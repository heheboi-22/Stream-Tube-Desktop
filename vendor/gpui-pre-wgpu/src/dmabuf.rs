//! Zero-copy Linux DMA-BUF → Vulkan (`wgpu::Texture`) importer and cache.
#![cfg(target_os = "linux")]

use anyhow::{Context as _, Result, anyhow};
use ash::vk;
use collections::FxHashMap;
use gpui::DmaBufSurface;
use std::os::fd::AsRawFd;

const DRM_FORMAT_ABGR8888: u32 = u32::from_le_bytes(*b"AB24");
const DRM_FORMAT_XBGR8888: u32 = u32::from_le_bytes(*b"XB24");
const DRM_FORMAT_ARGB8888: u32 = u32::from_le_bytes(*b"AR24");
const DRM_FORMAT_XRGB8888: u32 = u32::from_le_bytes(*b"XR24");
const DRM_FORMAT_MOD_INVALID: u64 = 0x00ff_ffff_ffff_ffff;

pub(crate) struct ImportedDmaBuf {
    pub(crate) _texture: wgpu::Texture,
    pub(crate) _view: wgpu::TextureView,
    pub(crate) bind_group: wgpu::BindGroup,
    pub(crate) generation: u64,
    pub(crate) last_used_frame: u64,
}

#[derive(Default)]
pub(crate) struct DmaBufTextureCache {
    entries: FxHashMap<u64, ImportedDmaBuf>,
    frame_counter: u64,
}

impl DmaBufTextureCache {
    pub(crate) fn begin_frame(&mut self) {
        self.frame_counter = self.frame_counter.wrapping_add(1);
    }

    pub(crate) fn get_or_import(
        &mut self,
        device: &wgpu::Device,
        surface_layout: &wgpu::BindGroupLayout,
        params_buffer: &wgpu::Buffer,
        params_size: std::num::NonZeroU64,
        sampler: &wgpu::Sampler,
        surface: &DmaBufSurface,
    ) -> Result<()> {
        let frame = self.frame_counter;
        if let Some(entry) = self.entries.get_mut(&surface.id) {
            if entry.generation == surface.generation {
                entry.last_used_frame = frame;
                return Ok(());
            }
        }

        let texture = import_dmabuf_texture(device, surface)?;
        let view = texture.create_view(&wgpu::TextureViewDescriptor::default());
        let bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("dmabuf_surface_bind_group"),
            layout: surface_layout,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: wgpu::BindingResource::Buffer(wgpu::BufferBinding {
                        buffer: params_buffer,
                        offset: 0,
                        size: Some(params_size),
                    }),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::TextureView(&view),
                },
                wgpu::BindGroupEntry {
                    binding: 2,
                    resource: wgpu::BindingResource::Sampler(sampler),
                },
            ],
        });
        self.entries.insert(
            surface.id,
            ImportedDmaBuf {
                _texture: texture,
                _view: view,
                bind_group,
                generation: surface.generation,
                last_used_frame: frame,
            },
        );
        Ok(())
    }

    pub(crate) fn get(&self, id: u64) -> Option<&wgpu::BindGroup> {
        self.entries.get(&id).map(|e| &e.bind_group)
    }

    pub(crate) fn evict_stale(&mut self) {
        if self.entries.is_empty() {
            return;
        }
        let now = self.frame_counter;
        // Drop entries unused for >120 frames (~2s at 60fps), or aggressively if cache grows >12.
        let max_age = if self.entries.len() > 12 { 16 } else { 120 };
        self.entries
            .retain(|_, entry| now.wrapping_sub(entry.last_used_frame) <= max_age);
    }
}

fn map_drm_format(fourcc: u32) -> Result<(vk::Format, wgpu::TextureFormat)> {
    match fourcc {
        DRM_FORMAT_ABGR8888 | DRM_FORMAT_XBGR8888 => {
            Ok((vk::Format::R8G8B8A8_UNORM, wgpu::TextureFormat::Rgba8Unorm))
        }
        DRM_FORMAT_ARGB8888 | DRM_FORMAT_XRGB8888 => {
            Ok((vk::Format::B8G8R8A8_UNORM, wgpu::TextureFormat::Bgra8Unorm))
        }
        other => Err(anyhow!("Unsupported DMA-BUF DRM fourcc: {other:#010x}")),
    }
}

fn import_dmabuf_texture(
    device: &wgpu::Device,
    surface: &DmaBufSurface,
) -> Result<wgpu::Texture> {
    if surface.planes.is_empty() {
        return Err(anyhow!("DMA-BUF surface has no planes"));
    }
    let (vk_format, wgpu_format) = map_drm_format(surface.drm_format)?;
    let width = surface.width.max(1);
    let height = surface.height.max(1);

    let hal_tex = unsafe {
        let hal_device = device
            .as_hal::<wgpu::hal::api::Vulkan>()
            .ok_or_else(|| anyhow!("wgpu device is not Vulkan"))?;
        let raw_device = hal_device.raw_device();
        let raw_instance = hal_device.shared_instance().raw_instance();
        let physical_device = hal_device.raw_physical_device();

        let ext_mem_fd = ash::khr::external_memory_fd::Device::new(raw_instance, raw_device);

        let mut ext_mem_img = vk::ExternalMemoryImageCreateInfo::default()
            .handle_types(vk::ExternalMemoryHandleTypeFlags::DMA_BUF_EXT);

        let plane_layouts: Vec<vk::SubresourceLayout> = surface
            .planes
            .iter()
            .map(|p| vk::SubresourceLayout {
                offset: u64::from(p.offset),
                size: 0,
                row_pitch: u64::from(p.stride),
                array_pitch: 0,
                depth_pitch: 0,
            })
            .collect();

        let use_modifier = surface.drm_modifier != DRM_FORMAT_MOD_INVALID;
        let mut mod_info = vk::ImageDrmFormatModifierExplicitCreateInfoEXT::default()
            .drm_format_modifier(surface.drm_modifier)
            .plane_layouts(&plane_layouts);

        let mut img_info = vk::ImageCreateInfo::default()
            .image_type(vk::ImageType::TYPE_2D)
            .format(vk_format)
            .extent(vk::Extent3D {
                width,
                height,
                depth: 1,
            })
            .mip_levels(1)
            .array_layers(1)
            .samples(vk::SampleCountFlags::TYPE_1)
            .tiling(if use_modifier {
                vk::ImageTiling::DRM_FORMAT_MODIFIER_EXT
            } else {
                // DRM_FORMAT_MOD_INVALID indicates driver-private implicit tiling
                // (e.g. Mesa RadeonSI/AMD GEM BO metadata); OPTIMAL lets Vulkan
                // query the kernel BO tiling instead of misreading tiled data as linear.
                vk::ImageTiling::OPTIMAL
            })
            .usage(vk::ImageUsageFlags::SAMPLED)
            .sharing_mode(vk::SharingMode::EXCLUSIVE)
            .initial_layout(vk::ImageLayout::UNDEFINED)
            .push_next(&mut ext_mem_img);

        if use_modifier {
            img_info = img_info.push_next(&mut mod_info);
        }

        let vk_image = raw_device
            .create_image(&img_info, None)
            .context("vkCreateImage for DMA-BUF failed")?;

        let mem_reqs = raw_device.get_image_memory_requirements(vk_image);

        let dup_fd = libc::dup(surface.planes[0].fd.as_raw_fd());
        if dup_fd < 0 {
            raw_device.destroy_image(vk_image, None);
            return Err(anyhow!("dup() on DMA-BUF fd failed"));
        }

        let mut fd_props = vk::MemoryFdPropertiesKHR::default();
        if let Err(e) = ext_mem_fd.get_memory_fd_properties(
            vk::ExternalMemoryHandleTypeFlags::DMA_BUF_EXT,
            dup_fd,
            &mut fd_props,
        ) {
            libc::close(dup_fd);
            raw_device.destroy_image(vk_image, None);
            return Err(anyhow!("vkGetMemoryFdPropertiesKHR failed: {e}"));
        }

        let mem_props = raw_instance.get_physical_device_memory_properties(physical_device);
        let type_mask = mem_reqs.memory_type_bits & fd_props.memory_type_bits;
        let memory_type_index = find_memory_type(&mem_props, type_mask).ok_or_else(|| {
            libc::close(dup_fd);
            raw_device.destroy_image(vk_image, None);
            anyhow!(
                "No compatible Vulkan memory type for DMA-BUF (img={:#x}, fd={:#x})",
                mem_reqs.memory_type_bits,
                fd_props.memory_type_bits
            )
        })?;

        let mut import_info = vk::ImportMemoryFdInfoKHR::default()
            .handle_type(vk::ExternalMemoryHandleTypeFlags::DMA_BUF_EXT)
            .fd(dup_fd);
        let mut dedicated_info = vk::MemoryDedicatedAllocateInfo::default().image(vk_image);
        let alloc_info = vk::MemoryAllocateInfo::default()
            .allocation_size(mem_reqs.size)
            .memory_type_index(memory_type_index)
            .push_next(&mut import_info)
            .push_next(&mut dedicated_info);

        let vk_memory = match raw_device.allocate_memory(&alloc_info, None) {
            Ok(mem) => mem,
            Err(e) => {
                libc::close(dup_fd);
                raw_device.destroy_image(vk_image, None);
                return Err(anyhow!("vkAllocateMemory for DMA-BUF failed: {e}"));
            }
        };

        if let Err(e) = raw_device.bind_image_memory(vk_image, vk_memory, 0) {
            raw_device.free_memory(vk_memory, None);
            raw_device.destroy_image(vk_image, None);
            return Err(anyhow!("vkBindImageMemory for DMA-BUF failed: {e}"));
        }

        let hal_desc = wgpu::hal::TextureDescriptor {
            label: Some("dmabuf_video_surface"),
            size: wgpu::Extent3d {
                width,
                height,
                depth_or_array_layers: 1,
            },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu_format,
            usage: wgpu::TextureUses::RESOURCE,
            memory_flags: wgpu::hal::MemoryFlags::empty(),
            view_formats: vec![],
        };

        hal_device.texture_from_raw(
            vk_image,
            &hal_desc,
            None,
            wgpu::hal::vulkan::TextureMemory::Dedicated(vk_memory),
        )
    };

    let wgpu_desc = wgpu::TextureDescriptor {
        label: Some("dmabuf_video_surface"),
        size: wgpu::Extent3d {
            width,
            height,
            depth_or_array_layers: 1,
        },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu_format,
        usage: wgpu::TextureUsages::TEXTURE_BINDING,
        view_formats: &[],
    };

    Ok(unsafe {
        device.create_texture_from_hal::<wgpu::hal::api::Vulkan>(
            hal_tex,
            &wgpu_desc,
            wgpu::TextureUses::UNINITIALIZED,
        )
    })
}

fn find_memory_type(
    props: &vk::PhysicalDeviceMemoryProperties,
    type_mask: u32,
) -> Option<u32> {
    // Prefer DEVICE_LOCAL if available, otherwise accept any matching bit.
    for i in 0..props.memory_type_count {
        if (type_mask & (1 << i)) != 0
            && props.memory_types[i as usize]
                .property_flags
                .contains(vk::MemoryPropertyFlags::DEVICE_LOCAL)
        {
            return Some(i);
        }
    }
    for i in 0..props.memory_type_count {
        if (type_mask & (1 << i)) != 0 {
            return Some(i);
        }
    }
    None
}
