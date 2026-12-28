# Patches to `gpui-pre-linux`

Copy of [gpui-pre-linux 0.3.12](https://crates.io/crates/gpui-pre-linux)
(Zed's `gpui_linux` crate, Apache-2.0) with two fixes so touchscreens work:
one for Wayland (`src/linux/wayland/client.rs`) and one for X11 (below).

## Wayland: bind `wl_touch`

The Wayland client bound only `wl_keyboard` and `wl_pointer`, so a touchscreen
did nothing (issue #343). It now binds `wl_touch` when the seat has the Touch
capability and forwards each contact as a raw `PlatformInput::Touch`
(`TouchEvent`). GPUI core's portable `TouchGestureRecognizer` then turns taps
into clicks and one-finger pans into `ScrollSource::Touch` scrolls with
momentum, the same path the Windows backend relies on, instead of a drag that
selects text.

- Compositor touch ids can be reused, so each contact gets a fresh `TouchId`.
- Each contact stays with the window it started on.
- `wl_touch::Event::Cancel` sends `TouchPhase::Cancelled` for every active contact.

## X11: real touch events

The X11 client selected only XI2 pointer events, so the X server emulated a
mouse drag for every touch (a swipe selected text). Each window now also
selects `XI_TouchBegin`/`XI_TouchUpdate`/`XI_TouchEnd` (`src/linux/x11/window.rs`),
which makes the server send real touches instead, and `src/linux/x11/client.rs`
forwards them as `PlatformInput::Touch` to the same recognizer. XI2 touch ids are
unique per device, so `TouchId` is `(deviceid << 32) | detail`. This also covers
XWayland sessions and gamescope (Steam Game Mode), which gives apps only X11.

## Fork, X11: no half-drawn frames without explicit sync

On XWayland under a compositor without `wp_linux_drm_syncobj` (for example wlroots
with a `vkms` output next to the real GPU), the compositor could show a buffer the GPU
was still drawing: for one frame the mini player or text was missing, with green
blocks on AMD. `supports_explicit_sync` (`src/linux/x11/window.rs`) asks the X server
for the Present `SYNCOBJ` capability, and without it the renderer finishes each frame
before presenting it. Needs x11rb's `present` feature.
