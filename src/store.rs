// Saves the library to its own folder; imports the current app's data once, read-only.
use crate::model::*;
use serde_json::Value;
use std::path::{Path, PathBuf};

pub fn now_ms() -> f64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as f64).unwrap_or(0.0)
}

fn local_app_data() -> PathBuf {
    std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(std::env::temp_dir)
}

// MELODIX_NATIVE_DATA moves everything elsewhere (used for tests).
pub fn data_dir() -> PathBuf {
    let d = std::env::var_os("MELODIX_NATIVE_DATA").map(PathBuf::from).unwrap_or_else(|| local_app_data().join("MelodixNative"));
    let _ = std::fs::create_dir_all(&d);
    d
}

pub fn sub_dir(name: &str) -> PathBuf {
    let d = data_dir().join(name);
    let _ = std::fs::create_dir_all(&d);
    d
}

// The folder of the current (web based) Melodix; only ever read.
pub fn old_dir() -> PathBuf {
    let new = local_app_data().join("Melodix").join("Data");
    let first = local_app_data().join("Moodex");
    if !new.join("storage.json").exists() && first.join("storage.json").exists() { first } else { new }
}

// Melodix 2 listed its download folder live and kept a chosen one in config.json.
fn old_downloads(s: &mut Settings) -> String {
    let cfg = std::fs::read(old_dir().join("config.json")).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).unwrap_or(Value::Null);
    match cfg["downloadDir"].as_str().filter(|d| Path::new(d).is_dir()) {
        Some(d) => {
            s.download_dir = d.into();
            d.into()
        }
        None => std::env::var_os("USERPROFILE").map(|h| PathBuf::from(h).join("Downloads").to_string_lossy().into_owned()).unwrap_or_default(),
    }
}

fn file() -> PathBuf {
    data_dir().join("library.json")
}

pub fn load() -> Library {
    let read = |p: PathBuf| std::fs::read(p).ok().and_then(|b| serde_json::from_slice::<Library>(&b).ok());
    let mut lib = read(file()).or_else(|| read(file().with_extension("bak"))).unwrap_or_default();
    if !lib.imported {
        import_old(&mut lib, &old_dir().join("storage.json"));
        if old_dir().join("storage.json").exists() {
            lib.old_downloads = old_downloads(&mut lib.settings);
        }
        lib.imported = true;
    }
    lib.make_days();
    lib
}

// Taken together with a copy of the library: saves run side by side, and an older copy
// must not replace a newer one.
pub fn order() -> u64 {
    static N: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
    N.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
}

// Write to a side file first so a crash never leaves half a library.
pub fn save(lib: &Library, order: u64) -> anyhow::Result<()> {
    static LAST: std::sync::Mutex<u64> = std::sync::Mutex::new(0);
    let mut last = LAST.lock().unwrap();
    if order < *last {
        return Ok(());
    }
    let (f, tmp) = (file(), file().with_extension(format!("{}.tmp", std::process::id())));
    std::fs::write(&tmp, serde_json::to_vec(lib)?)?;
    if f.exists() {
        let _ = std::fs::copy(&f, f.with_extension("bak"));
    }
    std::fs::rename(tmp, f)?;
    *last = order;
    Ok(())
}

fn tracks(v: &Value) -> Vec<Track> {
    v.as_array().map(|a| a.iter().filter_map(Track::from_value).collect()).unwrap_or_default()
}

// A picked file was stored as a web address of some kind; only real files are taken over.
fn media_path(u: &str) -> String {
    let dec = |s: &str| url::form_urlencoded::parse(format!("u={}", s.replace('+', "%2B")).as_bytes()).next().map(|(_, v)| v.into_owned()).unwrap_or_default();
    let tail = u.strip_prefix("file:///").or_else(|| u.split_once("asset.localhost/").map(|x| x.1)).or_else(|| u.split_once("path=").map(|x| x.1.split('&').next().unwrap_or("")));
    let p = tail.map(dec).unwrap_or_else(|| u.to_string());
    if !p.starts_with("http") && Path::new(&p).is_file() { p } else { String::new() }
}

// Tray, startup and update choices live in a file of their own.
fn import_window(s: &mut Settings, path: &Path) {
    let v = std::fs::read(path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()).unwrap_or(Value::Null);
    let flag = |k: &str, d: bool| v[k].as_bool().unwrap_or(d);
    s.tray_close = flag("trayOnClose", true);
    s.tray_min = flag("minimizeToTray", false);
    s.start_min = flag("startMinimized", false);
    s.remember_window = flag("rememberWindow", true);
    s.multi = flag("multiInstance", false);
    s.update_auto = flag("autoCheckUpdates", true);
    s.update_load = flag("autoDownloadUpdates", false);
    s.update_notify = flag("notifyUpdates", true);
    #[cfg(windows)]
    {
        s.launch = crate::win::launches();
    }
}

pub fn import_old(lib: &mut Library, path: &Path) {
    import_window(&mut lib.settings, &path.with_file_name("melodix-desktop.json"));
    let Some(root) = std::fs::read(path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { return };
    let text = |k: &str| root.get(k).map(|v| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string()));
    let json = |k: &str| text(k).and_then(|t| serde_json::from_str::<Value>(&t).ok()).unwrap_or(Value::Null);
    let num = |k: &str, d: f32| text(k).and_then(|t| t.parse::<f32>().ok()).unwrap_or(d);
    let flag = |k: &str, d: bool| text(k).map(|t| t == "1" || t == "true").unwrap_or(d);
    let word = |k: &str, d: &str| text(k).filter(|t| !t.is_empty()).unwrap_or_else(|| d.to_string());

    lib.history = tracks(&json("devsize_history"));
    lib.liked = tracks(&json("devsize_favorites"));
    lib.local = ["moodex_local_tracks", "devsize_local_tracks"].iter().map(|k| tracks(&json(k))).find(|l| !l.is_empty()).unwrap_or_default();
    lib.local.retain(Track::is_local);
    if let Some(a) = json("devsize_playlists").as_array() {
        lib.playlists = a
            .iter()
            .enumerate()
            .map(|(i, p)| Playlist {
                id: p["id"].as_str().map(str::to_string).unwrap_or_else(|| format!("pl{i}")),
                name: p["name"].as_str().unwrap_or("Playlist").to_string(),
                tracks: tracks(&p["tracks"]),
                ..Default::default()
            })
            .collect();
    }
    lib.albums = json("moodex_saved_albums").as_array().map(|a| a.iter().filter_map(|x| serde_json::from_value(x.clone()).ok()).collect()).unwrap_or_default();
    lib.stats = serde_json::from_value(json("moodex_play_stats")).unwrap_or_default();
    lib.periods = serde_json::from_value(json("moodex_play_periods")).unwrap_or_default();
    lib.artists = serde_json::from_value(json("moodex_artist_meta_cache")).unwrap_or_default();
    lib.blocked_tracks = tracks(&json("moodex_blocked_tracks"));
    if let Some(a) = json("moodex_blocked_artists").as_array() {
        lib.blocked_artists = a.iter().filter_map(|v| v.as_str().or(v["name"].as_str())).map(str::to_string).collect();
    }
    if let Some(a) = json("moodex_favorite_artists").as_array() {
        lib.followed = a.iter().filter_map(|v| v.as_str().or(v["name"].as_str())).map(str::to_string).collect();
    }
    // New names were kept under "platform:id".
    for (id, r) in json("moodex_track_renames").as_object().into_iter().flatten() {
        let id = id.split_once(':').map_or(id.as_str(), |x| x.1);
        let (title, artist) = (r["title"].as_str().unwrap_or(""), r["artist"].as_str().unwrap_or(""));
        if title.is_empty() || artist.is_empty() {
            continue;
        }
        for t in [&mut lib.history, &mut lib.liked, &mut lib.local].into_iter().flatten().chain(lib.playlists.iter_mut().flat_map(|p| &mut p.tracks)).filter(|t| t.id == id) {
            (t.title, t.artist) = (title.into(), artist.into());
        }
        lib.renames.insert(id.into(), (title.into(), artist.into()));
    }
    let mixes = json("moodex_daily_mixes");
    lib.mixes_day = mixes["day"].as_str().unwrap_or("").to_string();
    if let Some(a) = mixes["mixes"].as_array() {
        lib.mixes = a
            .iter()
            .map(|m| Mix {
                id: m["id"].as_str().unwrap_or("").into(),
                title: m["title"].as_str().unwrap_or("Daily Mix").into(),
                artists: m["artists"].as_array().map(|x| x.iter().filter_map(|s| s.as_str().map(str::to_string)).collect()).unwrap_or_default(),
                tracks: tracks(&m["tracks"]),
            })
            .collect();
    }
    let shelf = |v: &Value| Shelf {
        ts: v["ts"].as_f64().unwrap_or(0.0),
        tracks: tracks(&v["tracks"]),
        albums: v["albums"].as_array().map(|a| a.iter().filter_map(|x| serde_json::from_value(x.clone()).ok()).collect()).unwrap_or_default(),
        seed: v["seedKey"].as_str().unwrap_or("").to_string(),
    };
    lib.wave = shelf(&json("moodex_my_wave_cache"));
    lib.trending = shelf(&json("moodex_trending_cache_v3"));
    if let Some(o) = json("moodex_home_shelves_v1").as_object() {
        lib.shelves = o.iter().map(|(k, v)| (k.clone(), shelf(v))).collect();
    }

    let s = &mut lib.settings;
    s.ui_scale = num("devsize_ui_scale", s.ui_scale);
    s.font_scale = num("moodex_font_scale", 100.0);
    s.search_pos = word("moodex_search_pos", "middle");
    s.lang = word("moodex_ui_lang", "en");
    s.lyric_lang = word("moodex_tr_lang", "en");
    s.font = word("moodex_font", "google");
    s.icon_pack = word("moodex_icon_pack", "material");
    s.engine = word("moodex_platform", "all");
    s.banner_fit = word("moodex_banner_fit", "zoom");
    s.bg_opacity = num("moodex_bg_opacity", 100.0);
    s.bg_blur = num("moodex_bg_blur", 0.0);
    s.cover_bg_on = flag("moodex_adv_cover_bg", true);
    s.banner_media = media_path(&word("moodex_banner_media", ""));
    s.bg_media = media_path(&word("moodex_bg_url", ""));
    s.lastfm.on = word("moodex_lastfm_enabled", "true") != "false";
    s.lastfm.user = word("moodex_lastfm_user", "");
    s.lastfm.session = word("moodex_lastfm_sk", "");
    s.lastfm.key = word("moodex_lastfm_apikey", "");
    s.lastfm.secret = word("moodex_lastfm_apisecret", "");
    s.preset = word("moodex_theme_preset", "dark");
    s.accent = word("moodex_theme_accent", "#3953c6");
    s.palette = word("moodex_palette_style", "classic");
    s.intensity = num("moodex_theme_intensity", 100.0);
    s.brightness = num("moodex_theme_brightness", 50.0);
    s.contrast = flag("moodex_theme_contrast", false);
    s.accent_from_cover = flag("moodex_accent_from_cover", false);
    s.tint_bg = flag("moodex_adv_intensity_bg", false);
    s.sb_surface = word("moodex_sb_surface", "glass");
    s.sidebar_collapsed = flag("moodex_sidebar_collapsed", true);
    s.app_icon = word("moodex_app_icon", "13-blueprint.svg");
    s.right_width = num("moodex_right_panel_width", 387.0);
    s.banner_on = flag("moodex_adv_track_banners", true);
    s.banner_blur = num("moodex_banner_blur", 5.0);
    s.banner_opacity = num("moodex_banner_opacity", 70.0);
    s.banner_fade = num("moodex_banner_fade", 100.0);
    s.cover_bg = num("moodex_cover_bg_brightness", 45.0);
    s.progress_style = word("moodex_progress_style", "neon");
    s.progress_knob = flag("moodex_progress_knob", false);
    s.viz_style = word("moodex_viz_style", "bars");
    s.viz_colors = word("moodex_viz_colors", "gradient");
    s.viz_opacity = num("moodex_bar_viz_opacity", 85.0);
    s.viz_sens = num("moodex_viz_sens", 100.0);
    s.viz_smooth = num("moodex_viz_smooth", 60.0);
    s.viz_height = num("moodex_viz_height", 64.0);
    s.viz_gap = num("moodex_viz_gap", 25.0);
    s.viz_bars = num("moodex_viz_bars", 96.0);
    s.kara_viz = flag("moodex_tvk_visualizer", true);
    s.cover_shape = word("moodex_cover_shape", "circle");
    s.search_artists = flag("moodex_search_artists", true);
    s.show_local = flag("moodex_show_local", true);
    s.crossfade = num("moodex_crossfade", 0.0);
    s.discord = flag("devsize_discord_rpc", true);
    s.discord_artist = flag("moodex_discord_artist_status", false);
    s.explicit = flag("moodex_show_explicit", true);
    s.song_only = flag("moodex_song_only", true);
    s.download_dir = word("moodex_download_dir", "");
    s.download_format = word("moodex_download_format", "mp3");
    s.scan_folders = serde_json::from_value(json("moodex_auto_scan_folders")).unwrap_or_default();
    s.autohide_time = flag("moodex_adv_autohide_timestamps", true);
    s.ui_alpha = num("moodex_ui_alpha", 20.0);
    s.reduce_motion = flag("moodex_adv_reduce_motion", false);
    s.perf = flag("moodex_perf_mode", false);
    s.update_home = flag("moodex_home_update_btn", true);
    s.volume = num("moodex_volume", 0.6).clamp(0.0, 1.0);
    s.muted = flag("moodex_muted", false);
    s.shuffle = flag("moodex_shuffle", false);
    s.repeat = num("moodex_repeat", 0.0) as u8 % 3;

    // Banners picked for single songs were kept under "platform:id".
    let name = |t: &Track| format!("{}:{}", t.platform, t.id);
    for (id, a) in json("moodex_track_art").as_object().into_iter().flatten() {
        let path = media_path(a["banner"].as_str().unwrap_or(""));
        let Some(t) = lib.history.iter().chain(&lib.liked).chain(&lib.local).chain(lib.playlists.iter().flat_map(|p| &p.tracks)).find(|t| name(t) == *id) else { continue };
        let on = a["bannerCustomFx"].as_bool().or(a["bannerFx"]["enabled"].as_bool()).unwrap_or(false);
        let fx = |k: &str, o: &str, d: f64| a[k].as_f64().or(a["bannerFx"][o].as_f64()).unwrap_or(d) as f32;
        let b = Banner { path, fx: on.then(|| [fx("bannerBlur", "blur", 3.0), fx("bannerOpacity", "opacity", 100.0), fx("bannerFade", "fade", 100.0)]) };
        if b != Banner::default() {
            lib.banners.insert(t.key(), b);
        }
    }

    let a = json("moodex_audio_settings");
    let f = |v: &Value, d: f32| v.as_f64().map(|x| x as f32).unwrap_or(d);
    let q = json("moodex_hq_settings");
    let snd = &mut lib.sound;
    snd.speed = f(&a["speed"], 1.0);
    snd.speed_pitch = f(&a["speedPitch"], 1.0);
    snd.pitch = f(&a["pitch"], 0.0);
    snd.gain = f(&a["volume"], 1.0);
    snd.reverb = f(&a["reverb"], 0.0);
    snd.distortion = f(&a["distortion"], 0.0);
    snd.echo = f(&a["echo"], 0.0);
    snd.eq = [f(&a["eq"]["low"], 0.0), f(&a["eq"]["mid"], 0.0), f(&a["eq"]["high"], 0.0)];
    for i in 0..10 {
        snd.bands[i] = f(&a["eqBands"][i], 0.0);
    }
    snd.normalize = flag("moodex_audio_normalize", false);
    snd.hq = flag("moodex_hq_enabled", false);
    snd.hq_engine = q["engine"].as_str().unwrap_or("hqmusic-3").to_string();
    snd.hq_vocal = f(&q["vocal"], 0.0);
    snd.hq_air = f(&q["air"], 0.0);
    snd.hq_bass = f(&q["bass"], 0.0);
}

// Local calendar date without a time crate.
#[cfg(windows)]
pub fn local_date() -> (i32, u32, u32, u32, u32) {
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetLocalTime(t: *mut [u16; 8]);
    }
    let mut t = [0u16; 8];
    unsafe { GetLocalTime(&mut t) };
    (t[0] as i32, t[1] as u32, t[3] as u32, t[4] as u32, t[5] as u32)
}
#[cfg(not(windows))]
pub fn local_date() -> (i32, u32, u32, u32, u32) {
    (2026, 1, 1, 0, 0)
}

pub fn period_id(p: &str) -> String {
    let (y, m, d, ..) = local_date();
    match p {
        "year" => format!("{y}"),
        "month" => format!("{y}-{m:02}"),
        _ => format!("{y}-{m:02}-{d:02}"),
    }
}

impl Library {
    pub fn bucket(&mut self, p: &str) -> &mut Period {
        let id = period_id(p);
        let b = self.periods.entry(p.to_string()).or_default();
        if b.id != id {
            *b = Period { id, ..Default::default() };
        }
        b
    }
    // Adds plays and heard seconds to all time, today, month and year.
    pub fn add_play(&mut self, t: &Track, plays: u64, secs: f64) {
        let key = t.key();
        let now = now_ms();
        let e = self.stats.entry(key.clone()).or_insert_with(|| PlayStat { first_played: now, ..Default::default() });
        e.title = t.title.clone();
        e.artist = t.artist.clone();
        if !t.thumbnail.is_empty() {
            e.thumbnail = t.thumbnail.clone();
        }
        e.platform = t.platform.clone();
        e.count += plays;
        e.seconds += secs;
        if plays > 0 {
            e.last_played = now;
        }
        for p in ["today", "month", "year"] {
            let b = self.bucket(p);
            b.plays += plays;
            b.seconds += secs;
            let r = b.list.entry(key.clone()).or_insert_with(|| (0, 0.0, t.title.clone(), t.artist.clone()));
            r.0 += plays;
            r.1 += secs;
            b.songs = b.list.len() as u64;
        }
        self.add_day(t, plays, secs);
    }
    pub fn push_history(&mut self, t: &Track) {
        self.history.retain(|x| !x.same(t));
        self.history.insert(0, t.clone());
        self.history.truncate(200);
    }
    pub fn is_liked(&self, t: &Track) -> bool {
        self.liked.iter().any(|x| x.same(t))
    }
    pub fn toggle_like(&mut self, t: &Track) -> bool {
        if self.is_liked(t) {
            self.liked.retain(|x| !x.same(t));
            false
        } else {
            self.liked.insert(0, t.clone());
            true
        }
    }
    pub fn is_blocked(&self, t: &Track) -> bool {
        let a = t.artist.to_lowercase();
        self.blocked_artists.iter().any(|b| b.to_lowercase() == a) || self.blocked_tracks.iter().any(|b| b.same(t))
    }
    pub fn local_path(&self, t: &Track) -> Option<String> {
        if t.is_local() {
            return Some(t.path.clone());
        }
        self.downloads.iter().find(|d| d.same(t) && Path::new(&d.path).exists()).map(|d| d.path.clone())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn plays_count_in_every_period() {
        let mut l = Library::default();
        let t = Track { title: "A".into(), artist: "B".into(), ..Default::default() };
        l.add_play(&t, 1, 0.0);
        l.add_play(&t, 0, 12.5);
        assert_eq!(l.stats["a|b"].count, 1);
        assert_eq!(l.periods["today"].plays, 1);
        assert_eq!(l.periods["year"].list["a|b"].1, 12.5);
    }
    // The same shapes Melodix 2 writes: every value is JSON inside a string.
    #[test]
    fn a_melodix_2_library_comes_along() {
        let dir = std::env::temp_dir().join(format!("melodix-old-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let song = |id: &str, title: &str| serde_json::json!({"id": id, "title": title, "artist": "X", "platform": "youtube", "duration": "3:05", "thumbnail": ""});
        let old = serde_json::json!({
            "devsize_favorites": serde_json::json!([song("aaa", "One"), song("bbb", "Two")]).to_string(),
            "devsize_playlists": serde_json::json!([{"id": "p1", "name": "Road", "tracks": [song("aaa", "One")]}]).to_string(),
            "devsize_local_tracks": serde_json::json!([{"id": "l1", "title": "File", "artist": "Y", "platform": "local", "path": "C:\\a.mp3"}]).to_string(),
            "moodex_favorite_artists": r#"["Ann",{"name":"Bob","fans":3}]"#,
            "moodex_track_renames": r#"{"youtube:aaa":{"title":"Uno","artist":"Z","updatedAt":1}}"#,
            "devsize_discord_rpc": "false",
            "moodex_show_explicit": "0",
            "moodex_volume": "0.25",
        });
        std::fs::write(dir.join("storage.json"), old.to_string()).unwrap();
        std::fs::write(dir.join("melodix-desktop.json"), r#"{"trayOnClose":false,"autoCheckUpdates":false}"#).unwrap();
        let mut l = Library::default();
        import_old(&mut l, &dir.join("storage.json"));
        let _ = std::fs::remove_dir_all(dir);
        assert_eq!((l.liked.len(), l.playlists.len(), l.local.len()), (2, 1, 1));
        assert_eq!((l.liked[0].title.as_str(), l.liked[0].duration), ("Uno", 185.0));
        assert_eq!((l.playlists[0].name.as_str(), l.playlists[0].tracks[0].artist.as_str()), ("Road", "Z"));
        assert_eq!(l.followed, ["Ann", "Bob"]);
        let s = &l.settings;
        assert!(!s.discord && !s.explicit && !s.tray_close && !s.update_auto && s.song_only);
        assert_eq!(s.volume, 0.25);
    }
    #[test]
    fn old_proxied_thumb_is_unwrapped() {
        assert_eq!(unproxy("http://127.0.0.1:1/api/image-proxy?url=https%3A%2F%2Fa.b%2Fc&x=1"), "https://a.b/c");
    }
}
