//! Import/export of subscriptions, history and playlists.
//! Supports YouTube Takeout (CSV + watch-history.json), NewPipe JSON, FreeTube .db (NDJSON), OPML,
//! and Stream Tube's own full backup JSON.
use crate::api::types::VideoItem;
use crate::store;
use anyhow::{Result, anyhow};
use serde_json::{Value, json};
use std::path::Path;

#[derive(Default, Debug)]
pub struct ImportReport {
    pub subscriptions: usize,
    pub history: usize,
    pub playlists: usize,
    pub playlist_videos: usize,
}

impl std::fmt::Display for ImportReport {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&crate::i18n::tf!(
            "Imported {0} subscriptions, {1} history entries, {2} playlists ({3} videos)",
            self.subscriptions,
            self.history,
            self.playlists,
            self.playlist_videos
        ))
    }
}

fn channel_id_from_url(u: &str) -> Option<String> {
    let i = u.find("/channel/")? + 9;
    let id: String = u[i..].chars().take_while(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_').collect();
    (id.len() == 24).then_some(id)
}

fn is_channel_id(id: &str) -> bool {
    id.len() == 24 && id.starts_with("UC") && id[2..].chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

/// Channels blocked in FreeTube, read from its `settings.db`. NeDB keeps one JSON
/// record per line, and `channelsHidden` holds a JSON string of channel objects
/// (older versions stored plain channel ID strings).
pub fn freetube_blocked_channels(text: &str) -> Vec<(String, String)> {
    let mut channels: Vec<(String, String)> = Vec::new();
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() {
            continue;
        }
        let Ok(record) = serde_json::from_str::<Value>(line) else { continue };
        if record.get("_id").and_then(Value::as_str) != Some("channelsHidden") {
            continue;
        }
        let value = match record.get("value") {
            Some(Value::String(s)) => serde_json::from_str::<Value>(s).ok(),
            Some(v) => Some(v.clone()),
            None => None,
        };
        let Some(Value::Array(entries)) = value else { continue };
        // NeDB keeps old versions of a record in the same file: the last one
        // wins. A malformed latest revision is skipped above, so the previous
        // valid one stays rather than wiping the list.
        channels.clear();
        for entry in entries {
            let (id, name) = match entry {
                Value::String(id) => (id, String::new()),
                Value::Object(o) => (
                    o.get("name").and_then(Value::as_str).unwrap_or_default().to_string(),
                    o.get("preferredName").and_then(Value::as_str).unwrap_or_default().to_string(),
                ),
                _ => continue,
            };
            let id = id.trim().to_string();
            if !is_channel_id(&id) || channels.iter().any(|(c, _)| *c == id) {
                continue;
            }
            let name = if name.trim().is_empty() { id.clone() } else { name.trim().to_string() };
            channels.push((id, name));
        }
    }
    channels
}

/// Replaces placeholder names (legacy FreeTube entries store only the ID) with
/// the local subscription name when the channel is followed.
fn fill_legacy_names(channels: &mut [(String, String)], known: impl Iterator<Item = (String, String)>) {
    let known: std::collections::HashMap<String, String> = known.collect();
    for (id, name) in channels {
        if name == id {
            if let Some(subscribed) = known.get(id) {
                *name = subscribed.clone();
            }
        }
    }
}

/// FreeTube's settings.db is a few kilobytes of settings, so a larger file is
/// the wrong pick (a video, another app's database) and is not loaded.
const MAX_FREETUBE_DB: u64 = 16 * 1024 * 1024;

/// Reads at most `max` bytes; a longer file is an error instead of a large
/// allocation.
fn read_capped(path: &Path, max: u64) -> Result<Vec<u8>> {
    use std::io::Read;
    let mut buf = Vec::new();
    let read = std::fs::File::open(path)?.take(max + 1).read_to_end(&mut buf)?;
    anyhow::ensure!(read as u64 <= max, "not a FreeTube settings.db: the file is larger than {} MB", max / (1024 * 1024));
    Ok(buf)
}

/// Adds the channels blocked in FreeTube to Settings → Content filters and
/// returns how many were new.
pub fn import_freetube_blocked_channels(path: &Path) -> Result<usize> {
    let raw = read_capped(path, MAX_FREETUBE_DB)?;
    let text = String::from_utf8_lossy(&raw);
    let mut channels = freetube_blocked_channels(&text);
    if channels.is_empty() {
        return Ok(0);
    }
    if channels.iter().any(|(id, name)| id == name) {
        fill_legacy_names(
            &mut channels,
            store::subscriptions().into_iter().map(|s| (s.channel_id, s.name)),
        );
    }
    let mut added = 0;
    store::update_settings(|s| {
        for (id, name) in channels {
            if !s.blocked_channels.iter().any(|(c, _)| *c == id) {
                s.blocked_channels.push((id, name));
                added += 1;
            }
        }
    });
    Ok(added)
}

pub fn import_file(path: &Path) -> Result<ImportReport> {
    let raw = std::fs::read(path)?;
    let text = String::from_utf8_lossy(&raw).trim_start_matches('\u{feff}').to_string();
    let mut rep = ImportReport::default();
    let trimmed = text.trim_start();

    // OPML
    if trimmed.starts_with("<?xml") || trimmed.starts_with("<opml") {
        for part in text.split("<outline").skip(1) {
            let get = |a: &str| -> Option<String> {
                let p = part.find(&format!("{a}=\""))? + a.len() + 2;
                let q = part[p..].find('"')?;
                Some(part[p..p + q].replace("&amp;", "&"))
            };
            if let Some(url) = get("xmlUrl") {
                if let Some(id) = url.split("channel_id=").nth(1).map(|s| s.chars().take(24).collect::<String>()) {
                    let name = get("title").or_else(|| get("text")).unwrap_or_else(|| id.clone());
                    store::subscribe(&id, &name, None);
                    rep.subscriptions += 1;
                }
            }
        }
        return Ok(rep);
    }

    // JSON documents
    if trimmed.starts_with('{') || trimmed.starts_with('[') {
        if let Ok(v) = serde_json::from_str::<Value>(&text) {
            import_json_value(&v, &mut rep)?;
            let backup = v.get("streamtube").is_some() || v.get("ferrotube").is_some();
            if !backup && rep.subscriptions + rep.history + rep.playlists == 0 {
                return Err(anyhow!(crate::i18n::t("Nothing to import in this file").to_string()));
            }
            return Ok(rep);
        }
        // FreeTube .db = newline-delimited JSON
        for line in text.lines().filter(|l| !l.trim().is_empty()) {
            if let Ok(v) = serde_json::from_str::<Value>(line) {
                import_freetube_line(&v, &mut rep);
            }
        }
        if rep.subscriptions + rep.history + rep.playlists > 0 {
            return Ok(rep);
        }
        return Err(anyhow!("Unrecognized JSON format"));
    }

    // CSV (YouTube Takeout subscriptions.csv: Channel Id,Channel Url,Channel Title)
    let mut lines = text.lines();
    let header = lines.next().unwrap_or_default().to_lowercase();
    if header.contains("channel") {
        for line in lines {
            let cols = split_csv(line);
            if cols.is_empty() {
                continue;
            }
            let id = cols
                .iter()
                .find_map(|c| if c.starts_with("UC") && c.len() == 24 { Some(c.clone()) } else { channel_id_from_url(c) });
            if let Some(id) = id {
                let name = cols.get(2).cloned().filter(|n| !n.is_empty()).unwrap_or_else(|| id.clone());
                store::subscribe(&id, &name, None);
                rep.subscriptions += 1;
            }
        }
        return Ok(rep);
    }
    Err(anyhow!("Unrecognized file format"))
}

fn split_csv(line: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut q = false;
    let mut chars = line.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '"' if q && chars.peek() == Some(&'"') => {
                cur.push('"');
                chars.next();
            }
            '"' => q = !q,
            ',' if !q => out.push(std::mem::take(&mut cur).trim().to_string()),
            _ => cur.push(c),
        }
    }
    out.push(cur.trim().to_string());
    out
}

fn import_json_value(v: &Value, rep: &mut ImportReport) -> Result<()> {
    // Stream Tube backup (also from when the app was called Ferrotube)
    if v.get("streamtube").is_some() || v.get("ferrotube").is_some() {
        for s in v["subscriptions"].as_array().into_iter().flatten() {
            if let (Some(id), Some(name)) = (s["channel_id"].as_str(), s["name"].as_str()) {
                store::subscribe(id, name, s["avatar"].as_str());
                rep.subscriptions += 1;
            }
        }
        for h in v["history"].as_array().into_iter().flatten() {
            if let Ok(vi) = serde_json::from_value::<VideoItem>(h["video"].clone()) {
                let added = store::history_import(&vi, h["watched_at"].as_i64(), h["progress"].as_f64().unwrap_or(0.0), h["duration"].as_f64().unwrap_or(0.0));
                rep.history += added as usize;
            }
        }
        for p in v["playlists"].as_array().into_iter().flatten() {
            let name = p["name"].as_str().unwrap_or("Imported");
            let id = existing_or_new_playlist(name);
            rep.playlists += 1;
            for item in p["videos"].as_array().into_iter().flatten() {
                if let Ok(vi) = serde_json::from_value::<VideoItem>(item.clone()) {
                    store::playlist_add(id, &vi);
                    rep.playlist_videos += 1;
                }
            }
        }
        for p in v["profiles"].as_array().into_iter().flatten() {
            let pid = existing_or_new_profile(p["name"].as_str().unwrap_or("Profile"), p["color"].as_u64().unwrap_or(0x3ea6ff) as u32);
            for c in p["channels"].as_array().into_iter().flatten().filter_map(Value::as_str) {
                store::set_profile_channel(pid, c, true);
            }
        }
        if let Some(s) = v.get("settings") {
            if s.is_object() {
                // a backup from another version keeps every setting that still fits
                let st = store::settings_from_value(s.clone());
                store::update_settings(|cur| *cur = st);
            }
        }
        return Ok(());
    }
    // NewPipe subscriptions (entries carry a channel "url"; a one-line FreeTube
    // profiles.db has "id" instead and is handled further down)
    if let Some(subs) = newpipe_subscriptions(v) {
        for s in subs {
            if let Some(id) = s["url"].as_str().and_then(channel_id_from_url) {
                store::subscribe(&id, s["name"].as_str().unwrap_or(&id), None);
                rep.subscriptions += 1;
            }
        }
        return Ok(());
    }
    // YouTube Takeout watch-history.json
    if let Some(arr) = v.as_array() {
        for e in arr {
            let Some(url) = e["titleUrl"].as_str() else { continue };
            let Some(id) = url.split("v=").nth(1).map(|s| s.chars().take(11).collect::<String>()) else { continue };
            let title = e["title"].as_str().unwrap_or("").trim_start_matches("Watched ").to_string();
            let (channel_name, channel_id) = e["subtitles"]
                .get(0)
                .map(|s| (s["name"].as_str().unwrap_or("").to_string(), s["url"].as_str().and_then(channel_id_from_url)))
                .unwrap_or_default();
            let vi = VideoItem {
                thumbnail: format!("https://i.ytimg.com/vi/{id}/mqdefault.jpg"),
                id,
                title,
                channel_name,
                channel_id,
                ..Default::default()
            };
            let watched_at = e["time"].as_str().and_then(|t| chrono::DateTime::parse_from_rfc3339(t).ok()).map(|t| t.timestamp());
            rep.history += store::history_import(&vi, watched_at, 0.0, 0.0) as usize;
        }
        // single FreeTube playlist export array
        if rep.history == 0 {
            for p in arr {
                import_freetube_line(p, rep);
            }
        }
        return Ok(());
    }
    import_freetube_line(v, rep);
    Ok(())
}

fn newpipe_subscriptions(v: &Value) -> Option<&Vec<Value>> {
    let subs = v.get("subscriptions")?.as_array()?;
    (v.get("_id").is_none() && subs.iter().any(|s| s.get("url").is_some())).then_some(subs)
}

fn existing_or_new_playlist(name: &str) -> i64 {
    store::playlists()
        .into_iter()
        .find(|p| p.name == name)
        .map(|p| p.id)
        .unwrap_or_else(|| store::playlist_create(name))
}

fn existing_or_new_profile(name: &str, color: u32) -> i64 {
    store::profiles()
        .into_iter()
        .find(|p| p.name == name)
        .map(|p| p.id)
        .unwrap_or_else(|| store::create_profile(name, color))
}

fn freetube_video(v: &Value) -> Option<VideoItem> {
    let id = v["videoId"].as_str()?.to_string();
    Some(VideoItem {
        thumbnail: format!("https://i.ytimg.com/vi/{id}/mqdefault.jpg"),
        title: v["title"].as_str().unwrap_or("").to_string(),
        channel_name: v["author"].as_str().unwrap_or("").to_string(),
        channel_id: v["authorId"].as_str().map(str::to_string),
        duration_secs: v["lengthSeconds"].as_u64().or_else(|| v["lengthSeconds"].as_str().and_then(|s| s.parse().ok())),
        duration_text: v["lengthSeconds"]
            .as_u64()
            .or_else(|| v["lengthSeconds"].as_str().and_then(|s| s.parse().ok()))
            .map(crate::api::json::format_duration),
        id,
        ..Default::default()
    })
}

fn import_freetube_line(v: &Value, rep: &mut ImportReport) {
    // profile with subscriptions
    if let Some(subs) = v["subscriptions"].as_array() {
        let profile_name = v["name"].as_str().unwrap_or("");
        let pid = if v["_id"].as_str() != Some("allChannels") && !profile_name.is_empty() {
            Some(existing_or_new_profile(profile_name, 0x3ea6ff))
        } else {
            None
        };
        for s in subs {
            if let Some(id) = s["id"].as_str() {
                store::subscribe(id, s["name"].as_str().unwrap_or(id), s["thumbnail"].as_str());
                if let Some(pid) = pid {
                    store::set_profile_channel(pid, id, true);
                } else {
                    rep.subscriptions += 1;
                }
            }
        }
        return;
    }
    // playlist
    if let Some(videos) = v["videos"].as_array() {
        let name = v["playlistName"].as_str().unwrap_or("Imported playlist");
        let name = if name == "Favorites" { "Favorites" } else { name };
        let id = existing_or_new_playlist(name);
        rep.playlists += 1;
        for item in videos {
            if let Some(vi) = freetube_video(item) {
                store::playlist_add(id, &vi);
                rep.playlist_videos += 1;
            }
        }
        return;
    }
    // history entry
    if v.get("timeWatched").is_some() {
        if let Some(mut vi) = freetube_video(v) {
            vi.views_text = v["viewCount"].as_u64().map(|c| format!("{} views", crate::api::json::compact_number(c)));
            let watched_at = v["timeWatched"].as_f64().map(|ms| (ms / 1000.0) as i64);
            let progress = v["watchProgress"].as_f64().unwrap_or(0.0);
            rep.history += store::history_import(&vi, watched_at, progress, vi.duration_secs.unwrap_or(0) as f64) as usize;
        }
    }
}

pub fn export_backup(path: &Path) -> Result<()> {
    let subs = store::subscriptions();
    let history: Vec<Value> = store::history_list("", usize::MAX)
        .into_iter()
        .map(|h| json!({ "video": h.video, "watched_at": h.watched_at, "progress": h.progress, "duration": h.duration }))
        .collect();
    let playlists: Vec<Value> = store::playlists()
        .into_iter()
        .map(|p| json!({ "name": p.name, "videos": store::playlist_items(p.id) }))
        .collect();
    let profiles: Vec<Value> = store::profiles()
        .into_iter()
        .map(|p| json!({ "name": p.name, "color": p.color, "channels": p.channels }))
        .collect();
    let doc = json!({
        "streamtube": 1,
        "subscriptions": subs,
        "history": history,
        "playlists": playlists,
        "profiles": profiles,
        "settings": *store::settings_snapshot(),
    });
    std::fs::write(path, serde_json::to_vec_pretty(&doc)?)?;
    Ok(())
}

pub fn export_subscriptions(path: &Path) -> Result<()> {
    let subs = store::subscriptions();
    let ext = path.extension().and_then(|e| e.to_str()).unwrap_or("").to_lowercase();
    let content = match ext.as_str() {
        "csv" => {
            let mut s = String::from("Channel Id,Channel Url,Channel Title\n");
            for c in &subs {
                s.push_str(&format!(
                    "{},http://www.youtube.com/channel/{},\"{}\"\n",
                    c.channel_id,
                    c.channel_id,
                    c.name.replace('"', "\"\"")
                ));
            }
            s
        }
        "opml" | "xml" => {
            let mut s = String::from("<opml version=\"1.1\"><body><outline text=\"YouTube Subscriptions\" title=\"YouTube Subscriptions\">\n");
            for c in &subs {
                let n = c.name.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;");
                s.push_str(&format!(
                    "<outline text=\"{n}\" title=\"{n}\" type=\"rss\" xmlUrl=\"https://www.youtube.com/feeds/videos.xml?channel_id={}\"/>\n",
                    c.channel_id
                ));
            }
            s.push_str("</outline></body></opml>\n");
            s
        }
        _ => serde_json::to_string_pretty(&json!({
            "app_version": "0.27.0",
            "app_version_int": 1000,
            "subscriptions": subs.iter().map(|c| json!({
                "service_id": 0,
                "url": format!("https://www.youtube.com/channel/{}", c.channel_id),
                "name": c.name
            })).collect::<Vec<_>>()
        }))?,
    };
    std::fs::write(path, content)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn csv_split() {
        assert_eq!(split_csv("a,\"b, c\",d"), vec!["a", "b, c", "d"]);
        assert_eq!(channel_id_from_url("http://www.youtube.com/channel/UCsBjURrPoezykLs9EqgamOA"), Some("UCsBjURrPoezykLs9EqgamOA".into()));
    }

    #[test]
    fn imported_history_keeps_its_dates_and_profiles_are_not_doubled() {
        let find = |id: &str| store::history_list("", usize::MAX).into_iter().find(|h| h.video.id == id).unwrap();
        let takeout: Value = serde_json::from_str(
            r#"[{"titleUrl":"https://www.youtube.com/watch?v=imptakeout1","title":"Watched A","time":"2023-05-01T10:00:00.500Z"}]"#,
        )
        .unwrap();
        let mut rep = ImportReport::default();
        import_json_value(&takeout, &mut rep).unwrap();
        assert_eq!(rep.history, 1);
        assert_eq!(find("imptakeout1").watched_at, 1682935200);

        let freetube: Value = serde_json::from_str(r#"{"videoId":"impfreetub1","title":"B","timeWatched":1600000000123,"watchProgress":42.5,"lengthSeconds":100}"#).unwrap();
        import_freetube_line(&freetube, &mut rep);
        let b = find("impfreetub1");
        assert_eq!((b.watched_at, b.progress, b.duration), (1600000000, 42.5, 100.0));

        // an older backup doesn't take the entry back in time
        assert!(store::history_import(&b.video, Some(1500000000), 5.0, 100.0));
        let b = find("impfreetub1");
        assert_eq!((b.watched_at, b.progress), (1600000000, 42.5));

        let backup: Value = serde_json::from_str(r#"{"streamtube":1,"profiles":[{"name":"Import test","color":1,"channels":[]}]}"#).unwrap();
        import_json_value(&backup, &mut rep).unwrap();
        import_json_value(&backup, &mut rep).unwrap();
        assert_eq!(store::profiles().iter().filter(|p| p.name == "Import test").count(), 1);
    }

    #[test]
    fn reads_channels_hidden_from_a_freetube_settings_db() {
        let db = concat!(
            "{\"_id\":\"currentLocale\",\"value\":\"en-US\"}\n",
            "{\"_id\":\"channelsHidden\",\"value\":\"[]\"}\n",
            "{\"_id\":\"channelsHidden\",\"value\":\"[{\\\"name\\\":\\\"UCJTBRN07wXXuUNZ722TtQYg\\\",\\\"preferredName\\\":\\\"Some Channel\\\"},{\\\"name\\\":\\\"UCabcdefghijklmnopqrstuv\\\",\\\"preferredName\\\":\\\"\\\"}]\"}\n",
            // an appended update: legacy ID string, a duplicate, and an invalid entry
            "{\"_id\":\"channelsHidden\",\"value\":\"[\\\"UCJTBRN07wXXuUNZ722TtQYg\\\",{\\\"name\\\":\\\"UCabcdefghijklmnopqrstuv\\\",\\\"preferredName\\\":\\\"A Channel\\\"},{\\\"name\\\":\\\"not-an-id\\\"}]\"}\n",
        );
        assert_eq!(
            super::freetube_blocked_channels(db),
            vec![
                ("UCJTBRN07wXXuUNZ722TtQYg".to_string(), "UCJTBRN07wXXuUNZ722TtQYg".to_string()),
                ("UCabcdefghijklmnopqrstuv".to_string(), "A Channel".to_string()),
            ]
        );
    }

    #[test]
    fn a_file_that_is_not_freetube_settings_adds_nothing() {
        assert!(super::freetube_blocked_channels("not json\n").is_empty());
        assert!(super::freetube_blocked_channels(
            "{\"_id\":\"channelsHidden\",\"value\":\"not json\"}\n"
        ).is_empty());
        // a value that is valid JSON but not a channel array
        assert!(super::freetube_blocked_channels(
            "{\"_id\":\"channelsHidden\",\"value\":\"{\\\"name\\\":\\\"UCJTBRN07wXXuUNZ722TtQYg\\\"}\"}\n"
        ).is_empty());
    }

    #[test]
    fn a_broken_last_revision_keeps_the_previous_one() {
        let db = concat!(
            "{\"_id\":\"channelsHidden\",\"value\":\"[\\\"UCJTBRN07wXXuUNZ722TtQYg\\\"]\"}\n",
            "{\"_id\":\"channelsHidden\",\"value\":\"not json\"}\n",
        );
        assert_eq!(super::freetube_blocked_channels(db).len(), 1);
    }

    #[test]
    fn legacy_ids_take_the_name_of_a_local_subscription() {
        let mut channels = vec![
            ("UCJTBRN07wXXuUNZ722TtQYg".to_string(), "UCJTBRN07wXXuUNZ722TtQYg".to_string()),
            ("UCabcdefghijklmnopqrstuv".to_string(), "Preferred".to_string()),
        ];
        let known = vec![
            ("UCJTBRN07wXXuUNZ722TtQYg".to_string(), "Subscribed".to_string()),
            ("UCabcdefghijklmnopqrstuv".to_string(), "Other".to_string()),
        ];
        super::fill_legacy_names(&mut channels, known.into_iter());
        assert_eq!(channels[0].1, "Subscribed");
        assert_eq!(channels[1].1, "Preferred");
    }

    #[test]
    fn a_file_over_the_size_limit_is_not_read() {
        let dir = std::env::temp_dir().join(format!("st-freetube-size-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("settings.db");
        std::fs::write(&path, [0u8; 20]).unwrap();
        let over = super::read_capped(&path, 10);
        assert!(over.is_err(), "{over:?}");
        assert_eq!(super::read_capped(&path, 20).unwrap().len(), 20);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn one_line_freetube_profile_is_not_newpipe() {
        let freetube: Value = serde_json::from_str(
            r#"{"_id":"allChannels","name":"All Channels","subscriptions":[{"id":"UCsyntheticChannelAAAA01","name":"A","thumbnail":"https://example.invalid/a.jpg"}]}"#,
        )
        .unwrap();
        assert!(newpipe_subscriptions(&freetube).is_none());
        let newpipe: Value = serde_json::from_str(
            r#"{"app_version":"0.27","subscriptions":[{"service_id":0,"url":"https://www.youtube.com/channel/UCsBjURrPoezykLs9EqgamOA","name":"A"}]}"#,
        )
        .unwrap();
        assert_eq!(newpipe_subscriptions(&newpipe).map(Vec::len), Some(1));
    }
}
