// Plain data types shared by every module.
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap};

#[derive(Clone, Serialize, Deserialize, Default, PartialEq, Debug)]
#[serde(default)]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub thumbnail: String,
    pub url: String,
    pub platform: String,
    pub explicit: bool,
    // Set for files on disk (local library and downloads).
    pub path: String,
}

impl Track {
    pub fn key(&self) -> String {
        format!("{}|{}", self.title.trim().to_lowercase(), self.artist.trim().to_lowercase())
    }
    pub fn same(&self, o: &Track) -> bool {
        (!self.id.is_empty() && self.id == o.id) || self.key() == o.key()
    }
    pub fn is_local(&self) -> bool {
        !self.path.is_empty()
    }
    pub fn video_id(&self) -> Option<&str> {
        let ok = self.id.len() == 11
            && self.platform != "itunes"
            && self.platform != "local"
            && self.id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
        ok.then_some(self.id.as_str())
    }
    // Tolerant reader for the records of the current app.
    pub fn from_value(v: &Value) -> Option<Track> {
        let s = |k: &str| v.get(k).and_then(Value::as_str).unwrap_or("").to_string();
        let title = s("title");
        if title.is_empty() {
            return None;
        }
        let duration = match v.get("duration") {
            Some(Value::Number(n)) => n.as_f64().unwrap_or(0.0),
            Some(Value::String(t)) => parse_clock(t),
            _ => 0.0,
        };
        let mut thumb = s("thumbnail");
        if thumb.is_empty() {
            thumb = s("cover");
        }
        Some(Track {
            id: v.get("id").map(|i| i.as_str().map(str::to_string).unwrap_or_else(|| i.to_string())).unwrap_or_default(),
            title,
            artist: s("artist"),
            album: s("album"),
            duration,
            thumbnail: unproxy(&thumb),
            url: s("url"),
            platform: s("platform"),
            explicit: v.get("isExplicit").and_then(Value::as_bool).unwrap_or(false),
            path: [s("path"), s("filePath"), s("localPath")].into_iter().find(|p| !p.is_empty()).unwrap_or_default(),
        })
    }
}

// The current app sometimes stores a thumbnail behind its own local proxy.
pub fn unproxy(u: &str) -> String {
    if let Some(i) = u.find("/api/image-proxy?url=") {
        let tail = &u[i + 21..];
        let tail = tail.split('&').next().unwrap_or(tail);
        return url::form_urlencoded::parse(format!("u={tail}").as_bytes()).next().map(|(_, v)| v.into_owned()).unwrap_or_default();
    }
    u.to_string()
}

pub fn parse_clock(t: &str) -> f64 {
    let t = t.trim();
    if let Ok(n) = t.parse::<f64>() {
        return n;
    }
    if t.is_empty() || !t.bytes().all(|b| b.is_ascii_digit() || b == b':') {
        return 0.0;
    }
    t.split(':').fold(0.0, |a, p| a * 60.0 + p.parse::<f64>().unwrap_or(0.0))
}

pub fn clock(sec: f64) -> String {
    let s = if sec.is_finite() { sec.max(0.0) as u64 } else { 0 };
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

pub fn human_time(sec: f64) -> String {
    let m = (sec / 60.0).round() as u64;
    if m >= 60 { format!("{}h {}m", m / 60, m % 60) } else { format!("{m}m") }
}

#[derive(Clone, Serialize, Deserialize, Default, PartialEq, Debug)]
#[serde(default)]
pub struct Album {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub cover: String,
    pub year: String,
    #[serde(alias = "trackCount")]
    pub track_count: u32,
    #[serde(alias = "releaseDate")]
    pub release_date: String,
}

#[derive(Clone, Serialize, Deserialize, Default, PartialEq, Debug)]
#[serde(default)]
pub struct Artist {
    pub id: String,
    pub name: String,
    pub avatar: String,
    pub banner: String,
    pub listeners: String,
    pub tracks: Vec<Track>,
    pub albums: Vec<Album>,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Mix {
    pub id: String,
    pub title: String,
    pub artists: Vec<String>,
    pub tracks: Vec<Track>,
}

// A radio station: endless songs like its seeds, steered by the listener.
#[derive(Clone, Serialize, Deserialize, Default, Debug, PartialEq)]
#[serde(default)]
pub struct Station {
    // "you", "discover", "liked", "artist:<name>", "song:<key>" or "mood:<name>".
    pub id: String,
    pub name: String,
    pub about: String,
    pub seeds: Vec<Track>,
    // Mood stations find their seeds with this search.
    pub query: String,
    // 0 familiar (your own songs mixed in), 1 balanced, 2 discover (only songs you have not played).
    pub mode: u8,
    // Artists the listener took off this station.
    pub muted: Vec<String>,
}

// Fixed places on the dial for the built-in stations.
pub const DIAL: [(&str, f32); 9] = [("you", 88.1), ("mood:chill", 89.9), ("liked", 92.5), ("mood:sinhala", 94.3), ("mood:focus", 97.1), ("mood:throwback", 99.3), ("discover", 101.7), ("mood:workout", 104.5), ("mood:love", 106.7)];

impl Station {
    // Its frequency, 87.5 to 107.9 MHz in steps of 0.2.
    pub fn freq(&self) -> f32 {
        if let Some(d) = DIAL.iter().find(|d| d.0 == self.id) {
            return d.1;
        }
        let h = self.id.bytes().fold(2166136261u32, |h, b| (h ^ b as u32).wrapping_mul(16777619));
        87.5 + (h % 103) as f32 * 0.2
    }
    pub fn song(t: &Track) -> Station {
        Station { id: format!("song:{}", t.key()), name: t.title.clone(), about: format!("Song radio \u{b7} {}", t.artist), seeds: vec![t.clone()], mode: 1, ..Default::default() }
    }
    pub fn artist(name: &str, seeds: Vec<Track>) -> Station {
        Station { id: format!("artist:{}", name.trim().to_lowercase()), name: name.trim().to_string(), about: "Artist radio".into(), seeds, mode: 1, ..Default::default() }
    }
    pub fn mode_name(m: u8) -> &'static str {
        ["Familiar", "Balanced", "Discover"][m.min(2) as usize]
    }
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Playlist {
    pub id: String,
    // The same playlist on the user's other devices (sync.rs).
    #[serde(skip_serializing_if = "String::is_empty")]
    pub uid: String,
    pub name: String,
    pub tracks: Vec<Track>,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default, rename_all = "camelCase")]
pub struct PlayStat {
    pub title: String,
    pub artist: String,
    pub thumbnail: String,
    pub platform: String,
    pub count: u64,
    pub seconds: f64,
    pub first_played: f64,
    pub last_played: f64,
}

// One listen, with its time.
#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Heard {
    pub track: Track,
    pub at: i64,
    pub secs: f64,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Period {
    pub id: String,
    pub plays: u64,
    pub seconds: f64,
    pub songs: u64,
    pub list: BTreeMap<String, (u64, f64, String, String)>,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Shelf {
    pub ts: f64,
    pub tracks: Vec<Track>,
    pub albums: Vec<Album>,
    // What the shelf was built from (the song or the day).
    pub seed: String,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct ArtistMeta {
    pub avatar: String,
    pub fans: f64,
}

#[derive(Clone, Serialize, Deserialize, Debug)]
#[serde(default)]
pub struct Sound {
    pub speed: f32,
    pub speed_pitch: f32,
    pub pitch: f32,
    pub gain: f32,
    pub reverb: f32,
    pub distortion: f32,
    pub echo: f32,
    pub eq: [f32; 3],
    pub bands: [f32; 10],
    pub normalize: bool,
    pub hq: bool,
    pub hq_engine: String,
    pub hq_vocal: f32,
    pub hq_air: f32,
    pub hq_bass: f32,
}

impl Default for Sound {
    fn default() -> Self {
        Sound {
            speed: 1.0,
            speed_pitch: 1.0,
            pitch: 0.0,
            gain: 1.0,
            reverb: 0.0,
            distortion: 0.0,
            echo: 0.0,
            eq: [0.0; 3],
            bands: [0.0; 10],
            normalize: false,
            hq: false,
            hq_engine: "hqmusic-3".into(),
            hq_vocal: 0.0,
            hq_air: 0.0,
            hq_bass: 0.0,
        }
    }
}

#[derive(Clone, Serialize, Deserialize, Debug)]
#[serde(default)]
pub struct Lastfm {
    pub on: bool,
    pub user: String,
    pub session: String,
    // Only set when the user brings an API account of their own.
    pub key: String,
    pub secret: String,
}

impl Default for Lastfm {
    fn default() -> Self {
        Lastfm { on: true, user: String::new(), session: String::new(), key: String::new(), secret: String::new() }
    }
}

// A banner picked for one song; `fx` is its own blur, opacity and fade.
#[derive(Clone, Serialize, Deserialize, Default, PartialEq, Debug)]
#[serde(default)]
pub struct Banner {
    pub path: String,
    pub fx: Option<[f32; 3]>,
}

#[derive(Clone, Serialize, Deserialize, Debug)]
#[serde(default)]
pub struct Settings {
    // Interface
    pub ui_scale: f32,
    pub font_scale: f32,
    pub lang: String,
    pub lyric_lang: String,
    pub font: String,
    pub icon_pack: String,
    pub engine: String,
    pub search_pos: String,
    pub viz_on: bool,
    pub sidebar_collapsed: bool,
    pub right_panel: bool,
    pub right_width: f32,
    // Theme
    pub preset: String,
    pub accent: String,
    pub palette: String,
    pub intensity: f32,
    pub brightness: f32,
    pub accent_from_cover: bool,
    pub contrast: bool,
    pub tint_bg: bool,
    pub sb_surface: String,
    // "float" or "full".
    pub bar: String,
    pub app_icon: String,
    // Banners
    pub banner_on: bool,
    pub banner_media: String,
    pub banner_fit: String,
    pub bg_media: String,
    pub bg_opacity: f32,
    pub bg_blur: f32,
    pub cover_bg_on: bool,
    pub banner_blur: f32,
    pub banner_opacity: f32,
    pub banner_fade: f32,
    pub cover_bg: f32,
    // Tracks
    pub song_only: bool,
    pub search_artists: bool,
    pub show_local: bool,
    pub autoplay: bool,
    pub explicit: bool,
    pub persist_sound: bool,
    pub progress_style: String,
    pub progress_knob: bool,
    pub viz_style: String,
    pub viz_colors: String,
    pub viz_opacity: f32,
    pub viz_sens: f32,
    pub viz_smooth: f32,
    pub viz_height: f32,
    pub viz_gap: f32,
    pub viz_bars: f32,
    pub kara_viz: bool,
    pub disc_style: String,
    pub full_lyrics: bool,
    pub panel_lyrics: bool,
    pub cover_shape: String,
    pub output: String,
    pub crossfade: f32,
    pub lyrics_mode: String,
    // Integrations
    pub discord: bool,
    pub discord_artist: bool,
    pub lastfm: Lastfm,
    // Storage
    pub download_dir: String,
    pub download_format: String,
    pub scan_on: bool,
    pub scan_folders: Vec<String>,
    pub cache_mb: f32,
    // Startup
    pub launch: bool,
    pub start_min: bool,
    pub tray_close: bool,
    pub tray_min: bool,
    pub remember_window: bool,
    pub multi: bool,
    // Updates
    pub update_auto: bool,
    pub update_load: bool,
    pub update_notify: bool,
    pub update_home: bool,
    pub notified: String,
    // Advanced
    pub autohide_time: bool,
    pub ui_alpha: f32,
    pub reduce_motion: bool,
    // Performance mode.
    pub perf: bool,
    // Player
    pub volume: f32,
    pub muted: bool,
    pub shuffle: bool,
    pub repeat: u8,
    pub window: Option<[f32; 5]>,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            ui_scale: 100.0,
            font_scale: 100.0,
            lang: "en".into(),
            lyric_lang: "en".into(),
            font: "google".into(),
            icon_pack: "material".into(),
            engine: "all".into(),
            search_pos: "middle".into(),
            viz_on: true,
            sidebar_collapsed: true,
            right_panel: true,
            right_width: 387.0,
            // The look the author uses: colours from the album cover.
            preset: "album".into(),
            accent: "#3953c6".into(),
            palette: "neutral".into(),
            intensity: 100.0,
            brightness: 50.0,
            accent_from_cover: false,
            contrast: false,
            tint_bg: false,
            sb_surface: "glass".into(),
            bar: "float".into(),
            app_icon: "13-blueprint.svg".into(),
            banner_on: true,
            banner_media: String::new(),
            banner_fit: "zoom".into(),
            bg_media: String::new(),
            bg_opacity: 100.0,
            bg_blur: 0.0,
            cover_bg_on: true,
            banner_blur: 3.0,
            banner_opacity: 75.0,
            banner_fade: 100.0,
            cover_bg: 45.0,
            song_only: true,
            search_artists: true,
            show_local: true,
            autoplay: true,
            explicit: true,
            persist_sound: true,
            progress_style: "neon".into(),
            progress_knob: false,
            viz_style: "orbit".into(),
            viz_colors: "gradient".into(),
            viz_opacity: 85.0,
            viz_sens: 100.0,
            viz_smooth: 60.0,
            viz_height: 24.0,
            viz_gap: 25.0,
            viz_bars: 96.0,
            kara_viz: true,
            disc_style: "ripple".into(),
            full_lyrics: false,
            panel_lyrics: false,
            cover_shape: "circle".into(),
            output: String::new(),
            crossfade: 0.0,
            lyrics_mode: "word".into(),
            discord: true,
            discord_artist: false,
            lastfm: Lastfm::default(),
            download_dir: String::new(),
            download_format: "mp3".into(),
            scan_on: true,
            scan_folders: vec![],
            cache_mb: 1024.0,
            launch: false,
            start_min: false,
            tray_close: false,
            tray_min: false,
            remember_window: true,
            multi: false,
            update_auto: true,
            update_load: false,
            update_notify: true,
            update_home: true,
            notified: String::new(),
            autohide_time: false,
            ui_alpha: 20.0,
            reduce_motion: false,
            perf: false,
            volume: 0.6,
            muted: false,
            shuffle: false,
            repeat: 0,
            window: None,
        }
    }
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Library {
    pub imported: bool,
    pub settings: Settings,
    pub sound: Sound,
    pub history: Vec<Track>,
    pub liked: Vec<Track>,
    pub playlists: Vec<Playlist>,
    pub albums: Vec<Album>,
    pub banners: HashMap<String, Banner>,
    pub downloads: Vec<Track>,
    // Folder with downloads of Melodix 2 that still has to be listed.
    pub old_downloads: String,
    pub local: Vec<Track>,
    pub queue: Vec<Track>,
    pub queue_pos: usize,
    pub position: f64,
    pub stats: HashMap<String, PlayStat>,
    pub periods: BTreeMap<String, Period>,
    // Day since 1970 -> song name -> its shared key, plays, seconds. Past months are one day.
    pub days: BTreeMap<i32, BTreeMap<String, (String, u64, f64)>>,
    pub days_made: bool,
    // The latest listens, newest first.
    pub heard: Vec<Heard>,
    // When the other devices' library was last taken in; 0 when not signed in.
    pub synced: i64,
    pub mixes_day: String,
    pub mixes: Vec<Mix>,
    pub wave: Shelf,
    pub trending: Shelf,
    pub shelves: BTreeMap<String, Shelf>,
    pub artists: HashMap<String, ArtistMeta>,
    pub blocked_tracks: Vec<Track>,
    pub blocked_artists: Vec<String>,
    pub followed: Vec<String>,
    pub renames: HashMap<String, (String, String)>,
    pub searches: Vec<String>,
    // The station on air, and the ones tuned to lately.
    pub station: Option<Station>,
    pub stations: Vec<Station>,
}
