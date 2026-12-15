pub mod aspect;
pub mod controller;
#[cfg(target_os = "linux")]
mod egl;
pub mod mpv;
pub mod view;
pub mod preview;
pub mod proxy;
pub mod shorts_preload;
mod captions;
