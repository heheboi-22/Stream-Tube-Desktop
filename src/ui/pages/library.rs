use crate::api::history::{Account, Entry};
use crate::api::types::VideoItem;
use crate::i18n::{t as translate, tf};
use crate::store;
use crate::ui::app::{Route, confirm, navigate, prompt_text};
use crate::ui::cards::*;
use crate::ui::history::{AccountHistory, Snapshot, refresh_current};
use crate::ui::widgets::*;
use crate::ui::*;
use gpui_kit::component::input::{Input, InputState};
use std::collections::{HashMap, HashSet};
use std::time::Instant;

#[derive(Clone, Copy, PartialEq)]
enum HistTab {
    Account,
    Device,
    Searches,
}

pub struct HistoryPage {
    filter: Entity<InputState>,
    scroll: ScrollHandle,
    limit: usize,
    tab: HistTab,
    account: Option<Account>,
    snapshot: Option<Snapshot>,
    yt: Option<Load<Vec<Entry>>>,
    yt_cont: Option<String>,
    yt_loading_more: bool,
    yt_loaded_more: bool,
    yt_head: HashSet<String>,
    yt_revision: u64,
    /// local history read for this query, limit and history revision
    device: Option<(String, usize, u64, Vec<store::HistoryEntry>)>,
    /// what this device played lately, by history revision and minute
    recent: Option<(u64, i64, Vec<store::HistoryEntry>)>,
    /// the Shorts in the local history, by history revision
    local_shorts: Option<(u64, HashSet<String>)>,
    shelves: HashMap<String, Shelf>,
}

#[derive(Clone, Copy)]
enum Remove {
    Account,
    Device,
}

/// One history entry as the page lists it.
struct HistRow<'a> {
    video: &'a VideoItem,
    /// a Short to YouTube or to this device: YouTube lists a Short played here as a video
    short: bool,
    day: Option<String>,
    remove: Option<Remove>,
}

impl HistoryPage {
    pub fn new(window: &mut Window, cx: &mut Context<Self>) -> Self {
        let filter = cx.new(|cx| InputState::new(window, cx).placeholder(translate("Search history")));
        cx.observe(&filter, |_, _, cx| cx.notify()).detach();
        let account = Account::current();
        let tab = if account.is_some() { HistTab::Account } else { HistTab::Device };
        let mut s = Self {
            filter,
            scroll: ScrollHandle::new(),
            limit: 100,
            tab,
            account,
            snapshot: None,
            yt: None,
            yt_cont: None,
            yt_loading_more: false,
            yt_loaded_more: false,
            yt_head: HashSet::new(),
            yt_revision: 0,
            device: None,
            recent: None,
            local_shorts: None,
            shelves: HashMap::new(),
        };
        if !crate::incognito::active() {
            refresh_current(cx, true);
        }
        s.update_snapshot(cx);
        cx.observe_global::<AccountHistory>(|this, cx| this.update_snapshot(cx)).detach();
        s
    }

    fn update_snapshot(&mut self, cx: &mut Context<Self>) {
        let account = Account::current();
        let key = account.as_ref().map(Account::key);
        if self.account.as_ref().map(Account::key) != key {
            self.account = account;
            self.snapshot = None;
            self.yt_cont = None;
            self.yt_loading_more = false;
            self.yt_loaded_more = false;
            self.yt_head.clear();
            self.yt_revision += 1;
            self.yt = None;
            if key.is_none() && self.tab == HistTab::Account {
                self.tab = HistTab::Device;
            }
        }
        if let Some(snapshot) = cx.try_global::<AccountHistory>()
            .filter(|state| state.account_key == key)
            .and_then(|state| state.snapshot.clone())
        {
            if self.snapshot.as_ref().is_some_and(|old| std::sync::Arc::ptr_eq(old, &snapshot)) {
                return;
            }
            match snapshot.as_ref() {
                Ok(page) => {
                    let mut entries = page.entries.clone();
                    let head = entries.iter().map(|entry| entry.video.id.clone()).collect::<HashSet<_>>();
                    // A refresh of the newest page should not discard older
                    // pages or interrupt an in-flight continuation.
                    if self.yt_loaded_more || self.yt_loading_more {
                        if let Some(Load::Ready(existing)) = &mut self.yt {
                            entries.extend(existing.drain(..).filter(|entry| {
                                !self.yt_head.contains(&entry.video.id) && !head.contains(&entry.video.id)
                            }));
                        }
                    } else {
                        self.yt_revision += 1;
                        self.yt_cont = page.continuation.clone();
                    }
                    self.yt_head = head;
                    self.yt = Some(Load::Ready(entries));
                }
                Err(error) if !matches!(self.yt, Some(Load::Ready(_))) => self.yt = Some(Load::Error(error.clone())),
                Err(_) => {}
            }
            self.snapshot = Some(snapshot);
        } else if self.yt.is_none() && key.is_some() {
            self.yt = Some(Load::Loading);
        }
        cx.notify();
    }

    fn load_more_yt(&mut self, cx: &mut Context<Self>) {
        let Some(account) = self.account.clone() else {
            self.yt_loading_more = false;
            return;
        };
        let Some(tok) = self.yt_cont.take() else {
            self.yt_loading_more = false;
            return;
        };
        let revision = self.yt_revision;
        cx.spawn(async move |this, cx| {
            let res = blocking(move || account.page(Some(&tok))).await;
            let _ = this.update(cx, |t, cx| {
                if t.yt_revision != revision {
                    return;
                }
                t.yt_loading_more = false;
                if let Ok(page) = res {
                    t.yt_cont = page.continuation;
                    t.yt_loaded_more = true;
                    if let Some(Load::Ready(list)) = &mut t.yt {
                        let seen: HashSet<String> = list.iter().map(|entry| entry.video.id.clone()).collect();
                        list.extend(page.entries.into_iter().filter(|entry| !seen.contains(&entry.video.id)));
                    }
                }
                cx.notify();
            });
        })
        .detach();
    }

    fn account_list(&mut self, q: &str, view_w: f32, window: &mut Window, cx: &mut Context<Self>) -> Div {
        let list = div().flex().flex_col().gap_4().flex_1().min_w_0();
        let has_more = self.yt_cont.is_some();
        let recent = self.recent_entries();
        let revision = store::history_revision();
        if !self.local_shorts.as_ref().is_some_and(|(rev, _)| *rev == revision) {
            self.local_shorts = Some((revision, store::history_short_ids()));
        }
        let Self { yt, shelves, local_shorts, .. } = self;
        let local_shorts = &local_shorts.as_ref().expect("just read").1;
        let videos = match yt {
            None => return list.child(empty_state("history", "Sign in to see your YouTube watch history", "", cx)),
            Some(Load::Loading) => return list.child(loading_row(cx)),
            Some(Load::Error(e)) => {
                let e = e.clone();
                return list.child(empty_state("cloud-off", "Could not load your YouTube history", &e, cx));
            }
            Some(Load::Ready(videos)) => videos,
        };
        let ql = q.to_lowercase();
        let matches = |v: &VideoItem| ql.is_empty() || v.title.to_lowercase().contains(&ql) || v.channel_name.to_lowercase().contains(&ql);
        // what was just played here goes on top while YouTube catches up, as
        // YouTube's own entry when it has one
        let today = chrono::Local::now().date_naive();
        let listed: HashMap<&str, &Entry> = videos.iter().map(|entry| (entry.video.id.as_str(), entry)).collect();
        let mut rows: Vec<HistRow> = recent
            .iter()
            .filter(|h| matches(&h.video))
            .map(|h| {
                let entry = listed.get(h.video.id.as_str());
                HistRow {
                    video: entry.map_or(&h.video, |entry| &entry.video),
                    short: h.video.is_short || entry.is_some_and(|entry| entry.video.is_short),
                    day: Some(day_label(h.watched_at, today)),
                    remove: Some(if entry.is_some_and(|entry| entry.removal_token.is_some()) { Remove::Account } else { Remove::Device }),
                }
            })
            .collect();
        let top: HashSet<&str> = rows.iter().map(|row| row.video.id.as_str()).collect();
        rows.extend(videos.iter().filter(|entry| matches(&entry.video) && !top.contains(entry.video.id.as_str())).map(|entry| HistRow {
            video: &entry.video,
            short: entry.video.is_short || local_shorts.contains(&entry.video.id),
            day: entry.day.clone(),
            remove: entry.removal_token.is_some().then_some(Remove::Account),
        }));
        if rows.is_empty() {
            return list.child(empty_state("history", if q.is_empty() { "Your YouTube watch history is empty" } else { "No matches" }, "", cx));
        }
        let list = list.child(day_list("a", rows, shelves, view_w, window, cx));
        if has_more { list.child(loading_row(cx)) } else { list }
    }

    fn device_list(&mut self, q: &str, view_w: f32, window: &mut Window, cx: &mut Context<Self>) -> Div {
        let list = div().flex().flex_col().gap_4().flex_1().min_w_0();
        let revision = store::history_revision();
        if !self.device.as_ref().is_some_and(|(cq, limit, rev, _)| cq == q && *limit == self.limit && *rev == revision) {
            self.device = Some((q.to_string(), self.limit, revision, store::history_list(q, self.limit)));
        }
        let Self { device, shelves, .. } = self;
        let entries = &device.as_ref().expect("just read").3;
        if entries.is_empty() {
            return list.child(empty_state("history", if q.is_empty() { "Your watch history is empty" } else { "No matches" }, "", cx));
        }
        let today = chrono::Local::now().date_naive();
        let rows = entries
            .iter()
            .map(|h| HistRow { video: &h.video, short: h.video.is_short, day: Some(day_label(h.watched_at, today)), remove: Some(Remove::Device) })
            .collect();
        list.child(day_list("d", rows, shelves, view_w, window, cx))
    }

    /// Videos this device played in the last few minutes: YouTube can take that
    /// long to list a new watch, and a sync in between must not drop it.
    fn recent_entries(&mut self) -> Vec<store::HistoryEntry> {
        let now = crate::api::json::now();
        let (revision, minute) = (store::history_revision(), now / 60);
        if !self.recent.as_ref().is_some_and(|(rev, at, _)| *rev == revision && *at == minute) {
            self.recent = Some((revision, minute, played_since(store::history_list("", 50), now - RECENT_SECS)));
        }
        self.recent.as_ref().map(|(_, _, recent)| recent.clone()).unwrap_or_default()
    }

    fn remove(&mut self, kind: Remove, id: String, cx: &mut Context<Self>) {
        match kind {
            Remove::Account => self.remove_account_entry(id, cx),
            Remove::Device => {
                store::history_remove(&id);
                cx.default_global::<Watched>().0.remove(&id);
                crate::ui::app::refresh_all_pages(cx);
            }
        }
    }

    fn page_shelf(&mut self, key: &str, right: bool, view_w: f32, count: usize, cx: &mut Context<Self>) {
        self.shelves.entry(key.to_string()).or_default().page(right, view_w, count);
        cx.notify();
    }

    /// Removes an entry in the same account that supplied its feedback token.
    fn remove_account_entry(&mut self, id: String, cx: &mut Context<Self>) {
        let Some(account) = self.account.clone() else { return };
        let Some(Load::Ready(list)) = &mut self.yt else { return };
        let Some(pos) = list.iter().position(|entry| entry.video.id == id) else { return };
        let Some(token) = list[pos].removal_token.clone() else { return };
        let removed = list.remove(pos);
        let key = account.key();
        let revision = self.yt_revision;
        cx.notify();
        cx.spawn(async move |this, cx| {
            let id2 = id.clone();
            let res = blocking(move || account.remove(&id2, &token)).await;
            if res.is_ok() {
                let _ = cx.update(|cx| {
                    cx.default_global::<Watched>().0.remove(&id);
                    crate::ui::app::refresh_all_pages(cx);
                });
            }
            let _ = this.update(cx, |t, cx| match res {
                Ok(()) => {
                    if t.account.as_ref().map(Account::key) == Some(key) {
                        if let Some(Load::Ready(list)) = &mut t.yt {
                            list.retain(|entry| entry.video.id != id);
                        }
                    }
                    toast(cx, translate("Removed from watch history"));
                    cx.notify();
                }
                Err(e) => {
                    if t.yt_revision == revision {
                        if let Some(Load::Ready(list)) = &mut t.yt {
                            list.insert(pos.min(list.len()), removed);
                        }
                    }
                    toast(cx, tf!("Couldn't remove it from YouTube: {0}", crate::ui::friendly_error(&e.to_string())));
                    cx.notify();
                }
            });
        })
        .detach();
    }

    fn search_list(&mut self, q: &str, cx: &mut Context<Self>) -> Div {
        let p = pal(cx);
        let mut list = div().flex().flex_col().gap_1().flex_1().min_w_0();
        let ql = q.to_lowercase();
        let items: Vec<String> = store::search_history("", 500).into_iter().filter(|s| ql.is_empty() || s.to_lowercase().contains(&ql)).collect();
        if items.is_empty() {
            return list.child(empty_state("search", if q.is_empty() { "No searches yet" } else { "No matches" }, translate("Searches made in this app show here"), cx));
        }
        for (i, item) in items.into_iter().enumerate() {
            let (a, b) = (item.clone(), item.clone());
            list = list.child(
                div()
                    .id(SharedString::from(format!("sh-{i}")))
                    .flex()
                    .items_center()
                    .gap_3()
                    .px_3()
                    .py_2()
                    .rounded_lg()
                    .cursor_pointer()
                    .hover(|d| d.bg(p.hover))
                    .on_click(move |_, window, cx| navigate(Route::Search(a.clone()), window, cx))
                    .child(icon("history").size_4().text_color(p.text2))
                    .child(div().flex_1().min_w_0().truncate().text_color(p.text).child(item))
                    .child(icon_button(SharedString::from(format!("shx-{i}")), "x", cx).on_click(cx.listener(move |_, _, _, cx| {
                        cx.stop_propagation();
                        store::search_history_remove(&b);
                        cx.notify();
                    }))),
            );
        }
        list
    }
}

fn loading_row(cx: &App) -> Div {
    let p = pal(cx);
    div().py_6().flex().justify_center().text_color(p.text2).child(translate("Loading…"))
}

impl Render for HistoryPage {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        if crate::incognito::active() {
            return incognito_state("Watch and search history are paused while Incognito is on.", cx).into_any_element();
        }
        localize_placeholder(&self.filter, "Search history", window, cx);
        let p = pal(cx);
        let s = store::settings_snapshot();
        let q = self.filter.read(cx).value().to_string();
        if near_bottom(&self.scroll, 800.0) {
            match self.tab {
                HistTab::Device => self.limit += 100,
                HistTab::Account if !self.yt_loading_more && self.yt_cont.is_some() => {
                    self.yt_loading_more = true;
                    cx.defer_in_entity(|t, cx| t.load_more_yt(cx));
                }
                _ => {}
            }
        }
        let width = content_width(cx).min(px(1100.));
        let signed_in = self.account.is_some();
        let mut tabs = div().flex().gap_2();
        let tab_defs: Vec<(HistTab, &str)> = if signed_in {
            vec![(HistTab::Account, "YouTube history"), (HistTab::Device, "On this device"), (HistTab::Searches, "Searches")]
        } else {
            vec![(HistTab::Device, "Watched"), (HistTab::Searches, "Searches")]
        };
        for (t, label) in tab_defs {
            tabs = tabs.child(chip(SharedString::from(format!("ht-{label}")), translate(label), self.tab == t, cx).on_click(cx.listener(move |this, _, _, cx| {
                this.tab = t;
                if t == HistTab::Account {
                    refresh_current(cx, true);
                }
                cx.notify();
            })));
        }
        // the list column: the page less the side column and the gap
        let view_w: f32 = (width - px(352.)).into();
        let list = match self.tab {
            HistTab::Account => self.account_list(&q, view_w, window, cx),
            HistTab::Device => self.device_list(&q, view_w, window, cx),
            HistTab::Searches => self.search_list(&q, cx),
        };
        let side = div()
            .flex()
            .flex_col()
            .gap_4()
            .w(px(320.))
            .flex_none()
            .child(div().flex().items_center().gap_2().border_b_1().border_color(p.border).pb_1().child(icon("search").size_4().text_color(p.text2)).child(Input::new(&self.filter).appearance(false).cleanable(true)))
            .child(
                pill("h-clear", Some("trash-2"), "Clear all watch history", cx).on_click(|_, window, cx| {
                    confirm("Clear watch history?", "All watch history on this device and resume positions will be deleted.", "Clear", window, cx, |_, cx| {
                        store::history_clear();
                        cx.default_global::<Watched>().0.clear();
                        crate::ui::app::refresh_all_pages(cx);
                    });
                }),
            )
            .child(
                pill("h-pause", Some(if s.history_enabled { "pause" } else { "play" }), if s.history_enabled { "Pause watch history" } else { "Turn on watch history" }, cx).on_click(cx.listener(|_, _, _, cx| {
                    store::update_settings(|s| s.history_enabled ^= true);
                    cx.notify();
                })),
            )
            .child(
                pill("h-search", Some("search-x"), "Clear search history", cx).on_click(cx.listener(|_, _, _, cx| {
                    store::search_history_clear();
                    toast(cx, translate("Search history cleared"));
                    cx.notify();
                })),
            );
        page_scroll("hist-scroll", &self.scroll).child(
            div().flex().justify_center().px_6().pt_6().pb_24().child(
                div()
                    .w(width)
                    .flex()
                    .flex_col()
                    .gap_4()
                    .child(section_title(translate("History"), cx).text_3xl())
                    .child(tabs)
                    .child(div().flex().gap_8().child(list).child(side)),
            ),
        )
        .into_any_element()
    }
}

const SHORT_W: f32 = 200.;
const SHORT_GAP: f32 = 16.;
const SHORT_STRIDE: f32 = SHORT_W + SHORT_GAP;
const GLIDE_SECS: f32 = 0.3;

/// Where a Shorts shelf is scrolled to, and the glide to a new page.
#[derive(Default)]
struct Shelf {
    shown: f32,
    from: f32,
    to: f32,
    started: Option<Instant>,
    /// touchpad scrolling not yet turned into a page
    wheel: f32,
}

impl Shelf {
    /// Moves the shown position along the glide; true while it is still moving.
    fn tick(&mut self, max: f32) -> bool {
        if let Some(started) = self.started {
            let t = started.elapsed().as_secs_f32() / GLIDE_SECS;
            if t < 1.0 {
                self.shown = self.from + (self.to - self.from) * (1.0 - (1.0 - t).powi(3));
                return true;
            }
            self.started = None;
        }
        // a narrower window can leave it past the end
        self.to = self.to.clamp(0., max);
        self.shown = self.to;
        false
    }

    fn page(&mut self, right: bool, view_w: f32, count: usize) {
        let to = shelf_target(self.to, view_w, shelf_max(count, view_w), right);
        if (to - self.to).abs() > 0.5 {
            self.from = self.shown;
            self.to = to;
            self.started = Some(Instant::now());
        }
    }
}

fn shelf_max(count: usize, view_w: f32) -> f32 {
    (count as f32 * SHORT_STRIDE - SHORT_GAP - view_w).max(0.)
}

/// One page of whole cards on from `at`, like youtube.com's arrows: with three
/// cards and a bit of a fourth in view, the next three start at the left edge.
fn shelf_target(at: f32, view_w: f32, max: f32, right: bool) -> f32 {
    let per_page = ((view_w + SHORT_GAP) / SHORT_STRIDE).floor().max(1.);
    let card = at / SHORT_STRIDE;
    let first = if right { (card + 0.01).floor() + per_page } else { ((card - 0.01).ceil() - per_page).max(0.) };
    (first * SHORT_STRIDE).min(max)
}

/// "Today", "Yesterday", the weekday within a week, then the date, like youtube.com.
fn day_label(watched_at: i64, today: chrono::NaiveDate) -> String {
    use chrono::Datelike;
    let Some(day) = chrono::DateTime::from_timestamp(watched_at, 0).map(|d| d.with_timezone(&chrono::Local).date_naive()) else {
        return String::new();
    };
    match (today - day).num_days() {
        0 => translate("Today").to_string(),
        1 => translate("Yesterday").to_string(),
        2..=6 => day.format("%A").to_string(),
        _ if day.year() == today.year() => day.format("%b %-d").to_string(),
        _ => day.format("%b %-d, %Y").to_string(),
    }
}

/// How long something played here stays on top of the YouTube history.
const RECENT_SECS: i64 = 15 * 60;

/// The entries of a newest-first history played after `since`.
fn played_since(history: Vec<store::HistoryEntry>, since: i64) -> Vec<store::HistoryEntry> {
    history.into_iter().take_while(|h| h.watched_at > since).collect()
}

/// A history entry as a Shorts card: YouTube may list it as a video, and a Short
/// saved with its 4:3 or 16:9 video thumbnail (one played from the Shorts feed)
/// blurs when cut to the tall card, so it gets its vertical Shorts frame. No
/// length, so it shows the SHORTS badge like the rest.
fn as_short(v: &VideoItem) -> VideoItem {
    let landscape = v.thumbnail.starts_with("https://i.ytimg.com/vi/") && !v.thumbnail.contains("/oar");
    VideoItem {
        thumbnail: if landscape { format!("https://i.ytimg.com/vi/{}/oar2.jpg", v.id) } else { v.thumbnail.clone() },
        is_short: true,
        duration_text: None,
        ..v.clone()
    }
}

struct DayGroup {
    day: String,
    shorts: Vec<usize>,
    videos: Vec<usize>,
}

/// Rows in order, by day; a row without a day stays with the one before it.
fn group_by_day<'a>(rows: impl IntoIterator<Item = (Option<&'a str>, bool)>) -> Vec<DayGroup> {
    let mut groups: Vec<DayGroup> = Vec::new();
    for (index, (day, short)) in rows.into_iter().enumerate() {
        let same = match (day, groups.last()) {
            (_, None) => false,
            (None, Some(_)) => true,
            (Some(day), Some(group)) => group.day == day,
        };
        if !same {
            groups.push(DayGroup { day: day.unwrap_or_default().to_string(), shorts: Vec::new(), videos: Vec::new() });
        }
        let group = groups.last_mut().expect("pushed above");
        if short { group.shorts.push(index) } else { group.videos.push(index) }
    }
    groups
}

/// History by day: each day's Shorts on a shelf above its videos.
fn day_list(prefix: &str, rows: Vec<HistRow>, shelves: &mut HashMap<String, Shelf>, view_w: f32, window: &mut Window, cx: &mut Context<HistoryPage>) -> Div {
    let p = pal(cx);
    let mut list = div().flex().flex_col().gap_4();
    for group in group_by_day(rows.iter().map(|row| (row.day.as_deref(), row.short))) {
        if !group.day.is_empty() {
            list = list.child(div().pt_4().text_lg().font_weight(FontWeight::BOLD).text_color(p.text).child(group.day.clone()));
        }
        if !group.shorts.is_empty() {
            let key = format!("{prefix}{}", group.day);
            let shelf = shelves.entry(key.clone()).or_default();
            let shorts = group.shorts.iter().map(|&i| &rows[i]).collect();
            list = list.child(shorts_shelf(key, shorts, shelf, view_w, window, cx).when(!group.videos.is_empty(), |d| d.pb_4().border_b_1().border_color(p.border)));
        }
        for &i in &group.videos {
            let row = &rows[i];
            let id = row.video.id.clone();
            list = list.child(
                div()
                    .flex()
                    .items_start()
                    .gap_2()
                    .child(div().flex_1().min_w_0().child(video_row(row.video, px(246.), cx)))
                    .when_some(row.remove, |d, kind| {
                        d.child(icon_button(SharedString::from(format!("{prefix}x-{id}")), "x", cx).on_click(cx.listener(move |this, _, _, cx| {
                            cx.stop_propagation();
                            this.remove(kind, id.clone(), cx);
                        })))
                    }),
            );
        }
    }
    list
}

/// A day's Shorts in a row; the arrows and the mouse wheel move it a page of
/// whole cards at a time.
fn shorts_shelf(key: String, rows: Vec<&HistRow>, shelf: &mut Shelf, view_w: f32, window: &mut Window, cx: &mut Context<HistoryPage>) -> Div {
    let p = pal(cx);
    let count = rows.len();
    let max = shelf_max(count, view_w);
    if shelf.tick(max) {
        window.request_animation_frame();
    }
    let x = shelf.shown;
    // only cards in or next to the view are drawn, so the rest aren't decoded
    let (lo, hi) = (x.min(shelf.to) - SHORT_STRIDE, x.max(shelf.to) + view_w + SHORT_STRIDE);
    let page = cx.entity().downgrade();
    let cards: Vec<AnyElement> = rows
        .iter()
        .enumerate()
        .map(|(i, row)| {
            let at = i as f32 * SHORT_STRIDE;
            let slot = div().flex_none().w(px(SHORT_W));
            if at + SHORT_W < lo || at > hi {
                return slot.into_any_element();
            }
            let extra: Vec<crate::ui::app::MenuItem> = row.remove.map(|kind| {
                let (page, id) = (page.clone(), row.video.id.clone());
                crate::ui::app::MenuItem::new("trash-2", translate("Remove from watch history"), move |_, cx| {
                    let _ = page.update(cx, |this, cx| this.remove(kind, id.clone(), cx));
                })
            }).into_iter().collect();
            slot.child(shorts_card_with(&as_short(row.video), px(SHORT_W), extra, cx)).into_any_element()
        })
        .collect();
    let arrow = |right: bool| {
        let key = key.clone();
        let fade = p.bg.opacity(0.);
        div()
            .absolute()
            .top_0()
            .bottom_0()
            .w(px(72.))
            .flex()
            .items_center()
            .block_mouse_except_scroll()
            .when(!right, |d| d.left_0().justify_start())
            .when(right, |d| d.right_0().justify_end())
            // a soft fade behind the arrow, without a solid band over the card under it
            .when(!right, |d| d.bg(linear_gradient(90., linear_color_stop(p.bg, 0.), linear_color_stop(fade, 1.))))
            .when(right, |d| d.bg(linear_gradient(90., linear_color_stop(fade, 0.), linear_color_stop(p.bg, 1.))))
            .child(
                icon_button(SharedString::from(format!("{key}-{}", if right { "next" } else { "prev" })), if right { "chevron-right" } else { "chevron-left" }, cx)
                    .on_click(cx.listener(move |this, _, _, cx| this.page_shelf(&key, right, view_w, count, cx))),
            )
    };
    let wheel_key = key.clone();
    div()
        .flex()
        .flex_col()
        .gap_3()
        .child(div().flex().items_center().gap_2().child(icon("zap").text_color(p.accent)).child(section_title(translate("Shorts"), cx)))
        .child(
            div()
                .id(SharedString::from(format!("{key}-shelf")))
                .relative()
                .w_full()
                .overflow_hidden()
                // the wheel pages the shelf like the arrows, and never the page under it
                .on_scroll(cx.listener(move |this, ev: &ScrollEvent, window, cx| {
                    cx.stop_propagation();
                    let d = ev.delta.pixel_delta(window.line_height());
                    let mut amount: f32 = (if d.x.abs() > d.y.abs() { d.x } else { d.y }).into();
                    let shelf = this.shelves.entry(wheel_key.clone()).or_default();
                    if ev.delta.precise() {
                        // a touchpad swipe is many small steps: one page per swipe
                        if shelf.started.is_some() {
                            shelf.wheel = 0.;
                            return;
                        }
                        shelf.wheel += amount;
                        if shelf.wheel.abs() < 40. {
                            return;
                        }
                        amount = std::mem::take(&mut shelf.wheel);
                    }
                    if amount != 0. {
                        this.page_shelf(&wheel_key, amount < 0., view_w, count, cx);
                    }
                }))
                .child(div().relative().left(px(-x)).flex().gap(px(SHORT_GAP)).children(cards))
                .when(x > 0.5, |d| d.child(arrow(false)))
                .when(x < max - 0.5, |d| d.child(arrow(true))),
        )
}

pub struct LibraryPage {
    scroll: ScrollHandle,
    /// the signed-in account's YouTube playlists
    yt: Option<Load<Vec<crate::api::types::PlaylistItem>>>,
}

impl LibraryPage {
    pub fn new(_window: &mut Window, cx: &mut Context<Self>) -> Self {
        let mut s = Self { scroll: ScrollHandle::new(), yt: None };
        if crate::api::auth::signed_in() {
            s.yt = Some(Load::Loading);
            cx.spawn(async move |this, cx| {
                let res = blocking(crate::api::auth::my_playlists).await;
                let _ = this.update(cx, |t, cx| {
                    t.yt = Some(match res {
                        Ok(l) => Load::Ready(l),
                        Err(e) => Load::Error(e.to_string()),
                    });
                    cx.notify();
                });
            })
            .detach();
        }
        s
    }
}

impl Render for LibraryPage {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        if crate::incognito::active() {
            return incognito_state("Playlists and history are hidden while Incognito is on.", cx).into_any_element();
        }
        let p = pal(cx);
        let width = content_width(cx);
        let (_, w) = grid_columns(width, 260.0, window.rem_size());
        let pls = store::playlists();
        let mut cards: Vec<AnyElement> = pls
            .iter()
            .map(|pl| {
                let id = pl.id;
                div()
                    .id(SharedString::from(format!("lp-{id}")))
                    .flex()
                    .flex_col()
                    .gap_2()
                    .w(w)
                    .cursor_pointer()
                    .on_click(move |_, window, cx| navigate(Route::LocalPlaylist(id), window, cx))
                    .child(playlist_thumb(pl.thumbnail.clone(), Some(tf!("{0} videos", pl.count)), w, w * (9. / 16.), cx))
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap_2()
                            .when(pl.protected, |d| d.child(icon(if pl.name == "Watch later" { "clock" } else { "heart" }).size_4().text_color(p.text2)))
                            .child(div().text_base().font_weight(FontWeight::SEMIBOLD).text_color(p.text).child(if pl.protected { translate(&pl.name).to_string() } else { pl.name.clone() })),
                    )
                    .child(div().text_xs().text_color(p.text2).child(translate("Local, private")))
                    .into_any_element()
            })
            .collect();
        cards.push(
            div()
                .id("lp-new")
                .flex()
                .flex_col()
                .items_center()
                .justify_center()
                .gap_2()
                .w(w)
                .h(w * (9. / 16.))
                .rounded_xl()
                .border_2()
                .border_dashed()
                .border_color(p.border)
                .cursor_pointer()
                .hover(move |s| s.bg(p.surface))
                .child(icon("plus").size_8().text_color(p.text2))
                .child(div().text_sm().text_color(p.text2).child(translate("New playlist")))
                .on_click(|_, window, cx| {
                    prompt_text("New playlist", "Playlist name", window, cx, |name, _, cx| {
                        store::playlist_create(&name);
                        cx.refresh_windows();
                    });
                })
                .into_any_element(),
        );
        let saved = store::saved_playlists();
        let history: Vec<_> = store::history_list("", 12).into_iter().map(|h| h.video).collect();
        let (_, hw) = grid_columns(width, 220.0, window.rem_size());
        page_scroll("lib-scroll", &self.scroll).child(
            div()
                .flex()
                .flex_col()
                .gap_10()
                .px_6()
                .pt_6()
                .pb_24()
                .when(!history.is_empty(), |d| {
                    d.child(
                        div()
                            .flex()
                            .flex_col()
                            .gap_4()
                            .child(
                                div()
                                    .flex()
                                    .items_center()
                                    .justify_between()
                                    .child(section_title(translate("History"), cx))
                                    .child(pill("lib-hist", None, "View all", cx).on_click(|_, window, cx| navigate(Route::History, window, cx))),
                            )
                            .child(div().flex().gap_4().overflow_hidden().children(history.iter().take(6).map(|v| video_card(v, hw, true, cx)))),
                    )
                })
                .when_some(self.yt.as_ref().map(|l| match l {
                    Load::Loading => spinner(cx).into_any_element(),
                    Load::Error(e) => div().text_sm().text_color(p.text2).child(tf!("Could not load your YouTube playlists: {0}", e)).into_any_element(),
                    Load::Ready(l) if l.is_empty() => div().text_sm().text_color(p.text2).child(translate("No playlists on your account yet")).into_any_element(),
                    Load::Ready(l) => grid(l.iter().map(|pl| playlist_card(pl, w, cx)).collect(), width).into_any_element(),
                }), |d, body| {
                    d.child(div().flex().flex_col().gap_4().child(section_title(translate("Your YouTube playlists"), cx)).child(body))
                })
                .child(div().flex().flex_col().gap_4().child(section_title(translate("On this computer"), cx)).child(grid(cards, width)))
                .when(!saved.is_empty(), |d| {
                    d.child(
                        div()
                            .flex()
                            .flex_col()
                            .gap_4()
                            .child(section_title(translate("Saved playlists"), cx))
                            .child(grid(saved.iter().map(|pl| playlist_card(pl, w, cx)).collect(), width)),
                    )
                }),
        )
        .into_any_element()
    }
}

#[cfg(test)]
mod tests {
    use super::{SHORT_STRIDE, day_label, group_by_day, played_since, shelf_max, shelf_target, as_short, translate};
    use crate::{api::types::VideoItem, store::HistoryEntry};

    #[test]
    fn shorts_show_as_shorts_with_their_vertical_thumbnail() {
        // as YouTube lists a Short played here: a video with a length
        let video = |thumbnail: &str| VideoItem { id: "abc".into(), thumbnail: thumbnail.into(), duration_text: Some("1:14".into()), ..Default::default() };
        let card = as_short(&video("https://i.ytimg.com/vi/abc/hqdefault.jpg"));
        assert_eq!((card.thumbnail.as_str(), card.is_short, card.duration_text), ("https://i.ytimg.com/vi/abc/oar2.jpg", true, None));
        assert_eq!(as_short(&video("https://i.ytimg.com/vi/abc/oar2.jpg")).thumbnail, "https://i.ytimg.com/vi/abc/oar2.jpg");
        assert_eq!(as_short(&video("https://example.com/x.jpg")).thumbnail, "https://example.com/x.jpg");
    }

    #[test]
    fn keeps_local_watches_youtube_does_not_list_yet_on_top() {
        let entry = |id: &str, watched_at| HistoryEntry { video: VideoItem { id: id.into(), ..Default::default() }, watched_at, progress: 0., duration: 0. };
        let local = || vec![entry("short", 30), entry("video", 20), entry("youtube-first", 10), entry("older", 5)];
        let ids = |list: Vec<HistoryEntry>| list.into_iter().map(|h| h.video.id).collect::<Vec<_>>();
        assert_eq!(ids(played_since(local(), 10)), ["short", "video"]);
        assert_eq!(ids(played_since(local(), 0)).len(), 4);
        assert!(played_since(local(), 30).is_empty());
    }

    #[test]
    fn shelf_arrows_move_a_page_of_whole_cards() {
        // three cards and part of a fourth in view
        let view = 3. * SHORT_STRIDE + 100.;
        let max = shelf_max(10, view);
        assert_eq!(shelf_target(0., view, max, true), 3. * SHORT_STRIDE);
        assert_eq!(shelf_target(3. * SHORT_STRIDE, view, max, true), 6. * SHORT_STRIDE);
        // the last page ends at the last card
        assert_eq!(shelf_target(6. * SHORT_STRIDE, view, max, true), max);
        assert_eq!(shelf_target(max, view, max, false), 4. * SHORT_STRIDE);
        assert_eq!(shelf_target(SHORT_STRIDE, view, max, false), 0.);
        // a shelf that fits doesn't move
        assert_eq!(shelf_target(0., view, shelf_max(3, view), true), 0.);
    }

    #[test]
    fn groups_rows_by_day_with_shorts_apart() {
        let groups = group_by_day([(Some("Today"), true), (Some("Today"), false), (None, true), (Some("Yesterday"), false)]);
        let got: Vec<_> = groups.iter().map(|g| (g.day.as_str(), g.shorts.clone(), g.videos.clone())).collect();
        assert_eq!(got, [("Today", vec![0, 2], vec![1]), ("Yesterday", vec![], vec![3])]);
    }

    #[test]
    fn labels_days_like_youtube() {
        use chrono::TimeZone;
        let at = |y, m, d| chrono::Local.with_ymd_and_hms(y, m, d, 12, 0, 0).unwrap().timestamp();
        let today = chrono::NaiveDate::from_ymd_opt(2026, 12, 18).unwrap();
        assert_eq!(day_label(at(2026, 12, 18), today), translate("Today"));
        assert_eq!(day_label(at(2026, 12, 17), today), translate("Yesterday"));
        assert_eq!(day_label(at(2026, 12, 14), today), "Monday");
        assert_eq!(day_label(at(2026, 3, 2), today), "Mar 2");
        assert_eq!(day_label(at(2025, 3, 2), today), "Mar 2, 2025");
    }
}
