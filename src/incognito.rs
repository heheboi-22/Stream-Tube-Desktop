//! In-memory Incognito mode: masks the signed-in YouTube account and optional
//! browser session, and pauses local history/search writes without touching
//! stored credentials. Always resets to off on app restart.
use std::sync::atomic::{AtomicBool, Ordering};

static ACTIVE: AtomicBool = AtomicBool::new(false);

#[cfg(test)]
std::thread_local! {
    static TEST_OVERRIDE: std::cell::Cell<Option<bool>> = const { std::cell::Cell::new(None) };
}

pub fn active() -> bool {
    #[cfg(test)]
    if let Some(value) = TEST_OVERRIDE.with(std::cell::Cell::get) {
        return value;
    }
    ACTIVE.load(Ordering::Acquire)
}

/// Switches Incognito mode on or off. Returns `true` when the state changed.
pub fn set(on: bool) -> bool {
    if ACTIVE.swap(on, Ordering::AcqRel) == on {
        return false;
    }
    crate::store::bump_history_recording_revision();
    crate::api::streams::clear_cache();
    true
}

#[cfg(test)]
pub(crate) struct TestGuard {
    previous: Option<bool>,
}

#[cfg(test)]
impl TestGuard {
    pub(crate) fn enable() -> Self {
        let previous = TEST_OVERRIDE.with(|cell| cell.replace(Some(true)));
        Self { previous }
    }
}

#[cfg(test)]
impl Drop for TestGuard {
    fn drop(&mut self) {
        TEST_OVERRIDE.with(|cell| cell.set(self.previous));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::types::VideoItem;
    use gpui_kit::AssetSource;

    #[test]
    fn incognito_masks_sessions_and_pauses_recording() {
        let _guard = TestGuard::enable();
        assert!(active());
        assert!(!crate::api::auth::signed_in());
        assert!(crate::api::auth::account().is_none());
        assert!(crate::api::auth::session_identity().is_none());
        assert!(crate::api::auth::access_token().is_none());
        assert!(!crate::api::web::connected());
        assert!(crate::api::web::account_name().is_none());
        assert!(crate::api::web::session_identity().is_none());
        assert!(crate::api::web::write_cookies_file().is_none());
        assert!(crate::api::history::Account::current().is_none());
        assert!(crate::store::history_recording_revision().is_none());
        assert!(!crate::recommend::available());
    }

    #[test]
    fn incognito_blocks_local_writes_and_reads() {
        let vid = "incog_test_vid_1";
        let ch = "UCincog_test_chan_1";
        let q = "incog_test_query_1";
        let _guard = TestGuard::enable();

        crate::store::history_add(&VideoItem { id: vid.into(), title: "Secret".into(), ..Default::default() });
        crate::store::history_progress(vid, 42.0, 200.0);
        assert!(crate::store::resume_position(vid).is_none());

        crate::store::search_history_add(q);
        assert!(!crate::store::search_history_merge_remote(q, 100));

        crate::store::set_channel_speed(ch, 1.75);
        assert!(crate::store::channel_speed(ch).is_none());

        crate::store::set_rating(vid, 1);
        assert_eq!(crate::store::rating(vid), 0);

        drop(_guard);
        assert!(crate::store::history_list(vid, 10).iter().all(|h| h.video.id != vid));
        assert!(!crate::store::search_history(q, 10).iter().any(|s| s == q));
        assert!(crate::store::channel_speed(ch).is_none());
        assert_eq!(crate::store::rating(vid), 0);
    }

    #[test]
    fn incognito_icon_asset_loads() {
        let bytes = crate::assets::Assets.load("icons/incognito.svg").unwrap().unwrap();
        let svg = std::str::from_utf8(&bytes).unwrap();
        assert!(svg.starts_with("<svg ") && svg.ends_with("</svg>"));
    }
}
