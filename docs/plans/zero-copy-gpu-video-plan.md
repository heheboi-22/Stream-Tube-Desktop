# Rencana Implementasi: Zero-Copy GPU Video Pipeline (`libmpv` EGL → DMA-BUF → `wgpu` Vulkan)

## Latar Belakang & Tujuan

Saat ini StreamTube menjalankan `libmpv` dengan software render API (`api = "sw"`) dan `hwdec = "auto-copy"`. Setiap frame video disalin dari GPU ke RAM, dikonversi warnanya oleh CPU (`libswscale`), disalin ulang untuk menimpa alpha channel (~8 MB per frame di 1080p), lalu diunggah ulang sebagai `RenderImage` baru ke GPU. Saat CPU terbebani 100% (misalnya `cargo build` / kompilasi Rust), thread `mpv-render` dan UI kehabisan jatah CPU sehingga video patah-patah.

Tujuan implementasi ini adalah mengganti jalur render di Linux menjadi **zero-copy di VRAM** (setara browser modern) dengan tetap mempertahankan 100% integrasi UI GPUI (scroll, kontrol player, subtitle, rounded corners, aspect-ratio crop, dan PiP), serta fallback otomatis ke jalur `sw` pada platform/driver yang tidak mendukung.

## Verifikasi Environment Lokal

- **GPU:** AMD Radeon 610M (Mendocino / RDNA2), `radeonsi` + `libvulkan_radeon.so` (RADV, Mesa 26.3.1)
- **libmpv:** `2.6.0` (`libmpv.so.2`)
- **EGL:** 1.5 Surfaceless platform dengan `EGL_KHR_surfaceless_context`, `EGL_MESA_image_dma_buf_export`, `EGL_EXT_image_dma_buf_import_modifiers`
- **GPUI Renderer:** `vendor/gpui-pre-wgpu` (`wgpu 30.0.1` + Vulkan)

---

## Arsitektur Jalur Frame

```text
YouTube stream
  → libmpv (hwdec=auto / VA-API decode di GPU)
  → mpv_render_context (MPV_RENDER_API_TYPE_OPENGL, headless EGL surfaceless)
  → Triple-buffered GL_TEXTURE_2D + FBO (di VRAM)
  → Export DMA-BUF fd (sekali per ukuran/resize via eglExportDMABUFImageMESA)
  → Import ke wgpu Vulkan (sekali per slot via VK_EXT_external_memory_dma_buf + wgpu::hal)
  → WgpuRenderer menggambar wgpu::Texture langsung di PrimitiveBatch::Surfaces (dengan rounded corners & clip)
```

- **0 byte** salinan piksel ke RAM per frame.
- **0** konversi warna `libswscale` di CPU.
- **0** alokasi `Vec<u8>` / pembuatan `RenderImage` baru per frame.

---

## Rincian Perubahan per Komponen

### Tahap 1: Vulkan External Memory / DMA-BUF di `vendor/gpui-pre-wgpu`

1. **`vendor/gpui-pre-wgpu/Cargo.toml`**
   - Tambahkan dependensi Linux-only: `ash` (versi sesuai `Cargo.lock` agar tidak duplikat) dan `wgpu-hal` jika belum terekspos langsung lewat `wgpu::hal`.
2. **`vendor/gpui-pre-wgpu/src/wgpu_context.rs`**
   - Pada `create_device` (Linux + `wgpu::Backend::Vulkan`), gunakan `adapter.as_hal::<wgpu::hal::api::Vulkan>()` + `open_with_callback` untuk mengaktifkan ekstensi Vulkan berikut bila didukung `VkPhysicalDevice`:
     - `VK_KHR_external_memory_fd`
     - `VK_EXT_external_memory_dma_buf`
     - `VK_EXT_image_drm_format_modifier`
   - Bungkus kembali menjadi `(wgpu::Device, wgpu::Queue)` lewat `adapter.create_device_from_hal`.
   - Simpan flag `supports_dmabuf_import: bool` di `WgpuContext`. Jika ekstensi tidak tersedia atau backend bukan Vulkan, fallback mulus ke `adapter.request_device(...)`.

### Tahap 2: Primitif External Surface di `vendor/gpui-pre`

1. **`vendor/gpui-pre/src/elements/surface.rs` & `vendor/gpui-pre/src/scene.rs`**
   - Tambahkan tipe Linux-only:
     - `DmaBufPlane { fd: Arc<OwnedFd>, offset: u32, stride: u32 }`
     - `DmaBufSurface { id: u64, width: u32, height: u32, drm_format: u32, drm_modifier: u64, planes: SmallVec<[DmaBufPlane; 4]>, generation: u64 }`
   - Perluas `PaintSurface` agar membawa `corner_radii: Corners<ScaledPixels>` dan `content_mask` (serta `DmaBufSurface` di Linux).
2. **`vendor/gpui-pre/src/window.rs`**
   - Tambahkan/perluas `window.paint_dma_buf_surface(clip, bounds, corner_radii, surface)` (atau perluas `paint_surface`) dan hook pembersihan `drop_external_surface(id: u64)` agar slot tekstur yang sudah tidak dipakai (misal saat resize atau ganti video) langsung dibebaskan dari cache renderer.

### Tahap 3: Importer & Shader DMA-BUF di `vendor/gpui-pre-wgpu`

1. **`vendor/gpui-pre-wgpu/src/dmabuf.rs` (modul baru, `#[cfg(target_os = "linux")]`)**
   - Kelola cache `HashMap<u64, ImportedDmaBufTexture>` (berisi `wgpu::Texture`, `wgpu::TextureView`, `wgpu::BindGroup`, serta handle `vk::DeviceMemory` untuk cleanup saat `Drop`).
   - Saat `DmaBufSurface.id` baru ditemui:
     - `dup()` file descriptor plane (karena `vkAllocateMemory` mengambil alih ownership fd).
     - Buat `vk::Image` dengan `VkExternalMemoryImageCreateInfo` (`DMA_BUF_BIT_EXT`) + `VkImageDrmFormatModifierExplicitCreateInfoEXT`.
     - Import memori lewat `VkImportMemoryFdInfoKHR` dan bind ke `vk::Image`.
     - Bungkus ke `wgpu::Texture` via `device.create_texture_from_hal::<wgpu::hal::api::Vulkan>(...)`.
   - Sediakan fungsi evict/drop untuk `id` yang sudah di-retire saat resize atau shutdown.
2. **`vendor/gpui-pre-wgpu/src/shaders.wgsl` & `src/wgpu_renderer.rs`**
   - Tambahkan pipeline + shader `vs_external_surface` / `fs_external_surface` untuk RGBA/BGRA 2D texture dengan dukungan `bounds`, `content_mask`, dan SDF `corner_radii`.
   - Implementasikan `PrimitiveBatch::Surfaces(surfaces)` di `WgpuRenderer::draw`.

### Tahap 4: `libmpv` OpenGL/EGL Render Context + Triple Buffer di `src/player/mpv.rs`

1. **Dynamic EGL/GL Loader (`src/player/egl.rs`, `#[cfg(target_os = "linux")]`)**
   - Load `libEGL.so.1` dan `libGL.so.1` secara dinamis dengan `libloading` (tanpa dependensi C build-time).
   - Buat headless EGL context via `EGL_PLATFORM_SURFACELESS_MESA` + `EGL_KHR_surfaceless_context`.
   - Sediakan helper untuk membuat 3 slot `(GLuint fbo, GLuint tex, Arc<DmaBufSurface>)` berukuran `(w, h)` dan mengekspornya via `eglCreateImageKHR` + `eglExportDMABUFImageQueryMESA` + `eglExportDMABUFImageMESA`.
2. **`src/player/mpv.rs`**
   - Tambahkan konstanta & binding `MPV_RENDER_API_TYPE_OPENGL`, `MPV_RENDER_PARAM_OPENGL_INIT_PARAMS`, `MPV_RENDER_PARAM_OPENGL_FBO`, `MPV_RENDER_PARAM_FLIP_Y`.
   - Di thread `mpv-render`:
     - Coba inisialisasi jalur GPU (EGL + `mpv_render_context` `"opengl"`).
     - Jika sukses: render tiap frame ke slot ring berikutnya `(idx + 1) % 3`, sinkronkan dengan `glFlush()` / EGL fence sync, dan publish `Arc<DmaBufSurface>`.
     - Jika gagal (driver/platform tidak mendukung): otomatis fallback ke jalur `"sw"`.
   - Catat `hwdec` mode yang dipakai: `"auto"` (zero-copy) saat jalur GPU aktif, `"auto-copy"` saat fallback `"sw"`.
3. **Optimasi Ringan Jalur Fallback `"sw"`**
   - Tambahkan recycling buffer pool kecil untuk `VideoFrame.data` agar fallback `"sw"` tidak melakukan `malloc` 8 MB setiap frame.

### Tahap 5: Integrasi `src/player/controller.rs` & `src/player/view.rs`

1. **`src/player/controller.rs`**
   - Ganti `frame: Option<Arc<RenderImage>>` menjadi enum `PlayerFrame { Cpu(Arc<RenderImage>), Gpu(Arc<DmaBufSurface>) }`.
   - Set opsi mpv `hwdec=auto` ketika GPU render aktif dan `s.hwdec == true`.
   - Untuk `ambient_mode` & `aspect_mode == "auto"` pada jalur GPU: ambil sampel downsample kecil (mis. 16×9 / 32×18) maksimal 1×/detik di thread `mpv-render` atau nonaktifkan readback full-res agar tidak mengganggu zero-copy.
2. **`src/player/view.rs`**
   - Di `canvas` paint callback (baris 608–623), cabang berdasarkan `PlayerFrame`:
     - `PlayerFrame::Gpu(surface)` → panggil `window.paint_dma_buf_surface(clip, image, corners, surface)`.
     - `PlayerFrame::Cpu(img)` → tetap `window.paint_image(clip, image, corners, img, 0, false)`.
3. **Stats for Nerds / Diagnostics**
   - Tampilkan indikator jalur render (`GPU zero-copy (DMA-BUF)` vs `CPU software`) di overlay Stats for Nerds agar mudah diverifikasi.

---

## Rencana Verifikasi & Uji Coba

1. **Build & Unit Test:** `cargo check` dan `cargo test` memastikan tidak ada regresi kompilasi atau tes di `view.rs` / `mpv.rs`.
2. **Verifikasi Jalur Aktif:** Putar video 1080p60 & 4K60, cek Stats for Nerds bahwa `hwdec` aktif (`vaapi`) dan render mode adalah `GPU zero-copy (DMA-BUF)`.
3. **Stress Test Kompilasi Rust:** Putar video 1080p60 sambil menjalankan `cargo build --release` pada proyek Rust lain — pastikan tidak ada stutter/dropped frames signifikan dan penggunaan CPU proses `streamtube` tetap rendah.
4. **Uji UI & Edge Cases:**
   - Resize window, toggle Theater Mode, Fullscreen, Mini-player (rounded top corners), PiP, dan swap komentar/rekomendasi.
   - Pastikan tidak ada VRAM leak saat resize berulang atau ganti-ganti video.
   - Uji fallback dengan env override (mis. `STREAMTUBE_FORCE_SW_RENDER=1`) untuk memastikan jalur `"sw"` tetap berfungsi normal.
