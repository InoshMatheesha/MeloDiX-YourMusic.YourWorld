// YouTube Music search, radio, albums, artists; iTunes charts; lyrics; song-only segments.
use crate::model::*;
use anyhow::{Result, anyhow};
use reqwest::blocking::Client;
use serde_json::{Value, json};
use std::sync::OnceLock;
use std::time::Duration;

const UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";
const SONGS: &str = "EgWKAQIIAWoMEA4QChADEAQQCRAF";
const ALBUMS: &str = "EgWKAQIYAWoMEA4QChADEAQQCRAF";
const ARTISTS: &str = "EgWKAQIgAWoMEA4QChADEAQQCRAF";

pub fn client() -> &'static Client {
    static C: OnceLock<Client> = OnceLock::new();
    C.get_or_init(|| Client::builder().user_agent(UA).timeout(Duration::from_secs(12)).connect_timeout(Duration::from_secs(7)).build().unwrap_or_default())
}

// Downloads can run long, so they only limit the wait for a connection.
pub fn slow_client() -> &'static Client {
    static C: OnceLock<Client> = OnceLock::new();
    C.get_or_init(|| Client::builder().user_agent(UA).timeout(None).connect_timeout(Duration::from_secs(10)).build().unwrap_or_default())
}

fn ytm(path: &str, mut body: Value) -> Result<Value> {
    body["context"] = json!({ "client": { "clientName": "WEB_REMIX", "clientVersion": "1.20250101.01.00", "hl": "en", "gl": "US" } });
    let r = client()
        .post(format!("https://music.youtube.com/youtubei/v1/{path}?prettyPrint=false"))
        .header("Origin", "https://music.youtube.com")
        .header("Referer", "https://music.youtube.com/")
        .json(&body)
        .send()?
        .error_for_status()?;
    Ok(r.json()?)
}

// Visits every object stored under `key`, at any depth.
fn each<'a>(v: &'a Value, key: &str, f: &mut dyn FnMut(&'a Value)) {
    match v {
        Value::Object(o) => {
            for (k, x) in o {
                if k == key { f(x) } else { each(x, key, f) }
            }
        }
        Value::Array(a) => a.iter().for_each(|x| each(x, key, f)),
        _ => {}
    }
}

fn first<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    let mut hit = None;
    each(v, key, &mut |x| {
        if hit.is_none() {
            hit = Some(x)
        }
    });
    hit
}

fn runs(v: &Value) -> String {
    v["runs"].as_array().map(|a| a.iter().filter_map(|r| r["text"].as_str()).collect::<String>()).unwrap_or_default().trim().to_string()
}

fn big_thumb(u: &str, size: u32) -> String {
    match u.rfind("=w") {
        Some(i) if u.contains("googleusercontent") || u.contains("ggpht") => format!("{}=w{size}-h{size}-l90-rj", &u[..i]),
        _ => u.to_string(),
    }
}

fn last_thumb(v: &Value) -> String {
    let mut out = String::new();
    each(v, "thumbnails", &mut |t| {
        if out.is_empty()
            && let Some(u) = t.as_array().and_then(|a| a.last()).and_then(|x| x["url"].as_str())
        {
            out = u.to_string();
        }
    });
    if out.starts_with("//") { format!("https:{out}") } else { out }
}

fn segments(v: &Value) -> Vec<String> {
    let mut out = vec![String::new()];
    for r in v["runs"].as_array().into_iter().flatten() {
        let t = r["text"].as_str().unwrap_or("");
        if t.trim() == "\u{2022}" { out.push(String::new()) } else { out.last_mut().unwrap().push_str(t) }
    }
    out.into_iter().map(|s| s.trim().to_string()).filter(|s| !s.is_empty()).collect()
}

fn strip_topic(a: &str) -> String {
    a.trim().trim_end_matches(" - Topic").trim().to_string()
}

fn list_item(r: &Value, artist: &str, cover: &str) -> Option<Track> {
    let col = |i: usize| &r["flexColumns"][i]["musicResponsiveListItemFlexColumnRenderer"]["text"];
    let id = r["playlistItemData"]["videoId"].as_str().or_else(|| first(&r["overlay"], "watchEndpoint").and_then(|w| w["videoId"].as_str()))?;
    let title = runs(col(0));
    if title.is_empty() {
        return None;
    }
    let mut seg: Vec<String> = segments(col(1)).into_iter().filter(|s| !matches!(s.to_lowercase().as_str(), "song" | "video")).collect();
    let mut dur = 0.0;
    if let Some(c) = seg.pop_if(|s| s.contains(':') && parse_clock(s) > 0.0) {
        dur = parse_clock(&c);
    }
    if dur == 0.0 {
        dur = parse_clock(&runs(&r["fixedColumns"][0]["musicResponsiveListItemFixedColumnRenderer"]["text"]));
    }
    if dur > 0.0 && dur < 30.0 {
        return None;
    }
    let mut thumb = big_thumb(&last_thumb(&r["thumbnail"]), 544);
    if thumb.is_empty() {
        thumb = if cover.is_empty() { format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg") } else { cover.to_string() };
    }
    let who = seg.first().map(|s| strip_topic(s)).filter(|s| !s.is_empty() && !s.ends_with(" plays"));
    Some(Track {
        id: id.to_string(),
        title,
        artist: who.unwrap_or_else(|| if artist.is_empty() { "Unknown Artist".into() } else { artist.into() }),
        album: seg.get(1).cloned().unwrap_or_default(),
        duration: dur,
        thumbnail: thumb,
        url: format!("https://www.youtube.com/watch?v={id}"),
        platform: "youtube".into(),
        explicit: r["badges"].to_string().contains("MUSIC_EXPLICIT_BADGE"),
        path: String::new(),
    })
}

pub fn search_songs(q: &str, limit: usize) -> Result<Vec<Track>> {
    let j = ytm("search", json!({ "query": q, "params": SONGS }))?;
    let mut out: Vec<Track> = vec![];
    each(&j, "musicResponsiveListItemRenderer", &mut |r| {
        if let Some(t) = list_item(r, "", "")
            && !out.iter().any(|x| x.id == t.id)
        {
            out.push(t)
        }
    });
    out.truncate(limit);
    Ok(out)
}

// Plain YouTube videos, for music that YouTube Music does not list.
pub fn search_videos(q: &str, limit: usize) -> Result<Vec<Track>> {
    let body = json!({ "query": q, "params": "EgIQAQ==", "context": { "client": { "clientName": "WEB", "clientVersion": "2.20250101.00.00", "hl": "en", "gl": "US" } } });
    let j: Value = client().post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false").json(&body).send()?.error_for_status()?.json()?;
    let mut out: Vec<Track> = vec![];
    each(&j, "videoRenderer", &mut |r| {
        let Some(id) = r["videoId"].as_str() else { return };
        let duration = parse_clock(r["lengthText"]["simpleText"].as_str().unwrap_or(""));
        // Live streams have no length and cannot be cached.
        if duration < 30.0 || out.iter().any(|t| t.id == id) {
            return;
        }
        let (title, artist) = crate::cloud::tidy(&runs(&r["title"]), &runs(&r["ownerText"]));
        out.push(Track { id: id.into(), title, artist, duration, thumbnail: format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg"), url: format!("https://www.youtube.com/watch?v={id}"), platform: "youtube".into(), ..Default::default() });
    });
    out.truncate(limit);
    Ok(out)
}

fn browse_id(r: &Value) -> Option<String> {
    first(&r["navigationEndpoint"], "browseId").and_then(Value::as_str).map(str::to_string)
}

pub fn search_albums(q: &str) -> Result<Vec<Album>> {
    let j = ytm("search", json!({ "query": q, "params": ALBUMS }))?;
    let mut out = vec![];
    each(&j, "musicResponsiveListItemRenderer", &mut |r| {
        let Some(id) = browse_id(r) else { return };
        let seg = segments(&r["flexColumns"][1]["musicResponsiveListItemFlexColumnRenderer"]["text"]);
        let year = seg.last().filter(|s| s.len() == 4 && s.parse::<u32>().is_ok()).cloned().unwrap_or_default();
        let mut title = runs(&r["flexColumns"][0]["musicResponsiveListItemFlexColumnRenderer"]["text"]);
        if seg.first().is_some_and(|k| k == "EP") && !title.ends_with(" EP") {
            title.push_str(" - EP");
        }
        out.push(Album { id, title, artist: seg.get(1).cloned().unwrap_or_default(), cover: big_thumb(&last_thumb(&r["thumbnail"]), 544), year, ..Default::default() });
    });
    Ok(out)
}

pub fn search_artists(q: &str) -> Result<Vec<Artist>> {
    let j = ytm("search", json!({ "query": q, "params": ARTISTS }))?;
    let mut out = vec![];
    each(&j, "musicResponsiveListItemRenderer", &mut |r| {
        let Some(id) = browse_id(r).filter(|i| i.starts_with("UC")) else { return };
        out.push(Artist {
            id,
            name: runs(&r["flexColumns"][0]["musicResponsiveListItemFlexColumnRenderer"]["text"]),
            avatar: big_thumb(&last_thumb(&r["thumbnail"]), 544),
            listeners: segments(&r["flexColumns"][1]["musicResponsiveListItemFlexColumnRenderer"]["text"]).pop().unwrap_or_default(),
            ..Default::default()
        });
    });
    Ok(out)
}

pub fn suggest(q: &str) -> Result<Vec<String>> {
    let j = ytm("music/get_search_suggestions", json!({ "input": q }))?;
    let mut out = vec![];
    each(&j, "searchSuggestionRenderer", &mut |r| out.push(runs(&r["suggestion"])));
    out.retain(|s| !s.is_empty());
    out.truncate(8);
    Ok(out)
}

pub fn album_page(a: &Album) -> Result<(Album, Vec<Track>)> {
    // iTunes albums (New releases) are matched to YouTube Music by name first.
    let mut id = a.id.clone();
    if !id.starts_with("MPRE") {
        let name = a.title.trim_end_matches(" - Single").trim_end_matches(" - EP");
        let hits = search_albums(&format!("{} {}", a.artist, name))?;
        let low = name.to_lowercase();
        let hit = hits.iter().find(|h| h.title.to_lowercase() == low).or(hits.iter().find(|h| h.title.to_lowercase().contains(&low))).or(hits.first());
        id = hit.map(|h| h.id.clone()).ok_or_else(|| anyhow!("This album was not found"))?;
    }
    let j = ytm("browse", json!({ "browseId": id }))?;
    let mut out = a.clone();
    if let Some(h) = first(&j, "musicResponsiveHeaderRenderer") {
        out.title = runs(&h["title"]);
        let who = runs(&h["straplineTextOne"]);
        if !who.is_empty() {
            out.artist = who;
        }
        if let Some(y) = segments(&h["subtitle"]).pop() {
            out.year = y;
        }
        out.cover = big_thumb(&last_thumb(&h["thumbnail"]), 544);
    }
    let mut tracks = vec![];
    if let Some(shelf) = first(&j, "musicShelfRenderer") {
        each(shelf, "musicResponsiveListItemRenderer", &mut |r| tracks.extend(list_item(r, &out.artist, &out.cover)));
    }
    for t in &mut tracks {
        t.thumbnail = out.cover.clone();
        t.album = out.title.clone();
    }
    out.track_count = tracks.len() as u32;
    Ok((out, tracks))
}

pub fn artist_page(name: &str, id: &str) -> Result<Artist> {
    let mut found = Artist { id: id.into(), name: name.into(), ..Default::default() };
    if id.is_empty() {
        let hits = search_artists(name)?;
        let low = name.to_lowercase();
        found = hits.iter().find(|a| a.name.to_lowercase() == low).or(hits.first()).cloned().ok_or_else(|| anyhow!("Artist not found"))?;
    }
    let j = ytm("browse", json!({ "browseId": found.id }))?;
    if let Some(h) = first(&j, "musicImmersiveHeaderRenderer").or_else(|| first(&j, "musicVisualHeaderRenderer")) {
        found.name = runs(&h["title"]);
        let t = last_thumb(&h["thumbnail"]);
        found.banner = match t.rfind("=w") {
            Some(i) => format!("{}=w1440-h720-p-l90-rj", &t[..i]),
            None => t,
        };
        if found.avatar.is_empty() {
            found.avatar = found.banner.clone();
        }
        let m = runs(&h["monthlyListenerCount"]);
        if !m.is_empty() {
            found.listeners = m;
        }
    }
    if let Some(s) = first(&j, "musicShelfRenderer") {
        each(s, "musicResponsiveListItemRenderer", &mut |r| found.tracks.extend(list_item(r, &found.name.clone(), "")));
    }
    if let Ok(more) = search_songs(&found.name, 20) {
        let low = found.name.to_lowercase();
        for t in more {
            if t.artist.to_lowercase().contains(&low) && !found.tracks.iter().any(|x| x.same(&t)) {
                found.tracks.push(t);
            }
        }
    }
    each(&j, "musicTwoRowItemRenderer", &mut |r| {
        let Some(id) = browse_id(r).filter(|i| i.starts_with("MPRE")) else { return };
        let seg = segments(&r["subtitle"]);
        found.albums.push(Album {
            id,
            title: runs(&r["title"]),
            artist: found.name.clone(),
            cover: big_thumb(&last_thumb(&r["thumbnailRenderer"]), 544),
            year: seg.last().cloned().unwrap_or_default(),
            ..Default::default()
        });
    });
    Ok(found)
}

// Songs known only by name (charts, local files) are matched by search.
pub fn video_id(t: &Track) -> Result<String> {
    if let Some(v) = t.video_id() {
        return Ok(v.to_string());
    }
    let hits = search_songs(&format!("{} {}", t.artist, t.title), 5)?;
    hits.into_iter().next().map(|h| h.id).ok_or_else(|| anyhow!("No playable version was found"))
}

// Bare song name: no brackets, no "feat.", no punctuation.
pub fn core_title(t: &str) -> String {
    let mut depth = 0;
    let mut s = String::new();
    for c in t.to_lowercase().chars() {
        match c {
            '(' | '[' => depth += 1,
            ')' | ']' => depth -= 1,
            _ if depth <= 0 => s.push(c),
            _ => {}
        }
    }
    let s = s.split(" feat").next().unwrap_or("").split(" ft.").next().unwrap_or("").to_string();
    s.chars().filter(|c| c.is_alphanumeric()).collect()
}

pub fn radio(seed: &Track, queued: &[Track], limit: usize) -> Result<Vec<Track>> {
    let id = video_id(seed)?;
    let j = ytm("next", json!({ "videoId": id, "playlistId": format!("RDAMVM{id}"), "isAudioOnly": true }))?;
    let mut seen: Vec<String> = queued.iter().chain([seed]).map(|t| core_title(&t.title)).filter(|c| c.chars().count() >= 3).collect();
    let mut out = vec![];
    each(&j, "playlistPanelVideoRenderer", &mut |p| {
        let Some(vid) = p["videoId"].as_str() else { return };
        let title = runs(&p["title"]);
        let core = core_title(&title);
        if title.is_empty() || vid == id || out.len() >= limit || queued.iter().any(|q| q.id == vid) || seen.contains(&core) {
            return;
        }
        if core.chars().count() >= 3 {
            seen.push(core);
        }
        let seg = segments(&p["longBylineText"]);
        out.push(Track {
            id: vid.into(),
            title,
            artist: strip_topic(seg.first().map(String::as_str).unwrap_or("Unknown artist")),
            album: seg.get(1).filter(|s| !s.ends_with("views")).cloned().unwrap_or_default(),
            duration: parse_clock(&runs(&p["lengthText"])),
            thumbnail: big_thumb(&last_thumb(&p["thumbnail"]), 544),
            url: format!("https://www.youtube.com/watch?v={vid}"),
            platform: "youtube".into(),
            ..Default::default()
        });
    });
    Ok(out)
}

fn get_json(u: &str) -> Result<Value> {
    Ok(client().get(u).send()?.error_for_status()?.json()?)
}

fn itunes_cover(e: &Value) -> String {
    let raw = e["im:image"].as_array().and_then(|a| a.last()).and_then(|i| i["label"].as_str()).unwrap_or("");
    match raw.rfind('/') {
        Some(i) if raw.contains("bb.") => format!("{}/600x600bb.jpg", &raw[..i]),
        _ => raw.to_string(),
    }
}

pub fn top_songs(region: &str, limit: usize) -> Result<Vec<Track>> {
    let j = get_json(&format!("https://itunes.apple.com/{region}/rss/topsongs/limit={limit}/json"))?;
    let label = |e: &Value, k: &str| e[k]["label"].as_str().unwrap_or("").to_string();
    Ok(j["feed"]["entry"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|e| Track {
            id: format!("it-{}", e["id"]["attributes"]["im:id"].as_str().unwrap_or("")),
            title: label(e, "im:name"),
            artist: label(e, "im:artist"),
            album: e["im:collection"]["im:name"]["label"].as_str().unwrap_or("").into(),
            thumbnail: itunes_cover(e),
            platform: "itunes".into(),
            ..Default::default()
        })
        .filter(|t| !t.title.is_empty())
        .collect())
}

fn top_albums(region: &str) -> Vec<Album> {
    let Ok(j) = get_json(&format!("https://itunes.apple.com/{region}/rss/topalbums/limit=40/json")) else { return vec![] };
    j["feed"]["entry"]
        .as_array()
        .into_iter()
        .flatten()
        .map(|e| Album {
            id: e["id"]["attributes"]["im:id"].as_str().unwrap_or("").into(),
            title: e["im:name"]["label"].as_str().unwrap_or("").into(),
            artist: e["im:artist"]["label"].as_str().unwrap_or("").into(),
            cover: itunes_cover(e),
            year: String::new(),
            track_count: e["im:itemCount"]["label"].as_str().and_then(|s| s.parse().ok()).unwrap_or(0),
            release_date: e["im:releaseDate"]["label"].as_str().unwrap_or("").into(),
        })
        .filter(|a| !a.id.is_empty() && !a.title.is_empty())
        .collect()
}

fn day_number(date: &str) -> i64 {
    let mut p = date.get(..10).unwrap_or("").split('-').map(|x| x.parse::<i64>().unwrap_or(0));
    let (y, m, d) = (p.next().unwrap_or(0), p.next().unwrap_or(0), p.next().unwrap_or(0));
    y * 365 + y / 4 + m * 30 + d
}

// Albums from the last four months, newest first, mixed across storefronts.
pub fn new_releases() -> Result<Vec<Album>> {
    let lists: Vec<Vec<Album>> = ["lk", "in", "us"].iter().map(|r| top_albums(r)).collect();
    let (y, m, d, ..) = crate::store::local_date();
    let today = day_number(&format!("{y:04}-{m:02}-{d:02}"));
    let mut seen = std::collections::HashSet::new();
    let mut out = vec![];
    for i in 0..40 {
        for l in &lists {
            if let Some(a) = l.get(i)
                && seen.insert(format!("{}|{}", a.title, a.artist).to_lowercase())
                && today - day_number(&a.release_date) <= 120
            {
                out.push(a.clone());
            }
        }
    }
    out.sort_by(|a, b| b.release_date.cmp(&a.release_date));
    out.truncate(24);
    if out.len() < 6 { Err(anyhow!("no recent albums")) } else { Ok(out) }
}


// Songs trending in Sri Lanka, from several Sinhala searches mixed together.
pub fn trending_lk() -> Result<Vec<Track>> {
    let year = crate::store::local_date().0;
    let queries = ["trending sinhala songs this week".to_string(), format!("sinhala new songs {year}"), format!("new sinhala song {year}"), format!("sinhala hit songs {year}")];
    let lists: Vec<Vec<Track>> = std::thread::scope(|s| {
        let h: Vec<_> = queries.iter().map(|q| s.spawn(move || search_songs(q, 20).unwrap_or_default())).collect();
        h.into_iter().map(|t| t.join().unwrap_or_default()).collect()
    });
    let bad = ["nonstop", "non stop", "mashup", "jukebox", "medley", "karaoke", "slowed", "reverb", "hindi", "bollywood", "telugu"];
    let mut out: Vec<Track> = vec![];
    for i in 0..20 {
        for l in &lists {
            let Some(t) = l.get(i) else { continue };
            let low = t.title.to_lowercase();
            if bad.iter().any(|b| low.contains(b)) || (t.duration > 0.0 && !(100.0..480.0).contains(&t.duration)) {
                continue;
            }
            if !out.iter().any(|o| o.same(t) || core_title(&o.title) == core_title(&t.title)) {
                out.push(t.clone());
            }
        }
    }
    if out.is_empty() { Err(anyhow!("nothing trending")) } else { Ok(out) }
}

fn lyric_words(s: &str) -> String {
    let mut depth = 0;
    let mut out = String::new();
    for c in s.chars() {
        match c {
            '(' | '[' => depth += 1,
            ')' | ']' => depth -= 1,
            _ if depth > 0 => {}
            // Vowel signs of Indic scripts are not alphanumeric but must stay.
            c if c.is_alphanumeric() || (c as u32) > 0x0900 => out.push(c),
            _ => out.push(' '),
        }
    }
    let mut t = format!(" {} ", out.to_lowercase());
    for w in [" official music video ", " official video ", " official audio ", " music video ", " lyrics ", " remastered ", " visualizer ", " feat ", " ft ", " topic ", " vevo "] {
        t = t.replace(w, " ");
    }
    t.split_whitespace().collect::<Vec<_>>().join(" ")
}

// Synced lyrics if there are any, otherwise plain text; empty means none.
pub fn lyrics(title: &str, artist: &str, duration: f64) -> Result<String> {
    let (t, a) = (lyric_words(title), lyric_words(artist));
    let get = |u: url::Url| -> Result<Option<Value>> {
        let r = client().get(u).header("User-Agent", "Melodix").send()?;
        if r.status().is_success() { Ok(Some(r.json()?)) } else { Ok(None) }
    };
    let u = url::Url::parse_with_params("https://lrclib.net/api/get", &[("track_name", &t), ("artist_name", &a)])?;
    if let Some(j) = get(u)?
        && let Some(s) = j["syncedLyrics"].as_str().filter(|s| !s.is_empty())
    {
        return Ok(s.to_string());
    }
    let u = url::Url::parse_with_params("https://lrclib.net/api/search", &[("q", format!("{a} {t}"))])?;
    let list = get(u)?.and_then(|j| j.as_array().cloned()).unwrap_or_default();
    // A version of nearly the same length keeps the timing right.
    let close = |v: &Value| duration <= 0.0 || (v["duration"].as_f64().unwrap_or(0.0) - duration).abs() < 12.0;
    let text = |v: &Value, k: &str| v[k].as_str().filter(|s| !s.is_empty()).map(str::to_string);
    let synced = list.iter().filter(|v| close(v)).find_map(|v| text(v, "syncedLyrics")).or_else(|| list.iter().find_map(|v| text(v, "syncedLyrics")));
    Ok(synced.or_else(|| list.iter().find_map(|v| text(v, "plainLyrics"))).unwrap_or_default())
}

pub fn translate(lines: &[String], to: &str) -> Result<Vec<String>> {
    translate_from("auto", lines, to)
}

pub fn translate_from(from: &str, lines: &[String], to: &str) -> Result<Vec<String>> {
    let mut out = vec![];
    // Short pieces keep the address within limits.
    for part in lines.chunks(25) {
        let text = part.join("\n");
        let ask = |c: &str| -> Result<Vec<String>> {
            let u = url::Url::parse_with_params("https://translate.googleapis.com/translate_a/single", &[("client", c), ("sl", from), ("tl", to), ("dt", "t"), ("q", &text)])?;
            let j: Value = client().get(u).send()?.error_for_status()?.json()?;
            let all: String = j[0].as_array().into_iter().flatten().filter_map(|x| x[0].as_str()).collect();
            Ok(all.split('\n').map(|s| s.trim().to_string()).collect())
        };
        let mut got = ask("dict-chrome-ex").or_else(|_| ask("gtx"))?;
        got.resize(part.len(), String::new());
        out.extend(got);
    }
    Ok(out)
}

// Non-music parts of a video; only a short hash prefix leaves the computer.
pub fn skip_segments(id: &str) -> Vec<(f64, f64)> {
    let prefix = &crate::util::sha256_hex(id.as_bytes())[..4];
    let Ok(u) = url::Url::parse_with_params(&format!("https://sponsor.ajay.app/api/skipSegments/{prefix}"), &[("categories", "[\"music_offtopic\"]"), ("actionTypes", "[\"skip\"]")]) else {
        return vec![];
    };
    let Ok(j) = client().get(u).send().and_then(|r| r.error_for_status()).and_then(|r| r.json::<Value>()) else { return vec![] };
    let mut raw: Vec<(f64, f64)> = j
        .as_array()
        .into_iter()
        .flatten()
        .filter(|v| v["videoID"] == id)
        .flat_map(|v| v["segments"].as_array().cloned().unwrap_or_default())
        .filter(|s| s["votes"].as_i64().unwrap_or(0) > -2)
        .filter_map(|s| Some((s["segment"][0].as_f64()?, s["segment"][1].as_f64()?)))
        .filter(|(a, b)| b - a >= 1.0)
        .collect();
    raw.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut out: Vec<(f64, f64)> = vec![];
    for s in raw {
        match out.last_mut() {
            Some(l) if s.0 <= l.1 + 0.5 => l.1 = l.1.max(s.1),
            _ => out.push(s),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn core_title_drops_versions() {
        assert_eq!(core_title("Blinding Lights (Remix) [Live]"), "blindinglights");
        assert_eq!(core_title("Starboy feat. Daft Punk"), "starboy");
    }
    // Live checks: cargo test net -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_endpoints() {
        let s = search_songs("tame impala let it happen", 10).unwrap();
        println!("songs {} {:?}", s.len(), s[0]);
        println!("videos {:?}", search_videos("tame impala live", 10).unwrap()[0]);
        println!("albums {:?}", search_albums("tame impala").unwrap()[0]);
        let ar = artist_page("Tame Impala", "").unwrap();
        println!("artist {} {} tracks {} albums {} banner {}", ar.name, ar.listeners, ar.tracks.len(), ar.albums.len(), ar.banner);
        let (a, t) = album_page(&ar.albums[0]).unwrap();
        println!("album {a:?} {} {:?}", t.len(), t.first());
        println!("radio {}", radio(&s[0], &[], 25).unwrap().len());
        println!("suggest {:?}", suggest("tame").unwrap());
        println!("top {:?}", top_songs("in", 5).unwrap()[0]);
        println!("new {}", new_releases().unwrap().len());
        println!("trend {}", trending_lk().unwrap().len());
        println!("lyr {}", lyrics("Blinding Lights", "The Weeknd", 200.0).unwrap().len());
        println!("tr {:?}", translate(&["Hello".into(), "Good night".into()], "si").unwrap());
        println!("skip {:?}", skip_segments("sOnqjkJTMaA"));
    }
}
