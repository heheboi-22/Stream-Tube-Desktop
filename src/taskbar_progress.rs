//! Displays the active video's playback progress on the OS taskbar / dock icon.
//!
//! - Playing: normal / accent progress bar (`0..=100%` of `time / duration`).
//! - Paused: yellow progress bar (Windows `TBPF_PAUSED`, macOS `NSDockTile`; Linux's
//!   Unity LauncherEntry D-Bus API has no paused-color flag so it keeps the bar visible).
//! - Loading / playing live stream: indeterminate indicator on Windows (`TBPF_INDETERMINATE`)
//!   and macOS (animated `NSDockTile` pill); hidden on Linux.
//! - Stopped / idle / error / paused live stream: clears the indicator.

use crate::player::controller::{Player, PlayerHandle, player};
use gpui_kit::{App, Entity, Subscription, Window};
use std::cell::RefCell;
use std::rc::Rc;
use std::time::{Duration, Instant};

/// Resolution of quantized progress (`0..=1000` = `0.0%..=100.0%`).
const PROGRESS_SCALE: u16 = 1000;
/// Minimum interval between steady playback ticks (state changes and seeks bypass this).
const TICK_INTERVAL: Duration = Duration::from_millis(250);
/// Jump threshold (`1.0%`) that bypasses the steady tick throttle (e.g. seeking).
const SEEK_JUMP: u16 = 10;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum ProgressState {
    None,
    Indeterminate,
    Playing(u16),
    Paused(u16),
}

impl ProgressState {
    pub(crate) fn from_player(p: &Player) -> Self {
        let Some(video) = p.video.as_ref() else {
            return Self::None;
        };
        if p.eof || p.error.is_some() {
            return Self::None;
        }
        let live = video.is_live || p.streams.as_ref().is_some_and(|s| s.is_live);
        Self::from_values(p.time, p.duration, p.paused, live, p.loading)
    }

    fn from_values(time: f64, duration: f64, paused: bool, live: bool, loading: bool) -> Self {
        if loading {
            return Self::Indeterminate;
        }
        if live {
            return if paused { Self::None } else { Self::Indeterminate };
        }
        if !duration.is_finite() || duration <= 0.0 {
            return Self::None;
        }
        let t = if time.is_finite() { time.max(0.0) } else { 0.0 };
        let frac = (t / duration).clamp(0.0, 1.0);
        let permille = (frac * f64::from(PROGRESS_SCALE)).round() as u16;
        if paused { Self::Paused(permille) } else { Self::Playing(permille) }
    }
}

/// Coalesces rapid player notifications so the OS taskbar / dock is updated
/// immediately on state changes or seeks, and at most every `TICK_INTERVAL` during
/// steady playback.
struct Throttle {
    published: ProgressState,
    last_sent: Option<Instant>,
}

impl Throttle {
    fn new() -> Self {
        Self { published: ProgressState::None, last_sent: None }
    }

    fn should_publish(&mut self, next: ProgressState, now: Instant) -> bool {
        if next == self.published {
            return false;
        }
        let immediate = match (self.published, next) {
            (ProgressState::Playing(a), ProgressState::Playing(b))
            | (ProgressState::Paused(a), ProgressState::Paused(b)) => {
                a.abs_diff(b) >= SEEK_JUMP
                    || self.last_sent.is_none_or(|t| now.saturating_duration_since(t) >= TICK_INTERVAL)
            }
            // Any transition between None / Playing / Paused applies immediately.
            _ => true,
        };
        if immediate {
            self.published = next;
            self.last_sent = Some(now);
            true
        } else {
            false
        }
    }
}

struct Controller {
    backend: platform::Backend,
    throttle: Throttle,
    #[cfg(target_os = "macos")]
    indeterminate_task: Option<gpui_kit::Task<()>>,
}

impl Controller {
    fn update(ctrl: &Rc<RefCell<Self>>, state: ProgressState, cx: &mut App) {
        let published = {
            let mut this = ctrl.borrow_mut();
            if !this.throttle.should_publish(state, Instant::now()) {
                return;
            }
            this.backend.apply(state);
            state
        };
        #[cfg(target_os = "macos")]
        {
            if published == ProgressState::Indeterminate {
                let needs_task = ctrl.borrow().indeterminate_task.is_none();
                if needs_task {
                    let weak = Rc::downgrade(ctrl);
                    let task = cx.spawn(async move |cx| loop {
                        cx.background_executor().timer(Duration::from_millis(80)).await;
                        let keep_going = cx.update(|_| {
                            let Some(ctrl) = weak.upgrade() else { return false };
                            let mut this = ctrl.borrow_mut();
                            if this.throttle.published != ProgressState::Indeterminate {
                                return false;
                            }
                            this.backend.tick_indeterminate();
                            true
                        });
                        if !keep_going {
                            break;
                        }
                    });
                    ctrl.borrow_mut().indeterminate_task = Some(task);
                }
            } else {
                ctrl.borrow_mut().indeterminate_task = None;
            }
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = (published, cx);
        }
    }

    fn shutdown(&mut self) -> impl std::future::Future<Output = ()> + 'static + use<> {
        #[cfg(target_os = "macos")]
        {
            self.indeterminate_task = None;
        }
        self.throttle.published = ProgressState::None;
        self.throttle.last_sent = None;
        self.backend.shutdown()
    }
}

fn observe_player(active: &Entity<Player>, ctrl: &Rc<RefCell<Controller>>, cx: &mut App) -> Subscription {
    let state = ProgressState::from_player(active.read(cx));
    Controller::update(ctrl, state, cx);
    let ctrl = ctrl.clone();
    cx.observe(active, move |entity, cx| {
        let state = ProgressState::from_player(entity.read(cx));
        Controller::update(&ctrl, state, cx);
    })
}

pub(crate) fn init(window: &Window, cx: &mut App) {
    let Some(backend) = platform::Backend::new(window) else {
        return;
    };
    let ctrl = Rc::new(RefCell::new(Controller {
        backend,
        throttle: Throttle::new(),
        #[cfg(target_os = "macos")]
        indeterminate_task: None,
    }));
    let active = player(cx);
    let mut binding = (active.entity_id(), observe_player(&active, &ctrl, cx));
    let observed = ctrl.clone();
    cx.observe_global::<PlayerHandle>(move |cx| {
        let active = player(cx);
        if binding.0 != active.entity_id() {
            binding = (active.entity_id(), observe_player(&active, &observed, cx));
        }
    })
    .detach();
    cx.on_app_quit(move |_| ctrl.borrow_mut().shutdown())
        .detach();
}

#[cfg(windows)]
mod platform {
    use super::{PROGRESS_SCALE, ProgressState};
    use gpui_kit::Window;
    use raw_window_handle::{HasWindowHandle, RawWindowHandle};
    use windows::Win32::Foundation::HWND;
    use windows::Win32::System::Com::{CLSCTX_INPROC_SERVER, CoCreateInstance};
    use windows::Win32::UI::Shell::{
        ITaskbarList3, TBPF_INDETERMINATE, TBPF_NOPROGRESS, TBPF_NORMAL, TBPF_PAUSED, TaskbarList,
    };

    pub(super) struct Backend {
        hwnd: HWND,
        taskbar: ITaskbarList3,
    }

    impl Backend {
        pub(super) fn new(window: &Window) -> Option<Self> {
            let handle = HasWindowHandle::window_handle(window).ok()?;
            let RawWindowHandle::Win32(win32) = handle.as_raw() else { return None };
            let hwnd = HWND(win32.hwnd.get() as _);
            let taskbar: ITaskbarList3 =
                unsafe { CoCreateInstance(&TaskbarList, None, CLSCTX_INPROC_SERVER) }.ok()?;
            // SAFETY: `HrInit` must be called once before any taskbar progress method.
            unsafe { taskbar.HrInit() }.ok()?;
            Some(Self { hwnd, taskbar })
        }

        pub(super) fn apply(&mut self, state: ProgressState) {
            // SAFETY: `self.hwnd` is the main window on this thread and `self.taskbar`
            // was initialized via `HrInit`. Setting value before state ensures `TBPF_PAUSED`
            // is not reverted to `TBPF_NORMAL` when transitioning from `TBPF_NOPROGRESS`.
            unsafe {
                match state {
                    ProgressState::None => {
                        let _ = self.taskbar.SetProgressState(self.hwnd, TBPF_NOPROGRESS);
                    }
                    ProgressState::Indeterminate => {
                        let _ = self.taskbar.SetProgressState(self.hwnd, TBPF_INDETERMINATE);
                    }
                    ProgressState::Playing(v) => {
                        let _ = self
                            .taskbar
                            .SetProgressValue(self.hwnd, u64::from(v), u64::from(PROGRESS_SCALE));
                        let _ = self.taskbar.SetProgressState(self.hwnd, TBPF_NORMAL);
                    }
                    ProgressState::Paused(v) => {
                        let _ = self
                            .taskbar
                            .SetProgressValue(self.hwnd, u64::from(v), u64::from(PROGRESS_SCALE));
                        let _ = self.taskbar.SetProgressState(self.hwnd, TBPF_PAUSED);
                    }
                }
            }
        }

        pub(super) fn shutdown(&mut self) -> std::future::Ready<()> {
            self.apply(ProgressState::None);
            std::future::ready(())
        }
    }
}

#[cfg(target_os = "macos")]
mod platform {
    use super::{PROGRESS_SCALE, ProgressState};
    use gpui_kit::Window;
    use objc2::rc::Retained;
    use objc2::{MainThreadMarker, MainThreadOnly};
    use objc2_app_kit::{
        NSApplication, NSBox, NSBoxType, NSColor, NSDockTile, NSImageScaling, NSImageView,
        NSTitlePosition, NSView,
    };
    use objc2_foundation::{NSPoint, NSRect, NSSize};

    struct DockViews {
        _container: Retained<NSView>,
        fill: Retained<NSBox>,
        fill_origin: NSPoint,
        inner_max_w: f64,
        inner_h: f64,
    }

    pub(super) struct Backend {
        mtm: MainThreadMarker,
        app: Retained<NSApplication>,
        dock_tile: Retained<NSDockTile>,
        views: Option<DockViews>,
        last_paused: Option<bool>,
        indeterminate_phase: f64,
    }

    impl Backend {
        pub(super) fn new(_window: &Window) -> Option<Self> {
            let mtm = MainThreadMarker::new()?;
            let app = NSApplication::sharedApplication(mtm);
            let dock_tile = app.dockTile();
            Some(Self { mtm, app, dock_tile, views: None, last_paused: None, indeterminate_phase: 0.0 })
        }

        fn ensure_views(&mut self) -> &DockViews {
            if self.views.is_none() {
                let mtm = self.mtm;
                let tile_size = self.dock_tile.size();
                let w = if tile_size.width > 0.0 { tile_size.width } else { 128.0 };
                let h = if tile_size.height > 0.0 { tile_size.height } else { 128.0 };
                let full_rect = NSRect::new(NSPoint::new(0.0, 0.0), NSSize::new(w, h));

                let container = NSView::initWithFrame(NSView::alloc(mtm), full_rect);

                let icon_view = NSImageView::initWithFrame(NSImageView::alloc(mtm), full_rect);
                if let Some(icon) = self.app.applicationIconImage() {
                    icon_view.setImage(Some(&icon));
                }
                icon_view.setImageScaling(NSImageScaling::ScaleProportionallyUpOrDown);
                container.addSubview(&icon_view);

                let margin = (w * 0.08).round();
                let bar_w = (w - margin * 2.0).max(16.0);
                let bar_h = (h * 0.11).clamp(10.0, 18.0).round();
                let bar_y = (h * 0.08).round();
                let pad = 1.5;
                let inner_h = (bar_h - pad * 2.0).max(4.0);
                let inner_max_w = (bar_w - pad * 2.0).max(4.0);

                let track_rect = NSRect::new(NSPoint::new(margin, bar_y), NSSize::new(bar_w, bar_h));
                let track = NSBox::initWithFrame(NSBox::alloc(mtm), track_rect);
                track.setBoxType(NSBoxType::Custom);
                track.setTitlePosition(NSTitlePosition::NoTitle);
                track.setBorderWidth(1.0);
                track.setCornerRadius(bar_h * 0.5);
                track.setTransparent(false);
                track.setContentViewMargins(NSSize::new(0.0, 0.0));
                track.setFillColor(&NSColor::colorWithSRGBRed_green_blue_alpha(0.0, 0.0, 0.0, 0.68));
                track.setBorderColor(&NSColor::colorWithSRGBRed_green_blue_alpha(1.0, 1.0, 1.0, 0.28));
                container.addSubview(&track);

                let fill_origin = NSPoint::new(margin + pad, bar_y + pad);
                let fill_rect = NSRect::new(fill_origin, NSSize::new(0.0, inner_h));
                let fill = NSBox::initWithFrame(NSBox::alloc(mtm), fill_rect);
                fill.setBoxType(NSBoxType::Custom);
                fill.setTitlePosition(NSTitlePosition::NoTitle);
                fill.setBorderWidth(0.0);
                fill.setCornerRadius(inner_h * 0.5);
                fill.setTransparent(false);
                fill.setContentViewMargins(NSSize::new(0.0, 0.0));
                container.addSubview(&fill);

                self.dock_tile.setContentView(Some(&container));
                self.views = Some(DockViews { _container: container, fill, fill_origin, inner_max_w, inner_h });
                self.last_paused = None;
            }
            self.views.as_ref().expect("just initialized")
        }

        fn render_indeterminate(&mut self) {
            let need_color = self.last_paused != Some(false);
            let (fill, fill_origin, inner_max_w, inner_h) = {
                let views = self.ensure_views();
                (views.fill.clone(), views.fill_origin, views.inner_max_w, views.inner_h)
            };
            if need_color {
                fill.setFillColor(&NSColor::controlAccentColor());
                self.last_paused = Some(false);
            }
            let pill_w = (inner_max_w * 0.35).clamp(inner_h, inner_max_w);
            let travel = (inner_max_w - pill_w).max(0.0);
            // Smooth ease-in-out bounce across the track.
            let pos = 0.5 - 0.5 * (self.indeterminate_phase * std::f64::consts::TAU).cos();
            let frame = NSRect::new(
                NSPoint::new(fill_origin.x + travel * pos, fill_origin.y),
                NSSize::new(pill_w, inner_h),
            );
            fill.setHidden(false);
            fill.setFrame(frame);
            self.dock_tile.display();
        }

        pub(super) fn tick_indeterminate(&mut self) {
            self.indeterminate_phase = (self.indeterminate_phase + 0.05) % 1.0;
            self.render_indeterminate();
        }

        pub(super) fn apply(&mut self, state: ProgressState) {
            match state {
                ProgressState::None => {
                    if self.views.take().is_some() {
                        self.dock_tile.setContentView(None);
                        self.dock_tile.display();
                        self.last_paused = None;
                    }
                }
                ProgressState::Indeterminate => {
                    self.indeterminate_phase = 0.0;
                    self.render_indeterminate();
                }
                ProgressState::Playing(v) | ProgressState::Paused(v) => {
                    let paused = matches!(state, ProgressState::Paused(_));
                    let need_color = self.last_paused != Some(paused);
                    let frac = f64::from(v) / f64::from(PROGRESS_SCALE);
                    let (fill, fill_origin, fill_w, inner_h) = {
                        let views = self.ensure_views();
                        (views.fill.clone(), views.fill_origin, views.inner_max_w * frac, views.inner_h)
                    };
                    if need_color {
                        let color = if paused {
                            NSColor::colorWithSRGBRed_green_blue_alpha(1.0, 0.80, 0.0, 1.0)
                        } else {
                            NSColor::controlAccentColor()
                        };
                        fill.setFillColor(&color);
                        self.last_paused = Some(paused);
                    }
                    if fill_w < 0.5 {
                        fill.setHidden(true);
                    } else {
                        fill.setHidden(false);
                        fill.setFrame(NSRect::new(fill_origin, NSSize::new(fill_w, inner_h)));
                    }
                    self.dock_tile.display();
                }
            }
        }

        pub(super) fn shutdown(&mut self) -> std::future::Ready<()> {
            self.apply(ProgressState::None);
            std::future::ready(())
        }
    }

    impl Drop for Backend {
        fn drop(&mut self) {
            self.apply(ProgressState::None);
        }
    }
}

#[cfg(target_os = "linux")]
mod platform {
    use super::{PROGRESS_SCALE, ProgressState};
    use futures::{
        StreamExt,
        channel::{mpsc, oneshot},
    };
    use gpui_kit::Window;
    use std::collections::HashMap;
    use zbus::zvariant::Value;

    const DEFAULT_DESKTOP_ID: &str = "streamtube";
    const APPIMAGE_DESKTOP_ID: &str = "io.github.avaneesh_inamdar.StreamTube";
    const LAUNCHER_PATH: &str = "/com/canonical/unity/launcherentry/streamtube";
    const LAUNCHER_IFACE: &str = "com.canonical.Unity.LauncherEntry";

    fn format_app_uri(desktop_id: &str) -> String {
        let trimmed = desktop_id.trim();
        let trimmed = trimmed.strip_prefix("application://").unwrap_or(trimmed);
        let base = trimmed.strip_suffix(".desktop").unwrap_or(trimmed);
        let base = if base.is_empty() { DEFAULT_DESKTOP_ID } else { base };
        format!("application://{base}.desktop")
    }

    pub(super) fn parse_flatpak_info_id(contents: &str) -> Option<String> {
        let mut in_application = false;
        for raw_line in contents.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') || line.starts_with(';') {
                continue;
            }
            if line.starts_with('[') && line.ends_with(']') {
                in_application = line == "[Application]";
                continue;
            }
            if in_application {
                if let Some(name) = line.strip_prefix("name=") {
                    let name = name.trim();
                    if !name.is_empty() {
                        return Some(name.to_string());
                    }
                }
            }
        }
        None
    }

    pub(super) fn resolve_app_uri(
        flatpak_id: Option<&str>,
        flatpak_info: Option<&str>,
        bamf_hint: Option<&str>,
        is_appimage: bool,
    ) -> String {
        if let Some(id) = flatpak_id.map(str::trim).filter(|s| !s.is_empty()) {
            return format_app_uri(id);
        }
        if let Some(id) = flatpak_info.and_then(parse_flatpak_info_id) {
            return format_app_uri(&id);
        }
        if let Some(hint) = bamf_hint.map(str::trim).filter(|s| !s.is_empty()) {
            if let Some(file_name) = std::path::Path::new(hint).file_name().and_then(|s| s.to_str()) {
                if !file_name.trim().is_empty() {
                    return format_app_uri(file_name);
                }
            }
        }
        if is_appimage {
            return format_app_uri(APPIMAGE_DESKTOP_ID);
        }
        format_app_uri(DEFAULT_DESKTOP_ID)
    }

    fn current_app_uri() -> String {
        let flatpak_id = std::env::var("FLATPAK_ID").ok();
        let flatpak_info = if flatpak_id.as_deref().map(str::trim).is_none_or(str::is_empty) {
            std::fs::read_to_string("/.flatpak-info").ok()
        } else {
            None
        };
        let bamf_hint = std::env::var("BAMF_DESKTOP_FILE_HINT").ok();
        let is_appimage = std::env::var_os("APPIMAGE").is_some();
        resolve_app_uri(
            flatpak_id.as_deref(),
            flatpak_info.as_deref(),
            bamf_hint.as_deref(),
            is_appimage,
        )
    }

    enum Msg {
        Update(ProgressState),
        Clear(oneshot::Sender<()>),
    }

    pub(super) struct Backend {
        send: mpsc::UnboundedSender<Msg>,
    }

    async fn emit_update(conn: &zbus::Connection, app_uri: &str, state: ProgressState) -> zbus::Result<()> {
        let mut props: HashMap<&str, Value<'_>> = HashMap::with_capacity(2);
        match state {
            ProgressState::Playing(v) | ProgressState::Paused(v) => {
                props.insert("progress", Value::F64(f64::from(v) / f64::from(PROGRESS_SCALE)));
                props.insert("progress-visible", Value::Bool(true));
            }
            // Linux Unity LauncherEntry has no indeterminate mode, so hide it for live/loading.
            ProgressState::None | ProgressState::Indeterminate => {
                props.insert("progress", Value::F64(0.0));
                props.insert("progress-visible", Value::Bool(false));
            }
        }
        conn.emit_signal(
            None::<zbus::names::BusName<'_>>,
            LAUNCHER_PATH,
            LAUNCHER_IFACE,
            "Update",
            &(app_uri, props),
        )
        .await
    }

    pub(super) fn linux_payload(state: ProgressState) -> (bool, u16) {
        match state {
            ProgressState::None | ProgressState::Indeterminate => (false, 0),
            ProgressState::Playing(v) | ProgressState::Paused(v) => (true, v),
        }
    }

    impl Backend {
        pub(super) fn new(_window: &Window) -> Option<Self> {
            let (send, mut rx) = mpsc::unbounded::<Msg>();
            let app_uri = current_app_uri();
            let worker = move || {
                futures::executor::block_on(async move {
                    let Ok(conn) = zbus::Connection::session().await else {
                        return;
                    };
                    let mut last_sent: Option<(bool, u16)> = None;
                    while let Some(first) = rx.next().await {
                        let mut latest = None;
                        let mut clear_acks = Vec::new();
                        let mut handle_msg = |msg: Msg| match msg {
                            Msg::Update(state) => latest = Some(state),
                            Msg::Clear(ack) => {
                                latest = Some(ProgressState::None);
                                clear_acks.push(ack);
                            }
                        };
                        handle_msg(first);
                        // Coalesce bursty updates into the most recent state.
                        while let Ok(next) = rx.try_recv() {
                            handle_msg(next);
                        }
                        if let Some(state) = latest {
                            let payload = linux_payload(state);
                            let should_emit = if !clear_acks.is_empty() {
                                // Only clear on shutdown if we previously showed a bar.
                                last_sent.is_some_and(|(visible, _)| visible)
                            } else {
                                last_sent != Some(payload)
                            };
                            if should_emit {
                                let _ = emit_update(&conn, &app_uri, state).await;
                                last_sent = Some(payload);
                            }
                        }
                        for ack in clear_acks {
                            let _ = ack.send(());
                        }
                    }
                });
            };
            std::thread::Builder::new()
                .name("taskbar-progress".into())
                .spawn(worker)
                .ok()?;
            Some(Self { send })
        }

        pub(super) fn apply(&mut self, state: ProgressState) {
            let _ = self.send.unbounded_send(Msg::Update(state));
        }

        pub(super) fn shutdown(&mut self) -> impl std::future::Future<Output = ()> + 'static + use<> {
            let (tx, rx) = oneshot::channel();
            let _ = self.send.unbounded_send(Msg::Clear(tx));
            async move {
                let _ = rx.await;
            }
        }
    }
}

#[cfg(not(any(windows, target_os = "macos", target_os = "linux")))]
mod platform {
    use super::ProgressState;
    use gpui_kit::Window;

    pub(super) struct Backend;

    impl Backend {
        pub(super) fn new(_window: &Window) -> Option<Self> {
            None
        }

        pub(super) fn apply(&mut self, _state: ProgressState) {}

        pub(super) fn shutdown(&mut self) -> std::future::Ready<()> {
            self.apply(ProgressState::None);
            std::future::ready(())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn progress_state_handles_playing_paused_live_loading_and_bounds() {
        assert_eq!(ProgressState::from_values(30.0, 120.0, false, false, false), ProgressState::Playing(250));
        assert_eq!(ProgressState::from_values(60.0, 120.0, true, false, false), ProgressState::Paused(500));
        assert_eq!(ProgressState::from_values(-5.0, 120.0, false, false, false), ProgressState::Playing(0));
        assert_eq!(ProgressState::from_values(150.0, 120.0, false, false, false), ProgressState::Playing(1000));
        assert_eq!(ProgressState::from_values(f64::NAN, 120.0, false, false, false), ProgressState::Playing(0));
        // Playing live streams and loading videos report indeterminate progress (shown on Windows/macOS, hidden on Linux).
        assert_eq!(ProgressState::from_values(30.0, 120.0, false, true, false), ProgressState::Indeterminate);
        assert_eq!(ProgressState::from_values(0.0, 0.0, false, false, true), ProgressState::Indeterminate);
        assert_eq!(ProgressState::from_values(0.0, 120.0, true, false, true), ProgressState::Indeterminate);
        // Paused live streams clear the indicator on all platforms.
        assert_eq!(ProgressState::from_values(30.0, 120.0, true, true, false), ProgressState::None);
        assert_eq!(ProgressState::from_values(0.0, 0.0, true, true, false), ProgressState::None);
        // Unknown/invalid duration when not loading or live clears the indicator.
        assert_eq!(ProgressState::from_values(30.0, 0.0, false, false, false), ProgressState::None);
        assert_eq!(ProgressState::from_values(30.0, f64::NAN, false, false, false), ProgressState::None);
    }

    #[test]
    fn throttle_updates_immediately_on_state_change_and_seek_but_limits_ticks() {
        let mut throttle = Throttle::new();
        let t0 = Instant::now();
        // Initial None -> None is ignored
        assert!(!throttle.should_publish(ProgressState::None, t0));
        // None -> Indeterminate applies immediately; duplicate Indeterminate is ignored
        assert!(throttle.should_publish(ProgressState::Indeterminate, t0));
        assert!(!throttle.should_publish(ProgressState::Indeterminate, t0 + Duration::from_secs(1)));
        // Indeterminate -> Playing applies immediately
        assert!(throttle.should_publish(ProgressState::Playing(100), t0 + Duration::from_millis(10)));
        // Duplicate value is ignored
        assert!(!throttle.should_publish(ProgressState::Playing(100), t0 + Duration::from_secs(1)));
        // Small tick inside TICK_INTERVAL is throttled
        assert!(!throttle.should_publish(ProgressState::Playing(102), t0 + Duration::from_millis(50)));
        // Small tick after TICK_INTERVAL is published
        assert!(throttle.should_publish(ProgressState::Playing(102), t0 + Duration::from_millis(300)));
        // Large jump (seek >= 1%) bypasses TICK_INTERVAL
        assert!(throttle.should_publish(ProgressState::Playing(250), t0 + Duration::from_millis(320)));
        // State transition Playing -> Paused applies immediately even with same value
        assert!(throttle.should_publish(ProgressState::Paused(250), t0 + Duration::from_millis(330)));
        // Paused -> None applies immediately
        assert!(throttle.should_publish(ProgressState::None, t0 + Duration::from_millis(340)));
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn linux_hides_indeterminate_progress() {
        assert_eq!(platform::linux_payload(ProgressState::None), (false, 0));
        assert_eq!(platform::linux_payload(ProgressState::Indeterminate), (false, 0));
        assert_eq!(platform::linux_payload(ProgressState::Playing(420)), (true, 420));
        assert_eq!(platform::linux_payload(ProgressState::Paused(420)), (true, 420));
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn linux_app_uri_handles_flatpak_snap_appimage_and_native() {
        assert_eq!(
            platform::resolve_app_uri(Some("io.github.avaneesh_inamdar.StreamTube"), None, None, false),
            "application://io.github.avaneesh_inamdar.StreamTube.desktop"
        );
        let flatpak_info = "[Application]\nname=io.github.avaneesh_inamdar.StreamTube\nruntime=org.freedesktop.Platform/x86_64/24.08\n";
        assert_eq!(
            platform::resolve_app_uri(None, Some(flatpak_info), None, false),
            "application://io.github.avaneesh_inamdar.StreamTube.desktop"
        );
        assert_eq!(
            platform::resolve_app_uri(
                None,
                None,
                Some("/var/lib/snapd/desktop/applications/streamtube_streamtube.desktop"),
                false
            ),
            "application://streamtube_streamtube.desktop"
        );
        assert_eq!(
            platform::resolve_app_uri(None, None, None, true),
            "application://io.github.avaneesh_inamdar.StreamTube.desktop"
        );
        assert_eq!(
            platform::resolve_app_uri(None, None, None, false),
            "application://streamtube.desktop"
        );
    }
}
