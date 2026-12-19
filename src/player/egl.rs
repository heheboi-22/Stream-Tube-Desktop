//! Headless surfaceless EGL + OpenGL FBO ring backed by explicit linear GBM DMA-BUFs (Linux).
//! Dynamically loads `libEGL.so.1`, `libGL.so.1`, and `libgbm.so.1` at runtime (no C build deps).
#![cfg(target_os = "linux")]
#![allow(non_camel_case_types)]

use anyhow::{Result, anyhow};
use gpui_kit::{DmaBufPlane, DmaBufSurface};
use libloading::Library;
use smallvec::SmallVec;
use std::ffi::{CStr, c_char, c_int, c_uint, c_void};
use std::fs::{File, OpenOptions};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::path::PathBuf;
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
type GbmDevice = *mut c_void;
type GbmBo = *mut c_void;

const DRM_FORMAT_ABGR8888: u32 = u32::from_le_bytes(*b"AB24");
const DRM_FORMAT_MOD_LINEAR: u64 = 0;
const DRM_FORMAT_MOD_INVALID: u64 = 0x00ff_ffff_ffff_ffff;

const GBM_BO_USE_RENDERING: u32 = 1 << 2;
const GBM_BO_USE_LINEAR: u32 = 1 << 4;

const EGL_FALSE: EGLBoolean = 0;
const EGL_NONE: EGLint = 0x3038;
const EGL_NO_DISPLAY: EGLDisplay = std::ptr::null_mut();
const EGL_NO_CONTEXT: EGLContext = std::ptr::null_mut();
const EGL_NO_SURFACE: EGLSurface = std::ptr::null_mut();
const EGL_NO_IMAGE_KHR: EGLImageKHR = std::ptr::null_mut();
const EGL_DEFAULT_DISPLAY: *mut c_void = std::ptr::null_mut();

const EGL_EXTENSIONS: EGLint = 0x3055;
const EGL_WIDTH: EGLint = 0x3057;
const EGL_HEIGHT: EGLint = 0x3056;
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
const EGL_PLATFORM_GBM_KHR: EGLenum = 0x31D7;
const EGL_PLATFORM_SURFACELESS_MESA: EGLenum = 0x31DD;
const EGL_LINUX_DMA_BUF_EXT: EGLenum = 0x3270;
const EGL_LINUX_DRM_FOURCC_EXT: EGLint = 0x3271;
const EGL_DMA_BUF_PLANE0_FD_EXT: EGLint = 0x3272;
const EGL_DMA_BUF_PLANE0_OFFSET_EXT: EGLint = 0x3273;
const EGL_DMA_BUF_PLANE0_PITCH_EXT: EGLint = 0x3274;
const EGL_DMA_BUF_PLANE0_MODIFIER_LO_EXT: EGLint = 0x3443;
const EGL_DMA_BUF_PLANE0_MODIFIER_HI_EXT: EGLint = 0x3444;

const GL_NO_ERROR: GLenum = 0;
const GL_TEXTURE_2D: GLenum = 0x0DE1;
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
const RING_INIT_SLOTS: usize = 4;
const RING_MAX_SLOTS: usize = 8;

struct GbmFns {
    _gbm_lib: Library,
    create_device: unsafe extern "C" fn(c_int) -> GbmDevice,
    device_destroy: unsafe extern "C" fn(GbmDevice),
    bo_create: unsafe extern "C" fn(GbmDevice, u32, u32, u32, u32) -> GbmBo,
    bo_create_with_modifiers:
        Option<unsafe extern "C" fn(GbmDevice, u32, u32, u32, *const u64, c_uint) -> GbmBo>,
    bo_create_with_modifiers2:
        Option<unsafe extern "C" fn(GbmDevice, u32, u32, u32, *const u64, c_uint, u32) -> GbmBo>,
    bo_destroy: unsafe extern "C" fn(GbmBo),
    bo_get_fd: unsafe extern "C" fn(GbmBo) -> c_int,
    bo_get_stride: unsafe extern "C" fn(GbmBo) -> u32,
    bo_get_offset: unsafe extern "C" fn(GbmBo, c_int) -> u32,
    bo_get_modifier: Option<unsafe extern "C" fn(GbmBo) -> u64>,
}

impl GbmFns {
    fn load() -> Result<Self> {
        unsafe {
            let gbm_lib = Library::new("libgbm.so.1")
                .or_else(|_| Library::new("libgbm.so"))
                .map_err(|e| anyhow!("load libgbm: {e}"))?;

            macro_rules! gbm_sym {
                ($n:literal) => {
                    *gbm_lib
                        .get(concat!($n, "\0").as_bytes())
                        .map_err(|e| anyhow!("missing {}: {e}", $n))?
                };
            }

            let bo_create_with_modifiers = gbm_lib
                .get::<unsafe extern "C" fn(GbmDevice, u32, u32, u32, *const u64, c_uint) -> GbmBo>(
                    b"gbm_bo_create_with_modifiers\0",
                )
                .ok()
                .map(|s| *s);
            let bo_create_with_modifiers2 = gbm_lib
                .get::<unsafe extern "C" fn(
                    GbmDevice,
                    u32,
                    u32,
                    u32,
                    *const u64,
                    c_uint,
                    u32,
                ) -> GbmBo>(b"gbm_bo_create_with_modifiers2\0")
                .ok()
                .map(|s| *s);
            let bo_get_modifier = gbm_lib
                .get::<unsafe extern "C" fn(GbmBo) -> u64>(b"gbm_bo_get_modifier\0")
                .ok()
                .map(|s| *s);

            Ok(Self {
                create_device: gbm_sym!("gbm_create_device"),
                device_destroy: gbm_sym!("gbm_device_destroy"),
                bo_create: gbm_sym!("gbm_bo_create"),
                bo_create_with_modifiers,
                bo_create_with_modifiers2,
                bo_destroy: gbm_sym!("gbm_bo_destroy"),
                bo_get_fd: gbm_sym!("gbm_bo_get_fd"),
                bo_get_stride: gbm_sym!("gbm_bo_get_stride"),
                bo_get_offset: gbm_sym!("gbm_bo_get_offset"),
                bo_get_modifier,
                _gbm_lib: gbm_lib,
            })
        }
    }
}

fn open_gbm_device(gbm: &GbmFns) -> Result<(File, GbmDevice)> {
    let mut nodes: Vec<PathBuf> = std::fs::read_dir("/dev/dri")
        .map_err(|e| anyhow!("read /dev/dri: {e}"))?
        .filter_map(|entry| {
            let path = entry.ok()?.path();
            let name = path.file_name()?.to_str()?;
            name.starts_with("renderD").then_some(path)
        })
        .collect();
    nodes.sort();

    for path in nodes {
        if let Ok(file) = OpenOptions::new().read(true).write(true).open(&path) {
            let dev = unsafe { (gbm.create_device)(file.as_raw_fd()) };
            if !dev.is_null() {
                return Ok((file, dev));
            }
        }
    }
    Err(anyhow!("No usable DRM render node (/dev/dri/renderD*) for GBM"))
}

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
    // GL
    gl_gen_textures: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_delete_textures: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_bind_texture: unsafe extern "C" fn(GLenum, GLuint),
    gl_tex_parameteri: unsafe extern "C" fn(GLenum, GLenum, GLint),
    gl_egl_image_target_texture_2d: unsafe extern "C" fn(GLenum, EGLImageKHR),
    gl_gen_framebuffers: unsafe extern "C" fn(GLsizei, *mut GLuint),
    gl_delete_framebuffers: unsafe extern "C" fn(GLsizei, *const GLuint),
    gl_bind_framebuffer: unsafe extern "C" fn(GLenum, GLuint),
    gl_framebuffer_texture_2d: unsafe extern "C" fn(GLenum, GLenum, GLenum, GLuint, GLint),
    gl_check_framebuffer_status: unsafe extern "C" fn(GLenum) -> GLenum,
    gl_get_error: unsafe extern "C" fn() -> GLenum,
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
                gl_gen_textures: load_proc(get_proc_address, b"glGenTextures\0")?,
                gl_delete_textures: load_proc(get_proc_address, b"glDeleteTextures\0")?,
                gl_bind_texture: load_proc(get_proc_address, b"glBindTexture\0")?,
                gl_tex_parameteri: load_proc(get_proc_address, b"glTexParameteri\0")?,
                gl_egl_image_target_texture_2d: load_proc(
                    get_proc_address,
                    b"glEGLImageTargetTexture2DOES\0",
                )?,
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
                gl_get_error: load_proc(get_proc_address, b"glGetError\0")?,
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
    bo: GbmBo,
    surface: Arc<DmaBufSurface>,
}

/// Owns a thread-local surfaceless EGL OpenGL context and a triple-buffered FBO ring
/// backed by explicit linear (`DRM_FORMAT_MOD_LINEAR`) GBM DMA-BUFs.
pub(super) struct EglDmaBufContext {
    fns: EglFns,
    gbm: GbmFns,
    _drm_file: File,
    gbm_device: GbmDevice,
    display: EGLDisplay,
    context: EGLContext,
    has_import_modifiers: bool,
    slots: Vec<FboSlot>,
    size: (u32, u32),
    next_idx: usize,
    frame_generation: u64,
}

impl EglDmaBufContext {
    pub(super) fn new() -> Result<Self> {
        let fns = EglFns::load()?;
        let gbm = GbmFns::load()?;
        let (drm_file, gbm_device) = open_gbm_device(&gbm)?;

        unsafe {
            let mut display = EGL_NO_DISPLAY;
            if let Some(get_plat) = fns.get_platform_display {
                display = get_plat(EGL_PLATFORM_GBM_KHR, gbm_device, std::ptr::null());
                if display == EGL_NO_DISPLAY {
                    display = get_plat(
                        EGL_PLATFORM_SURFACELESS_MESA,
                        EGL_DEFAULT_DISPLAY,
                        std::ptr::null(),
                    );
                }
            }
            if display == EGL_NO_DISPLAY {
                display = (fns.get_display)(EGL_DEFAULT_DISPLAY);
            }
            if display == EGL_NO_DISPLAY {
                (gbm.device_destroy)(gbm_device);
                return Err(anyhow!("eglGetPlatformDisplay(GBM/SURFACELESS) failed"));
            }

            let (mut major, mut minor) = (0, 0);
            if (fns.initialize)(display, &mut major, &mut minor) == EGL_FALSE {
                (gbm.device_destroy)(gbm_device);
                return Err(anyhow!("eglInitialize failed"));
            }

            let exts_ptr = (fns.query_string)(display, EGL_EXTENSIONS);
            let exts = if exts_ptr.is_null() {
                ""
            } else {
                CStr::from_ptr(exts_ptr).to_str().unwrap_or("")
            };
            if !exts.contains("EGL_EXT_image_dma_buf_import")
                || !exts.contains("EGL_KHR_surfaceless_context")
            {
                (fns.terminate)(display);
                (gbm.device_destroy)(gbm_device);
                return Err(anyhow!(
                    "Missing required EGL extensions (need EGL_EXT_image_dma_buf_import + EGL_KHR_surfaceless_context)"
                ));
            }
            let has_import_modifiers = exts.contains("EGL_EXT_image_dma_buf_import_modifiers");

            if (fns.bind_api)(EGL_OPENGL_API) == EGL_FALSE {
                (fns.terminate)(display);
                (gbm.device_destroy)(gbm_device);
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
                (gbm.device_destroy)(gbm_device);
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
                (gbm.device_destroy)(gbm_device);
                return Err(anyhow!("eglCreateContext failed"));
            }

            if (fns.make_current)(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context) == EGL_FALSE {
                (fns.destroy_context)(display, context);
                (fns.terminate)(display);
                (gbm.device_destroy)(gbm_device);
                return Err(anyhow!("eglMakeCurrent(surfaceless) failed"));
            }

            Ok(Self {
                fns,
                gbm,
                _drm_file: drm_file,
                gbm_device,
                display,
                context,
                has_import_modifiers,
                slots: Vec::new(),
                size: (0, 0),
                next_idx: 0,
                frame_generation: 0,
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
        let mut new_slots = Vec::with_capacity(RING_INIT_SLOTS);
        for _ in 0..RING_INIT_SLOTS {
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
        // Prefer a slot not currently held by Player.gpu_frame or a GPUI Scene
        // so OpenGL never overwrites a DMA-BUF while Vulkan is sampling it.
        let len = self.slots.len();
        let mut chosen = None;
        for offset in 0..len {
            let idx = (self.next_idx + offset) % len;
            if Arc::strong_count(&self.slots[idx].surface) == 1 {
                chosen = Some(idx);
                break;
            }
        }

        let idx = match chosen {
            Some(idx) => idx,
            None if len < RING_MAX_SLOTS && self.size.0 > 0 && self.size.1 > 0 => {
                match self.create_slot(self.size.0, self.size.1) {
                    Ok(slot) => {
                        self.slots.push(slot);
                        self.slots.len() - 1
                    }
                    Err(e) => {
                        eprintln!("[mpv] Failed to grow DMA-BUF ring ({len} -> {}): {e:#}", len + 1);
                        self.next_idx % len
                    }
                }
            }
            None => self.next_idx % len,
        };

        self.next_idx = (idx + 1) % self.slots.len();
        self.frame_generation = self.frame_generation.wrapping_add(1);
        let generation = self.frame_generation;
        let slot = &mut self.slots[idx];
        if let Some(surface) = Arc::get_mut(&mut slot.surface) {
            surface.generation = generation;
        } else {
            let mut next = (*slot.surface).clone();
            next.generation = generation;
            slot.surface = Arc::new(next);
        }
        (slot.fbo as c_int, slot.surface.clone())
    }

    pub(super) fn finish(&self) {
        unsafe {
            (self.fns.gl_finish)();
        }
    }

    fn create_slot(&self, w: u32, h: u32) -> Result<FboSlot> {
        unsafe {
            let linear_mod = DRM_FORMAT_MOD_LINEAR;
            let bo = self
                .gbm
                .bo_create_with_modifiers2
                .map(|f| {
                    f(
                        self.gbm_device,
                        w,
                        h,
                        DRM_FORMAT_ABGR8888,
                        &linear_mod,
                        1,
                        GBM_BO_USE_RENDERING,
                    )
                })
                .filter(|p| !p.is_null())
                .or_else(|| {
                    self.gbm
                        .bo_create_with_modifiers
                        .map(|f| f(self.gbm_device, w, h, DRM_FORMAT_ABGR8888, &linear_mod, 1))
                        .filter(|p| !p.is_null())
                })
                .unwrap_or_else(|| {
                    (self.gbm.bo_create)(
                        self.gbm_device,
                        w,
                        h,
                        DRM_FORMAT_ABGR8888,
                        GBM_BO_USE_RENDERING | GBM_BO_USE_LINEAR,
                    )
                });
            if bo.is_null() {
                return Err(anyhow!("gbm_bo_create(AB24, LINEAR, {w}x{h}) failed"));
            }

            let raw_fd = (self.gbm.bo_get_fd)(bo);
            if raw_fd < 0 {
                (self.gbm.bo_destroy)(bo);
                return Err(anyhow!("gbm_bo_get_fd failed"));
            }
            let owned_fd = OwnedFd::from_raw_fd(raw_fd);
            let stride = (self.gbm.bo_get_stride)(bo);
            let offset = (self.gbm.bo_get_offset)(bo, 0);
            let queried_mod = self
                .gbm
                .bo_get_modifier
                .map(|f| f(bo))
                .unwrap_or(DRM_FORMAT_MOD_LINEAR);
            let modifier = if queried_mod == DRM_FORMAT_MOD_INVALID {
                DRM_FORMAT_MOD_LINEAR
            } else {
                queried_mod
            };

            let mut attribs = vec![
                EGL_WIDTH,
                w as EGLint,
                EGL_HEIGHT,
                h as EGLint,
                EGL_LINUX_DRM_FOURCC_EXT,
                DRM_FORMAT_ABGR8888 as EGLint,
                EGL_DMA_BUF_PLANE0_FD_EXT,
                owned_fd.as_raw_fd() as EGLint,
                EGL_DMA_BUF_PLANE0_OFFSET_EXT,
                offset as EGLint,
                EGL_DMA_BUF_PLANE0_PITCH_EXT,
                stride as EGLint,
            ];
            if self.has_import_modifiers {
                attribs.push(EGL_DMA_BUF_PLANE0_MODIFIER_LO_EXT);
                attribs.push((modifier & 0xffff_ffff) as u32 as EGLint);
                attribs.push(EGL_DMA_BUF_PLANE0_MODIFIER_HI_EXT);
                attribs.push((modifier >> 32) as u32 as EGLint);
            }
            attribs.push(EGL_NONE);

            let image = (self.fns.create_image_khr)(
                self.display,
                EGL_NO_CONTEXT,
                EGL_LINUX_DMA_BUF_EXT,
                std::ptr::null_mut(),
                attribs.as_ptr(),
            );
            if image == EGL_NO_IMAGE_KHR {
                (self.gbm.bo_destroy)(bo);
                return Err(anyhow!("eglCreateImageKHR(EGL_LINUX_DMA_BUF_EXT) failed"));
            }

            // Clear any prior GL error before binding the EGLImage to a texture.
            while (self.fns.gl_get_error)() != GL_NO_ERROR {}

            let mut tex: GLuint = 0;
            (self.fns.gl_gen_textures)(1, &mut tex);
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, tex);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            (self.fns.gl_tex_parameteri)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            (self.fns.gl_egl_image_target_texture_2d)(GL_TEXTURE_2D, image);
            let gl_err = (self.fns.gl_get_error)();
            (self.fns.gl_bind_texture)(GL_TEXTURE_2D, 0);
            if gl_err != GL_NO_ERROR {
                (self.fns.gl_delete_textures)(1, &tex);
                (self.fns.destroy_image_khr)(self.display, image);
                (self.gbm.bo_destroy)(bo);
                return Err(anyhow!(
                    "glEGLImageTargetTexture2DOES failed with GL error {gl_err:#x}"
                ));
            }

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
                (self.fns.destroy_image_khr)(self.display, image);
                (self.gbm.bo_destroy)(bo);
                return Err(anyhow!("GL framebuffer incomplete: {status:#x}"));
            }

            let mut planes = SmallVec::new();
            planes.push(DmaBufPlane {
                fd: Arc::new(owned_fd),
                offset,
                stride,
            });

            let surface = Arc::new(DmaBufSurface {
                id: NEXT_SURFACE_ID.fetch_add(1, Ordering::Relaxed),
                width: w,
                height: h,
                drm_format: DRM_FORMAT_ABGR8888,
                drm_modifier: modifier,
                planes,
                generation: 0,
            });

            Ok(FboSlot {
                fbo,
                tex,
                image,
                bo,
                surface,
            })
        }
    }

    fn destroy_slots(&mut self) {
        unsafe {
            for slot in self.slots.drain(..) {
                (self.fns.gl_delete_framebuffers)(1, &slot.fbo);
                (self.fns.gl_delete_textures)(1, &slot.tex);
                (self.fns.destroy_image_khr)(self.display, slot.image);
                (self.gbm.bo_destroy)(slot.bo);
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
            (self.gbm.device_destroy)(self.gbm_device);
        }
    }
}
