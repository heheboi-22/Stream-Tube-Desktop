use crate::media_session::{self, Clock, Command, Snapshot, State};
use futures::{StreamExt, channel::mpsc};
use gpui_kit::{App, Window};
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use windows::Foundation::{TimeSpan, TypedEventHandler, Uri};
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
    SystemMediaTransportControls, SystemMediaTransportControlsButton as Button,
    SystemMediaTransportControlsButtonPressedEventArgs,
    SystemMediaTransportControlsTimelineProperties,
};
use windows::Storage::Streams::RandomAccessStreamReference;
use windows::Win32::Foundation::HWND;
use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;
use windows::core::{HSTRING, factory};

fn to_timespan(secs: f64) -> TimeSpan {
    TimeSpan {
        Duration: (secs.max(0.0) * 10_000_000.0).round() as i64,
    }
}

#[derive(Default)]
struct Published {
    video: Option<(String, String, String)>,
    playback: Option<(MediaPlaybackStatus, bool, bool)>,
    rate: Option<f64>,
    timeline: Option<(f64, bool)>,
    clock: Clock,
}

impl Published {
    fn update(
        &mut self,
        transport: &SystemMediaTransportControls,
        snapshot: Option<Snapshot>,
        time: f64,
    ) -> windows::core::Result<()> {
        let Some(snap) = snapshot else {
            if self.video.is_some() || self.playback.is_some() {
                let display = transport.DisplayUpdater()?;
                display.ClearAll()?;
                display.Update()?;
                transport.SetIsEnabled(false)?;
                transport.SetPlaybackStatus(MediaPlaybackStatus::Closed)?;
                self.video = None;
                self.playback = None;
                self.rate = None;
                self.timeline = None;
                self.clock = Clock::default();
            }
            return Ok(());
        };

        let meta = (snap.id.clone(), snap.title.clone(), snap.channel.clone());
        let track_changed = self.video.as_ref() != Some(&meta);
        if track_changed {
            let display = transport.DisplayUpdater()?;
            display.SetType(MediaPlaybackType::Music)?;
            let properties = display.MusicProperties()?;
            properties.SetTitle(&HSTRING::from(&snap.title))?;
            properties.SetArtist(&HSTRING::from(&snap.channel))?;
            if let Ok(uri) = Uri::CreateUri(&HSTRING::from(media_session::thumbnail_url(&snap.id)))
            {
                if let Ok(thumb) = RandomAccessStreamReference::CreateFromUri(&uri) {
                    let _ = display.SetThumbnail(&thumb);
                }
            }
            display.Update()?;
            self.video = Some(meta);
        }

        let status = match snap.state {
            State::Playing => MediaPlaybackStatus::Playing,
            State::Paused => MediaPlaybackStatus::Paused,
            State::Stopped => MediaPlaybackStatus::Stopped,
        };
        let pb = (status, snap.can_next, snap.can_previous);
        if self.playback != Some(pb) {
            transport.SetIsEnabled(true)?;
            transport.SetIsPlayEnabled(true)?;
            transport.SetIsPauseEnabled(true)?;
            transport.SetIsStopEnabled(true)?;
            transport.SetIsNextEnabled(snap.can_next)?;
            transport.SetIsPreviousEnabled(snap.can_previous)?;
            transport.SetPlaybackStatus(status)?;
            self.playback = Some(pb);
        }

        let prev_rate = self.rate.unwrap_or(0.0);
        let rate_changed = self.rate != Some(snap.rate);
        if rate_changed {
            let _ = transport.SetPlaybackRate(snap.rate);
            self.rate = Some(snap.rate);
        }

        let tl_meta = (snap.duration, snap.can_seek());
        let tl_changed = self.timeline != Some(tl_meta);
        if track_changed || rate_changed || tl_changed || self.clock.drifted(prev_rate, time) {
            let clamped = if snap.duration > 0.0 {
                time.clamp(0.0, snap.duration)
            } else {
                time.max(0.0)
            };
            let timeline = SystemMediaTransportControlsTimelineProperties::new()?;
            timeline.SetStartTime(to_timespan(0.0))?;
            timeline.SetMinSeekTime(to_timespan(0.0))?;
            timeline.SetEndTime(to_timespan(snap.duration))?;
            timeline.SetMaxSeekTime(to_timespan(if snap.can_seek() {
                snap.duration
            } else {
                0.0
            }))?;
            timeline.SetPosition(to_timespan(clamped))?;
            transport.UpdateTimelineProperties(&timeline)?;
            self.clock.set(clamped);
            self.timeline = Some(tl_meta);
        }

        Ok(())
    }
}

pub(crate) fn init(window: &Window, cx: &mut App) {
    let Ok(handle) = HasWindowHandle::window_handle(window) else {
        return;
    };
    let RawWindowHandle::Win32(handle) = handle.as_raw() else {
        return;
    };
    let Ok(interop) =
        factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>()
    else {
        return;
    };
    // SAFETY: the HWND belongs to the live main window on this thread.
    let Ok(transport) = (unsafe {
        interop.GetForWindow::<SystemMediaTransportControls>(HWND(handle.hwnd.get() as _))
    }) else {
        return;
    };

    let (send, mut commands) = mpsc::unbounded();

    let btn_send = send.clone();
    let btn_handler = TypedEventHandler::<
        SystemMediaTransportControls,
        SystemMediaTransportControlsButtonPressedEventArgs,
    >::new(move |_, event| {
        if let Some(event) = event.as_ref() {
            if let Ok(button) = event.Button() {
                let cmd = match button {
                    Button::Play => Some(Command::Play),
                    Button::Pause => Some(Command::Pause),
                    Button::Stop => Some(Command::Stop),
                    Button::Next => Some(Command::Next),
                    Button::Previous => Some(Command::Previous),
                    _ => None,
                };
                if let Some(cmd) = cmd {
                    let _ = btn_send.unbounded_send(cmd);
                }
            }
        }
        Ok(())
    });
    let Ok(btn_token) = transport.ButtonPressed(&btn_handler) else {
        return;
    };

    let seek_send = send;
    let seek_handler = TypedEventHandler::<
        SystemMediaTransportControls,
        PlaybackPositionChangeRequestedEventArgs,
    >::new(move |_, event| {
        if let Some(event) = event.as_ref() {
            if let Ok(pos) = event.RequestedPlaybackPosition() {
                let secs = (pos.Duration as f64 / 10_000_000.0).max(0.0);
                let _ = seek_send.unbounded_send(Command::Seek(secs));
            }
        }
        Ok(())
    });
    let seek_token = transport.PlaybackPositionChangeRequested(&seek_handler).ok();

    let mut published = Published::default();
    let observed = transport.clone();
    media_session::follow(cx, move |snapshot, time, _| {
        let _ = published.update(&observed, snapshot, time);
    });

    cx.spawn(async move |cx| {
        while let Some(cmd) = commands.next().await {
            let _ = cx.update(|cx| media_session::apply(cmd, cx));
        }
    })
    .detach();

    cx.on_app_quit(move |_| {
        let _ = transport.RemoveButtonPressed(btn_token);
        if let Some(token) = seek_token {
            let _ = transport.RemovePlaybackPositionChangeRequested(token);
        }
        let _ = transport.SetIsEnabled(false);
        std::future::ready(())
    })
    .detach();
}
