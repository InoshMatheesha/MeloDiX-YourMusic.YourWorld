// Everything the app does apart from drawing: queue, playback, home shelves, search, downloads.
use crate::audio::{Engine, Event};
use crate::lyrics::{self, Lyrics};
use crate::model::*;
use crate::{cloud, discord, imports, net, store, stream, sync, util};
use crossbeam_channel::{Receiver, Sender, unbounded};
use rand::Rng;
use rand::seq::SliceRandom;
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Tone {
    Info,
    Good,
    Warn,
    Bad,
}

pub struct Toast {
    pub text: String,
    pub tone: Tone,
    pub born: Instant,
}

#[derive(Clone, Copy, PartialEq)]
pub enum Sleep {
    Off,
    At(Instant, u32),
    TrackEnd,
}

#[derive(Default)]
pub struct Found {
    pub query: String,
    pub busy: bool,
    pub songs: Vec<Track>,
    pub albums: Vec<Album>,
    pub artists: Vec<Artist>,
    pub error: String,
}

#[derive(Clone)]
pub enum Opened {
    Album(Album, Vec<Track>),
    Artist(Artist),
}

pub struct Detail {
    pub what: Opened,
    pub busy: bool,
    pub error: String,
}

pub enum Msg {
    Blob(u64, Result<(Arc<stream::Blob>, String), String>),
    Lyrics(u64, Result<Lyrics, String>),
    Translated(u64, Result<Vec<String>, String>),
    Skips(u64, Vec<(f64, f64)>),
    Radio(Track, Vec<Track>),
    Tuned(u64, Vec<Track>),
    Songs(u64, Result<Vec<Track>, String>),
    MoreSongs(u64, Vec<Track>),
    Albums(u64, Vec<Album>),
    Artists(u64, Vec<Artist>),
    Suggest(String, Vec<String>),
    Shelf(String, Shelf),
    ShelvesDone,
    Wave(Vec<Track>),
    Mix(Mix),
    MixesDone,
    Meta(String, ArtistMeta),
    AlbumPage(String, Result<(Album, Vec<Track>), String>),
    ArtistPage(String, Result<Artist, String>),
    DlProgress(String, f32),
    DlDone(Box<Track>, PathBuf),
    DlFail(Box<Track>, String),
    OldDownloads(Vec<Track>),
    Scanned(Vec<Track>, bool),
    Sizes(u64, u64),
    Raw(u64, String),
    Say(Tone, String),
    Fm(u64, crate::lastfm::News),
    Brought(u64, Goal, Result<Vec<imports::Found>, String>),
    Cloud(u64, Box<sync::News>),
}

// Where imported songs go.
#[derive(Clone, PartialEq, Debug)]
pub enum Goal {
    // A new list with the name it had.
    Named,
    New,
    List(String),
}

// The running import, shown by its sheet.
#[derive(Default)]
pub struct Bring {
    n: u64,
    pub busy: bool,
    pub done: bool,
    pub error: String,
}

pub struct Core {
    pub lib: Library,
    pub eng: Engine,
    ctx: egui::Context,
    tx: Sender<Msg>,
    rx: Receiver<Msg>,
    pub token: u64,
    next: Option<(u64, usize, bool)>,
    pub playing: bool,
    pub loading: bool,
    pub lyrics: Lyrics,
    pub lyrics_busy: bool,
    pub translated: Option<Vec<String>>,
    pub translate_on: bool,
    pub lyric_edit: Option<String>,
    skips: Vec<(f64, f64)>,
    unsaved: f64,
    heard: f64,
    counted: bool,
    tick_at: Instant,
    dirty: bool,
    saved_at: Instant,
    past: Vec<usize>,
    fails: u32,
    // The song now playing was already started over once after it failed.
    rescued: bool,
    radio_busy: bool,
    // Counts stations tuned to, so a late first batch is dropped.
    station_gen: u64,
    pub tuning: bool,
    // The queue ran out and more songs are on the way.
    waiting: bool,
    pub found: Found,
    // SoundCloud results that came before the main ones.
    late: Option<(u64, Vec<Track>)>,
    pub suggests: Vec<String>,
    gen_id: u64,
    pub detail: Option<Detail>,
    pub downloading: Vec<(Track, f32)>,
    pub sleep: Sleep,
    pub toasts: Vec<Toast>,
    pub shelves_busy: bool,
    pub mixes_busy: bool,
    pub wave_busy: bool,
    pub scanning: bool,
    pub sizes: (u64, u64),
    // When to bring the cache under its new limit.
    pub trim_at: Option<Instant>,
    meta_asked: HashSet<String>,
    asked: String,
    discord_key: String,
    discord_at: Instant,
    pub fm: crate::lastfm::Beat,
    pub bring: Bring,
    pub cloud: sync::Cloud,
}

pub const SHELVES: [(&str, &str, &str); 7] = [
    ("sp-shelf-india", "top:in", "Top songs in India"),
    ("sp-shelf-tamil", "tamil hit songs", "Tamil hits"),
    ("sp-shelf-fresh", "new sinhala songs {y}", "Fresh Sinhala drops"),
    ("sp-shelf-global", "top:us", "Global top songs"),
    ("sp-shelf-bollywood", "bollywood romantic songs", "Bollywood romance"),
    ("sp-shelf-chill", "lofi chill songs", "Chill & lo-fi"),
    ("sp-shelf-ghazal", "ghazal sufi songs", "Ghazal & Sufi essentials"),
];
const FRESH_MS: f64 = 3.0 * 3600.0 * 1000.0;

fn text_of<T>(r: anyhow::Result<T>) -> Result<T, String> {
    r.map_err(|e| {
        log::warn!("{e:#}");
        let s = e.to_string();
        if s.contains("error sending request") || s.contains("dns") { "No connection. Check your internet and try again.".into() } else { s }
    })
}

// Streamed songs, covers and lyrics on the disk.
fn cache_size() -> u64 {
    let d = store::data_dir();
    ["audio", "pictures", "lyrics"].iter().map(|s| stream::dir_size(&d.join(s))).sum()
}

impl Core {
    pub fn new(ctx: &egui::Context) -> Core {
        let mut lib = store::load();
        if !lib.settings.persist_sound {
            lib.sound = Sound::default();
        }
        let vol = if lib.settings.muted { 0.0 } else { lib.settings.volume };
        let eng = Engine::new(&lib.sound, vol * vol, &lib.settings.output);
        eng.set_crossfade(lib.settings.crossfade);
        discord::set_enabled(lib.settings.discord);
        let (tx, rx) = unbounded();
        lib.queue_pos = lib.queue_pos.min(lib.queue.len().saturating_sub(1));
        let now = Instant::now();
        let cloud = sync::Cloud::load(&lib);
        let mut c = Core {
            lib,
            cloud,
            eng,
            ctx: ctx.clone(),
            tx,
            rx,
            token: 0,
            next: None,
            playing: false,
            loading: false,
            lyrics: Lyrics::default(),
            lyrics_busy: false,
            translated: None,
            translate_on: false,
            lyric_edit: None,
            skips: vec![],
            unsaved: 0.0,
            heard: 0.0,
            counted: false,
            tick_at: now,
            dirty: true,
            saved_at: now,
            past: vec![],
            fails: 0,
            rescued: false,
            radio_busy: false,
            station_gen: 0,
            tuning: false,
            waiting: false,
            found: Found::default(),
            late: None,
            suggests: vec![],
            gen_id: 0,
            detail: None,
            downloading: vec![],
            sleep: Sleep::Off,
            toasts: vec![],
            shelves_busy: false,
            mixes_busy: false,
            wave_busy: false,
            scanning: false,
            sizes: (0, 0),
            trim_at: None,
            meta_asked: HashSet::new(),
            asked: String::new(),
            discord_key: String::new(),
            discord_at: now,
            fm: Default::default(),
            bring: Bring::default(),
        };
        c.find_old_downloads();
        // The last song waits where it was left; nothing plays until asked.
        if c.current().is_some() {
            c.token = 1;
            c.ask_lyrics();
        }
        c.refresh_home(false);
        if c.lib.settings.scan_on {
            c.scan(false);
        }
        let mb = c.lib.settings.cache_mb;
        util::go(move || stream::trim_cache(mb));
        c
    }

    pub fn work(&self, f: impl FnOnce(&Sender<Msg>) + Send + 'static) {
        let (tx, ctx) = (self.tx.clone(), self.ctx.clone());
        util::go(move || {
            f(&tx);
            ctx.request_repaint();
        });
    }

    pub fn say(&mut self, tone: Tone, s: impl Into<String>) {
        let text = s.into();
        if self.toasts.last().is_some_and(|t| t.text == text) {
            return;
        }
        self.toasts.push(Toast { text, tone, born: Instant::now() });
        if self.toasts.len() > 3 {
            self.toasts.remove(0);
        }
    }

    pub fn touch(&mut self) {
        self.dirty = true;
    }

    pub fn current(&self) -> Option<&Track> {
        self.lib.queue.get(self.lib.queue_pos)
    }

    pub fn duration(&self) -> f64 {
        let d = self.eng.duration();
        if d > 0.0 { d } else { self.current().map(|t| t.duration).unwrap_or(0.0) }
    }

    pub fn position(&self) -> f64 {
        if self.eng.loaded() { self.eng.position() } else { self.lib.position }
    }

    // ---------- playback ----------

    pub fn play_list(&mut self, list: Vec<Track>, at: usize) {
        self.off_air();
        self.begin(list, at);
    }

    // The station stays on: used by stations themselves.
    fn begin(&mut self, list: Vec<Track>, at: usize) {
        let want = list.get(at).cloned();
        let list: Vec<Track> = list.into_iter().filter(|t| want.as_ref().is_some_and(|w| w.same(t)) || !self.hidden(t)).collect();
        let at = want.and_then(|w| list.iter().position(|t| t.same(&w))).unwrap_or(0);
        if list.is_empty() {
            return;
        }
        self.lib.queue = list;
        self.lib.queue_pos = at;
        self.past.clear();
        self.start(0.0, true);
    }

    pub fn hidden(&self, t: &Track) -> bool {
        self.lib.is_blocked(t) || (t.explicit && !self.lib.settings.explicit)
    }

    // One song, followed by songs like it.
    pub fn play_radio(&mut self, t: Track) {
        self.off_air();
        self.lib.queue = vec![t];
        self.lib.queue_pos = 0;
        self.past.clear();
        self.start(0.0, true);
        self.refill();
    }

    pub fn jump(&mut self, i: usize) {
        if i < self.lib.queue.len() {
            self.past.push(self.lib.queue_pos);
            self.lib.queue_pos = i;
            self.start(0.0, true);
        }
    }

    fn start(&mut self, from: f64, play: bool) {
        self.flush_heard();
        let Some(t) = self.current().cloned() else { return };
        self.token += 1;
        self.next = None;
        self.eng.stop();
        self.loading = true;
        self.waiting = false;
        self.playing = play;
        self.lib.position = from;
        self.heard = 0.0;
        self.counted = false;
        self.rescued = false;
        self.skips.clear();
        self.fetch(self.token, t.clone());
        self.ask_lyrics();
        self.lib.push_history(&t);
        self.touch();
    }

    fn fetch(&self, token: u64, t: Track) {
        let local = self.lib.local_path(&t);
        let only_song = self.lib.settings.song_only && local.is_none();
        self.work(move |tx| {
            let r = stream::open(&t, local).and_then(|b| {
                b.ready()?;
                Ok(b)
            });
            let id = net_id(&t);
            let _ = tx.send(Msg::Blob(token, text_of(r.map(|b| (b, id.clone())))));
            if only_song && !id.is_empty() {
                let _ = tx.send(Msg::Skips(token, net::skip_segments(&id)));
            }
        });
    }

    fn ask_lyrics(&mut self) {
        self.lyrics = Lyrics::default();
        self.translated = None;
        self.lyrics_busy = false;
        let Some(t) = self.current().cloned() else { return };
        self.lyrics_busy = true;
        let k = self.token;
        self.work(move |tx| {
            let _ = tx.send(Msg::Lyrics(k, text_of(lyrics::fetch(&t.title, &t.artist, t.duration))));
        });
    }

    pub fn toggle(&mut self) {
        if self.current().is_none() {
            // Nothing queued yet: start with the "For you" list.
            let w = self.lib.wave.tracks.clone();
            let list = if w.is_empty() { self.lib.history.clone() } else { w };
            return self.play_list(list, 0);
        }
        if !self.eng.loaded() && !self.loading {
            return self.start(self.lib.position, true);
        }
        self.playing = !self.playing;
        self.eng.play(self.playing);
    }

    pub fn pause(&mut self) {
        self.playing = false;
        self.eng.play(false);
    }

    pub fn seek(&mut self, to: f64) {
        let to = to.clamp(0.0, (self.duration() - 0.5).max(0.0));
        self.lib.position = to;
        if self.eng.loaded() {
            self.eng.seek(to);
        }
    }

    fn pick_next(&self, natural: bool) -> Option<usize> {
        let (n, at) = (self.lib.queue.len(), self.lib.queue_pos);
        let s = &self.lib.settings;
        if n == 0 {
            return None;
        }
        if natural && s.repeat == 2 {
            return Some(at);
        }
        let ok = |i: &usize| !self.hidden(&self.lib.queue[*i]);
        if s.shuffle && n > 1 {
            let left: Vec<usize> = (0..n).filter(|i| *i != at && !self.past.contains(i)).filter(ok).collect();
            if !left.is_empty() {
                return Some(left[rand::rng().random_range(0..left.len())]);
            }
            return (s.repeat == 1).then(|| (at + 1) % n);
        }
        (at + 1..n).find(ok).or(if s.repeat == 1 { (0..n).find(ok) } else { None })
    }

    pub fn skip(&mut self) {
        match self.next.map(|n| n.1).filter(|i| *i != self.lib.queue_pos).or_else(|| self.pick_next(false)) {
            Some(i) => {
                self.past.push(self.lib.queue_pos);
                self.lib.queue_pos = i;
                self.start(0.0, true);
            }
            None => self.wait_for_more(),
        }
    }

    fn wait_for_more(&mut self) {
        if self.lib.settings.autoplay || self.lib.station.is_some() {
            self.flush_heard();
            self.eng.stop();
            self.lib.position = 0.0;
            self.waiting = true;
            self.playing = true;
            self.loading = true;
            self.refill();
        } else {
            self.pause();
            self.seek(0.0);
        }
    }

    pub fn back(&mut self) {
        if self.position() > 4.0 {
            return self.seek(0.0);
        }
        let i = self.past.pop().unwrap_or(self.lib.queue_pos.saturating_sub(1));
        if i < self.lib.queue.len() && i != self.lib.queue_pos {
            self.lib.queue_pos = i;
            self.start(0.0, true);
        } else {
            self.seek(0.0);
        }
    }

    // The song lined up behind this one changed; get it again.
    pub fn replan(&mut self) {
        self.next = None;
        self.eng.clear_next();
        self.touch();
    }

    fn refill(&mut self) {
        if self.radio_busy {
            return;
        }
        let Some(seed) = self.lib.queue.last().or(self.current()).cloned() else { return };
        self.radio_busy = true;
        if let Some(st) = self.lib.station.clone() {
            let tune = self.tune_input(&st);
            self.work(move |tx| {
                let _ = tx.send(Msg::Radio(seed, station_batch(&tune, 20)));
            });
            return;
        }
        let q = self.lib.queue.clone();
        self.work(move |tx| {
            let r = net::radio(&seed, &q, 25).unwrap_or_else(|e| {
                log::warn!("radio: {e:#}");
                vec![]
            });
            let _ = tx.send(Msg::Radio(seed, r));
        });
    }

    fn flush_heard(&mut self) {
        if self.unsaved > 0.5
            && let Some(t) = self.current().cloned()
        {
            self.lib.add_play(&t, 0, self.unsaved);
        }
        self.unsaved = 0.0;
    }

    pub fn set_volume(&mut self, v: f32) {
        let s = &mut self.lib.settings;
        s.volume = v.clamp(0.0, 1.0);
        s.muted = false;
        self.apply_volume(1.0);
        self.touch();
    }

    pub fn mute(&mut self) {
        self.lib.settings.muted ^= true;
        self.apply_volume(1.0);
        self.touch();
    }

    fn apply_volume(&self, k: f32) {
        let s = &self.lib.settings;
        let v = if s.muted { 0.0 } else { s.volume };
        self.eng.set_volume(v * v * k);
    }

    // ---------- queue edits ----------

    pub fn play_next(&mut self, t: Track) {
        if self.lib.queue.is_empty() {
            return self.play_list(vec![t], 0);
        }
        let at = self.lib.queue_pos + 1;
        self.say(Tone::Good, format!("Playing next: {}", t.title));
        self.lib.queue.insert(at, t);
        self.past.iter_mut().filter(|p| **p >= at).for_each(|p| *p += 1);
        self.replan();
    }

    pub fn add_queue(&mut self, list: Vec<Track>) {
        let n = list.len();
        if self.lib.queue.is_empty() {
            return self.play_list(list, 0);
        }
        self.say(Tone::Good, if n == 1 { format!("Added to queue: {}", list[0].title) } else { format!("Added {n} tracks to the queue") });
        self.lib.queue.extend(list);
        self.replan();
    }

    pub fn remove_at(&mut self, i: usize) {
        if i >= self.lib.queue.len() || i == self.lib.queue_pos {
            return;
        }
        self.lib.queue.remove(i);
        if i < self.lib.queue_pos {
            self.lib.queue_pos -= 1;
        }
        self.past.retain(|p| *p != i);
        self.past.iter_mut().filter(|p| **p > i).for_each(|p| *p -= 1);
        self.replan();
    }

    pub fn move_item(&mut self, from: usize, to: usize) {
        let n = self.lib.queue.len();
        if from >= n || to >= n || from == to {
            return;
        }
        let t = self.lib.queue.remove(from);
        self.lib.queue.insert(to, t);
        let p = &mut self.lib.queue_pos;
        if *p == from {
            *p = to;
        } else if from < *p && to >= *p {
            *p -= 1;
        } else if from > *p && to <= *p {
            *p += 1;
        }
        self.past.clear();
        self.replan();
    }

    // Moves a song inside a playlist.
    pub fn move_in_list(&mut self, id: &str, from: usize, to: usize) {
        if let Some(p) = self.lib.playlists.iter_mut().find(|p| p.id == id)
            && from < p.tracks.len()
            && to < p.tracks.len()
        {
            let t = p.tracks.remove(from);
            p.tracks.insert(to, t);
            self.touch();
        }
    }

    // Moves a whole playlist in the drawer.
    pub fn move_list(&mut self, from: usize, to: usize) {
        let l = &mut self.lib.playlists;
        if from < l.len() && to < l.len() {
            let p = l.remove(from);
            l.insert(to, p);
            self.touch();
        }
    }

    // The cache is trimmed a moment after the limit stops moving.
    pub fn limit_cache(&mut self, mb: f32) {
        self.lib.settings.cache_mb = mb;
        self.trim_at = Some(Instant::now() + Duration::from_secs(2));
        self.touch();
    }

    // ---------- radio stations ----------

    // Starts a station: a song station plays its song at once, the others
    // after their first batch arrives.
    pub fn tune(&mut self, mut st: Station) {
        if let Some(old) = self.lib.stations.iter().find(|o| o.id == st.id) {
            st.mode = old.mode;
            st.muted = old.muted.clone();
            if st.seeds.is_empty() {
                st.seeds = old.seeds.clone();
            }
        }
        self.station_gen += 1;
        self.radio_busy = false;
        self.remember(&st);
        self.lib.station = Some(st.clone());
        self.touch();
        if st.id.starts_with("song:")
            && let Some(t) = st.seeds.first().cloned()
        {
            self.begin(vec![t], 0);
            self.refill();
            return;
        }
        self.tuning = true;
        let g = self.station_gen;
        let mut tune = self.tune_input(&st);
        self.work(move |tx| {
            if tune.seeds.is_empty() && !st.query.is_empty() {
                match net::search_songs(&st.query, 8) {
                    Ok(mut l) => {
                        l.truncate(5);
                        tune.seeds = l;
                    }
                    Err(e) => log::warn!("station {}: {e:#}", st.id),
                }
            }
            let _ = tx.send(Msg::Tuned(g, station_batch(&tune, 24)));
        });
    }

    fn remember(&mut self, st: &Station) {
        self.lib.stations.retain(|o| o.id != st.id);
        self.lib.stations.insert(0, st.clone());
        self.lib.stations.truncate(10);
    }

    fn off_air(&mut self) {
        if self.lib.station.take().is_some() {
            self.station_gen += 1;
            self.tuning = false;
            self.touch();
        }
    }

    // Leaves the station; the songs already lined up stay.
    pub fn station_off(&mut self) {
        self.off_air();
    }

    // What a worker needs to pick the next songs of a station.
    fn tune_input(&self, st: &Station) -> Tune {
        let from = self.lib.queue_pos.min(self.lib.queue.len().saturating_sub(1));
        let recent: Vec<Track> = self.lib.queue.iter().skip(from.saturating_sub(4)).filter(|t| !t.is_local()).cloned().collect();
        let names: HashSet<String> = st.seeds.iter().chain(&recent).map(|t| t.artist.trim().to_lowercase()).collect();
        let liked = st.id == "liked";
        let mut own: Vec<Track> = self.lib.liked.iter().chain(&self.lib.history).filter(|t| !t.is_local() && !self.hidden(t) && (liked || names.contains(&t.artist.trim().to_lowercase()))).cloned().collect();
        own.dedup_by(|a, b| a.same(b));
        own.shuffle(&mut rand::rng());
        own.truncate(12);
        Tune {
            seeds: st.seeds.clone(),
            recent,
            mode: st.mode,
            muted: st.muted.clone(),
            own,
            heard: self.lib.history.iter().map(Track::key).chain(self.lib.stats.keys().cloned()).collect(),
            queued: self.lib.queue.clone(),
        }
    }

    fn edit_station(&mut self, f: impl FnOnce(&mut Station)) {
        let Some(st) = self.lib.station.as_mut() else { return };
        f(st);
        let st = st.clone();
        if let Some(o) = self.lib.stations.iter_mut().find(|o| o.id == st.id) {
            *o = st;
        }
        self.touch();
    }

    // Drops the songs lined up after the playing one and gets new ones.
    fn retune(&mut self) {
        let keep = (self.lib.queue_pos + 1).min(self.lib.queue.len());
        self.lib.queue.truncate(keep);
        self.replan();
        self.radio_busy = false;
        self.refill();
    }

    pub fn station_mode(&mut self, m: u8) {
        if self.lib.station.as_ref().is_none_or(|s| s.mode == m) {
            return;
        }
        self.edit_station(|s| s.mode = m);
        self.retune();
    }

    // The playing song becomes one of the station's seeds.
    pub fn station_more(&mut self) {
        let Some(t) = self.current().cloned().filter(|t| !t.is_local()) else { return };
        if self.lib.station.as_ref().is_some_and(|s| s.seeds.iter().any(|x| x.same(&t))) {
            self.say(Tone::Info, "This song already steers the station");
            return;
        }
        let a = t.artist.trim().to_lowercase();
        self.edit_station(|s| {
            s.muted.retain(|m| *m != a);
            s.seeds.insert(0, t.clone());
            s.seeds.truncate(6);
        });
        self.say(Tone::Good, format!("Tuning toward {}", t.title));
        self.retune();
    }

    // Takes the playing song's artist off the station and moves on.
    pub fn station_less(&mut self) {
        let Some(t) = self.current().cloned() else { return };
        let a = t.artist.trim().to_lowercase();
        self.edit_station(|s| {
            if !s.muted.contains(&a) {
                s.muted.push(a.clone());
            }
            s.seeds.retain(|x| x.artist.trim().to_lowercase() != a);
        });
        let from = self.lib.queue_pos + 1;
        if from < self.lib.queue.len() {
            let rest: Vec<Track> = self.lib.queue.split_off(from).into_iter().filter(|x| x.artist.trim().to_lowercase() != a).collect();
            self.lib.queue.extend(rest);
            self.replan();
        }
        self.say(Tone::Info, format!("Less of {} on this station", t.artist));
        self.skip();
    }

    // The stations made from what the listener plays.
    pub fn made_stations(&self) -> Vec<Station> {
        let mut out = vec![];
        // Drawn every frame, so nothing here may be left to chance: the
        // songs are shuffled when the station plays.
        let seeds: Vec<Track> = self.seeds_with(8, false).into_iter().map(|s| s.0).collect();
        if !seeds.is_empty() {
            out.push(Station { id: "you".into(), name: "Your Radio".into(), about: "Everything you love, nonstop".into(), seeds: seeds.iter().take(5).cloned().collect(), mode: 0, ..Default::default() });
            out.push(Station { id: "discover".into(), name: "Discovery".into(), about: "Songs you have never played".into(), seeds: seeds.iter().skip(3).take(5).cloned().collect(), mode: 2, ..Default::default() });
        }
        let liked: Vec<Track> = self.lib.liked.iter().filter(|t| !t.is_local() && !self.hidden(t)).take(5).cloned().collect();
        if liked.len() >= 2 {
            out.push(Station { id: "liked".into(), name: "Liked Radio".into(), about: "Built from your favorites".into(), seeds: liked, mode: 0, ..Default::default() });
        }
        out
    }

    // One station for each artist played most.
    pub fn artist_stations(&self, n: usize) -> Vec<Station> {
        self.top_artists("all", n)
            .into_iter()
            .filter_map(|(name, ..)| {
                let low = name.trim().to_lowercase();
                let mut seeds: Vec<Track> = self.lib.history.iter().chain(&self.lib.liked).filter(|t| !t.is_local() && t.artist.trim().to_lowercase() == low).cloned().collect();
                seeds.dedup_by(|a, b| a.same(b));
                seeds.truncate(4);
                (!seeds.is_empty()).then(|| Station::artist(&name, seeds))
            })
            .collect()
    }

    pub fn mood_stations(&self) -> Vec<Station> {
        let lk: Vec<Track> = self.lib.trending.tracks.iter().filter(|t| !self.hidden(t)).take(5).cloned().collect();
        let m = |id: &str, name: &str, about: &str, query: &str| Station { id: format!("mood:{id}"), name: name.into(), about: about.into(), query: query.into(), mode: 1, ..Default::default() };
        vec![
            Station { seeds: lk, ..m("sinhala", "Sinhala Hits", "What Sri Lanka plays now", "sinhala new songs") },
            m("chill", "Chill", "Slow down, breathe out", "lofi chill beats"),
            m("focus", "Focus", "Calm music for deep work", "instrumental focus music"),
            m("workout", "Workout", "High energy to keep moving", "workout gym motivation songs"),
            m("throwback", "Throwbacks", "Hits from the 2000s", "2000s pop hits"),
            m("love", "Love Songs", "For someone special", "romantic love songs"),
        ]
    }

    // Keeps the playing song and drops the rest.
    pub fn clear_queue(&mut self) {
        if let Some(t) = self.current().cloned() {
            self.lib.queue = vec![t];
            self.lib.queue_pos = 0;
        }
        self.past.clear();
        self.replan();
    }

    // ---------- library edits ----------

    pub fn like(&mut self, t: &Track) {
        let on = self.lib.toggle_like(t);
        self.say(Tone::Good, if on { "Added to Liked songs" } else { "Removed from Liked songs" });
        self.touch();
    }

    pub fn block_track(&mut self, t: &Track) {
        self.lib.blocked_tracks.push(t.clone());
        self.say(Tone::Info, format!("Blocked: {}", t.title));
        self.after_block();
    }

    pub fn block_artist(&mut self, name: &str) {
        if self.lib.blocked_artists.iter().any(|a| a.eq_ignore_ascii_case(name)) {
            self.lib.blocked_artists.retain(|a| !a.eq_ignore_ascii_case(name));
            self.say(Tone::Info, format!("Unblocked: {name}"));
        } else {
            self.lib.blocked_artists.push(name.into());
            self.say(Tone::Info, format!("Blocked: {name}"));
        }
        self.after_block();
    }

    fn after_block(&mut self) {
        let playing_hidden = self.current().is_some_and(|t| self.hidden(t));
        self.replan();
        if playing_hidden && self.playing {
            self.skip();
        }
    }

    pub fn follow(&mut self, name: &str) {
        if self.lib.followed.iter().any(|a| a == name) {
            self.lib.followed.retain(|a| a != name);
        } else {
            self.lib.followed.push(name.into());
            self.say(Tone::Good, format!("Following {name}"));
        }
        self.touch();
    }

    pub fn new_playlist(&mut self, name: &str, first: Option<Track>) -> String {
        let id = format!("pl{}", store::now_ms() as u64);
        let name = if name.trim().is_empty() { format!("Playlist {}", self.lib.playlists.len() + 1) } else { name.trim().to_string() };
        self.lib.playlists.push(Playlist { id: id.clone(), name, tracks: first.into_iter().collect(), ..Default::default() });
        self.touch();
        id
    }

    pub fn add_to(&mut self, id: &str, t: &Track) {
        let Some(p) = self.lib.playlists.iter_mut().find(|p| p.id == id) else { return };
        let (dup, name) = (p.tracks.iter().any(|x| x.same(t)), p.name.clone());
        if !dup {
            p.tracks.push(t.clone());
        }
        self.say(if dup { Tone::Info } else { Tone::Good }, format!("{} {name}", if dup { "Already in" } else { "Added to" }));
        self.touch();
    }

    // Gives a song another name everywhere it appears.
    pub fn rename(&mut self, t: &Track, title: &str, artist: &str) {
        let l = &mut self.lib;
        let lists = [&mut l.history, &mut l.liked, &mut l.downloads, &mut l.local, &mut l.queue, &mut l.wave.tracks];
        for x in lists.into_iter().flatten().chain(l.playlists.iter_mut().flat_map(|p| p.tracks.iter_mut())).filter(|x| x.same(t)) {
            x.title = title.trim().into();
            x.artist = artist.trim().into();
        }
        l.renames.insert(t.id.clone(), (title.trim().into(), artist.trim().into()));
        self.ask_lyrics();
        self.touch();
    }

    pub fn has_album(&self, a: &Album) -> bool {
        self.lib.albums.iter().any(|x| same_album(x, a))
    }

    // Keeps an album in the Albums tab, or takes it out again.
    pub fn keep_album(&mut self, a: &Album) {
        if self.has_album(a) {
            self.lib.albums.retain(|x| !same_album(x, a));
            self.say(Tone::Info, "Removed from Albums");
        } else {
            self.lib.albums.insert(0, a.clone());
            self.say(Tone::Good, "Saved to Albums");
        }
        self.touch();
    }

    pub fn set_banner(&mut self, t: &Track, f: impl FnOnce(&mut Banner)) {
        let b = self.lib.banners.entry(t.key()).or_default();
        f(b);
        if *b == Banner::default() {
            self.lib.banners.remove(&t.key());
        }
        self.touch();
    }

    // ---------- imports ----------

    pub fn bring(&mut self, into: Goal, f: impl FnOnce() -> anyhow::Result<Vec<imports::Found>> + Send + 'static) {
        let n = self.bring.n + 1;
        self.bring = Bring { n, busy: true, ..Default::default() };
        self.work(move |tx| {
            let _ = tx.send(Msg::Brought(n, into, text_of(f())));
        });
    }

    // Closing the sheet lets go of a running import.
    pub fn drop_bring(&mut self) {
        self.bring = Bring { n: self.bring.n + 1, ..Default::default() };
    }

    fn take_in(&mut self, into: Goal, found: Vec<imports::Found>) {
        let lists = found.len();
        let mut songs = 0;
        for (i, (name, list)) in found.into_iter().enumerate() {
            let old = match &into {
                Goal::List(id) => self.lib.playlists.iter_mut().find(|p| p.id == *id),
                _ => None,
            };
            if let Some(p) = old {
                for t in list {
                    if !p.tracks.iter().any(|x| x.same(&t)) {
                        p.tracks.push(t);
                        songs += 1;
                    }
                }
                continue;
            }
            songs += list.len();
            let name = if into == Goal::New { format!("Playlist {}", self.lib.playlists.len() + 1) } else { name };
            let id = format!("pl{}-{i}", store::now_ms() as u64);
            self.lib.playlists.push(Playlist { id, name, tracks: list, ..Default::default() });
        }
        self.say(Tone::Good, if lists > 1 { format!("Imported {songs} songs in {lists} playlists") } else { format!("Imported {songs} songs") });
        self.touch();
    }

    // ---------- home ----------

    pub fn refresh_home(&mut self, force: bool) {
        let now = store::now_ms();
        if !self.shelves_busy {
            let mut todo: Vec<(String, String)> = vec![];
            let stale = |s: Option<&Shelf>| force || s.is_none_or(|s| now - s.ts > FRESH_MS || (s.tracks.is_empty() && s.albums.is_empty()));
            let because = self.lib.history.iter().find(|t| !t.is_local() && !self.hidden(t)).cloned();
            let because = because.filter(|t| {
                let s = self.lib.shelves.get("sp-because");
                stale(s) || s.is_some_and(|s| s.seed != t.key())
            });
            if stale(Some(&self.lib.trending)) {
                todo.push(("trending".into(), "lk".into()));
            }
            for (id, q, _) in SHELVES {
                if stale(self.lib.shelves.get(id)) {
                    todo.push((id.into(), q.replace("{y}", &store::local_date().0.to_string())));
                }
            }
            if stale(self.lib.shelves.get("sp-newrel")) {
                todo.push(("sp-newrel".into(), "new".into()));
            }
            if because.is_some() || !todo.is_empty() {
                self.shelves_busy = true;
                self.work(move |tx| {
                    if let Some(t) = because
                        && let Ok(r) = net::radio(&t, &[], 18)
                    {
                        let _ = tx.send(Msg::Shelf("sp-because".into(), Shelf { tracks: r, seed: t.key(), ..Default::default() }));
                    }
                    for (id, q) in todo {
                        let s = if q == "lk" {
                            net::trending_lk().map(|t| Shelf { tracks: t, ..Default::default() })
                        } else if q == "new" {
                            net::new_releases().map(|a| Shelf { albums: a, ..Default::default() })
                        } else if let Some(r) = q.strip_prefix("top:") {
                            net::top_songs(r, 24).map(|t| Shelf { tracks: t, ..Default::default() })
                        } else {
                            net::search_songs(&q, 20).map(|t| Shelf { tracks: t, ..Default::default() })
                        };
                        match s {
                            Ok(s) => {
                                let _ = tx.send(Msg::Shelf(id, s));
                            }
                            Err(e) => log::warn!("shelf {id}: {e:#}"),
                        }
                    }
                    let _ = tx.send(Msg::ShelvesDone);
                });
            }
        }
        if force || now - self.lib.wave.ts > FRESH_MS || self.lib.wave.tracks.is_empty() {
            self.make_wave();
        }
        if force || self.lib.mixes_day != store::period_id("today") {
            self.make_mixes();
        }
        for (name, _, _, _) in self.top_artists("all", 20) {
            self.ask_meta(&name);
        }
    }

    // Songs the listener likes most, with some chance in it.
    fn seeds(&self, n: usize) -> Vec<(Track, f64)> {
        self.seeds_with(n, true)
    }

    // `luck` off gives the same answer every time, for things drawn each frame.
    fn seeds_with(&self, n: usize, luck: bool) -> Vec<(Track, f64)> {
        let mut rng = rand::rng();
        let mut seen = HashSet::new();
        let mut all: Vec<(Track, f64)> = vec![];
        for (i, t) in self.lib.history.iter().chain(&self.lib.liked).enumerate() {
            if t.is_local() || self.hidden(t) || !seen.insert(t.key()) {
                continue;
            }
            let st = self.lib.stats.get(&t.key());
            let plays = st.map(|s| s.count as f64).unwrap_or(0.0);
            let recent = 1.0 / (1.0 + i as f64 / 25.0);
            let liked = if self.lib.is_liked(t) { 1.5 } else { 0.0 };
            let k = if luck { rng.random_range(0.7..1.3) } else { 1.0 };
            all.push((t.clone(), ((1.0 + plays).ln() + recent + liked) * k));
        }
        all.sort_by(|a, b| b.1.total_cmp(&a.1));
        all.truncate(n);
        all
    }

    pub fn make_wave(&mut self) {
        let seeds: Vec<Track> = self.seeds(5).into_iter().map(|s| s.0).collect();
        if seeds.is_empty() || self.wave_busy {
            return;
        }
        self.wave_busy = true;
        self.work(move |tx| {
            let _ = tx.send(Msg::Wave(blend(&seeds, 30)));
        });
    }

    fn make_mixes(&mut self) {
        if self.mixes_busy {
            return;
        }
        let mut by: Vec<(String, Vec<Track>, f64)> = vec![];
        for (t, w) in self.seeds(60) {
            match by.iter_mut().find(|b| b.0.eq_ignore_ascii_case(&t.artist)) {
                Some(b) if b.1.len() < 2 => {
                    b.1.push(t);
                    b.2 += w;
                }
                Some(_) => {}
                None => by.push((t.artist.clone(), vec![t], w)),
            }
        }
        by.sort_by(|a, b| b.2.total_cmp(&a.2));
        by.truncate(28);
        if by.len() < 4 {
            return;
        }
        let n = (by.len() / 2).min(5);
        self.mixes_busy = true;
        self.work(move |tx| {
            let mut made = 0;
            for i in 0..n {
                let part: Vec<_> = by.iter().skip(i).step_by(n).collect();
                let seeds: Vec<Track> = part.iter().flat_map(|p| p.1.clone()).take(5).collect();
                let tracks = blend(&seeds, 20);
                if tracks.len() >= 8 {
                    made += 1;
                    let m = Mix { id: format!("daily-mix-{made}"), title: format!("Daily Mix {made}"), artists: part.iter().map(|p| p.0.clone()).collect(), tracks };
                    let _ = tx.send(Msg::Mix(m));
                }
            }
            let _ = tx.send(Msg::MixesDone);
        });
    }

    pub fn ask_meta(&mut self, name: &str) {
        let key = name.trim().to_lowercase();
        if key.is_empty() || self.lib.artists.get(&key).is_some_and(|m| !m.avatar.is_empty()) || !self.meta_asked.insert(key.clone()) {
            return;
        }
        let name = name.to_string();
        self.work(move |tx| {
            // Joined names ("A & B") are looked up by the first one.
            let first = name.split([',', '&']).next().unwrap_or(&name).trim().to_string();
            if let Ok(l) = net::search_artists(&first)
                && let Some(a) = l.into_iter().next()
            {
                let _ = tx.send(Msg::Meta(key, ArtistMeta { avatar: a.avatar, fans: 0.0 }));
            }
        });
    }

    // name, plays, seconds, a cover
    pub fn top_artists(&self, period: &str, n: usize) -> Vec<(String, u64, f64, String)> {
        let mut m: HashMap<String, (String, u64, f64, String)> = HashMap::new();
        for (_, plays, secs, title, artist, thumb) in self.top_rows(period) {
            let _ = title;
            let e = m.entry(artist.to_lowercase()).or_insert((artist, 0, 0.0, thumb));
            e.1 += plays;
            e.2 += secs;
        }
        let mut v: Vec<_> = m.into_values().filter(|a| !a.0.is_empty() && a.1 > 0).collect();
        // The name settles ties, so the order holds from one frame to the next.
        v.sort_by(|a, b| b.1.cmp(&a.1).then(b.2.total_cmp(&a.2)).then_with(|| a.0.to_lowercase().cmp(&b.0.to_lowercase())));
        v.truncate(n);
        v
    }

    // key, plays, seconds, title, artist, cover; most played first
    pub fn top_rows(&self, period: &str) -> Vec<(String, u64, f64, String, String, String)> {
        let thumb = |k: &str| self.lib.stats.get(k).map(|s| unproxy(&s.thumbnail)).unwrap_or_default();
        let mut v: Vec<_> = if period == "all" {
            self.lib.stats.iter().map(|(k, s)| (k.clone(), s.count, s.seconds, s.title.clone(), s.artist.clone(), thumb(k))).collect()
        } else {
            match self.lib.periods.get(period).filter(|p| p.id == store::period_id(period)) {
                Some(p) => p.list.iter().map(|(k, r)| (k.clone(), r.0, r.1, r.2.clone(), r.3.clone(), thumb(k))).collect(),
                None => vec![],
            }
        };
        // Signed in: what the user's other devices played counts too.
        if let Some(away) = self.cloud.away.rows.get(period).filter(|a| !a.is_empty()) {
            let at: HashMap<String, usize> = v.iter().enumerate().map(|(i, r)| (r.0.clone(), i)).collect();
            for (k, a) in away {
                match at.get(k) {
                    Some(&i) => {
                        v[i].1 += a.0;
                        v[i].2 += a.1;
                    }
                    None => v.push((k.clone(), a.0, a.1, a.2.clone(), a.3.clone(), a.4.clone())),
                }
            }
        }
        v.sort_by(|a, b| b.1.cmp(&a.1).then(b.2.total_cmp(&a.2)).then_with(|| a.0.cmp(&b.0)));
        v
    }

    pub fn find_track(&self, key: &str) -> Option<Track> {
        let l = &self.lib;
        l.history.iter().chain(&l.liked).chain(l.playlists.iter().flat_map(|p| &p.tracks)).chain(&l.downloads).find(|t| t.key() == key).cloned()
    }

    pub fn on_repeat(&self) -> Vec<Track> {
        self.top_rows("all").iter().filter(|r| r.1 >= 2).take(60).filter_map(|r| self.find_track(&r.0)).filter(|t| !self.hidden(t)).take(16).collect()
    }

    // Albums seen in the history, newest first.
    pub fn played_albums(&self) -> Vec<Album> {
        let mut out: Vec<Album> = vec![];
        for t in self.lib.history.iter().chain(&self.lib.liked) {
            if t.album.is_empty() || t.is_local() || out.iter().any(|a| a.title.eq_ignore_ascii_case(&t.album)) {
                continue;
            }
            out.push(Album { title: t.album.clone(), artist: t.artist.clone(), cover: t.thumbnail.clone(), ..Default::default() });
            if out.len() >= 16 {
                break;
            }
        }
        out
    }

    // ---------- search and pages ----------

    pub fn search(&mut self, q: &str) {
        let q = q.trim().to_string();
        if q.is_empty() {
            return;
        }
        self.gen_id += 1;
        let g = self.gen_id;
        self.found = Found { query: q.clone(), busy: true, ..Default::default() };
        self.suggests.clear();
        self.lib.searches.retain(|s| !s.eq_ignore_ascii_case(&q));
        self.lib.searches.insert(0, q.clone());
        self.lib.searches.truncate(12);
        self.touch();
        let (a, b, c) = (q.clone(), q.clone(), q.clone());
        let engine = self.lib.settings.engine.clone();
        if engine == "all" {
            self.work(move |tx| {
                let r = cloud::search(&c, 12).unwrap_or_else(|e| {
                    log::warn!("soundcloud: {e:#}");
                    vec![]
                });
                let _ = tx.send(Msg::MoreSongs(g, r));
            });
        }
        self.work(move |tx| {
            let r = match engine.as_str() {
                "youtube" => net::search_videos(&q, 30),
                "soundcloud" => cloud::search(&q, 30),
                _ => net::search_songs(&q, 30),
            };
            let _ = tx.send(Msg::Songs(g, text_of(r)));
        });
        self.work(move |tx| {
            let _ = tx.send(Msg::Albums(g, net::search_albums(&a).unwrap_or_default()));
        });
        self.work(move |tx| {
            let _ = tx.send(Msg::Artists(g, net::search_artists(&b).unwrap_or_default()));
        });
    }

    pub fn suggest(&mut self, q: &str) {
        let q = q.trim().to_string();
        self.asked = q.clone();
        if q.len() < 2 {
            self.suggests.clear();
            return;
        }
        self.work(move |tx| {
            if let Ok(l) = net::suggest(&q) {
                let _ = tx.send(Msg::Suggest(q, l));
            }
        });
    }

    pub fn open_album_page(&mut self, a: Album) {
        self.detail = Some(Detail { what: Opened::Album(a.clone(), vec![]), busy: true, error: String::new() });
        self.work(move |tx| {
            let key = a.title.clone();
            let r = (|| {
                if !a.id.is_empty() {
                    return net::album_page(&a);
                }
                // Albums known by name only are looked up first.
                let l = net::search_albums(&format!("{} {}", a.artist, a.title))?;
                let hit = l.iter().find(|x| x.title.eq_ignore_ascii_case(&a.title)).or(l.first()).cloned();
                net::album_page(&hit.ok_or_else(|| anyhow::anyhow!("This album was not found"))?)
            })();
            let _ = tx.send(Msg::AlbumPage(key, text_of(r)));
        });
    }

    pub fn open_artist_page(&mut self, name: &str, id: &str) {
        let a = Artist { name: name.into(), id: id.into(), ..Default::default() };
        self.detail = Some(Detail { what: Opened::Artist(a), busy: true, error: String::new() });
        let (name, id) = (name.to_string(), id.to_string());
        self.work(move |tx| {
            let r = net::artist_page(&name, &id).or_else(|e| {
                let first = name.split([',', '&']).next().unwrap_or(&name).trim();
                if first != name { net::artist_page(first, "") } else { Err(e) }
            });
            let _ = tx.send(Msg::ArtistPage(name, text_of(r)));
        });
    }

    // ---------- files ----------

    pub fn download_dir(&self) -> PathBuf {
        let d = &self.lib.settings.download_dir;
        if !d.is_empty() {
            return PathBuf::from(d);
        }
        std::env::var_os("USERPROFILE").map(PathBuf::from).unwrap_or_else(std::env::temp_dir).join("Downloads").join("Melodix")
    }

    pub fn download(&mut self, t: &Track) {
        if t.is_local() || self.lib.downloads.iter().any(|d| d.same(t)) {
            return self.say(Tone::Info, "Already on this computer");
        }
        if self.downloading.iter().any(|d| d.0.same(t)) {
            return;
        }
        self.downloading.push((t.clone(), 0.0));
        self.say(Tone::Info, format!("Downloading {}", t.title));
        let (t, dir, fmt) = (t.clone(), self.download_dir(), self.lib.settings.download_format.clone());
        let ctx = self.ctx.clone();
        self.work(move |tx| {
            let key = t.key();
            let r = stream::download(&t, &dir, &fmt, |p| {
                let _ = tx.send(Msg::DlProgress(key.clone(), p));
                ctx.request_repaint();
            });
            let _ = tx.send(match r {
                Ok(p) => Msg::DlDone(Box::new(t), p),
                Err(e) => Msg::DlFail(Box::new(t), format!("{e:#}")),
            });
        });
    }

    // Takes a song off the list; the file goes too when asked.
    pub fn drop_download(&mut self, t: &Track, delete: bool) {
        if delete
            && Path::new(&t.path).exists()
            && let Err(e) = std::fs::remove_file(&t.path)
        {
            return self.say(Tone::Bad, format!("The file could not be deleted: {e}"));
        }
        self.lib.downloads.retain(|d| d.path != t.path);
        self.say(Tone::Info, "Removed from Downloads");
        self.touch();
    }

    pub fn scan(&mut self, tell: bool) {
        if self.scanning {
            return;
        }
        self.scanning = true;
        let mut dirs: Vec<PathBuf> = self.lib.settings.scan_folders.iter().map(PathBuf::from).collect();
        if dirs.is_empty()
            && let Some(h) = std::env::var_os("USERPROFILE")
        {
            dirs.push(PathBuf::from(h).join("Music"));
        }
        self.work(move |tx| {
            let mut out = vec![];
            for d in dirs {
                stream::scan(&d, &mut out, 0);
            }
            let _ = tx.send(Msg::Scanned(out, tell));
        });
    }

    // Runs once after moving up from Melodix 2.
    pub fn find_old_downloads(&mut self) {
        let d = std::mem::take(&mut self.lib.old_downloads);
        if d.is_empty() {
            return;
        }
        self.work(move |tx| {
            let mut l: Vec<(std::time::SystemTime, Track)> = std::fs::read_dir(d)
                .into_iter()
                .flatten()
                .flatten()
                .filter_map(|e| Some((e.metadata().ok()?.modified().ok()?, stream::read_file(&e.path())?)))
                .collect();
            l.sort_by_key(|x| std::cmp::Reverse(x.0));
            let _ = tx.send(Msg::OldDownloads(l.into_iter().map(|x| x.1).collect()));
        });
    }

    pub fn add_files(&mut self, files: Vec<PathBuf>) {
        self.work(move |tx| {
            let l: Vec<Track> = files.iter().filter_map(|f| stream::read_file(f)).collect();
            let _ = tx.send(Msg::Scanned(l, true));
        });
    }

    pub fn measure(&self) {
        let files: Vec<String> = self.lib.downloads.iter().map(|t| t.path.clone()).collect();
        self.work(move |tx| {
            let own = files.iter().filter_map(|f| Some(std::fs::metadata(f).ok()?.len())).sum();
            let _ = tx.send(Msg::Sizes(cache_size(), own));
        });
    }

    pub fn clear_cache(&mut self) {
        let own = self.sizes.1;
        self.work(move |tx| {
            stream::trim_cache(0.0);
            for s in ["pictures", "lyrics"] {
                for e in std::fs::read_dir(store::data_dir().join(s)).into_iter().flatten().flatten() {
                    let _ = std::fs::remove_file(e.path());
                }
            }
            let _ = tx.send(Msg::Sizes(cache_size(), own));
            let _ = tx.send(Msg::Say(Tone::Good, "Cache cleared".into()));
        });
    }

    // ---------- lyrics tools ----------

    pub fn toggle_translation(&mut self) {
        self.translate_on ^= true;
        if self.translate_on && self.translated.is_none() {
            self.ask_translation();
        }
    }

    fn ask_translation(&mut self) {
        let lines: Vec<String> = self.lyrics.lines.iter().map(|l| l.text.clone()).collect();
        if lines.is_empty() {
            return;
        }
        let to = self.lib.settings.lyric_lang.clone();
        let k = self.token;
        self.work(move |tx| {
            let _ = tx.send(Msg::Translated(k, text_of(net::translate(&lines, &to))));
        });
    }

    // The language changed, so the shown translation is made again.
    pub fn retranslate(&mut self) {
        self.translated = None;
        if self.translate_on {
            self.ask_translation();
        }
    }

    pub fn edit_lyrics(&mut self) {
        let Some(t) = self.current().cloned() else { return };
        let k = self.token;
        self.work(move |tx| {
            let r = lyrics::raw(&t.title, &t.artist, t.duration).map(|r| r.0).unwrap_or_default();
            let _ = tx.send(Msg::Raw(k, r));
        });
    }

    pub fn save_lyrics(&mut self, text: &str) {
        if let Some(t) = self.current() {
            lyrics::save_custom(&t.title, &t.artist, text);
            self.say(Tone::Good, "Lyrics saved");
            self.ask_lyrics();
        }
    }

    // ---------- every frame ----------

    pub fn tick(&mut self) {
        let dt = self.tick_at.elapsed().as_secs_f64().min(2.0);
        self.tick_at = Instant::now();
        while let Ok(m) = self.rx.try_recv() {
            self.take(m);
        }
        while let Ok(e) = self.eng.events.try_recv() {
            self.event(e);
        }
        if self.eng.loaded() {
            self.lib.position = self.eng.position();
        }
        if self.trim_at.is_some_and(|t| t <= Instant::now()) {
            self.trim_at = None;
            let mb = self.lib.settings.cache_mb;
            util::go(move || stream::trim_cache(mb));
        }
        let live = self.playing && self.eng.loaded() && !self.eng.buffering();
        if live {
            self.heard += dt;
            self.unsaved += dt;
            self.fails = 0;
            let need = (self.duration() * 0.5).clamp(5.0, 30.0);
            if !self.counted && self.heard >= need {
                self.counted = true;
                if let Some(t) = self.current().cloned() {
                    self.lib.add_play(&t, 1, 0.0);
                }
            }
            if self.unsaved > 15.0 {
                self.flush_heard();
                self.touch();
            }
            self.jump_talking();
            self.plan_next();
            self.fm_tick(dt);
        }
        self.run_sleep();
        self.tell_discord();
        self.cloud_tick();
        if self.dirty && self.saved_at.elapsed() > Duration::from_secs(4) {
            self.dirty = false;
            self.saved_at = Instant::now();
            self.cloud_watch();
            let (lib, order) = (self.lib.clone(), store::order());
            util::go(move || {
                if let Err(e) = store::save(&lib, order) {
                    log::error!("saving: {e:#}");
                }
            });
        }
        let life = |t: &Toast| if t.tone == Tone::Bad { 6.0 } else { 3.5 };
        self.toasts.retain(|t| t.born.elapsed().as_secs_f32() < life(t));
    }

    pub fn save_now(&mut self) {
        self.flush_heard();
        if let Err(e) = store::save(&self.lib, store::order()) {
            log::error!("saving: {e:#}");
        }
    }

    fn jump_talking(&mut self) {
        let (p, d) = (self.eng.position(), self.duration());
        let Some(&(_, b)) = self.skips.iter().find(|s| p >= s.0 && p < s.1 - 0.4) else { return };
        // A tail without music means the song is over.
        if d > 0.0 && b > d - 2.0 {
            if p > 20.0 {
                self.skips.clear();
                self.ended();
            }
        } else {
            self.seek(b);
        }
    }

    fn plan_next(&mut self) {
        let n = self.lib.queue.len();
        let left = n.saturating_sub(self.lib.queue_pos + 1);
        if (self.lib.settings.autoplay || self.lib.station.is_some()) && self.lib.settings.repeat == 0 && left < 3 && self.position() > 5.0 {
            self.refill();
        }
        let (p, d) = (self.position(), self.duration());
        if self.next.is_some() || (p < 12.0 && p < d - 25.0) {
            return;
        }
        if let Some(i) = self.pick_next(true) {
            let k = self.token * 1_000_000 + 1 + rand::rng().random_range(0..900_000u64);
            self.next = Some((k, i, false));
            self.fetch(k, self.lib.queue[i].clone());
        }
    }

    fn ended(&mut self) {
        if self.sleep == Sleep::TrackEnd {
            self.sleep = Sleep::Off;
            self.pause();
            self.seek(0.0);
            return self.say(Tone::Info, "Sleep timer: paused");
        }
        match self.pick_next(true) {
            Some(i) => {
                self.past.push(self.lib.queue_pos);
                self.lib.queue_pos = i;
                self.start(0.0, true);
            }
            None => self.wait_for_more(),
        }
    }

    fn event(&mut self, e: Event) {
        match e {
            Event::Advanced(k) => {
                let Some((id, i, _)) = self.next.take() else { return };
                if id != k || i >= self.lib.queue.len() {
                    return;
                }
                self.flush_heard();
                self.past.push(self.lib.queue_pos);
                self.lib.queue_pos = i;
                self.token = k;
                self.heard = 0.0;
                self.counted = false;
                self.rescued = false;
                self.skips.clear();
                self.ask_lyrics();
                if let Some(t) = self.current().cloned() {
                    self.lib.push_history(&t);
                    if self.lib.settings.song_only && !t.is_local() {
                        self.work(move |tx| {
                            let id = net_id(&t);
                            if !id.is_empty() {
                                let _ = tx.send(Msg::Skips(k, net::skip_segments(&id)));
                            }
                        });
                    }
                }
                self.touch();
                if self.sleep == Sleep::TrackEnd {
                    self.sleep = Sleep::Off;
                    self.pause();
                }
            }
            Event::Ended(k) if k == self.token => self.ended(),
            Event::Failed(k, m) if k == self.token => self.failed(m),
            Event::Failed(k, _) if self.next.is_some_and(|n| n.0 == k) => self.eng.clear_next(),
            _ => {}
        }
    }

    fn failed(&mut self, m: String) {
        // A dropped stream or a passing hiccup is not worth a skip: the song is
        // asked for again once, from where it stopped. A song that is gone is not.
        if !self.rescued && self.playing && m != stream::GONE && self.current().is_some() {
            log::warn!("playback failed, starting over: {m}");
            self.start(self.lib.position, true);
            self.rescued = true;
            return;
        }
        self.loading = false;
        self.fails += 1;
        self.say(Tone::Bad, m);
        if self.fails < 3 && self.playing && self.pick_next(false).is_some() {
            self.skip();
        } else {
            self.pause();
        }
    }

    fn run_sleep(&mut self) {
        let Sleep::At(end, _) = self.sleep else { return };
        let left = end.saturating_duration_since(Instant::now()).as_secs_f32();
        if left <= 0.0 {
            self.sleep = Sleep::Off;
            self.pause();
            self.apply_volume(1.0);
            self.say(Tone::Info, "Sleep timer: paused");
        } else if left < 8.0 {
            self.apply_volume(left / 8.0);
        }
    }

    pub fn set_sleep(&mut self, s: Sleep) {
        self.sleep = s;
        self.apply_volume(1.0);
    }

    fn tell_discord(&mut self) {
        if self.discord_at.elapsed() < Duration::from_millis(900) {
            return;
        }
        self.discord_at = Instant::now();
        let s = &self.lib.settings;
        let key = match self.current() {
            Some(t) if self.playing && s.discord => {
                let start = store::now_ms() - self.position() * 1000.0;
                format!("{}|{}|{:.0}", t.key(), s.discord_artist, start / 4000.0)
            }
            _ => String::new(),
        };
        if key == self.discord_key {
            return;
        }
        if key.is_empty() {
            discord::clear();
        } else if let Some(t) = self.current() {
            let thumb = if t.thumbnail.starts_with("http") { t.thumbnail.as_str() } else { "" };
            discord::update(json!({
                "title": t.title, "artist": t.artist, "duration": self.duration(), "thumbnail": thumb, "url": t.url,
                "artistInStatus": s.discord_artist, "startTimestamp": store::now_ms() - self.position() * 1000.0
            }));
        }
        self.discord_key = key;
    }

    fn take(&mut self, m: Msg) {
        match m {
            Msg::Blob(k, r) if k == self.token => match r {
                Ok((b, _)) => {
                    self.loading = false;
                    let d = self.current().map(|t| t.duration).unwrap_or(0.0);
                    self.eng.load(k, b, d, self.lib.position, self.playing);
                }
                Err(e) => self.failed(e),
            },
            Msg::Blob(k, r) => {
                if let Some(n) = self.next.as_mut().filter(|n| n.0 == k) {
                    match r {
                        Ok((b, _)) => {
                            n.2 = true;
                            let d = self.lib.queue.get(n.1).map(|t| t.duration).unwrap_or(0.0);
                            self.eng.set_next(k, b, d);
                        }
                        Err(e) => log::warn!("next song: {e}"),
                    }
                }
            }
            Msg::Lyrics(k, r) if k == self.token => {
                self.lyrics_busy = false;
                self.lyrics = r.unwrap_or_default();
                if self.translate_on {
                    self.ask_translation();
                }
            }
            Msg::Translated(k, r) if k == self.token => match r {
                Ok(l) => self.translated = Some(l),
                Err(e) => {
                    self.translate_on = false;
                    self.say(Tone::Bad, format!("Translation failed: {e}"));
                }
            },
            Msg::Skips(k, s) if k == self.token => self.skips = s,
            Msg::Raw(k, s) if k == self.token => self.lyric_edit = Some(s),
            Msg::Tuned(g, list) => {
                if g != self.station_gen {
                    return;
                }
                self.tuning = false;
                let list: Vec<Track> = list.into_iter().filter(|t| !self.hidden(t)).collect();
                if list.is_empty() {
                    self.loading = false;
                    self.off_air();
                    self.say(Tone::Bad, "This station has nothing to play right now. Check your connection and try again");
                } else {
                    self.begin(list, 0);
                }
            }
            Msg::Radio(seed, list) => {
                self.radio_busy = false;
                // Another list was started meanwhile, so these no longer fit.
                if !self.lib.queue.last().is_some_and(|t| t.same(&seed)) {
                    self.waiting = false;
                    return;
                }
                let list: Vec<Track> = list.into_iter().filter(|t| !self.hidden(t) && !self.lib.queue.iter().any(|q| q.same(t))).collect();
                let waiting = std::mem::take(&mut self.waiting);
                let got = !list.is_empty();
                self.lib.queue.extend(list);
                self.touch();
                if waiting {
                    self.loading = false;
                    if got {
                        self.skip();
                    } else {
                        self.playing = false;
                    }
                }
            }
            Msg::Songs(g, r) if g == self.gen_id => {
                self.found.busy = false;
                match r {
                    Ok(l) => self.found.songs = l.into_iter().filter(|t| !self.hidden(t)).collect(),
                    Err(e) => self.found.error = e,
                }
                if let Some((_, l)) = self.late.take().filter(|x| x.0 == g) {
                    self.add_found(l);
                }
            }
            // SoundCloud songs go under the others, without doubles.
            Msg::MoreSongs(g, l) if g == self.gen_id => {
                if self.found.busy {
                    self.late = Some((g, l));
                } else {
                    self.add_found(l);
                }
            }
            Msg::Albums(g, l) if g == self.gen_id => self.found.albums = l,
            Msg::Artists(g, l) if g == self.gen_id => self.found.artists = l,
            Msg::Suggest(q, l) if q == self.asked => self.suggests = l,
            Msg::Shelf(id, mut s) => {
                s.ts = store::now_ms();
                if s.tracks.is_empty() && s.albums.is_empty() {
                    return;
                }
                if id == "trending" {
                    self.lib.trending = s;
                } else {
                    self.lib.shelves.insert(id, s);
                }
                self.touch();
            }
            Msg::ShelvesDone => self.shelves_busy = false,
            Msg::Wave(l) => {
                self.wave_busy = false;
                let l: Vec<Track> = l.into_iter().filter(|t| !self.hidden(t)).collect();
                if l.len() > 3 {
                    self.lib.wave = Shelf { ts: store::now_ms(), tracks: l, ..Default::default() };
                    self.touch();
                }
            }
            Msg::Mix(m) => {
                let today = store::period_id("today");
                if self.lib.mixes_day != today || m.id == "daily-mix-1" {
                    self.lib.mixes.clear();
                    self.lib.mixes_day = today;
                }
                self.lib.mixes.push(m);
                self.touch();
            }
            Msg::MixesDone => self.mixes_busy = false,
            Msg::Meta(k, m) => {
                self.lib.artists.insert(k, m);
                self.touch();
            }
            Msg::AlbumPage(key, r) => {
                let Some(d) = &mut self.detail else { return };
                if !matches!(&d.what, Opened::Album(a, _) if a.title == key) {
                    return;
                }
                d.busy = false;
                match r {
                    Ok((mut a, t)) => {
                        if let Opened::Album(old, _) = &d.what
                            && a.cover.is_empty()
                        {
                            a.cover = old.cover.clone();
                        }
                        d.what = Opened::Album(a, t);
                    }
                    Err(e) => d.error = e,
                }
            }
            Msg::ArtistPage(key, r) => {
                let Some(d) = &mut self.detail else { return };
                if !matches!(&d.what, Opened::Artist(a) if a.name == key) {
                    return;
                }
                d.busy = false;
                match r {
                    Ok(a) => d.what = Opened::Artist(a),
                    Err(e) => d.error = e,
                }
            }
            Msg::DlProgress(k, p) => {
                if let Some(d) = self.downloading.iter_mut().find(|d| d.0.key() == k) {
                    d.1 = p;
                }
            }
            Msg::DlDone(t, p) => {
                self.downloading.retain(|d| !d.0.same(&t));
                let mut t = *t;
                t.path = p.to_string_lossy().into_owned();
                self.say(Tone::Good, format!("Downloaded {}", t.title));
                self.lib.downloads.insert(0, t);
                self.touch();
            }
            Msg::OldDownloads(l) => {
                for t in l {
                    if !self.lib.downloads.iter().any(|d| d.same(&t)) {
                        self.lib.downloads.push(t);
                    }
                }
                self.touch();
            }
            Msg::DlFail(t, e) => {
                self.downloading.retain(|d| !d.0.same(&t));
                self.say(Tone::Bad, format!("Download failed: {e}"));
            }
            Msg::Scanned(l, tell) => {
                self.scanning = false;
                let n = l.len();
                let before = self.lib.local.len();
                for t in l {
                    if !self.lib.local.iter().any(|x| x.path.eq_ignore_ascii_case(&t.path)) {
                        self.lib.local.push(t);
                    }
                }
                if tell {
                    self.say(Tone::Good, format!("{} new tracks, {n} files read", self.lib.local.len() - before));
                }
                self.touch();
            }
            Msg::Sizes(a, b) => self.sizes = (a, b),
            Msg::Say(t, s) => self.say(t, s),
            Msg::Fm(n, m) => self.fm_news(n, m),
            Msg::Cloud(n, m) => self.cloud_news(n, *m),
            Msg::Brought(n, into, r) if n == self.bring.n => {
                self.bring.busy = false;
                match r {
                    Ok(l) => {
                        self.bring.done = true;
                        self.take_in(into, l);
                    }
                    Err(e) => self.bring.error = e,
                }
            }
            _ => {}
        }
    }

    fn add_found(&mut self, l: Vec<Track>) {
        for t in l {
            if !self.hidden(&t) && !self.found.songs.iter().any(|x| x.same(&t)) {
                self.found.songs.push(t);
            }
        }
    }

    pub fn export(&mut self, path: PathBuf) {
        let r = serde_json::to_vec_pretty(&json!({ "app": "Melodix", "playlists": self.lib.playlists, "liked": self.lib.liked })).map_err(std::io::Error::other).and_then(|b| std::fs::write(path, b));
        match r {
            Ok(()) => self.say(Tone::Good, "Playlists exported"),
            Err(e) => self.say(Tone::Bad, format!("Export failed: {e}")),
        }
    }

    // Reads both our own files and the ones from the current app.
    pub fn import(&mut self, path: PathBuf) {
        let Some(v) = std::fs::read(path).ok().and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok()) else {
            return self.say(Tone::Bad, "This is not a playlist file");
        };
        let lists = v["playlists"].as_array().or(v.as_array()).cloned().unwrap_or_else(|| vec![v.clone()]);
        let mut n = 0;
        for p in lists {
            let tracks: Vec<Track> = p["tracks"].as_array().map(|a| a.iter().filter_map(Track::from_value).collect()).unwrap_or_default();
            if !tracks.is_empty() {
                let id = format!("pl{}-{n}", store::now_ms() as u64);
                self.lib.playlists.push(Playlist { id, name: p["name"].as_str().or(p["title"].as_str()).unwrap_or("Imported").into(), tracks, ..Default::default() });
                n += 1;
            }
        }
        if n > 0 { self.say(Tone::Good, format!("Imported {n} playlists")) } else { self.say(Tone::Bad, "No playlists in this file") }
        self.touch();
    }
}

fn same_album(a: &Album, b: &Album) -> bool {
    (!a.id.is_empty() && a.id == b.id) || (a.title.eq_ignore_ascii_case(&b.title) && a.artist.eq_ignore_ascii_case(&b.artist))
}

fn net_id(t: &Track) -> String {
    if t.is_local() || cloud::is(t) { String::new() } else { net::video_id(t).unwrap_or_default() }
}

// What a station's next songs are picked from.
#[derive(Default)]
struct Tune {
    seeds: Vec<Track>,
    recent: Vec<Track>,
    mode: u8,
    muted: Vec<String>,
    own: Vec<Track>,
    heard: HashSet<String>,
    queued: Vec<Track>,
}

// The next songs of a station. Familiar stays near the seeds and mixes in
// the listener's own songs; Discover follows the last songs played and only
// brings songs never played before.
fn station_batch(t: &Tune, n: usize) -> Vec<Track> {
    let mut rng = rand::rng();
    let mut seeds = t.seeds.clone();
    seeds.shuffle(&mut rng);
    let back = |k: usize| t.recent.iter().rev().take(k).cloned().collect::<Vec<_>>();
    let pick: Vec<Track> = match t.mode {
        0 => seeds.into_iter().take(4).collect(),
        1 => seeds.into_iter().take(3).chain(back(2)).collect(),
        _ => back(3).into_iter().chain(seeds.into_iter().take(1)).collect(),
    };
    let mut pick: Vec<Track> = pick.into_iter().fold(vec![], |mut v: Vec<Track>, x| {
        if !v.iter().any(|y| y.same(&x)) {
            v.push(x);
        }
        v
    });
    if pick.is_empty() {
        pick = t.recent.clone();
    }
    let muted = |x: &Track| t.muted.contains(&x.artist.trim().to_lowercase());
    let fresh = |x: &Track| !t.queued.iter().any(|q| q.same(x)) && !muted(x);
    let mut list: Vec<Track> = blend(&pick, n * 2).into_iter().filter(|x| fresh(x) && (t.mode < 2 || !t.heard.contains(&x.key()))).collect();
    if t.mode == 0 {
        // Every third song is one the listener already loves.
        let mine: Vec<Track> = t.own.iter().filter(|x| fresh(x) && !list.iter().any(|y| y.same(x))).cloned().collect();
        let mut own = mine.into_iter();
        let mut out = vec![];
        for (i, x) in list.into_iter().enumerate() {
            if i % 3 == 2
                && let Some(o) = own.next()
            {
                out.push(o);
            }
            out.push(x);
        }
        list = out;
    }
    list.truncate(n);
    list
}

// Radios of several songs, dealt out like cards so no artist runs in a block.
fn blend(seeds: &[Track], n: usize) -> Vec<Track> {
    let mut piles: Vec<Vec<Track>> = vec![];
    for s in seeds {
        match net::radio(s, &[], 14) {
            Ok(mut l) => {
                l.shuffle(&mut rand::rng());
                piles.push(l);
            }
            Err(e) => log::warn!("mix: {e:#}"),
        }
    }
    let mut out: Vec<Track> = vec![];
    while out.len() < n && piles.iter().any(|p| !p.is_empty()) {
        for p in &mut piles {
            if let Some(t) = p.pop()
                && !out.iter().any(|o| o.same(&t) || net::core_title(&o.title) == net::core_title(&t.title))
            {
                out.push(t);
            }
        }
    }
    out.truncate(n);
    out
}
