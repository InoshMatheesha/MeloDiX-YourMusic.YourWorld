// Brings playlists over from other services, by link, by export file or through a Spotify login.
use crate::cloud::{between, tidy};
use crate::model::*;
use crate::{cloud, net, store, stream, util};
use anyhow::{Context, Result, anyhow, bail};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Write};
use std::path::PathBuf;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Service {
    Spotify,
    YouTube,
    YtMusic,
    SoundCloud,
    Apple,
    Yandex,
}

impl Service {
    pub fn name(self) -> &'static str {
        match self {
            Service::Spotify => "Spotify",
            Service::YouTube => "YouTube",
            Service::YtMusic => "YouTube Music",
            Service::SoundCloud => "SoundCloud",
            Service::Apple => "Apple Music",
            Service::Yandex => "Yandex Music",
        }
    }
}

// A list ready to be added: its name and songs.
pub type Found = (String, Vec<Track>);

// Which service a pasted link comes from, for the one import box that takes any link.
pub fn detect(link: &str) -> Option<Service> {
    let link = link.trim();
    if link.starts_with("spotify:") {
        return Some(Service::Spotify);
    }
    let full = if link.contains("://") { link.to_string() } else { format!("https://{link}") };
    let host = url::Url::parse(&full).ok()?.host_str()?.to_lowercase();
    let on = |h: &str| host == h || host.ends_with(&format!(".{h}"));
    Some(if on("spotify.com") || on("spotify.link") {
        Service::Spotify
    } else if on("music.youtube.com") {
        Service::YtMusic
    } else if on("youtube.com") || on("youtu.be") {
        Service::YouTube
    } else if on("soundcloud.com") || host == "soundcloud.app.goo.gl" {
        Service::SoundCloud
    } else if on("apple.com") {
        Service::Apple
    } else if host.starts_with("music.yandex.") {
        Service::Yandex
    } else {
        return None;
    })
}

pub fn by_link(s: Service, link: &str) -> Result<Found> {
    let link = link.trim();
    if link.is_empty() {
        bail!("Paste a link first");
    }
    let full = if link.contains("://") || link.starts_with("spotify:") { link.to_string() } else { format!("https://{link}") };
    let host = url::Url::parse(&full).ok().and_then(|u| u.host_str().map(str::to_lowercase)).unwrap_or_default();
    let on = |h: &str| host == h || host.ends_with(&format!(".{h}"));
    let (name, list) = match s {
        Service::Spotify if on("spotify.com") || on("spotify.link") || full.starts_with("spotify:") => spotify(&full)?,
        Service::YouTube | Service::YtMusic if on("youtube.com") || on("youtu.be") => youtube(&full)?,
        Service::SoundCloud if on("soundcloud.com") || host == "soundcloud.app.goo.gl" => cloud::import(&full)?,
        Service::Apple if on("apple.com") => apple(&full)?,
        Service::Yandex if host.starts_with("music.yandex.") => yandex(&full)?,
        _ => bail!("This is not a {} link", s.name()),
    };
    let list = unique(list);
    if list.is_empty() {
        bail!("No songs were found at this link");
    }
    Ok((if name.trim().is_empty() { format!("{} playlist", s.name()) } else { name.trim().into() }, list))
}

fn unique(l: Vec<Track>) -> Vec<Track> {
    let mut seen = HashSet::new();
    l.into_iter().filter(|t| !t.title.is_empty() && seen.insert(t.key())).collect()
}

// Songs of other services are known by name; the player finds them when they are played.
fn named(from: &str, title: &str, artist: &str, album: &str, secs: f64, cover: &str) -> Track {
    let mut t = Track { title: title.trim().into(), artist: artist.trim().into(), album: album.trim().into(), duration: secs.round(), thumbnail: cover.into(), platform: from.into(), ..Default::default() };
    t.id = format!("{from}-{}", &util::sha1_hex(t.key().as_bytes())[..16]);
    t
}

fn s(v: &Value) -> &str {
    v.as_str().unwrap_or("")
}

fn names(v: &Value) -> String {
    v.as_array().into_iter().flatten().filter_map(|a| a["name"].as_str().or(a["profile"]["name"].as_str())).collect::<Vec<_>>().join(", ")
}

// ---------- Spotify ----------

fn spotify_id(link: &str) -> Result<(String, String)> {
    let mut link = link.to_string();
    if link.contains("spotify.link") {
        link = net::client().get(&link).send()?.url().to_string();
    }
    let parts: Vec<&str> = link.split(['/', ':', '?', '#']).collect();
    for k in ["playlist", "album", "track"] {
        if let Some(i) = parts.iter().position(|p| *p == k)
            && let Some(id) = parts.get(i + 1).filter(|x| x.len() == 22 && x.bytes().all(|b| b.is_ascii_alphanumeric()))
        {
            return Ok((k.into(), id.to_string()));
        }
    }
    bail!("This is not a Spotify playlist link")
}

fn spotify(link: &str) -> Result<Found> {
    let (kind, id) = spotify_id(link)?;
    // A connected account sees private and long lists too.
    if kind == "playlist"
        && let Ok(token) = token()
        && let Ok(f) = api_playlist(&token, &id)
        && !f.1.is_empty()
    {
        return Ok(f);
    }
    let r = net::client().get(format!("https://open.spotify.com/embed/{kind}/{id}")).header("Accept-Language", "en-US,en;q=0.9").send()?;
    match r.status().as_u16() {
        404 => bail!("This playlist was not found"),
        403 | 429 => bail!("Spotify is busy right now. Try again in a minute."),
        _ => {}
    }
    let page = r.error_for_status()?.text()?;
    let data = page.split_once("id=\"__NEXT_DATA__\"").and_then(|x| between(x.1, ">", "</script>")).ok_or_else(|| anyhow!("Spotify changed its page. Use Export files instead."))?;
    let j: Value = serde_json::from_str(data)?;
    let props = &j["props"]["pageProps"];
    if props["status"] == 404 {
        bail!("This playlist was not found, or it is private");
    }
    let state = &props["state"];
    let e = &state["data"]["entity"];
    let name = e["name"].as_str().or(e["title"].as_str()).unwrap_or("Spotify playlist").to_string();
    if kind == "playlist"
        && let Some(t) = state["settings"]["session"]["accessToken"].as_str()
    {
        match pathfinder(t, &id) {
            Ok(l) if !l.is_empty() => return Ok((name, l)),
            Ok(_) => {}
            Err(e) => log::warn!("spotify pages: {e:#}"),
        }
    }
    let mut cover = String::new();
    let pics = e["coverArt"]["sources"].as_array().or(e["visualIdentity"]["image"].as_array());
    if kind != "playlist"
        && let Some(u) = pics.and_then(|a| a.last()).and_then(|x| x["url"].as_str())
    {
        cover = u.into();
    }
    let secs = |v: &Value| v["duration"].as_f64().unwrap_or(0.0) / 1000.0;
    let mut l: Vec<Track> = e["trackList"].as_array().into_iter().flatten().map(|t| named("spotify", s(&t["title"]), &s(&t["subtitle"]).replace('\u{a0}', " "), "", secs(t), &cover)).collect();
    if l.is_empty() && kind == "track" {
        l.push(named("spotify", &name, &names(&e["artists"]), "", secs(e), &cover));
    }
    // The public page stops at 100 songs.
    if kind == "playlist" && l.len() >= 100 {
        bail!("Spotify only shows the first 100 songs of this playlist. Log in or use Export files to get all of it.");
    }
    Ok((name, l))
}

// The same question the Spotify web player asks, page by page.
fn pathfinder(token: &str, id: &str) -> Result<Vec<Track>> {
    const HASH: &str = "8964e8eafb21aa992a7d951d256d83285c04be2105d209262901de70cb97584a";
    let mut out = vec![];
    let mut at = 0;
    for _ in 0..100 {
        let body = json!({
            "variables": { "uri": format!("spotify:playlist:{id}"), "offset": at, "limit": 100, "enableWatchFeedEntrypoint": true },
            "operationName": "fetchPlaylist",
            "extensions": { "persistedQuery": { "version": 1, "sha256Hash": HASH } }
        });
        let j: Value = net::client().post("https://api-partner.spotify.com/pathfinder/v1/query").bearer_auth(token).header("Referer", "https://open.spotify.com/").json(&body).send()?.error_for_status()?.json()?;
        let c = &j["data"]["playlistV2"]["content"];
        let items = c["items"].as_array().ok_or_else(|| anyhow!("Spotify sent no songs"))?;
        for i in items {
            let t = &i["itemV2"]["data"];
            let album = &t["albumOfTrack"];
            let who = match names(&t["artists"]["items"]) {
                w if w.is_empty() => names(&album["artists"]["items"]),
                w => w,
            };
            let ms = t["trackDuration"]["totalMilliseconds"].as_f64().or(t["duration"]["totalMilliseconds"].as_f64()).unwrap_or(0.0);
            let pic = album["coverArt"]["sources"].as_array().and_then(|a| a.iter().max_by_key(|x| x["width"].as_u64().unwrap_or(0))).map(|x| s(&x["url"])).unwrap_or("");
            out.push(named("spotify", s(&t["name"]), &who, s(&album["name"]), ms / 1000.0, pic));
        }
        at += items.len();
        let total = c["totalCount"].as_u64().unwrap_or(0) as usize;
        if at >= total {
            return Ok(out);
        }
        if items.is_empty() {
            bail!("Spotify sent {at} of {total} songs");
        }
    }
    Ok(out)
}

// ---------- Spotify account ----------

const SCOPES: &str = "user-library-read playlist-read-private playlist-read-collaborative";
const PORT: u16 = 38472;

pub fn redirect() -> String {
    format!("http://127.0.0.1:{PORT}/api/spotify-callback")
}

fn auth_file() -> PathBuf {
    store::data_dir().join("spotify.bin")
}

// The login is kept encrypted for this Windows user only.
fn load_auth() -> Option<(String, String)> {
    let j: Value = serde_json::from_slice(&crate::win::unseal(&std::fs::read(auth_file()).ok()?)?).ok()?;
    Some((j["client"].as_str()?.into(), j["refresh"].as_str()?.into()))
}

fn save_auth(client: &str, refresh: &str) -> Result<()> {
    let b = crate::win::seal(json!({ "client": client, "refresh": refresh }).to_string().as_bytes()).ok_or_else(|| anyhow!("The login could not be stored safely"))?;
    Ok(std::fs::write(auth_file(), b)?)
}

pub fn connected() -> bool {
    auth_file().exists()
}

pub fn log_out() {
    let _ = std::fs::remove_file(auth_file());
}

fn ask_token(form: &[(&str, &str)]) -> Result<Value> {
    let r = net::client().post("https://accounts.spotify.com/api/token").form(form).send()?;
    let ok = r.status().is_success();
    let j: Value = r.json()?;
    if ok {
        return Ok(j);
    }
    if j["error"] == "invalid_grant" {
        log_out();
        bail!("The Spotify login has expired. Log in again.");
    }
    bail!("Spotify refused the login: {}", j["error_description"].as_str().or(j["error"].as_str()).unwrap_or("unknown reason"))
}

fn token() -> Result<String> {
    let (client, refresh) = load_auth().ok_or_else(|| anyhow!("Not connected to Spotify"))?;
    let j = ask_token(&[("grant_type", "refresh_token"), ("refresh_token", &refresh), ("client_id", &client)])?;
    if let Some(r) = j["refresh_token"].as_str() {
        save_auth(&client, r)?;
    }
    j["access_token"].as_str().map(str::to_string).ok_or_else(|| anyhow!("Spotify sent no access key"))
}

// Opens the browser and waits for Spotify to send the answer back to this computer.
pub fn log_in(client: &str) -> Result<()> {
    let client = client.trim();
    if client.len() != 32 || !client.bytes().all(|b| b.is_ascii_hexdigit()) {
        bail!("The Client ID has 32 letters and digits");
    }
    let port = std::net::TcpListener::bind(("127.0.0.1", PORT)).context("The login port is in use. Close other Melodix windows and try again.")?;
    let verifier = util::b64url(&rand::random::<[u8; 32]>());
    let state = util::b64url(&rand::random::<[u8; 16]>());
    let back = redirect();
    let u = url::Url::parse_with_params(
        "https://accounts.spotify.com/authorize",
        &[("response_type", "code"), ("client_id", client), ("scope", SCOPES), ("redirect_uri", &back), ("state", &state), ("code_challenge_method", "S256"), ("code_challenge", &util::b64url(&util::sha256(verifier.as_bytes())))],
    )?;
    open::that(u.as_str())?;
    let code = wait_for_code(port, "/api/spotify-callback", &state, "Melodix is connected to Spotify. You can close this tab.", "The Spotify login was cancelled. You can close this tab.", || false)?;
    let code = code.ok_or_else(|| anyhow!("The Spotify login was cancelled"))?;
    let j = ask_token(&[("grant_type", "authorization_code"), ("code", &code), ("redirect_uri", &back), ("client_id", client), ("code_verifier", &verifier)])?;
    save_auth(client, j["refresh_token"].as_str().ok_or_else(|| anyhow!("Spotify sent no login"))?)
}

// Waits for the browser to bring a login's answer back to this computer. None: the user said no.
pub fn wait_for_code(port: std::net::TcpListener, page: &str, state: &str, good: &str, bad: &str, stop: impl Fn() -> bool) -> Result<Option<String>> {
    port.set_nonblocking(true)?;
    let end = Instant::now() + Duration::from_secs(180);
    while Instant::now() < end && !stop() {
        let Ok((mut c, _)) = port.accept() else {
            std::thread::sleep(Duration::from_millis(150));
            continue;
        };
        c.set_nonblocking(false)?;
        c.set_read_timeout(Some(Duration::from_secs(5)))?;
        let mut buf = [0u8; 8192];
        let n = c.read(&mut buf).unwrap_or(0);
        let head = String::from_utf8_lossy(&buf[..n]);
        let path = head.split_whitespace().nth(1).unwrap_or("");
        let Ok(q) = url::Url::parse(&format!("http://127.0.0.1{path}")) else { continue };
        let get = |k: &str| q.query_pairs().find(|x| x.0 == k).map(|x| x.1.into_owned());
        let mine = q.path() == page && get("state").as_deref() == Some(state);
        let code = mine.then(|| get("code"));
        let text = match &code {
            Some(Some(_)) => good,
            Some(None) => bad,
            None => "Nothing to see here.",
        };
        let page = format!("<!DOCTYPE html><html><body style=\"font-family:sans-serif;background:#0f1014;color:#eee;display:grid;place-items:center;height:100vh\"><p>{text}</p></body></html>");
        let _ = write!(c, "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{page}", page.len());
        if let Some(code) = code {
            return Ok(code);
        }
    }
    if stop() {
        return Ok(None);
    }
    bail!("The browser did not answer. Try again.")
}

fn api(token: &str, u: &str) -> Result<Value> {
    for _ in 0..3 {
        let r = net::client().get(u).bearer_auth(token).send()?;
        if r.status().as_u16() == 429 {
            let wait = r.headers().get("retry-after").and_then(|v| v.to_str().ok()).and_then(|v| v.parse::<u64>().ok()).unwrap_or(2);
            if wait > 30 {
                break;
            }
            std::thread::sleep(Duration::from_secs(wait.max(1)));
            continue;
        }
        return Ok(r.error_for_status()?.json()?);
    }
    bail!("Spotify is busy right now. Try again in a minute.")
}

fn api_track(i: &Value) -> Option<Track> {
    let t = [&i["track"], &i["item"], i].into_iter().find(|x| x["name"].is_string())?;
    let pic = t["album"]["images"][0]["url"].as_str().unwrap_or("");
    Some(named("spotify", s(&t["name"]), &names(&t["artists"]), s(&t["album"]["name"]), t["duration_ms"].as_f64().unwrap_or(0.0) / 1000.0, pic))
}

fn api_pages(token: &str, first: Value) -> Result<Vec<Value>> {
    let (mut out, mut page) = (vec![], first);
    for _ in 0..200 {
        out.extend(page["items"].as_array().cloned().unwrap_or_default());
        match page["next"].as_str() {
            Some(n) if n.starts_with("https://api.spotify.com/") => page = api(token, n)?,
            _ => break,
        }
    }
    Ok(out)
}

fn api_playlist(token: &str, id: &str) -> Result<Found> {
    let j = api(token, &format!("https://api.spotify.com/v1/playlists/{id}"))?;
    let first = if j["items"]["items"].is_array() { j["items"].clone() } else { j["tracks"].clone() };
    Ok((s(&j["name"]).into(), api_pages(token, first)?.iter().filter_map(api_track).collect()))
}

// Everything the account holds: liked songs and playlists.
pub fn account(liked: bool, lists: bool) -> Result<Vec<Found>> {
    let token = token()?;
    let mut out = vec![];
    if liked {
        let first = api(&token, "https://api.spotify.com/v1/me/tracks?limit=50")?;
        out.push(("Liked Songs".to_string(), api_pages(&token, first)?.iter().filter_map(api_track).collect::<Vec<_>>()));
    }
    if lists {
        let first = api(&token, "https://api.spotify.com/v1/me/playlists?limit=50")?;
        for p in api_pages(&token, first)? {
            // Lists of other people may be closed to apps; those are passed over.
            match api_playlist(&token, s(&p["id"])) {
                Ok(f) => out.push(f),
                Err(e) => log::warn!("spotify list: {e:#}"),
            }
        }
    }
    finish(out)
}

fn finish(l: Vec<Found>) -> Result<Vec<Found>> {
    let l: Vec<Found> = l.into_iter().map(|(n, t)| (n, unique(t))).filter(|f| !f.1.is_empty()).collect();
    if l.is_empty() { Err(anyhow!("No songs were found")) } else { Ok(l) }
}

// ---------- export files ----------

pub fn files(paths: &[PathBuf], from: &str, liked: bool, lists: bool) -> Result<Vec<Found>> {
    if paths.is_empty() {
        bail!("Choose a file first");
    }
    let mut out: Vec<Found> = vec![];
    for p in paths {
        let name = p.file_stem().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        let text = decode(&std::fs::read(p)?);
        let ext = p.extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default();
        match ext.as_str() {
            "json" => {
                let j: Value = serde_json::from_str(&text).with_context(|| format!("{name} is not a valid export file"))?;
                out.extend(from_json(&j, &name, from, liked, lists));
            }
            "xml" => out.extend(from_plist(&text, from, liked, lists)),
            "m3u" | "m3u8" => out.push((name, from_m3u(&text, from))),
            _ => out.push((name, from_table(&text, from))),
        }
    }
    finish(out)
}

// iTunes writes its text exports as UTF-16.
fn decode(b: &[u8]) -> String {
    let wide = |t: &[u8], f: fn([u8; 2]) -> u16| String::from_utf16_lossy(&t.as_chunks::<2>().0.iter().map(|c| f(*c)).collect::<Vec<_>>());
    match b {
        [0xFF, 0xFE, t @ ..] => wide(t, u16::from_le_bytes),
        [0xFE, 0xFF, t @ ..] => wide(t, u16::from_be_bytes),
        _ => String::from_utf8_lossy(b).trim_start_matches('\u{feff}').to_string(),
    }
}

fn from_json(j: &Value, file: &str, from: &str, liked: bool, lists: bool) -> Vec<Found> {
    let mut out = vec![];
    let song = |t: &Value| {
        let x = if t["track"].is_object() { &t["track"] } else { t };
        let pick = |keys: &[&str]| keys.iter().filter_map(|k| x[*k].as_str()).find(|v| !v.is_empty()).unwrap_or("").to_string();
        let title = pick(&["trackName", "track", "title", "name"]);
        let who = match pick(&["artistName", "artist"]) {
            w if w.is_empty() => names(&x["artists"]),
            w => w,
        };
        (!title.is_empty()).then(|| named(from, &title, &who, &pick(&["albumName", "album"]), x["duration"].as_f64().unwrap_or(0.0), ""))
    };
    // Playlist1.json
    if lists {
        for p in j["playlists"].as_array().into_iter().flatten() {
            let items = p["items"].as_array().or(p["tracks"].as_array());
            out.push((p["name"].as_str().unwrap_or(file).to_string(), items.into_iter().flatten().filter_map(song).collect()));
        }
    }
    // YourLibrary.json
    if liked && j["tracks"].is_array() && !j["playlists"].is_array() {
        out.push(("Liked Songs".into(), j["tracks"].as_array().into_iter().flatten().filter_map(song).collect()));
    }
    if let Some(a) = j.as_array() {
        out.push((file.into(), a.iter().filter_map(song).collect()));
    }
    out
}

// Rows of a table, with quotes and doubled quotes.
fn cells(text: &str, sep: char) -> Vec<Vec<String>> {
    let (mut rows, mut row, mut cell, mut quoted) = (vec![], vec![], String::new(), false);
    let mut it = text.chars().peekable();
    while let Some(c) = it.next() {
        match c {
            '"' if quoted && it.peek() == Some(&'"') => {
                cell.push('"');
                it.next();
            }
            '"' if quoted || cell.is_empty() => quoted = !quoted,
            '\r' | '\n' if !quoted => {
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            c if c == sep && !quoted => row.push(std::mem::take(&mut cell)),
            c => cell.push(c),
        }
    }
    row.push(cell);
    rows.push(row);
    rows.retain(|r| r.iter().any(|x| !x.trim().is_empty()));
    rows
}

// CSV from Exportify, TuneMyMusic and the like, or the text export of iTunes.
fn from_table(text: &str, from: &str) -> Vec<Track> {
    let first = text.lines().next().unwrap_or("");
    let sep = if first.contains('\t') { '\t' } else if first.matches(';').count() > first.matches(',').count() { ';' } else { ',' };
    let rows = cells(text, sep);
    let Some(head) = rows.first().map(|r| r.iter().map(|c| c.trim().to_lowercase()).collect::<Vec<_>>()) else { return vec![] };
    let col = |names: &[&str]| names.iter().find_map(|n| head.iter().position(|h| h == n));
    let Some(title) = col(&["track name", "title", "name", "track", "song", "song name"]) else {
        // Plain lines of "Artist - Title".
        return text.lines().filter_map(|l| l.split_once(" - ")).map(|(a, t)| named(from, t, a, "", 0.0, "")).collect();
    };
    let artist = col(&["artist name(s)", "artist name", "artist names", "artist", "artists"]);
    let album = col(&["album name", "album"]);
    let ms = col(&["track duration (ms)", "duration (ms)", "duration_ms"]);
    let secs = col(&["time", "total time", "duration"]);
    rows[1..]
        .iter()
        .filter_map(|r| {
            let get = |c: Option<usize>| c.and_then(|c| r.get(c)).map(|v| v.trim()).unwrap_or("");
            let t = get(Some(title));
            let d = if ms.is_some() { get(ms).parse::<f64>().unwrap_or(0.0) / 1000.0 } else { parse_clock(get(secs)) };
            (!t.is_empty()).then(|| named(from, t, get(artist), get(album), d, ""))
        })
        .collect()
}

fn from_m3u(text: &str, from: &str) -> Vec<Track> {
    text.lines()
        .filter_map(|l| l.strip_prefix("#EXTINF:")?.split_once(','))
        .map(|(d, n)| {
            let (t, a) = tidy(n, "");
            named(from, &t, &a, "", d.split(' ').next().unwrap_or("").parse::<f64>().unwrap_or(0.0).max(0.0), "")
        })
        .collect()
}

fn unescape(s: &str) -> String {
    let mut out = String::new();
    let mut rest = s;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        rest = &rest[i..];
        let Some(j) = rest.find(';').filter(|j| *j < 10) else {
            out.push('&');
            rest = &rest[1..];
            continue;
        };
        let code = &rest[1..j];
        let num = code.strip_prefix("#x").and_then(|h| u32::from_str_radix(h, 16).ok()).or_else(|| code.strip_prefix('#').and_then(|d| d.parse().ok())).and_then(char::from_u32);
        match (code, num) {
            (_, Some(c)) => out.push(c),
            ("amp", _) => out.push('&'),
            ("lt", _) => out.push('<'),
            ("gt", _) => out.push('>'),
            ("quot", _) => out.push('"'),
            ("apos", _) => out.push('\''),
            _ => out.push_str(&rest[..=j]),
        }
        rest = &rest[j + 1..];
    }
    out + rest
}

// The library file of iTunes and Apple Music.
fn from_plist(text: &str, from: &str, liked: bool, lists: bool) -> Vec<Found> {
    let val = |d: &str, k: &str| -> String {
        let Some((_, r)) = d.split_once(&format!("<key>{k}</key>")) else { return String::new() };
        let r = r.trim_start();
        if r.starts_with("<true/>") {
            return "true".into();
        }
        r.split_once('>').map(|x| unescape(x.1.split('<').next().unwrap_or(""))).unwrap_or_default()
    };
    let (songs, playlists) = text.split_once("<key>Playlists</key>").unwrap_or((text, ""));
    let (mut by_id, mut order, mut loved) = (HashMap::new(), vec![], vec![]);
    for d in songs.split("<dict>").skip(1) {
        let (id, name) = (val(d, "Track ID"), val(d, "Name"));
        if id.is_empty() || name.is_empty() {
            continue;
        }
        let t = named(from, &name, &val(d, "Artist"), &val(d, "Album"), val(d, "Total Time").parse::<f64>().unwrap_or(0.0) / 1000.0, "");
        if val(d, "Loved") == "true" || val(d, "Favorited") == "true" {
            loved.push(t.clone());
        }
        order.push(t.clone());
        by_id.insert(id, t);
    }
    let mut out = vec![];
    if liked {
        out.push(("Favorite Songs".to_string(), loved));
    }
    if lists {
        // Each playlist ends with the array of its songs.
        for p in playlists.split("</array>").filter(|p| p.contains("<key>Playlist Items</key>")) {
            let (head, body) = p.split_once("<key>Playlist Items</key>").unwrap();
            let name = head.rsplit_once("<key>Name</key>").map(|x| val(&format!("<key>Name</key>{}", x.1), "Name")).unwrap_or_default();
            let t: Vec<Track> = body.split("<key>Track ID</key>").skip(1).filter_map(|x| by_id.get(between(x, ">", "<")?).cloned()).collect();
            out.push((if name.is_empty() { "Imported playlist".into() } else { name }, t));
        }
        // A file with songs only becomes one list.
        if playlists.is_empty() {
            out.push(("Apple Music".into(), order));
        }
    }
    out
}

// ---------- YouTube ----------

fn youtube(link: &str) -> Result<Found> {
    let u = url::Url::parse(link)?;
    let list = u.query_pairs().find(|q| q.0 == "list").map(|q| q.1.into_owned()).unwrap_or_default();
    let target = if list.is_empty() { link.to_string() } else { format!("https://www.youtube.com/playlist?list={list}") };
    let j = stream::describe(&target)?;
    let one = vec![j.clone()];
    let l = j["entries"].as_array().unwrap_or(&one);
    let out = l
        .iter()
        .filter(|t| !["[Private video]", "[Deleted video]"].contains(&s(&t["title"])))
        .filter_map(|t| {
            let id = t["id"].as_str().filter(|i| i.len() == 11)?;
            let (title, artist) = tidy(s(&t["title"]), t["artist"].as_str().or(t["channel"].as_str()).or(t["uploader"].as_str()).unwrap_or(""));
            Some(Track { id: id.into(), title, artist, duration: t["duration"].as_f64().unwrap_or(0.0), thumbnail: format!("https://i.ytimg.com/vi/{id}/hqdefault.jpg"), url: format!("https://www.youtube.com/watch?v={id}"), platform: "youtube".into(), ..Default::default() })
        })
        .collect();
    Ok((s(&j["title"]).trim_start_matches("Album - ").into(), out))
}

// ---------- Apple Music ----------

fn apple(link: &str) -> Result<Found> {
    let r = net::client().get(link).header("Accept-Language", "en-US,en;q=0.9").send()?;
    if r.status().as_u16() == 404 {
        bail!("This playlist was not found");
    }
    let page = r.error_for_status()?.text()?;
    let data = ["id=\"serialized-server-data\"", "id=schema:music-playlist", "id=\"schema:music-playlist\""].iter().find_map(|k| between(page.split_once(k)?.1, ">", "</script>")).ok_or_else(|| anyhow!("This playlist is private or Apple Music is busy"))?;
    let j: Value = serde_json::from_str(data)?;
    let (mut name, mut out) = (String::new(), vec![]);
    walk_apple(&j, &mut name, &mut out);
    if name.is_empty() {
        name = between(&page, "property=\"og:title\" content=\"", "\"").map(unescape).unwrap_or_default().replace(" on Apple Music", "");
    }
    Ok((name, out))
}

fn walk_apple(v: &Value, name: &mut String, out: &mut Vec<Track>) {
    if let Some(a) = v.as_array() {
        return a.iter().for_each(|x| walk_apple(x, name, out));
    }
    let Some(o) = v.as_object() else { return };
    let kind = s(&v["contentDescriptor"]["kind"]);
    let title = v["title"].as_str().or(v["name"].as_str()).unwrap_or("").trim();
    if name.is_empty() && (matches!(kind, "playlist" | "album") || v["@type"] == "MusicPlaylist") {
        *name = title.into();
    }
    let who = v["artistName"].as_str().or(v["byArtist"]["name"].as_str()).or(v["artist"].as_str()).unwrap_or("").trim();
    let ms = v["durationInMillis"].as_f64().or(v["duration"].as_f64()).unwrap_or(0.0);
    if !title.is_empty() && !who.is_empty() && (matches!(kind, "song" | "music-video") || v["@type"] == "MusicRecording" || ms > 0.0) {
        let pic = v["artwork"]["dictionary"]["url"].as_str().or(v["artwork"]["url"].as_str()).unwrap_or("").replace("{w}x{h}bb.{f}", "600x600bb.jpg").replace("{w}x{h}", "600x600").replace("{f}", "jpg").replace("{c}", "bb");
        out.push(named("apple", title, who, "", if ms > 1000.0 { ms / 1000.0 } else { ms }, &pic));
        return;
    }
    o.values().for_each(|x| walk_apple(x, name, out));
}

// ---------- Yandex Music ----------

fn yandex_get(path: &str, ids: Option<String>) -> Result<Value> {
    let u = format!("https://api.music.yandex.net{path}");
    let r = match ids {
        Some(i) => net::client().post(u).form(&[("track-ids", i)]),
        None => net::client().get(u),
    };
    let r = r.header("User-Agent", "Yandex-Music-API").header("X-Yandex-Music-Client", "YandexMusicAndroid/24023231").header("Accept", "application/json").send()?;
    match r.status().as_u16() {
        401 | 403 => bail!("This playlist is private"),
        404 => bail!("This playlist was not found"),
        _ => Ok(r.error_for_status()?.json::<Value>()?["result"].clone()),
    }
}

fn yandex_track(t: &Value) -> Option<Track> {
    let mut title = t["title"].as_str()?.to_string();
    if let Some(v) = t["version"].as_str().filter(|v| !v.is_empty() && !title.to_lowercase().contains(&v.to_lowercase())) {
        title = format!("{title} ({v})");
    }
    let al = &t["albums"][0];
    let pic = t["coverUri"].as_str().or(al["coverUri"].as_str()).unwrap_or("");
    let pic = if pic.is_empty() { String::new() } else { format!("https://{}", pic.replace("%%", "400x400")) };
    Some(named("yandex", &title, &names(&t["artists"]), s(&al["title"]), t["durationMs"].as_f64().unwrap_or(0.0) / 1000.0, &pic))
}

fn yandex(link: &str) -> Result<Found> {
    let u = url::Url::parse(link)?;
    let p: Vec<&str> = u.path_segments().map(|x| x.filter(|s| !s.is_empty()).collect()).unwrap_or_default();
    let after = |k: &str| p.iter().position(|x| *x == k).and_then(|i| p.get(i + 1)).copied();
    if let Some(id) = after("track") {
        let l: Vec<Track> = yandex_get("/tracks", Some(id.into()))?.as_array().into_iter().flatten().filter_map(yandex_track).collect();
        return Ok((l.first().map(|t| t.title.clone()).unwrap_or_default(), l));
    }
    if let Some(id) = after("album") {
        let j = yandex_get(&format!("/albums/{id}/with-tracks"), None)?;
        return Ok((s(&j["title"]).into(), j["volumes"].as_array().into_iter().flatten().filter_map(Value::as_array).flatten().filter_map(yandex_track).collect()));
    }
    let path = match (after("users"), after("playlists")) {
        (Some(a), Some(b)) => format!("/users/{a}/playlists/{b}"),
        (None, Some(b)) => format!("/playlist/{b}"),
        _ => bail!("This is not a Yandex Music playlist link"),
    };
    let j = yandex_get(&path, None)?;
    let items = j["tracks"].as_array().cloned().unwrap_or_default();
    let whole = |i: &Value| [&i["track"], i].into_iter().find(|x| x["title"].is_string()).cloned();
    let num = |v: &Value| v.as_str().map(str::to_string).unwrap_or_else(|| v.to_string());
    let missing: Vec<String> = items.iter().filter(|i| whole(i).is_none()).map(|i| num(&i["id"])).collect();
    let mut more = HashMap::new();
    for part in missing.chunks(100) {
        for t in yandex_get("/tracks", Some(part.join(",")))?.as_array().into_iter().flatten() {
            more.insert(num(&t["id"]), t.clone());
        }
    }
    let out = items.iter().filter_map(|i| whole(i).or_else(|| more.get(&num(&i["id"])).cloned())).filter_map(|t| yandex_track(&t)).collect();
    Ok((s(&j["title"]).into(), out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spotify_links_are_read() {
        let id = "37i9dQZF1DXcBWIGoYBM5M";
        for l in [format!("https://open.spotify.com/playlist/{id}?si=x"), format!("spotify:playlist:{id}"), format!("https://open.spotify.com/intl-de/playlist/{id}")] {
            assert_eq!(spotify_id(&l).unwrap(), ("playlist".to_string(), id.to_string()));
        }
        assert!(spotify_id("https://open.spotify.com/user/x").is_err());
    }

    #[test]
    fn links_are_told_apart() {
        let cases = [
            ("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x", Some(Service::Spotify)),
            ("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M", Some(Service::Spotify)),
            ("https://spotify.link/abc", Some(Service::Spotify)),
            ("  https://music.youtube.com/playlist?list=PL1  ", Some(Service::YtMusic)),
            ("https://www.youtube.com/playlist?list=PL1", Some(Service::YouTube)),
            ("youtu.be/abc", Some(Service::YouTube)),
            ("https://m.youtube.com/watch?v=abc", Some(Service::YouTube)),
            ("https://soundcloud.com/a/sets/b", Some(Service::SoundCloud)),
            ("https://on.soundcloud.com/x", Some(Service::SoundCloud)),
            ("https://music.apple.com/us/playlist/x/pl.1", Some(Service::Apple)),
            ("https://music.yandex.ru/users/a/playlists/3", Some(Service::Yandex)),
            ("https://notyoutube.com/x", None),
            ("hello there", None),
            ("", None),
        ];
        for (l, want) in cases {
            assert_eq!(detect(l), want, "{l}");
        }
    }

    #[test]
    fn export_files_are_read() {
        let j: Value = serde_json::from_str(r#"{"playlists":[{"name":"Road","items":[{"track":{"trackName":"A","artistName":"B","albumName":"C"}},{"track":null}]}]}"#).unwrap();
        let l = from_json(&j, "Playlist1", "spotify", true, true);
        assert_eq!((l[0].0.as_str(), l[0].1.len(), l[0].1[0].artist.as_str()), ("Road", 1, "B"));
        let j: Value = serde_json::from_str(r#"{"tracks":[{"artist":"X","album":"Y","track":"Z","uri":"u"}],"albums":[]}"#).unwrap();
        assert_eq!(from_json(&j, "YourLibrary", "spotify", true, true)[0].1[0].title, "Z");
        let t = from_table("\"Track Name\",\"Artist Name(s)\",\"Track Duration (ms)\"\r\n\"Say \"\"Hi\"\"\",\"A, B\",\"61000\"\r\n", "spotify");
        assert_eq!((t[0].title.as_str(), t[0].artist.as_str(), t[0].duration), ("Say \"Hi\"", "A, B", 61.0));
        let t = from_table("Name\tArtist\tAlbum\tTime\nSong\tBand\tRecord\t3:05\n", "apple");
        assert_eq!((t[0].title.as_str(), t[0].duration), ("Song", 185.0));
    }

    #[test]
    fn itunes_library_is_read() {
        let x = "<plist><dict><key>Tracks</key><dict><key>1</key><dict><key>Track ID</key><integer>1</integer><key>Name</key><string>R&amp;B</string><key>Artist</key><string>Q</string><key>Loved</key><true/></dict></dict><key>Playlists</key><array><dict><key>Name</key><string>Mine</string><key>Playlist ID</key><integer>9</integer><key>Playlist Items</key><array><dict><key>Track ID</key><integer>1</integer></dict></array></dict></array></dict></plist>";
        let l = from_plist(x, "apple", true, true);
        assert_eq!((l.len(), l[0].1.len(), l[1].0.as_str(), l[1].1[0].title.as_str()), (2, 1, "Mine", "R&B"));
    }

    #[test]
    #[ignore]
    fn live_links() {
        for (s, u) in [
            (Service::Spotify, "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
            (Service::Spotify, "https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"),
            (Service::YtMusic, "https://music.youtube.com/playlist?list=RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs"),
            (Service::YouTube, "https://www.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"),
            (Service::Apple, "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"),
            (Service::Yandex, "https://music.yandex.ru/album/3192570"),
        ] {
            match by_link(s, u) {
                Ok((n, l)) => println!("{s:?}: {n:?}, {} songs, first {} - {} ({}s) {}", l.len(), l[0].artist, l[0].title, l[0].duration, l[0].thumbnail),
                Err(e) => println!("{s:?}: FAILED {e:#}"),
            }
        }
    }
}
