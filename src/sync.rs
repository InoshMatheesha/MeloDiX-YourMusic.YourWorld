// The optional account: this computer, the user's phone and their other computers keep
// the same liked songs and playlists, and one Wrapped, through a hidden Melodix folder in
// the user's own Google Drive. Without signing in none of this does anything.
//
// Every device has one file in that folder and writes only that one; everybody reads all
// of them. How libraries join is the same here and on the phone (SyncRules.kt): both are
// checked against android/core/data/src/test/resources/sync/examples.json.
use crate::model::*;
use crate::player::{Core, Msg, Tone};
use crate::{imports, net, store, util, win};
use reqwest::blocking::{Client, RequestBuilder};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::io::{Read, Write};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

// ---------- the shared library ----------

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Song {
    pub title: String,
    pub artists: Vec<String>,
    pub album: String,
    pub ms: i64,
    pub cover: String,
}

impl Song {
    // How the same song is recognised when the two apps have different links for it.
    fn name_key(&self) -> String {
        format!("{}|{}", self.title.trim().to_lowercase(), self.artists.join(", ").trim().to_lowercase())
    }
}

// A song is in a list or was taken out of it, since "at". "added" orders the liked songs.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Mark {
    pub on: bool,
    pub at: i64,
    pub added: i64,
}

// A playlist. Its name, its order, each song and "deleted" each carry their own time.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct List {
    pub name: String,
    pub name_at: i64,
    pub made: i64,
    pub gone: bool,
    pub gone_at: i64,
    pub order: Vec<String>,
    pub order_at: i64,
    pub songs: BTreeMap<String, Mark>,
}

impl List {
    fn last_edit(&self) -> i64 {
        self.songs.values().map(|m| m.at).max().unwrap_or(0).max(self.name_at).max(self.order_at)
    }
    // A playlist changed on one device after another deleted it comes back.
    pub fn alive(&self) -> bool {
        !self.gone || self.last_edit() > self.gone_at
    }
    // The songs in it. Ones added elsewhere that the order does not know yet go last.
    fn ordered(&self) -> Vec<String> {
        let mut seen = HashSet::new();
        let mut out: Vec<String> = self.order.iter().filter(|k| self.songs.get(*k).is_some_and(|m| m.on) && seen.insert(k.as_str())).cloned().collect();
        let mut rest: Vec<(&String, &Mark)> = self.songs.iter().filter(|(k, m)| m.on && !seen.contains(k.as_str())).collect();
        rest.sort_by(|a, b| a.1.at.cmp(&b.1.at).then_with(|| text_order(a.0, b.0)));
        out.extend(rest.into_iter().map(|x| x.0.clone()));
        out
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Replica {
    pub songs: BTreeMap<String, Song>,
    pub liked: BTreeMap<String, Mark>,
    pub lists: BTreeMap<String, List>,
}

impl Replica {
    fn liked_on(&self) -> usize {
        self.liked.values().filter(|m| m.on).count()
    }
}

pub type Names = BTreeMap<String, String>;
pub type Days = BTreeMap<i32, BTreeMap<String, (u64, i64)>>;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub app: String,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct File {
    pub device: Device,
    pub saved_at: i64,
    pub cleared_at: i64,
    pub reset_at: i64,
    pub library: Replica,
    // key, when, milliseconds heard; newest first
    pub plays: Vec<(String, i64, i64)>,
    pub days: Days,
}

// The library on this computer, in the shared terms.
#[derive(Clone, Debug, Default)]
pub struct Local {
    songs: BTreeMap<String, Song>,
    liked: Vec<(String, i64)>,
    lists: Vec<LocalList>,
}

#[derive(Clone, Debug)]
pub struct LocalList {
    id: String,
    uid: String,
    name: String,
    made: i64,
    keys: Vec<String>,
}

// The phone app compares text by its UTF-16 units; ties have to end the same way here.
fn text_order(a: &str, b: &str) -> Ordering {
    a.encode_utf16().cmp(b.encode_utf16())
}

// ---------- the rules ----------

pub struct Absorbed {
    pub library: Replica,
    pub aliases: Names,
    // Playlists that got (or found) their shared id.
    pub uids: Names,
}

type Hidden<'a> = &'a dyn Fn(&str) -> bool;

pub fn merge(a: &Replica, b: &Replica) -> Replica {
    let mut songs = b.songs.clone();
    songs.extend(a.songs.clone());
    Replica { songs, liked: join(&a.liked, &b.liked, newer), lists: join(&a.lists, &b.lists, merge_list) }
}

fn join<T: Clone>(a: &BTreeMap<String, T>, b: &BTreeMap<String, T>, pick: fn(&T, &T) -> T) -> BTreeMap<String, T> {
    let mut out = a.clone();
    for (k, theirs) in b {
        let v = out.get(k).map(|mine| pick(mine, theirs)).unwrap_or_else(|| theirs.clone());
        out.insert(k.clone(), v);
    }
    out
}

fn newer(a: &Mark, b: &Mark) -> Mark {
    let first = if a.at != b.at {
        a.at > b.at
    } else if a.on != b.on {
        a.on
    } else {
        a.added >= b.added
    };
    if first { *a } else { *b }
}

fn merge_list(a: &List, b: &List) -> List {
    let pick = |x: i64, y: i64, tie: bool| if if x != y { x > y } else { tie } { a } else { b };
    let name = pick(a.name_at, b.name_at, text_order(&a.name, &b.name).is_ge());
    let gone = pick(a.gone_at, b.gone_at, !a.gone);
    let order = pick(a.order_at, b.order_at, text_order(&a.order.join("\n"), &b.order.join("\n")).is_ge());
    List {
        name: name.name.clone(),
        name_at: name.name_at,
        made: a.made.min(b.made),
        gone: gone.gone,
        gone_at: gone.gone_at,
        order: order.order.clone(),
        order_at: order.order_at,
        songs: join(&a.songs, &b.songs, newer),
    }
}

// Later than what it replaces, even if this computer's clock is behind.
fn stamp(now: i64, before: Option<i64>) -> i64 {
    now.max(before.unwrap_or(0) + 1)
}

fn reverse(aliases: &Names) -> HashMap<&str, Vec<&str>> {
    let mut out: HashMap<&str, Vec<&str>> = HashMap::new();
    for (mine, shared) in aliases {
        out.entry(shared).or_default().push(mine);
    }
    out
}

fn shared<'a>(names: &'a Names, k: &'a String) -> &'a String {
    names.get(k).unwrap_or(k)
}

fn distinct(l: impl IntoIterator<Item = String>) -> Vec<String> {
    let mut seen = HashSet::new();
    l.into_iter().filter(|k| seen.insert(k.clone())).collect()
}

fn take(marks: &BTreeMap<String, Mark>, keys: &[(String, i64)], local: &Local, songs: &BTreeMap<String, Song>, names: &mut Names, hidden: Hidden, joining: bool, now: i64) -> BTreeMap<String, Mark> {
    let mut out = marks.clone();
    let here: HashSet<&str> = keys.iter().map(|k| k.0.as_str()).collect();
    let on: BTreeSet<&str> = marks.iter().filter(|(_, m)| m.on).map(|(k, _)| k.as_str()).collect();
    let mut by_name: HashMap<String, &str> = HashMap::new();
    if joining {
        // The first of several wins, on every device.
        let mut l: Vec<&str> = on.iter().copied().filter(|k| !here.contains(k)).collect();
        l.sort_by(|a, b| text_order(b, a));
        by_name.extend(l.into_iter().filter_map(|k| Some((songs.get(k)?.name_key(), k))));
    }
    for (key, added) in keys {
        if on.contains(key.as_str()) || names.get(key).is_some_and(|k| on.contains(k.as_str())) {
            continue;
        }
        // The same song under another link: it counts once.
        if !names.contains_key(key)
            && let Some(twin) = local.songs.get(key).and_then(|s| by_name.get(&s.name_key()))
        {
            names.insert(key.clone(), twin.to_string());
            continue;
        }
        let k = shared(names, key).clone();
        let at = stamp(now, out.get(&k).map(|m| m.at));
        out.insert(k, Mark { on: true, at, added: *added });
    }
    if !joining {
        let back = reverse(names);
        for k in on {
            if hidden(k) || here.contains(k) || back.get(k).is_some_and(|l| l.iter().any(|m| here.contains(m))) {
                continue;
            }
            let m = marks[k];
            out.insert(k.into(), Mark { on: false, at: stamp(now, Some(m.at)), added: m.added });
        }
    }
    out
}

// Takes this computer's changes into "base": what it had after its last sync or, when
// joining, what the other devices have. Joining only ever adds; after that, what
// disappeared here was removed here, unless it is a song this app could not show.
pub fn absorb(base: &Replica, local: &Local, aliases: &Names, hidden: Hidden, joining: bool, now: i64, new_uid: &mut dyn FnMut() -> String) -> Absorbed {
    let mut names = aliases.clone();
    let mut uids = Names::new();
    let mut songs = base.songs.clone();
    let liked = take(&base.liked, &local.liked, local, &base.songs, &mut names, hidden, joining, now);
    let mut lists = base.lists.clone();
    let mut taken: HashSet<String> = local.lists.iter().filter(|l| !l.uid.is_empty()).map(|l| l.uid.clone()).collect();
    for mine in &local.lists {
        let linked = lists.get(&mine.uid).is_some_and(List::alive).then(|| mine.uid.clone());
        let same = |l: &List| l.name.trim().to_lowercase() == mine.name.trim().to_lowercase();
        let uid = linked.or_else(|| joining.then(|| lists.iter().find(|(id, l)| l.alive() && !taken.contains(*id) && same(l)).map(|x| x.0.clone())).flatten());
        let Some(uid) = uid else {
            // One the others don't know, or one they deleted that joining brings back.
            let id = if !mine.uid.is_empty() && !lists.contains_key(&mine.uid) { mine.uid.clone() } else { new_uid() };
            let order = distinct(mine.keys.iter().map(|k| shared(&names, k).clone()));
            let marks = order.iter().map(|k| (k.clone(), Mark { on: true, at: now, added: now })).collect();
            lists.insert(id.clone(), List { name: mine.name.clone(), name_at: now, made: mine.made, order, order_at: now, songs: marks, ..Default::default() });
            uids.insert(mine.id.clone(), id.clone());
            taken.insert(id);
            continue;
        };
        let was = lists[&uid].clone();
        taken.insert(uid.clone());
        if uid != mine.uid {
            uids.insert(mine.id.clone(), uid.clone());
        }
        let keys: Vec<(String, i64)> = distinct(mine.keys.iter().cloned()).into_iter().map(|k| (k, now)).collect();
        let marks = take(&was.songs, &keys, local, &base.songs, &mut names, hidden, joining, now);
        let mut next = List { songs: marks, ..was.clone() };
        if joining {
            let added: HashSet<&String> = next.songs.iter().filter(|(k, m)| m.on && !was.songs.get(*k).is_some_and(|m| m.on)).map(|x| x.0).collect();
            if !added.is_empty() {
                let extra = distinct(mine.keys.iter().map(|k| shared(&names, k)).filter(|k| added.contains(k)).cloned());
                next.order = was.ordered();
                next.order.extend(extra);
                next.order_at = stamp(now, Some(was.order_at));
            }
        } else {
            if mine.name != was.name {
                next.name = mine.name.clone();
                next.name_at = stamp(now, Some(was.name_at));
            }
            if canon(&mine.keys, &names) != shown(&was, &mine.keys, &names, hidden) {
                next.order = reorder(&next, &mine.keys, &names, hidden);
                next.order_at = stamp(now, Some(was.order_at));
            }
        }
        lists.insert(uid, next);
    }
    if !joining {
        for (uid, l) in &base.lists {
            if l.alive() && !taken.contains(uid) {
                lists.insert(uid.clone(), List { gone: true, gone_at: stamp(now, Some(l.last_edit().max(l.gone_at))), ..l.clone() });
            }
        }
    }
    let used: HashSet<&String> = liked.keys().chain(lists.values().flat_map(|l| l.songs.keys())).collect();
    for (k, s) in &local.songs {
        let k = shared(&names, k);
        if used.contains(k) && !songs.contains_key(k) {
            songs.insert(k.clone(), s.clone());
        }
    }
    Absorbed { library: Replica { songs, liked, lists }, aliases: names, uids }
}

// What to add to and remove from this app's liked songs to match the library.
pub fn liked_changes(all: &Replica, local: &[(String, i64)], aliases: &Names, hidden: Hidden) -> (Vec<(String, i64)>, Vec<String>) {
    let back = reverse(aliases);
    let here: HashSet<&str> = local.iter().map(|l| l.0.as_str()).collect();
    let on = |k: &String| all.liked.get(k).is_some_and(|m| m.on);
    let mut seen = HashSet::new();
    let mut add: Vec<(String, i64)> = all
        .liked
        .iter()
        .filter(|(k, m)| m.on && !hidden(k) && !here.contains(k.as_str()) && !back.get(k.as_str()).is_some_and(|l| l.iter().any(|x| here.contains(x))))
        .map(|(k, m)| (back.get(k.as_str()).map(|l| l[0].to_string()).unwrap_or_else(|| k.clone()), m.added))
        .filter(|x| seen.insert(x.0.clone()))
        .collect();
    add.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| text_order(&a.0, &b.0)));
    let remove = local.iter().map(|l| &l.0).filter(|k| !on(k) && !aliases.get(*k).is_some_and(on)).cloned().collect();
    (add, remove)
}

// The songs a playlist should have here, in this app's own keys; None when it is right already.
pub fn list_change(l: &List, current: &[String], aliases: &Names, hidden: Hidden) -> Option<Vec<String>> {
    let want = shown(l, current, aliases, hidden);
    (want != canon(current, aliases)).then_some(want)
}

// Puts items only this device has back next to the song they were after.
fn keep_others<T: PartialEq + Clone>(want: Vec<T>, current: &[T], other: impl Fn(&T) -> bool) -> Vec<T> {
    let mut out = want;
    for (i, item) in current.iter().enumerate().filter(|x| other(x.1)) {
        let after = current[..i].iter().rev().find(|x| out.contains(x));
        let at = after.and_then(|a| out.iter().rposition(|x| x == a)).map_or(0, |n| n + 1);
        out.insert(at, item.clone());
    }
    out
}

// A song that is here under two links counts once.
fn canon(keys: &[String], aliases: &Names) -> Vec<String> {
    let here: HashSet<&String> = keys.iter().collect();
    distinct(keys.iter().map(|k| aliases.get(k).filter(|a| here.contains(a)).unwrap_or(k).clone()))
}

fn shown(l: &List, current: &[String], aliases: &Names, hidden: Hidden) -> Vec<String> {
    let back = reverse(aliases);
    let here: HashSet<&str> = current.iter().map(String::as_str).collect();
    let mine = |k: String| {
        if here.contains(k.as_str()) {
            return k;
        }
        match back.get(k.as_str()) {
            Some(l) => l.iter().find(|x| here.contains(*x)).unwrap_or(&l[0]).to_string(),
            None => k,
        }
    };
    distinct(l.ordered().into_iter().filter(|k| !hidden(k)).map(mine))
}

// This device's order in shared keys, with the songs it could not show kept in their places.
fn reorder(l: &List, keys: &[String], aliases: &Names, hidden: Hidden) -> Vec<String> {
    let back = reverse(aliases);
    let before = l.ordered();
    let here: HashSet<&str> = keys.iter().map(String::as_str).collect();
    let mut slot: HashMap<String, Vec<String>> = HashMap::new();
    for k in before.iter().filter(|k| !hidden(k)) {
        let mine = if here.contains(k.as_str()) { None } else { back.get(k.as_str()).and_then(|l| l.iter().find(|x| here.contains(*x))) };
        slot.entry(mine.map_or_else(|| k.clone(), |m| m.to_string())).or_default().push(k.clone());
    }
    let mine = distinct(canon(keys, aliases).iter().flat_map(|k| slot.get(k).cloned().unwrap_or_default()));
    keep_others(mine, &before, |k| hidden(k))
}

// Another device's days that still count: a reset forgets every day up to its own.
fn days_after(f: &File, reset_at: i64) -> Days {
    if f.reset_at >= reset_at {
        return f.days.clone();
    }
    let reset = day_of(reset_at);
    f.days.iter().filter(|d| *d.0 > reset).map(|(d, s)| (*d, s.clone())).collect()
}

// ---------- the file ----------

const FORMAT: &str = "melodix-sync";
const VERSION: i64 = 1;

// Everything in a fixed order, so the same library always gives the same text.
fn write_file(f: &File) -> String {
    let mark = |m: &Mark| vec![json!(m.on as u8), json!(m.at)];
    let songs: Map<String, Value> = f
        .library
        .songs
        .iter()
        .map(|(k, s)| {
            let mut o = json!({ "t": s.title, "a": s.artists });
            if !s.album.is_empty() {
                o["b"] = json!(s.album);
            }
            if s.ms > 0 {
                o["d"] = json!(s.ms);
            }
            if !s.cover.is_empty() {
                o["c"] = json!(s.cover);
            }
            (k.clone(), o)
        })
        .collect();
    let liked: Map<String, Value> = f.library.liked.iter().map(|(k, m)| (k.clone(), json!([m.on as u8, m.at, m.added]))).collect();
    let lists: Map<String, Value> = f
        .library
        .lists
        .iter()
        .map(|(id, l)| {
            let songs: Map<String, Value> = l.songs.iter().map(|(k, m)| (k.clone(), Value::Array(mark(m)))).collect();
            let mut o = json!({ "name": l.name, "nameAt": l.name_at, "made": l.made, "order": l.order, "orderAt": l.order_at, "songs": songs });
            if l.gone_at > 0 {
                o["gone"] = json!(l.gone as u8);
                o["goneAt"] = json!(l.gone_at);
            }
            (id.clone(), o)
        })
        .collect();
    let days: Map<String, Value> = f.days.iter().map(|(d, s)| (d.to_string(), json!(s))).collect();
    json!({
        "format": FORMAT, "v": VERSION,
        "device": { "id": f.device.id, "name": f.device.name, "kind": f.device.kind, "app": f.device.app },
        "savedAt": f.saved_at, "clearedAt": f.cleared_at, "resetAt": f.reset_at,
        "songs": songs, "liked": liked, "lists": lists, "plays": f.plays, "days": days
    })
    .to_string()
}

fn num(v: &Value) -> i64 {
    v.as_i64().or(v.as_f64().map(|n| n as i64)).unwrap_or(0)
}

fn word(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

fn each<T>(v: &Value, f: impl Fn(&Value) -> Option<T>) -> BTreeMap<String, T> {
    v.as_object().into_iter().flatten().filter_map(|(k, x)| Some((k.clone(), f(x)?))).collect()
}

fn read_mark(v: &Value) -> Option<Mark> {
    let a = v.as_array().filter(|a| a.len() >= 2)?;
    Some(Mark { on: num(&a[0]) == 1, at: num(&a[1]), added: num(a.get(2).unwrap_or(&a[1])) })
}

fn read_replica(v: &Value) -> Replica {
    let texts = |v: &Value| -> Vec<String> { v.as_array().into_iter().flatten().filter_map(|s| s.as_str()).map(str::to_string).collect() };
    let song = |o: &Value| {
        let title = word(&o["t"]);
        let artists = texts(&o["a"]).into_iter().filter(|s| !s.trim().is_empty()).collect();
        (!title.trim().is_empty()).then(|| Song { title, artists, album: word(&o["b"]), ms: num(&o["d"]).max(0), cover: word(&o["c"]) })
    };
    let list = |o: &Value| {
        o.is_object().then(|| List {
            name: o["name"].as_str().unwrap_or("Playlist").into(),
            name_at: num(&o["nameAt"]),
            made: num(&o["made"]),
            gone: num(&o["gone"]) == 1,
            gone_at: num(&o["goneAt"]),
            order: texts(&o["order"]),
            order_at: num(&o["orderAt"]),
            songs: each(&o["songs"], read_mark),
        })
    };
    Replica { songs: each(&v["songs"], song), liked: each(&v["liked"], read_mark), lists: each(&v["lists"], list) }
}

enum Unread {
    Newer,
    Broken,
}

// Entries that make no sense are left out; a file that is not one is refused.
fn read_file(text: &str) -> Result<File, Unread> {
    let v: Value = serde_json::from_str(text).map_err(|_| Unread::Broken)?;
    let d = &v["device"];
    if v["format"] != FORMAT {
        return Err(Unread::Broken);
    }
    if num(&v["v"]) > VERSION {
        return Err(Unread::Newer);
    }
    if word(&d["id"]).is_empty() {
        return Err(Unread::Broken);
    }
    let day = |v: &Value| each(v, |s| s.as_array().map(|a| (num(a.first().unwrap_or(&Value::Null)).max(0) as u64, num(a.get(1).unwrap_or(&Value::Null)).max(0))));
    Ok(File {
        device: Device { id: word(&d["id"]), name: word(&d["name"]), kind: d["kind"].as_str().unwrap_or("pc").into(), app: word(&d["app"]) },
        saved_at: num(&v["savedAt"]),
        cleared_at: num(&v["clearedAt"]),
        reset_at: num(&v["resetAt"]),
        library: read_replica(&v),
        plays: v["plays"].as_array().into_iter().flatten().filter_map(|p| Some((p[0].as_str()?.to_string(), num(&p[1]), num(&p[2])))).filter(|p| p.1 > 0).collect(),
        days: v["days"].as_object().into_iter().flatten().filter_map(|(d, s)| Some((d.parse().ok()?, day(s)))).collect(),
    })
}

// ---------- songs here and there ----------

// "yt:VIDEO", "sc:user/track", or "name:title|artist" for a song without a link of its own.
// None for files that only exist on this computer.
pub fn key_of(t: &Track) -> Option<String> {
    // Old lists have ids of other services that happen to be as long as YouTube's.
    let other = |id: &str| t.platform != "youtube" && ["cand", "dz", "it", "sp", "ym"].iter().any(|p| id.strip_prefix(p).is_some_and(|r| r.starts_with(['-', '_'])));
    if let Some(id) = t.video_id().filter(|id| !other(id)) {
        return Some(format!("yt:{id}"));
    }
    let u = url::Url::parse(&t.url).ok();
    let host = u.as_ref().and_then(|u| u.host_str()).unwrap_or("");
    if host.ends_with("youtube.com")
        && let Some(v) = u.as_ref().and_then(|u| u.query_pairs().find(|q| q.0 == "v").map(|q| q.1.into_owned())).filter(|v| v.len() == 11)
    {
        return Some(format!("yt:{v}"));
    }
    if host.ends_with("soundcloud.com") {
        let path = u.as_ref().map(|u| u.path().trim_matches('/').to_string()).unwrap_or_default();
        if path.split('/').count() == 2 {
            return Some(format!("sc:{path}"));
        }
    }
    if t.is_local() || t.platform == "local" || t.title.trim().is_empty() {
        return None;
    }
    Some(format!("name:{}|{}", t.title.trim().to_lowercase(), artist(t).to_lowercase()))
}

fn artist(t: &Track) -> &str {
    t.artist.trim().trim_end_matches(" - Topic").trim()
}

fn song_of(t: &Track) -> Song {
    let web = unproxy(&t.thumbnail);
    Song {
        title: t.title.trim().into(),
        artists: artist(t).split(", ").map(str::trim).filter(|s| !s.is_empty()).map(str::to_string).collect(),
        album: t.album.clone(),
        ms: (t.duration * 1000.0).round() as i64,
        cover: if web.starts_with("http") { web } else { String::new() },
    }
}

pub fn track_of(key: &str, s: &Song) -> Track {
    let mut t = Track { title: s.title.clone(), artist: s.artists.join(", "), album: s.album.clone(), duration: s.ms as f64 / 1000.0, thumbnail: s.cover.clone(), ..Default::default() };
    if let Some(id) = key.strip_prefix("yt:") {
        t.id = id.into();
        t.platform = "youtube".into();
        t.url = format!("https://www.youtube.com/watch?v={id}");
    } else if let Some(path) = key.strip_prefix("sc:") {
        // SoundCloud's own number is looked up when the song is played (cloud.rs).
        t.id = format!("sc-{}", path.replace('/', "~"));
        t.platform = "soundcloud".into();
        t.url = format!("https://soundcloud.com/{path}");
    } else if let Some(name) = key.strip_prefix("name:")
        && key_of(&t).as_deref() != Some(key)
    {
        // Its details have to lead back to the same key, or it would look like another song.
        let (title, artist) = name.rsplit_once('|').unwrap_or((name, ""));
        (t.title, t.artist) = (title.into(), artist.into());
    }
    t
}

fn read_library(l: &Library, joining: bool, now: i64) -> Local {
    let mut songs = BTreeMap::new();
    let mut keys = |list: &[Track]| -> Vec<String> {
        let mut out = vec![];
        for t in list {
            if let Some(k) = key_of(t) {
                songs.entry(k.clone()).or_insert_with(|| song_of(t));
                out.push(k);
            }
        }
        out
    };
    let n = l.liked.len() as i64;
    // Melodix for Windows never kept when a song was liked, only the order.
    let liked = distinct(keys(&l.liked)).into_iter().enumerate().map(|(i, k)| (k, if joining { n - i as i64 } else { now - i as i64 })).collect();
    let made = |id: &str| id.trim_start_matches("pl").split('-').next().and_then(|s| s.parse().ok()).filter(|n| *n > 1_000_000_000_000).unwrap_or(now);
    let lists = l.playlists.iter().map(|p| LocalList { id: p.id.clone(), uid: p.uid.clone(), name: p.name.clone(), made: made(&p.id), keys: keys(&p.tracks) }).collect();
    Local { songs, liked, lists }
}

// Changes only what is different.
fn show(l: &mut Library, all: &Replica, aliases: &Names) {
    let none = |_: &str| false;
    let song = |k: &String| all.songs.get(k).or_else(|| all.songs.get(aliases.get(k)?)).map(|s| track_of(k, s));
    let mark = |k: &String| all.liked.get(shared(aliases, k)).or_else(|| all.liked.get(k)).map(|m| m.added);

    let liked: Vec<(String, i64)> = l.liked.iter().filter_map(key_of).map(|k| (k, 0)).collect();
    let (add, remove) = liked_changes(all, &liked, aliases, &none);
    let remove: HashSet<String> = remove.into_iter().collect();
    l.liked.retain(|t| key_of(t).is_none_or(|k| !remove.contains(&k)));
    if !add.is_empty() {
        let mut when: Vec<Option<i64>> = l.liked.iter().map(|t| key_of(t).and_then(|k| mark(&k))).collect();
        for (k, added) in add {
            let Some(t) = song(&k) else { continue };
            let at = when.iter().position(|w| w.is_some_and(|w| w < added)).unwrap_or(when.len());
            l.liked.insert(at, t);
            when.insert(at, Some(added));
        }
    }

    l.playlists.retain(|p| p.uid.is_empty() || all.lists.get(&p.uid).is_some_and(List::alive));
    for (uid, list) in all.lists.iter().filter(|x| x.1.alive()) {
        let i = l.playlists.iter().position(|p| p.uid == *uid).unwrap_or_else(|| {
            l.playlists.push(Playlist { id: format!("pl{uid}"), uid: uid.clone(), ..Default::default() });
            l.playlists.len() - 1
        });
        let p = &mut l.playlists[i];
        p.name = list.name.clone();
        let keys: Vec<String> = p.tracks.iter().filter_map(key_of).collect();
        if let Some(want) = list_change(list, &keys, aliases, &none) {
            // Files of this computer keep their place among the others.
            let file = |t: &Track| format!("file:{}", t.path);
            let now: Vec<String> = p.tracks.iter().map(|t| key_of(t).unwrap_or_else(|| file(t))).collect();
            let order = keep_others(want, &now, |k| k.starts_with("file:"));
            let mut had: HashMap<String, Track> = p.tracks.drain(..).map(|t| (key_of(&t).unwrap_or_else(|| file(&t)), t)).collect();
            p.tracks = order.iter().filter_map(|k| had.remove(k).or_else(|| song(k))).collect();
        }
    }
}

// ---------- listening ----------

// Today's day number in this place, and the first day of its month and year.
pub fn calendar() -> (i32, i32, i32) {
    let (y, m, d, ..) = store::local_date();
    (util::day_number(y, m, d), util::day_number(y, m, 1), util::day_number(y, 1, 1))
}

fn month_start(day: i32) -> i32 {
    let (y, m, _) = util::day_date(day);
    util::day_number(y, m, 1)
}

// The day a moment falls on here.
fn day_of(ms: i64) -> i32 {
    let (y, m, d, hh, mm) = store::local_date();
    let here = util::day_number(y, m, d) as i64 * 1440 + hh as i64 * 60 + mm as i64;
    // Time zones are whole quarters of an hour.
    let zone = ((here - store::now_ms() as i64 / 60_000) as f64 / 15.0).round() as i64 * 15;
    (ms / 60_000 + zone).div_euclid(1440) as i32
}

// name key -> plays, seconds, title, artist, cover
pub type Rows = BTreeMap<String, (u64, f64, String, String, String)>;

// What the user's other devices played, added up for each Wrapped tab.
#[derive(Default)]
pub struct Away {
    pub rows: HashMap<&'static str, Rows>,
    pub year: HashMap<String, f64>,
    day: i32,
}

type OtherDays = BTreeMap<i32, Rows>;

fn add_up(others: &BTreeMap<String, OtherDays>) -> Away {
    let (today, month, year) = calendar();
    let mut out = Away { day: today, ..Default::default() };
    for (id, days) in others {
        for (day, songs) in days {
            for (k, s) in songs {
                for (p, from) in [("today", today), ("month", month), ("year", year), ("all", i32::MIN)] {
                    if *day >= from {
                        let e = out.rows.entry(p).or_default().entry(k.clone()).or_insert_with(|| (0, 0.0, s.2.clone(), s.3.clone(), s.4.clone()));
                        e.0 += s.0;
                        e.1 += s.1;
                    }
                }
                if *day >= year {
                    *out.year.entry(id.clone()).or_default() += s.1;
                }
            }
        }
    }
    out
}

fn other_days(f: &File, reset_at: i64) -> OtherDays {
    let row = |k: &String, s: &(u64, i64)| {
        let song = f.library.songs.get(k)?;
        let t = track_of(k, song);
        Some((t.key(), (s.0, s.1 as f64 / 1000.0, t.title, t.artist, t.thumbnail)))
    };
    let mut out = OtherDays::new();
    for (d, songs) in days_after(f, reset_at) {
        let rows = out.entry(d).or_default();
        for (name, r) in songs.iter().filter_map(|(k, s)| row(k, s)) {
            let e = rows.entry(name).or_insert_with(|| (0, 0.0, r.2, r.3, r.4));
            e.0 += r.0;
            e.1 += r.1;
        }
    }
    out
}

impl Library {
    // Before 3.2 only totals were kept. What they still tell about days is put there, once.
    pub fn make_days(&mut self) {
        if self.days_made {
            return;
        }
        self.days_made = true;
        let keys: HashMap<String, String> = self.history.iter().chain(&self.liked).chain(self.playlists.iter().flat_map(|p| &p.tracks)).chain(&self.downloads).filter_map(|t| Some((t.key(), key_of(t)?))).collect();
        let mut days: HashMap<&str, i32> = HashMap::new();
        for (p, b) in &self.periods {
            let n: Vec<i32> = b.id.split('-').filter_map(|s| s.parse().ok()).collect();
            if let Some(y) = n.first() {
                days.insert(p, util::day_number(*y, n.get(1).map_or(1, |m| *m as u32), n.get(2).map_or(1, |d| *d as u32)));
            }
        }
        let year = days.get("year").copied().unwrap_or(calendar().2);
        let before = month_start(year - 1);
        for (name, s) in &self.stats {
            let key = keys.get(name).cloned().unwrap_or_else(|| if s.platform == "local" { String::new() } else { format!("name:{name}") });
            // Each longer period holds the shorter ones, so each gives only what is left.
            let mut seen = (0u64, 0.0f64);
            for p in ["today", "month", "year", "all"] {
                let (n, secs) = if p == "all" { (s.count, s.seconds) } else { self.periods.get(p).and_then(|b| b.list.get(name)).map_or(seen, |r| (r.0, r.1)) };
                let left = (n.saturating_sub(seen.0), (secs - seen.1).max(0.0));
                seen = (n.max(seen.0), secs.max(seen.1));
                if left.0 > 0 || left.1 > 0.01 {
                    let day = if p == "all" { before } else { days.get(p).copied().unwrap_or(before) };
                    let e = self.days.entry(day).or_default().entry(name.clone()).or_insert_with(|| (key.clone(), 0, 0.0));
                    e.1 += left.0;
                    e.2 += left.1;
                }
            }
        }
    }

    // Counts a listen on its day; months that are over become one day, their first.
    pub fn add_day(&mut self, t: &Track, plays: u64, secs: f64) {
        let (today, month, _) = calendar();
        if !self.days.contains_key(&today) {
            let old: Vec<i32> = self.days.range(..month).map(|d| *d.0).filter(|d| *d != month_start(*d)).collect();
            for d in old {
                let songs = self.days.remove(&d).unwrap_or_default();
                let to = self.days.entry(month_start(d)).or_default();
                for (k, s) in songs {
                    let e = to.entry(k).or_insert_with(|| (s.0, 0, 0.0));
                    e.1 += s.1;
                    e.2 += s.2;
                }
            }
        }
        let e = self.days.entry(today).or_default().entry(t.key()).or_insert_with(|| (key_of(t).unwrap_or_default(), 0, 0.0));
        e.1 += plays;
        e.2 += secs;
        // The latest listens with their times, for the history on the other devices.
        if plays > 0 {
            self.heard.insert(0, Heard { track: t.clone(), at: store::now_ms() as i64, secs: 0.0 });
            self.heard.truncate(PLAYS);
        }
        if let Some(h) = self.heard.first_mut().filter(|h| h.track.same(t)) {
            h.secs += secs;
        }
    }

    // All totals again from the days (after some of them went).
    fn recount(&mut self) {
        let (today, month, year) = calendar();
        let old = std::mem::take(&mut self.stats);
        self.periods.clear();
        for (day, songs) in self.days.clone() {
            for (name, (_, plays, secs)) in songs {
                let Some(was) = old.get(&name) else { continue };
                let e = self.stats.entry(name.clone()).or_insert_with(|| PlayStat { count: 0, seconds: 0.0, ..was.clone() });
                e.count += plays;
                e.seconds += secs;
                for (p, from) in [("today", today), ("month", month), ("year", year)] {
                    if day >= from {
                        let b = self.bucket(p);
                        b.plays += plays;
                        b.seconds += secs;
                        let r = b.list.entry(name.clone()).or_insert_with(|| (0, 0.0, was.title.clone(), was.artist.clone()));
                        r.0 += plays;
                        r.1 += secs;
                        b.songs = b.list.len() as u64;
                    }
                }
            }
        }
    }

    fn own_days(&self, aliases: &Names) -> Days {
        let month = calendar().1;
        let mut out = Days::new();
        for (d, songs) in &self.days {
            let to = out.entry(if *d >= month { *d } else { month_start(*d) }).or_default();
            for (key, plays, secs) in songs.values().filter(|s| !s.0.is_empty()) {
                let e = to.entry(shared(aliases, key).clone()).or_insert((0, 0));
                e.0 += plays;
                e.1 += (secs * 1000.0).round() as i64;
            }
        }
        out.retain(|_, s| !s.is_empty());
        out
    }
}

// Other devices' listens take their place in the history by when they were heard.
// Their files have the newest first; reversed, songs of the same moment keep their order.
fn show_history(l: &mut Library, others: &[&File], knew: i64, cleared_at: i64, aliases: &Names) {
    // A song without a known time is as old as the next one down that has one.
    let times = |l: &Library| -> Vec<i64> {
        let known: HashMap<String, i64> = l.heard.iter().rev().map(|h| (h.track.key(), h.at)).collect();
        let mut last = 0;
        let mut out: Vec<i64> = l.history.iter().rev().map(|t| { last = known.get(&t.key()).copied().unwrap_or(last).max(last); last }).collect();
        out.reverse();
        out
    };
    if cleared_at > knew {
        l.heard.retain(|h| h.at > cleared_at);
        let known: HashSet<String> = l.heard.iter().map(|h| h.track.key()).collect();
        l.history.retain(|t| known.contains(&t.key()));
    }
    let back = reverse(aliases);
    let mut new: Vec<(i64, Track)> = vec![];
    for f in others {
        for (k, at, _) in f.plays.iter().rev().filter(|p| p.1 > cleared_at) {
            if let Some(s) = f.library.songs.get(k) {
                new.push((*at, track_of(back.get(k.as_str()).map_or(k, |l| l[0]), s)));
            }
        }
    }
    new.sort_by_key(|n| n.0);
    let mut when = times(l);
    for (at, t) in new {
        if let Some(i) = l.history.iter().position(|x| x.same(&t)) {
            if when[i] >= at {
                continue;
            }
            l.history.remove(i);
            when.remove(i);
        }
        let i = when.iter().position(|w| *w <= at).unwrap_or(when.len());
        l.history.insert(i, t);
        when.insert(i, at);
    }
    l.history.truncate(200);
}

// ---------- what is remembered ----------

#[derive(Clone, Serialize, Deserialize, Default, Debug, PartialEq)]
#[serde(default)]
pub struct Account {
    pub name: String,
    pub email: String,
    pub photo: String,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct Seen {
    file: String,
    md5: String,
    pub name: String,
    pub kind: String,
    pub at: i64,
}

#[derive(Clone, Serialize, Deserialize, Default, Debug)]
#[serde(default)]
pub struct State {
    device: String,
    // Not signed in without one.
    pub account: Option<Account>,
    joined: bool,
    aliases: Names,
    own_file: String,
    uploaded: String,
    pub seen: BTreeMap<String, Seen>,
    cleared_at: i64,
    reset_at: i64,
    pub last_sync: i64,
    // The invite in Wrapped was answered; it never comes back.
    pub invited: bool,
}

fn new_device() -> String {
    rand::random::<[u8; 6]>().iter().map(|b| format!("{b:02x}")).collect()
}

fn path(name: &str) -> PathBuf {
    store::sub_dir("sync").join(name)
}

// Next to the file first, so a crash never leaves half of one.
fn put(name: &str, text: &str) {
    let (f, tmp) = (path(name), path(&format!("{name}.part")));
    if let Err(e) = std::fs::write(&tmp, text).and_then(|_| std::fs::rename(&tmp, &f)) {
        log::warn!("sync {name}: {e}");
    }
}

fn kept<T: serde::de::DeserializeOwned>(name: &str) -> Option<T> {
    serde_json::from_slice(&std::fs::read(path(name)).ok()?).ok()
}

// The library after the last sync, with the number the library file got at the same time.
fn load_base(synced: i64) -> Option<Replica> {
    let f = read_file(&std::fs::read_to_string(path("library.json")).ok()?).ok()?;
    (synced > 0 && f.saved_at == synced).then_some(f.library)
}

// ---------- Google ----------

#[derive(Clone, Debug, PartialEq)]
pub enum Trouble {
    Offline,
    SignInAgain,
    DriveFull,
    NewerApp,
    NotAllowed,
    Cancelled,
    // Another device deleted the synced data.
    Gone,
    Other(String),
}

type Res<T> = Result<T, Trouble>;

fn odd(e: impl std::fmt::Display) -> Trouble {
    Trouble::Other(e.to_string())
}

struct Setup {
    base: String,
    // Test builds: a stand-in for Drive without Google (scripts/pretend_drive.py).
    pretend: bool,
}

// Google's name for this app is given when it is built (BUILD.md) and is not in the source.
const CLIENT: Option<&str> = option_env!("MELODIX_GOOGLE_ID");
const SECRET: Option<&str> = option_env!("MELODIX_GOOGLE_SECRET");
const SCOPE: &str = "https://www.googleapis.com/auth/drive.appdata";

// None: this build cannot sign in, and shows nothing about accounts.
fn setup() -> Option<&'static Setup> {
    static S: OnceLock<Option<Setup>> = OnceLock::new();
    S.get_or_init(|| {
        if cfg!(any(debug_assertions, feature = "tour"))
            && let Ok(base) = std::env::var("MELODIX_PRETEND_DRIVE")
        {
            return Some(Setup { base, pretend: true });
        }
        CLIENT.filter(|c| !c.is_empty()).map(|_| Setup { base: "https://www.googleapis.com/".into(), pretend: false })
    })
    .as_ref()
}

pub fn available() -> bool {
    setup().is_some()
}

fn auth_file() -> PathBuf {
    path("google.bin")
}

// The login is kept encrypted for this Windows user only.
fn login() -> Option<String> {
    String::from_utf8(win::unseal(&std::fs::read(auth_file()).ok()?)?).ok()
}

static ACCESS: Mutex<Option<(String, Instant)>> = Mutex::new(None);

fn ask_token(form: &[(&str, &str)]) -> Res<Value> {
    let mut form = form.to_vec();
    form.push(("client_id", CLIENT.unwrap_or("")));
    if let Some(s) = SECRET.filter(|s| !s.is_empty()) {
        form.push(("client_secret", s));
    }
    let r = net::client().post("https://oauth2.googleapis.com/token").form(&form).send().map_err(|_| Trouble::Offline)?;
    let ok = r.status().is_success();
    let j: Value = r.json().map_err(|_| Trouble::Offline)?;
    if ok {
        if let Some(t) = j["access_token"].as_str() {
            let life = j["expires_in"].as_u64().unwrap_or(3600).saturating_sub(120);
            *ACCESS.lock().unwrap() = Some((t.into(), Instant::now() + Duration::from_secs(life)));
        }
        return Ok(j);
    }
    if j["error"] == "invalid_grant" { Err(Trouble::SignInAgain) } else { Err(odd(format!("Google: {}", j["error"]))) }
}

fn token() -> Res<String> {
    if setup().is_some_and(|s| s.pretend) {
        return Ok("pretend".into());
    }
    if let Some((t, _)) = ACCESS.lock().unwrap().as_ref().filter(|a| a.1 > Instant::now()) {
        return Ok(t.clone());
    }
    let refresh = login().ok_or(Trouble::SignInAgain)?;
    let j = ask_token(&[("grant_type", "refresh_token"), ("refresh_token", &refresh)])?;
    j["access_token"].as_str().map(str::to_string).ok_or(Trouble::SignInAgain)
}

// Google's own page in the browser; the answer comes back to this computer.
fn google_page() -> Res<()> {
    if setup().is_some_and(|s| s.pretend) {
        // As long as somebody needs to press "Continue" on Google's page.
        for _ in 0..15 {
            std::thread::sleep(Duration::from_millis(100));
            if STOP.load(std::sync::atomic::Ordering::Relaxed) {
                return Err(Trouble::Cancelled);
            }
        }
        return Ok(());
    }
    let port = std::net::TcpListener::bind(("127.0.0.1", 0)).map_err(odd)?;
    let back = format!("http://127.0.0.1:{}", port.local_addr().map_err(odd)?.port());
    let verifier = util::b64url(&rand::random::<[u8; 32]>());
    let state = util::b64url(&rand::random::<[u8; 16]>());
    let u = url::Url::parse_with_params(
        "https://accounts.google.com/o/oauth2/v2/auth",
        &[
            ("response_type", "code"), ("client_id", CLIENT.unwrap_or("")), ("scope", SCOPE), ("redirect_uri", &back), ("state", &state),
            ("code_challenge_method", "S256"), ("code_challenge", &util::b64url(&util::sha256(verifier.as_bytes()))), ("prompt", "select_account"),
        ],
    )
    .map_err(odd)?;
    open::that(u.as_str()).map_err(odd)?;
    let code = imports::wait_for_code(port, "/", &state, "You are signed in. Go back to Melodix, your music is joining.", "Nothing was changed. You can close this tab.", || STOP.load(std::sync::atomic::Ordering::Relaxed));
    let code = code.map_err(odd)?.ok_or(Trouble::Cancelled)?;
    let j = ask_token(&[("grant_type", "authorization_code"), ("code", &code), ("redirect_uri", &back), ("code_verifier", &verifier)])?;
    if !j["scope"].as_str().is_some_and(|s| s.contains("drive.appdata")) {
        return Err(Trouble::NotAllowed);
    }
    let sealed = win::seal(j["refresh_token"].as_str().ok_or(Trouble::SignInAgain)?.as_bytes()).ok_or_else(|| odd("The login could not be stored safely"))?;
    std::fs::write(auth_file(), sealed).map_err(odd)
}

static STOP: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

fn call(build: impl Fn(&Client, &str) -> RequestBuilder) -> Res<Vec<u8>> {
    static C: OnceLock<Client> = OnceLock::new();
    let c = C.get_or_init(|| Client::builder().user_agent("Melodix").timeout(Duration::from_secs(90)).connect_timeout(Duration::from_secs(10)).build().unwrap_or_default());
    let base = &setup().ok_or(Trouble::SignInAgain)?.base;
    for round in 0..2 {
        let r = build(c, base).bearer_auth(token()?).send().map_err(|_| Trouble::Offline)?;
        let code = r.status().as_u16();
        let body = r.bytes().map_err(|_| Trouble::Offline)?.to_vec();
        let has = |s: &str| String::from_utf8_lossy(&body).contains(s);
        match code {
            200..=299 => return Ok(body),
            // An old key: a new one is asked for, once.
            401 if round == 0 => *ACCESS.lock().unwrap() = None,
            401 => return Err(Trouble::SignInAgain),
            403 if has("storageQuotaExceeded") => return Err(Trouble::DriveFull),
            403 if has("insufficientPermissions") || has("insufficientScopes") => return Err(Trouble::NotAllowed),
            _ => return Err(odd(format!("Google Drive answered {code}: {}", String::from_utf8_lossy(&body).chars().take(200).collect::<String>()))),
        }
    }
    Err(Trouble::SignInAgain)
}

// Anything that is not an answer is a Wi-Fi login page and the like.
fn answer(b: Vec<u8>) -> Res<Value> {
    serde_json::from_slice(&b).map_err(|_| Trouble::Offline)
}

fn who() -> Res<Account> {
    let u = answer(call(|c, b| c.get(format!("{b}drive/v3/about?fields=user(displayName,emailAddress,photoLink)")))?)?["user"].clone();
    let email = word(&u["emailAddress"]);
    let name = u["displayName"].as_str().filter(|s| !s.trim().is_empty()).unwrap_or(email.split('@').next().unwrap_or("")).to_string();
    Ok(Account { name, photo: word(&u["photoLink"]), email })
}

#[derive(Clone, Debug)]
pub struct Entry {
    id: String,
    name: String,
    md5: String,
    at: String,
}

fn entries() -> Res<Vec<Entry>> {
    let (mut out, mut page) = (vec![], String::new());
    loop {
        let j = answer(call(|c, b| {
            let mut q = vec![("spaces", "appDataFolder"), ("pageSize", "100"), ("fields", "nextPageToken,files(id,name,md5Checksum,modifiedTime)")];
            if !page.is_empty() {
                q.push(("pageToken", &page));
            }
            c.get(format!("{b}drive/v3/files")).query(&q)
        })?)?;
        out.extend(j["files"].as_array().into_iter().flatten().map(|f| Entry { id: word(&f["id"]), name: word(&f["name"]), md5: word(&f["md5Checksum"]), at: word(&f["modifiedTime"]) }));
        page = word(&j["nextPageToken"]);
        if page.is_empty() {
            return Ok(out);
        }
    }
}

fn read_text(id: &str) -> Res<String> {
    let b = call(|c, base| c.get(format!("{base}drive/v3/files/{id}?alt=media")))?;
    // Some networks unpack it on the way.
    if !b.starts_with(&[0x1f, 0x8b]) {
        return Ok(String::from_utf8_lossy(&b).into_owned());
    }
    let mut s = String::new();
    // A file that unpacks to something huge is not one of ours.
    let _ = flate2::read::GzDecoder::new(&b[..]).take(64 << 20).read_to_string(&mut s);
    Ok(s)
}

fn write_text(id: &str, name: &str, text: &str) -> Res<String> {
    let mut z = flate2::write::GzEncoder::new(vec![], flate2::Compression::default());
    let zipped = z.write_all(text.as_bytes()).and_then(|_| z.finish()).map_err(odd)?;
    let j = if id.is_empty() {
        let mark = format!("melodix{}", new_device());
        let about = json!({ "name": name, "parents": ["appDataFolder"] });
        let mut b = format!("--{mark}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{about}\r\n--{mark}\r\nContent-Type: application/gzip\r\n\r\n").into_bytes();
        b.extend_from_slice(&zipped);
        b.extend_from_slice(format!("\r\n--{mark}--\r\n").as_bytes());
        call(|c, base| c.post(format!("{base}upload/drive/v3/files?uploadType=multipart&fields=id")).header("Content-Type", format!("multipart/related; boundary={mark}")).body(b.clone()))?
    } else {
        call(|c, base| c.patch(format!("{base}upload/drive/v3/files/{id}?uploadType=media&fields=id")).header("Content-Type", "application/gzip").body(zipped.clone()))?
    };
    Some(word(&answer(j)?["id"])).filter(|s| !s.is_empty()).ok_or_else(|| odd("Google Drive gave the file no name"))
}

fn delete(id: &str) -> Res<()> {
    match call(|c, b| c.delete(format!("{b}drive/v3/files/{id}"))) {
        // Gone already is fine.
        Err(Trouble::Other(s)) if s.contains("answered 404") => Ok(()),
        r => r.map(|_| ()),
    }
}

// ---------- one sync ----------

pub struct Got {
    entries: Vec<Entry>,
    own: Option<Entry>,
    files: Vec<(Entry, File)>,
    newer: bool,
}

fn own_name(device: &str) -> String {
    format!("device-{device}.json.gz")
}

// Reads what changed in the folder; everything, and an old file of this computer, when joining.
fn fetch(s: &State, joining: bool) -> Res<Got> {
    let list: Vec<Entry> = entries()?.into_iter().filter(|e| e.name.starts_with("device-") && e.name.ends_with(".json.gz")).collect();
    let mine = own_name(&s.device);
    let own = list.iter().filter(|e| e.name == mine).max_by(|a, b| a.at.cmp(&b.at)).cloned();
    if s.joined && !s.own_file.is_empty() && own.is_none() {
        return Err(Trouble::Gone);
    }
    let (mut files, mut newer) = (vec![], false);
    for e in &list {
        let known = !joining && !e.md5.is_empty() && s.seen.values().any(|x| x.file == e.id && x.md5 == e.md5);
        if if e.name == mine { !joining || own.as_ref().is_some_and(|o| o.id != e.id) } else { known } {
            continue;
        }
        match read_file(&read_text(&e.id)?) {
            Ok(f) => files.push((e.clone(), f)),
            Err(Unread::Newer) => newer = true,
            // That device will write a good one.
            Err(Unread::Broken) => log::warn!("sync: skipped {}", e.name),
        }
    }
    Ok(Got { entries: list, own, files, newer })
}

// What the first sync brought together, for its little show.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Report {
    pub here: usize,
    pub there: usize,
    pub now: usize,
    pub lists: usize,
    pub others: Vec<String>,
}

pub enum News {
    SignedIn(Res<Account>),
    Got(Res<Box<Got>>),
    // The file's id and what was put in it.
    Put(Res<(String, String)>),
    Deleted(Res<()>),
}

const PLAYS: usize = 300;
const CHANGE_WAIT: Duration = Duration::from_secs(20);
const OFTEN: Duration = Duration::from_secs(15 * 60);

#[derive(Default)]
pub struct Cloud {
    pub state: State,
    base: Option<Replica>,
    others: BTreeMap<String, OtherDays>,
    pub away: Away,
    // Answers to an earlier question are dropped.
    n: u64,
    pub signing: bool,
    pub busy: bool,
    pub joining: bool,
    pub report: Option<Report>,
    pub trouble: Option<Trouble>,
    pub gone: bool,
    // A newer Melodix wrote one of the files; said once the rest is in.
    newer: bool,
    next: Option<Instant>,
    print: u64,
    // The latest listen the others know of.
    heard: i64,
    // Since when nothing plays.
    calm_since: Option<Instant>,
}

impl Cloud {
    pub fn load(lib: &Library) -> Cloud {
        let mut c = Cloud { state: kept("state.json").unwrap_or_default(), ..Default::default() };
        let fresh = c.state.device.is_empty();
        // Copied to another computer the login cannot be read: this is a new device then.
        let lost = c.state.account.is_some() && setup().is_some_and(|s| !s.pretend) && login().is_none();
        if fresh || lost {
            c.state = State { device: new_device(), invited: c.state.invited, ..Default::default() };
            let _ = std::fs::remove_file(auth_file());
        }
        if c.state.account.is_some() && available() {
            c.base = load_base(lib.synced);
            c.others = kept("others.json").unwrap_or_default();
            // A device whose numbers are missing is read again.
            c.state.seen.retain(|id, _| c.others.contains_key(id));
            c.away = add_up(&c.others);
            c.next = Some(Instant::now() + Duration::from_secs(4));
            c.print = print(lib);
            c.heard = last_heard(lib);
        }
        c
    }

    pub fn signed_in(&self) -> bool {
        self.state.account.is_some() && available()
    }

    fn save(&self) {
        put("state.json", &serde_json::to_string(&self.state).unwrap_or_default());
    }
}

fn last_heard(l: &Library) -> i64 {
    l.heard.first().map_or(0, |h| h.at)
}

// Changes whenever the liked songs or playlists do.
fn print(l: &Library) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    let mut songs = |l: &[Track]| {
        l.len().hash(&mut h);
        l.iter().for_each(|t| (&t.id, &t.title, &t.artist).hash(&mut h));
    };
    songs(&l.liked);
    l.playlists.iter().for_each(|p| songs(&p.tracks));
    l.playlists.iter().for_each(|p| (&p.id, &p.name).hash(&mut h));
    h.finish()
}

pub fn this_device(id: &str) -> Device {
    let name = std::env::var("COMPUTERNAME").ok().filter(|s| !s.trim().is_empty()).unwrap_or_else(|| "My PC".into());
    Device { id: id.into(), name, kind: "pc".into(), app: env!("CARGO_PKG_VERSION").into() }
}

impl Core {
    fn cloud_ask(&mut self, f: impl FnOnce() -> News + Send + 'static) {
        self.cloud.n += 1;
        let n = self.cloud.n;
        self.work(move |tx| {
            let _ = tx.send(Msg::Cloud(n, Box::new(f())));
        });
    }

    // "Continue with Google", then the first sync.
    pub fn cloud_sign_in(&mut self) {
        if self.cloud.signing || !available() {
            return;
        }
        (self.cloud.signing, self.cloud.trouble, self.cloud.gone) = (true, None, false);
        STOP.store(false, std::sync::atomic::Ordering::Relaxed);
        self.cloud_ask(|| News::SignedIn(google_page().and_then(|_| who())));
    }

    // The sheet was closed while the browser waits.
    pub fn cloud_stop(&mut self) {
        if self.cloud.signing {
            STOP.store(true, std::sync::atomic::Ordering::Relaxed);
            self.cloud.signing = false;
            self.cloud.n += 1;
            self.cloud_not_again();
        }
        self.cloud.seen();
    }

    // Signing in once more was given up: the account still needs it, and still says so.
    fn cloud_not_again(&mut self) {
        if self.cloud.signed_in() {
            self.cloud_trouble(Trouble::SignInAgain);
        }
    }

    // Leaves the account. The music stays, and Wrapped counts this computer only again.
    pub fn cloud_sign_out(&mut self) {
        let _ = std::fs::remove_file(auth_file());
        *ACCESS.lock().unwrap() = None;
        for f in ["library.json", "others.json"] {
            let _ = std::fs::remove_file(path(f));
        }
        let s = &self.cloud.state;
        let state = State { device: s.device.clone(), aliases: s.aliases.clone(), invited: s.invited, ..Default::default() };
        self.cloud = Cloud { state, n: self.cloud.n + 1, ..Default::default() };
        self.cloud.save();
        self.lib.synced = 0;
        self.touch();
    }

    // Empties the hidden folder, then signs out. No device loses music.
    pub fn cloud_delete(&mut self) {
        (self.cloud.busy, self.cloud.trouble) = (true, None);
        self.cloud_ask(|| News::Deleted(entries().and_then(|l| l.iter().try_for_each(|e| delete(&e.id)))));
    }

    pub fn cloud_sync(&mut self) {
        let c = &mut self.cloud;
        if !c.signed_in() || c.busy {
            return;
        }
        let joining = !c.state.joined || c.base.is_none();
        (c.busy, c.trouble, c.next) = (true, None, None);
        c.joining = !c.state.joined;
        let s = c.state.clone();
        self.cloud_ask(move || News::Got(fetch(&s, joining).map(Box::new)));
    }

    // Called every frame.
    pub fn cloud_tick(&mut self) {
        if !self.cloud.signed_in() {
            return;
        }
        let now = Instant::now();
        // Paused after listening: handed over soon, in case the computer is switched off.
        let calm = if self.playing { None } else { self.cloud.calm_since.or(Some(now)) };
        if calm.is_some() && self.cloud.calm_since.is_none() && last_heard(&self.lib) != self.cloud.heard {
            self.cloud.next = Some(self.cloud.next.map_or(now + Duration::from_secs(60), |t| t.min(now + Duration::from_secs(60))));
        }
        self.cloud.calm_since = calm;
        if self.cloud.next.is_some_and(|t| t <= now) {
            self.cloud_sync();
        }
        if self.cloud.away.day != calendar().0 {
            self.cloud.away = add_up(&self.cloud.others);
        }
    }

    // The library was just saved: if a list changed, the others hear of it soon.
    pub fn cloud_watch(&mut self) {
        if self.cloud.signed_in() && !self.cloud.busy {
            let p = print(&self.lib);
            if p != self.cloud.print {
                self.cloud.print = p;
                let soon = Instant::now() + CHANGE_WAIT;
                self.cloud.next = Some(self.cloud.next.map_or(soon, |t| t.min(soon)));
            }
        }
    }

    pub fn cloud_no_invite(&mut self) {
        self.cloud.state.invited = true;
        self.cloud.save();
    }

    pub fn reset_stats(&mut self) {
        self.lib.stats.clear();
        self.lib.periods.clear();
        self.lib.days.clear();
        if self.cloud.signed_in() {
            self.cloud.state.reset_at = store::now_ms() as i64;
            self.cloud.save();
            self.cloud.others.values_mut().for_each(|d| d.clear());
            self.cloud.away = add_up(&self.cloud.others);
            self.cloud.next = Some(Instant::now() + Duration::from_secs(5));
        }
        self.touch();
    }

    pub fn cloud_news(&mut self, n: u64, news: News) {
        if n != self.cloud.n {
            return;
        }
        match news {
            News::SignedIn(r) => {
                self.cloud.signing = false;
                match r {
                    Ok(a) => {
                        // The same account again carries on where it was.
                        if self.cloud.state.account.as_ref().is_none_or(|o| o.email != a.email) {
                            let s = &self.cloud.state;
                            self.cloud.state = State { device: s.device.clone(), aliases: s.aliases.clone(), ..Default::default() };
                            (self.cloud.base, self.lib.synced) = (None, 0);
                        }
                        self.cloud.state.account = Some(a);
                        self.cloud.state.invited = true;
                        self.cloud.save();
                        self.cloud_sync();
                    }
                    Err(Trouble::Cancelled) => self.cloud_not_again(),
                    Err(e) => self.cloud_trouble(e),
                }
            }
            News::Got(Ok(got)) => self.cloud_apply(*got),
            News::Got(Err(Trouble::Gone)) => {
                self.cloud_sign_out();
                self.cloud.gone = true;
                self.say(Tone::Info, "The synced data was deleted from another device, so syncing stopped here. Your music is still on this computer.");
            }
            News::Put(Ok((id, hash))) => {
                let c = &mut self.cloud;
                (c.state.own_file, c.state.uploaded) = (id, hash);
                c.state.last_sync = store::now_ms() as i64;
                c.save();
                (c.busy, c.next) = (false, Some(Instant::now() + OFTEN));
                if std::mem::take(&mut c.newer) {
                    c.trouble = Some(Trouble::NewerApp);
                }
            }
            News::Deleted(Ok(())) => self.cloud_sign_out(),
            News::Got(Err(e)) | News::Put(Err(e)) | News::Deleted(Err(e)) => self.cloud_trouble(e),
        }
    }

    fn cloud_trouble(&mut self, e: Trouble) {
        log::warn!("sync: {e:?}");
        let c = &mut self.cloud;
        // Nothing helps until the user signs in again; the rest is tried again.
        c.next = (!matches!(e, Trouble::SignInAgain | Trouble::NotAllowed)).then(|| Instant::now() + Duration::from_secs(300));
        (c.busy, c.joining, c.report, c.trouble) = (false, false, None, Some(e));
    }

    // Joins what the others have with what is here, shows it, and hands back this computer's file.
    fn cloud_apply(&mut self, got: Got) {
        let file = take_in(&mut self.cloud, &mut self.lib, &got);
        let c = &mut self.cloud;
        let old = if got.own.is_some() { c.state.uploaded.clone() } else { String::new() };
        let own = got.own.as_ref().map(|e| e.id.clone()).unwrap_or_default();
        let extra: Vec<String> = got.entries.iter().filter(|e| e.name == own_name(&c.state.device) && e.id != own).map(|e| e.id.clone()).collect();
        let base = File { device: Device { id: "this".into(), ..Default::default() }, saved_at: self.lib.synced, library: c.base.clone().unwrap_or_default(), ..Default::default() };
        let days = serde_json::to_string(&c.others).unwrap_or_default();
        c.save();
        let (copy, order) = (self.lib.clone(), store::order());
        self.touch();
        self.cloud_ask(move || {
            News::Put((|| {
                store::save(&copy, order).map_err(odd)?;
                put("others.json", &days);
                put("library.json", &write_file(&base));
                let hash = util::sha256_hex(write_file(&file).as_bytes());
                let id = if hash == old { own } else { write_text(&own, &own_name(&file.device.id), &write_file(&File { saved_at: store::now_ms() as i64, ..file.clone() }))? };
                extra.iter().try_for_each(|e| delete(e))?;
                Ok((id, hash))
            })())
        });
    }

    // This year's listening: this computer first, then the others: name, kind, last sync, seconds.
    pub fn cloud_devices(&self) -> Vec<(String, String, i64, f64)> {
        let year = calendar().2;
        let mine: f64 = self.lib.days.range(year..).flat_map(|d| d.1.values()).map(|s| s.2).sum();
        let me = this_device(&self.cloud.state.device);
        let mut out = vec![(me.name, me.kind, self.cloud.state.last_sync, mine)];
        let mut l: Vec<_> = self.cloud.state.seen.iter().map(|(id, s)| (s.name.clone(), s.kind.clone(), s.at, self.cloud.away.year.get(id).copied().unwrap_or(0.0))).collect();
        l.sort_by_key(|d| std::cmp::Reverse(d.2));
        out.extend(l);
        out
    }
}

impl Cloud {
    // The first sync's result (or a problem) was read.
    pub fn seen(&mut self) {
        (self.report, self.gone) = (None, false);
        self.joining &= self.busy;
        if self.trouble != Some(Trouble::SignInAgain) {
            self.trouble = None;
        }
    }
}

// One sync's work on this computer's library. Gives the file the others get to read.
fn take_in(c: &mut Cloud, lib: &mut Library, got: &Got) -> File {
    let now = store::now_ms() as i64;
    let first = !c.state.joined;
    let remote = got.files.iter().fold(Replica::default(), |all, f| merge(&all, &f.1.library));
    let base = c.base.take();
    let joining = first || base.is_none();
    let base = base.unwrap_or_else(|| remote.clone());

    let local = read_library(lib, joining, now);
    let mine = absorb(&base, &local, &c.state.aliases, &|_| false, joining, now, &mut new_device);
    for p in &mut lib.playlists {
        if let Some(u) = mine.uids.get(&p.id) {
            p.uid = u.clone();
        }
    }
    let all = merge(&mine.library, &remote);
    c.state.aliases = mine.aliases;
    show(lib, &all, &c.state.aliases);

    let others: Vec<&(Entry, File)> = got.files.iter().filter(|f| f.1.device.id != c.state.device).collect();
    let cleared_at = got.files.iter().map(|f| f.1.cleared_at).max().unwrap_or(0).max(c.state.cleared_at);
    let reset_at = got.files.iter().map(|f| f.1.reset_at).max().unwrap_or(0).max(c.state.reset_at);
    show_history(lib, &others.iter().map(|f| &f.1).collect::<Vec<_>>(), c.state.cleared_at, cleared_at, &c.state.aliases);

    if reset_at > c.state.reset_at {
        let day = day_of(reset_at);
        lib.days.retain(|d, _| *d > day);
        lib.recount();
        c.others.values_mut().for_each(|days| days.retain(|d, _| *d > day));
    }
    if first {
        drop_copies(lib, &others.iter().map(|f| &f.1).collect::<Vec<_>>());
    }
    (c.state.cleared_at, c.state.reset_at) = (cleared_at, reset_at);

    // A device whose file is gone from the folder no longer counts.
    let there: HashSet<&str> = got.entries.iter().map(|e| e.id.as_str()).collect();
    c.state.seen.retain(|_, s| there.contains(s.file.as_str()));
    for (e, f) in &others {
        c.state.seen.insert(f.device.id.clone(), Seen { file: e.id.clone(), md5: e.md5.clone(), name: f.device.name.clone(), kind: f.device.kind.clone(), at: f.saved_at });
        c.others.insert(f.device.id.clone(), other_days(f, reset_at));
    }
    c.others.retain(|id, _| c.state.seen.contains_key(id));
    c.away = add_up(&c.others);
    if first {
        c.report = Some(Report {
            here: local.liked.len(),
            there: remote.liked_on(),
            now: all.liked_on(),
            lists: all.lists.values().filter(|l| l.alive()).count(),
            others: others.iter().map(|f| f.1.device.kind.clone()).collect(),
        });
    }
    c.state.joined = true;
    c.newer = got.newer;
    c.heard = last_heard(lib);
    c.print = print(lib);

    // The library is saved before what it is compared with next time. If the two do not
    // belong together (a crash, an old backup), the next sync joins and removes nothing.
    lib.synced = now;
    let file = own_file(lib, &c.state, &all);
    c.base = Some(all);
    file
}

// A computer set up from another one's files starts with that one's listening. Totals that
// are the same to the millisecond are not its own, or they would count twice.
fn drop_copies(lib: &mut Library, others: &[&File]) {
    let mine = lib.own_days(&Names::new());
    let month = calendar().1;
    let mut any = false;
    for f in others {
        for (day, songs) in &f.days {
            for k in songs.iter().filter(|x| x.1.1 > 0 && mine.get(day).and_then(|d| d.get(x.0)) == Some(x.1)).map(|x| x.0) {
                any = true;
                let whole = *day < month;
                for (_, l) in lib.days.iter_mut().filter(|(d, _)| if whole { month_start(**d) == *day } else { **d == *day }) {
                    l.retain(|_, e| e.0 != *k);
                }
            }
        }
    }
    if any {
        lib.recount();
    }
}

fn own_file(lib: &Library, s: &State, all: &Replica) -> File {
    let used: HashSet<&String> = all.liked.keys().chain(all.lists.values().flat_map(|l| l.songs.keys())).collect();
    let mut songs: BTreeMap<String, Song> = all.songs.iter().filter(|x| used.contains(x.0)).map(|(k, s)| (k.clone(), s.clone())).collect();
    let mut plays = vec![];
    for h in &lib.heard {
        if let Some(k) = key_of(&h.track) {
            let k = shared(&s.aliases, &k).clone();
            songs.entry(k.clone()).or_insert_with(|| song_of(&h.track));
            plays.push((k, h.at, (h.secs * 1000.0).round() as i64));
        }
    }
    for (name, (key, ..)) in lib.days.values().flatten().filter(|x| !x.1.0.is_empty()) {
        if let Some(st) = lib.stats.get(name) {
            songs.entry(shared(&s.aliases, key).clone()).or_insert_with(|| song_of(&Track { title: st.title.clone(), artist: st.artist.clone(), thumbnail: st.thumbnail.clone(), ..Default::default() }));
        }
    }
    File {
        device: this_device(&s.device),
        saved_at: 0,
        cleared_at: s.cleared_at,
        reset_at: s.reset_at,
        library: Replica { songs, liked: all.liked.clone(), lists: all.lists.clone() },
        plays,
        days: lib.own_days(&s.aliases),
    }
}

#[cfg(test)]
mod tests;
