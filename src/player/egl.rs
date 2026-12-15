//! Headless surfaceless EGL + OpenGL FBO ring with Mesa DMA-BUF export (Linux).
//! Dynamically loads `libEGL.so.1` and `libGL.so.1` at runtime (no C build deps).
#![cfg(target_os = "linux")]
#![allow(non_camel_case_types)]

use anyhow::{Result, anyhow};
use gpui_kit::{DmaBufPlane, DmaBufSurface};
use libloading::Library;
use smallvec::SmallVec;
use std::ffi::{CStr, c_char, c_int, c_uint, c_void};
use std::os::fd::{FromRawFd, OwnedFd};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

type EGLDisplay = *mut c_void;
type EGLConfig = *mut c_void;
type EGLContext = *mut c_void;
type EGLSurface = *mut c_void;
type EGLImageKHR = *mut c_void;
type EGLClientBuffer = *mut c_void;
type EGLBoolean = c_uint;
type EGLenum = c_uint;
type EGLint = c_int;
type GLenum = c_uint;
type GLint = c_int;
type GLuint = c_uint;
type GLsizei = c_int;

const EGL_FALSE: EGLBoolean = 0;
const EGL_NONE: EGLint = 0x3038;
const EGL_NO_DISPLAY: EGLDisplay = std::ptr::null_mut();
const EGL_NO_CONTEXT: EGLContext = std::ptr::null_mut();
const EGL_NO_SURFACE: EGLSurface = std::ptr::null_mut();
const EGL_NO_IMAGE_KHR: EGLImageKHR = std::ptr::null_mut();
const EGL_DEFAULT_DISPLAY: *mut c_void = std::ptr::null_mut();

const EGL_EXTENSIONS: EGLint = 0x3055;
const EGL_RED_SIZE: EGLint = 0x3024;
const EGL_GREEN_SIZE: EGLint = 0x3023;
const EGL_BLUE_SIZE: EGLint = 0x3022;
const EGL_ALPHA_SIZE: EGLint = 0x3021;
const EGL_SURFACE_TYPE: EGLint = 0x3033;
const EGL_RENDERABLE_TYPE: EGLint = 0x3040;
const EGL_OPENGL_BIT: EGLint = 0x0008;
const EGL_OPENGL_API: EGLenum = 0x30A2;
const EGL_CONTEXT_MAJOR_VERSION: EGLint = 0x3098;
const EGL_CONTEXT_MINOR_VERSION: EGLint = 0x30FB;
const EGL_CONTEXT_OPENGL_PROFILE_MASK: EGLint = 0x30FD;
const EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT: EGLint = 0x0000_0001;
const EGL_PLATFORM_SURFACELESS_MESA: EGLenum = 0x31DD;
const EGL_GL_TEXTURE_2D_KHR: EGLenum = 0x30B1;

const GL_TEXTURE_2D: GLenum = 0x0DE1;
const GL_RGBA8: GLint = 0x8058;
const GL_RGBA: GLenum = 0x1908;
const GL_UNSIGNED_BYTE: GLenum = 0x1401;
const GL_TEXTURE_MIN_FILTER: GLenum = 0x2801;
const GL_TEXTURE_MAG_FILTER: GLenum = 0x2800;
const GL_TEXTURE_WRAP_S: GLenum = 0x2802;
const GL_TEXTURE_WRAP_T: GLenum = 0x2803;
const GL_LINEAR: GLint = 0x2601;
const GL_CLAMP_TO_EDGE: GLint = 0x812F;
const GL_FRAMEBUFFER: GLenum = 0x8D40;
const GL_COLOR_ATTACHMENT0: GLenum = 0x8CE0;
const GL_FRAMEBUFFER_COMPLETE: GLenum = 0x8CD5;

static NEXT_SURFACE_ID: AtomicU64 = AtomicU64::new(1);

struct EglFns {
    _egl_lib: Library,
    _gl_lib: Library,
    get_proc_address: unsafe extern "C" fn(*const c_char) -> *mut c_void,
    get_platform_display: Option<
        unsafe extern "C" fn(EGLenum, *mut c_void, *const isize) -> EGLDisplay,
    >,
    get_display: unsafe extern "C" fn(*mut c_void) -> EGLDisplay,
    initialize: unsafe extern "C" fn(EGLDisplay, *mut EGLint, *mut EGLint) -> EGLBoolean,
    terminate: unsafe extern "C" fn(EGLDisplay) -> EGLBoolean,
    bind_api: unsafe extern "C" fn(EGLenum) -> EGLBoolean,
    choose_config: unsafe extern "C" fn(
        EGLDisplay,
        *const EGLint,
        *mut EGLConfig,
        EGLint,
        *mut EGLint,
    ) -> EGLBoolean,
    create_context: unsafe extern "C" fn(
        EGLDisplay,
        EGLConfig,
        EGLContext,
        *const EGLint,
    ) -> EGLContext,
    destroy_context: unsafe extern "C" fn(EGLDisplay, EGLContext) -> EGLBoolean,
    make_current: unsafe extern "C" fn(
        EGLDisplay,
        EGLSurface,
        EGLSurface,
        EGLContext,
    ) -> EGLBoolean,
    query_string: unsafe extern "C" fn(EGLDisplay, EGLint) -> *const c_char,
    create_image_khr: unsafe extern "C" fn(
        EGLDisplay,
        EGLContext,
        EGLenum,
        EGLClientBuffer,
        *const EGLint,
    ) -> EGLImageKHR,
    destroy_image_khr: unsafe extern "C" fn(EGLDisplay, EGLImageKHR) -> EGLBoolean,
    export_dmabuf_query: unsafe extern "C" fn(
        EGLDisplay,
        EGLImageKHR,
        *mut c_int,
        *mut c_int,
        *mut u64,
    ) -> EGLBoolean,
    export_dmabuf_image: unsafe extern "C" fn(
        EGLDisplay,
        EGLImageKHR,
        *mut c_int,
        *mut EGLint,
        *mut EGLint,
    ) -> EGLBoolean,
    // GL
    gl_gen_textures: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_delete_textures: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_bind_texture: unsafe extern "C" fn(GLenum, GLuint),
    gl_tex_image_2d: unsafe extern "C" fn(
        GLenum,
        GLint,
        GLint,
        GLsizei,
        GLsizei,
        GLint,
        GLenum,
        GLenum,
        *const c_void,
    ),
    gl_tex_parameteri: unsafe extern "C" fn(GLenum, GLenum, GLint),
    gl_gen_framebuffers: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_delete_framebuffers: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_bind_framebuffer: unsafe extern "C" fn(GLenum, GLuint),
    gl_framebuffer_texture_2d: unsafe extern "C" fn(GLenum, GLenum, GLenum, GLuint, GLint),
    gl_check_framebuffer_status: unsafe extern "C" fn(GLenum) -> GLenum,
    gl_finish: unsafe extern "C" fn(),
}

unsafe fn load_proc<T>(
    get_proc: unsafe extern "C" fn(*const c_char) -> *mut c_void,
    name: &[u8],
) -> Result<T> {
    let ptr = unsafe { get_proc(name.as_ptr().cast()) };
    if ptr.is_null() {
        let s = CStr::from_bytes_with_nul(name)
            .map(|c| c.to_string_lossy().into_owned())
            .unwrap_or_default();
        return Err(anyhow!("EGL/GL symbol not found: {s}"));
    }
    Ok(unsafe { std::mem::transmute_copy(&ptr) })
}

impl EglFns {
    fn load() -> Result<Self> {
        unsafe {
            let egl_lib = Library::new("libEGL.so.1")
                .or_else(|_| Library::new("libEGL.so"))
                .map_err(|e| anyhow!("load libEGL: {e}"))?;
            let gl_lib = Library::new("libGL.so.1")
                .or_else(|_| Library::new("libOpenGL.so.0"))
                .or_else(|_| Library::new("libGL.so"))
                .map_err(|e| anyhow!("load libGL: {e}"))?;

            macro_rules! egl_sym {
                ($n:literal) => {
                    *egl_lib
                        .get(concat!($n, "\0").as_bytes())
                        .map_err(|e| anyhow!("missing {}: {e}", $n))?
                };
            }

            let get_proc_address: unsafe extern "C" fn(*const c_char) -> *mut c_void =
                egl_sym!("eglGetProcAddress");
            let get_platform_display = egl_lib
                .get::<unsafe extern "C" fn(EGLenum, *mut c_void, *const isize) -> EGLDisplay>(
                    b"eglGetPlatformDisplay\0",
                )
                .ok()
                .map(|s| *s);

            Ok(Self {
                get_proc_address,
                get_platform_display,
                get_display: egl_sym!("eglGetDisplay"),
                initialize: egl_sym!("eglInitialize"),
                terminate: egl_sym!("eglTerminate"),
                bind_api: egl_sym!("eglBindAPI"),
                choose_config: egl_sym!("eglChooseConfig"),
                create_context: egl_sym!("eglCreateContext"),
                destroy_context: egl_sym!("eglDestroyContext"),
                make_current: egl_sym!("eglMakeCurrent"),
                query_string: egl_sym!("eglQueryString"),
                create_image_khr: load_proc(get_proc_address, b"eglCreateImageKHR\0")?,
                destroy_image_khr: load_proc(get_proc_address, b"eglDestroyImageKHR\0")?,
                export_dmabuf_query: load_proc(
                    get_proc_address,
                    b"eglExportDMABUFImageQueryMESA\0",
                )?,
                export_dmabuf_image: load_proc(
                    get_proc_address,
                    b"eglExportDMABUFImageMESA\0",
                )?,
                gl_gen_textures: load_proc(get_proc_address, b"glGenTextures\0")?,
                gl_delete_textures: load_proc(get_proc_address, b"glDeleteTextures\0")?,
                gl_bind_texture: load_proc(get_proc_address, b"glBindTexture\0")?,
                gl_tex_image_2d: load_proc(get_proc_address, b"glTexImage2D\0")?,
                gl_tex_parameteri: load_proc(get_proc_address, b"glTexParameteri\0")?,
                gl_gen_framebuffers: load_proc(get_proc_address, b"glGenFramebuffers\0")?,
                gl_delete_framebuffers: load_proc(get_proc_address, b"glDeleteFramebuffers\0")?,
                gl_bind_framebuffer: load_proc(get_proc_address, b"glBindFramebuffer\0")?,
                gl_framebuffer_texture_2d: load_proc(
                    get_proc_address,
                    b"glFramebufferTexture2D\0",
                )?,
                gl_check_framebuffer_status: load_proc(
                    get_proc_address,
                    b"glCheckFramebufferStatus\0",
                )?,
                gl_finish: load_proc(get_proc_address, b"glFinish\0")?,
                _egl_lib: egl_lib,
                _gl_lib: gl_lib,
            })
        }
    }
}

struct FboSlot {
    fbo: GLuint,
    tex: GLuint,
    image: EGLImageKHR,
    surface: Arc<DmaBufSurface>,
}

/// Owns a thread-local surfaceless EGL OpenGL context and a triple-buffered FBO ring
/// whose backing textures are exported as Linux DMA-BUFs.
pub(super) struct EglDmaBufContext {
    fns: EglFns,
    display: EGLDisplay,
    context: EGLContext,
    slots: Vec<FboSlot>,
    size: (u32, u32),
    next_idx: usize,
}

impl EglDmaBufContext {
    pub(super) fn new() -> Result<Self> {
        let fns = EglFns::load()?;
        unsafe {
            let display = if let Some(get_plat) = fns.get_platform_display {
                get_plat(
                    EGL_PLATFORM_SURFACELESS_MESA,
                    EGL_DEFAULT_DISPLAY,
                    std::ptr::null(),
                )
            } else {
                (fns.get_display)(EGL_DEFAULT_DISPLAY)
            };
            if display == EGL_NO_DISPLAY {
                return Err(anyhow!("eglGetPlatformDisplay(SURFACELESS_MESA) failed"));
            }

            let (mut major, mut minor) = (0, 0);
            if (fns.initialize)(display, &mut major, &mut minor) == EGL_FALSE {
                return Err(anyhow!("eglInitialize failed"));
            }

            let exts_ptr = (fns.query_string)(display, EGL_EXTENSIONS);
            let exts = if exts_ptr.is_null() {
                ""
            } else {
                CStr::from_ptr(exts_ptr).to_str().unwrap_or("")
            };
            if !exts.contains("EGL_MESA_image_dma_buf_export")
                || !exts.contains("EGL_KHR_surfaceless_context")
            {
                (fns.terminate)(display);
                return Err(anyhow!(
                    "Missing required EGL extensions (need EGL_MESA_image_dma_buf_export + EGL_KHR_surfaceless_context)"
                ));
            }

            if (fns.bind_api)(EGL_OPENGL_API) == EGL_FALSE {
                (fns.terminate)(display);
                return Err(anyhow!("eglBindAPI(OPENGL) failed"));
            }

            let config_attribs = [
                EGL_SURFACE_TYPE,
                0,
                EGL_RENDERABLE_TYPE,
                EGL_OPENGL_BIT,
                EGL_RED_SIZE,
                8,
                EGL_GREEN_SIZE,
                8,
                EGL_BLUE_SIZE,
                8,
                EGL_ALPHA_SIZE,
                8,
                EGL_NONE,
            ];
            let mut config: EGLConfig = std::ptr::null_mut();
            let mut num_configs: EGLint = 0;
            if (fns.choose_config)(display, config_attribs.as_ptr(), &mut config, 1, &mut num_configs)
                == EGL_FALSE
                || num_configs < 1
            {
                (fns.terminate)(display);
                return Err(anyhow!("eglChooseConfig failed"));
            }

            let ctx_attribs = [
                EGL_CONTEXT_MAJOR_VERSION,
                3,
                EGL_CONTEXT_MINOR_VERSION,
                3,
                EGL_CONTEXT_OPENGL_PROFILE_MASK,
                EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT,
                EGL_NONE,
            ];
            let context =
                (fns.create_context)(display, config, EGL_NO_CONTEXT, ctx_attribs.as_ptr());
            if context == EGL_NO_CONTEXT {
                (fns.terminate)(display);
                return Err(anyhow!("eglCreateContext failed"));
            }

            if (fns.make_current)(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context) == EGL_FALSE {
                (fns.destroy_context)(display, context);
                (fns.terminate)(display);
                return Err(anyhow!("eglMakeCurrent(surfaceless) failed"));
            }

            Ok(Self {
                fns,
                display,
                context,
                slots: Vec::new(),
                size: (0, 0),
                next_idx: 0,
            })
        }
    }

    pub(super) fn get_proc_address_fn(&self) -> unsafe extern "C" fn(*const c_char) -> *mut c_void {
        self.fns.get_proc_address
    }

    pub(super) fn ensure_ring(&mut self, w: u32, h: u32) -> Result<()> {
        if self.size == (w, h) && !self.slots.is_empty() {
            return Ok(());
        }
        self.destroy_slots();
        let mut new_slots = Vec::with_capacity(3);
        for _ in 0..3 {
            match self.create_slot(w, h) {
                Ok(slot) => new_slots.push(slot),
                Err(e) => {
                    self.slots = new_slots;
                    self.destroy_slots();
                    return Err(e);
                }
            }
        }
        self.slots = new_slots;
        self.size = (w, h);
        self.next_idx = 0;
        Ok(())
    }

    pub(super) fn next_slot(&mut self) -> (c_int, Arc<DmaBufSurface>) {
        let idx = self.next_idx % self.slots.len();
        self.next_idx = (idx + 1) % self.slots.len();
        let slot = &self.slots[idx];
        (slot.fbo as c_int, slot.surface.clone())
    }

    pub(super) fn finish(&self) {
        unsafe {
            (self.fns.gl_finish)();
        }
    }

    fn create_slot(&self, w: u32, h: u32) -> Result<FboSlot> {
        unsafe {
            let mut tex: GLuint = 0;
            (self.fns.gl_gen_textures)(1, &mut tex);
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, tex);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            (self.fns.gl_tex_image_2d)(
                GL_TEXTURE_2D,
                0,
                GL_RGBA8,
                w as GLsizei,
                h as GLsizei,
                0,
                GL_RGBA,
                GL_UNSIGNED_BYTE,
                std::ptr::null(),
            );
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, 0);

            let mut fbo: GLuint = 0;
            (self.fns.gl_gen_framebuffers)(1, &mut fbo);
            (self.fns.gl_bind_framebuffer)(GL_FRAMEBUFFER, fbo);
            (self.fns.gl_framebuffer_texture_2d)(
                GL_FRAMEBUFFER,
                GL_COLOR_ATTACHMENT0,
                GL_TEXTURE_2D,
                tex,
                0,
            );
            let status = (self.fns.gl_check_framebuffer_status)(GL_FRAMEBUFFER);
            (self.fns.gl_bind_framebuffer)(GL_FRAMEBUFFER, 0);
            if status != GL_FRAMEBUFFER_COMPLETE {
                (self.fns.gl_delete_framebuffers)(1, &fbo);
                (self.fns.gl_delete_textures)(1, &tex);
                return Err(anyhow!("GL framebuffer incomplete: {status:#x}"));
            }

            let image = (self.fns.create_image_khr)(
                self.display,
                self.context,
                EGL_GL_TEXTURE_2D_KHR,
                tex as usize as EGLClientBuffer,
                std::ptr::null(),
            );
            if image == EGL_NO_IMAGE_KHR {
                (self.fns.gl_delete_framebuffers)(1, &fbo);
                (self.fns.gl_delete_textures)(1, &tex);
                return Err(anyhow!("eglCreateImageKHR(EGL_GL_TEXTURE_2D_KHR) failed"));
            }

            let mut fourcc: c_int = 0;
            let mut num_planes: c_int = 0;
            let mut modifier: u64 = 0;
            if (self.fns.export_dmabuf_query)(
                self.display,
                image,
                &mut fourcc,
                &mut num_planes,
                &mut modifier,
            ) == EGL_FALSE
                || num_planes <= 0
                || num_planes > 4
            {
                (self.fns.destroy_image_khr)(self.display, image);
                (self.fns.gl_delete_framebuffers)(1, &fbo);
                (self.fns.gl_delete_textures)(1, &tex);
                return Err(anyhow!(
                    "eglExportDMABUFImageQueryMESA failed (planes={num_planes})"
                ));
            }

            let mut fds = [-1 as c_int; 4];
            let mut strides = [0 as EGLint; 4];
            let mut offsets = [0 as EGLint; 4];
            if (self.fns.export_dmabuf_image)(
                self.display,
                image,
                fds.as_mut_ptr(),
                strides.as_mut_ptr(),
                offsets.as_mut_ptr(),
            ) == EGL_FALSE
            {
                (self.fns.destroy_image_khr)(self.display, image);
                (self.fns.gl_delete_framebuffers)(1, &fbo);
                (self.fns.gl_delete_textures)(1, &tex);
                return Err(anyhow!("eglExportDMABUFImageMESA failed"));
            }

            let mut planes = SmallVec::new();
            for i in 0..(num_planes as usize) {
                if fds[i] < 0 {
                    for fd in &fds[i..(num_planes as usize)] {
                        if *fd >= 0 {
                            let _ = OwnedFd::from_raw_fd(*fd);
                        }
                    }
                    (self.fns.destroy_image_khr)(self.display, image);
                    (self.fns.gl_delete_framebuffers)(1, &fbo);
                    (self.fns.gl_delete_textures)(1, &tex);
                    return Err(anyhow!("eglExportDMABUFImageMESA returned invalid fd"));
                }
                planes.push(DmaBufPlane {
                    fd: Arc::new(OwnedFd::from_raw_fd(fds[i])),
                    offset: offsets[i].max(0) as u32,
                    stride: strides[i].max(0) as u32,
                });
            }

            let surface = Arc::new(DmaBufSurface {
                id: NEXT_SURFACE_ID.fetch_add(1, Ordering::Relaxed),
                width: w,
                height: h,
                drm_format: fourcc as u32,
                drm_modifier: modifier,
                planes,
                generation: 0,
            });

            Ok(FboSlot {
                fbo,
                tex,
                image,
                surface,
            })
        }
    }

    fn destroy_slots(&mut self) {
        unsafe {
            for slot in self.slots.drain(..) {
                (self.fns.destroy_image_khr)(self.display, slot.image);
                (self.fns.gl_delete_framebuffers)(1, &slot.fbo);
                (self.fns.gl_delete_textures)(1, &slot.tex);
            }
        }
        self.size = (0, 0);
        self.next_idx = 0;
    }
}

impl Drop for EglDmaBufContext {
    fn drop(&mut self) {
        self.destroy_slots();
        unsafe {
            let _ = (self.fns.make_current)(
                self.display,
                EGL_NO_SURFACE,
                EGL_NO_SURFACE,
                EGL_NO_CONTEXT,
            );
            let _ = (self.fns.destroy_context)(self.display, self.context);
            let _ = (self.fns.terminate)(self.display);
        }
    }
}
