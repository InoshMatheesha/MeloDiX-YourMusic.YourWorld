// SoundCloud: search, playlists and playable addresses.
use crate::model::*;
use crate::net;
use anyhow::{Result, anyhow, bail};
use serde_json::Value;
use std::sync::Mutex;

const API: &str = "https://api-v2.soundcloud.com";
static KEY: Mutex<Option<String>> = Mutex::new(None);

pub fn between<'a>(s: &'a str, a: &str, b: &str) -> Option<&'a str> {
    let i = s.find(a)? + a.len();
    Some(&s[i..i + s[i..].find(b)?])
}

// The web player's public id sits in one of its scripts.
fn find_key() -> Result<String> {
    let page = net::client().get("https://soundcloud.com").send()?.error_for_status()?.text()?;
    let scripts: Vec<&str> = page.split("src=\"").skip(1).filter_map(|s| s.split('"').next()).filter(|u| u.starts_with("https://a-v2.sndcdn.com/assets/") && u.ends_with(".js")).collect();
    for u in scripts.iter().rev().take(6) {
        let Ok(js) = net::client().get(*u).send().and_then(|r| r.text()) else { continue };
        for part in js.split("client_id").skip(1) {
            let id: String = part.trim_start_matches([':', '=', ' ', '"', '\'']).chars().take_while(char::is_ascii_alphanumeric).collect();
            if id.len() == 32 {
                return Ok(id);
            }
        }
    }
    bail!("SoundCloud could not be reached")
}

fn key(fresh: bool) -> Result<String> {
    let mut k = KEY.lock().unwrap();
    if fresh {
        *k = None;
    }
    if k.is_none() {
        *k = Some(find_key()?);
    }
    Ok(k.clone().unwrap())
}

// One call; a refused id is looked up again once.
fn get(u: &str) -> Result<Value> {
    for fresh in [false, true] {
        let mut a = url::Url::parse(u)?;
        a.query_pairs_mut().append_pair("client_id", &key(fresh)?);
        let r = net::client().get(a).send()?;
        if matches!(r.status().as_u16(), 401 | 403) && !fresh {
            continue;
        }
        return Ok(r.error_for_status()?.json()?);
    }
    bail!("SoundCloud refused the request")
}

fn track(t: &Value) -> Option<Track> {
    let id = t["id"].as_u64()?;
    let (title, artist) = tidy(t["title"].as_str().filter(|s| !s.is_empty())?, t["user"]["username"].as_str().unwrap_or(""));
    let art = t["artwork_url"].as_str().or(t["user"]["avatar_url"].as_str()).unwrap_or("");
    Some(Track {
        id: format!("sc-{id}"),
        title,
        artist,
        duration: (t["full_duration"].as_f64().or(t["duration"].as_f64()).unwrap_or(0.0) / 1000.0).round(),
        thumbnail: art.replace("-large.", "-t500x500."),
        url: t["permalink_url"].as_str().unwrap_or("").into(),
        platform: "soundcloud".into(),
        ..Default::default()
    })
}

// Splits "Artist - Song (Official Video)" into its parts.
pub fn tidy(title: &str, by: &str) -> (String, String) {
    const NOISE: [&str; 13] = ["official", "lyric", "lyrics", "visualizer", "visualiser", "hd", "hq", "4k", "mv", "music video", "audio", "video", "remastered"];
    let mut t = title.trim().to_string();
    for (a, b) in [('(', ')'), ('[', ']')] {
        let mut from = 0;
        while let Some(i) = t[from..].find(a).map(|i| i + from) {
            let Some(j) = t[i..].find(b).map(|j| i + j) else { break };
            let low = t[i + 1..j].trim().to_lowercase();
            if NOISE.iter().any(|n| low == *n || low.starts_with(&format!("{n} "))) {
                t.replace_range(i..j + 1, "");
                from = i;
            } else {
                from = j + 1;
            }
        }
    }
    let t = t.split_whitespace().collect::<Vec<_>>().join(" ");
    let by = by.trim().trim_end_matches(" - Topic").trim_end_matches("VEVO").trim().to_string();
    let cut = [" - ", " \u{2013} ", " \u{2014} "].iter().filter_map(|s| t.split_once(s)).next();
    if let Some((l, r)) = cut {
        let (l, r) = (l.trim(), r.trim());
        if (2..=60).contains(&l.chars().count()) && r.chars().count() >= 2 && (by.is_empty() || !r.to_lowercase().contains(&by.to_lowercase())) {
            return (r.into(), l.into());
        }
    }
    (if t.is_empty() { title.trim().into() } else { t }, if by.is_empty() { "Unknown artist".into() } else { by })
}

pub fn search(q: &str, limit: usize) -> Result<Vec<Track>> {
    let u = url::Url::parse_with_params(&format!("{API}/search/tracks"), &[("q", q), ("limit", &limit.to_string())])?;
    let j = get(u.as_str())?;
    // Songs with only a 30 second preview are left out.
    Ok(j["collection"].as_array().into_iter().flatten().filter(|t| t["policy"] != "SNIP" && t["policy"] != "BLOCK").filter_map(track).filter(|t| t.duration >= 30.0).collect())
}

pub fn is(t: &Track) -> bool {
    t.platform == "soundcloud" && t.id.starts_with("sc-")
}

// A direct address for the player, or the pieces when there is no single file.
pub enum Source {
    File(String),
    Pieces(Vec<String>),
}

pub fn source(t: &Track) -> Result<Source> {
    let id = t.id.trim_start_matches("sc-");
    // Songs that came from the phone are known by their link only.
    let j = if id.bytes().all(|b| b.is_ascii_digit()) { get(&format!("{API}/tracks/{id}"))? } else { resolve(&t.url)? };
    let list: Vec<&Value> = j["media"]["transcodings"].as_array().into_iter().flatten().filter(|x| x["snipped"] != true && !x.to_string().contains("encrypted")).collect();
    let by = |p: &str| list.iter().find(|x| x["format"]["protocol"] == p && x["format"]["mime_type"].as_str().is_some_and(|m| m.contains("mpeg") || m.contains("mp4"))).copied();
    let pick = by("progressive").or_else(|| by("hls")).ok_or_else(|| anyhow!("This song cannot be streamed from SoundCloud"))?;
    let mut u = url::Url::parse(pick["url"].as_str().unwrap_or(""))?;
    if let Some(a) = j["track_authorization"].as_str() {
        u.query_pairs_mut().append_pair("track_authorization", a);
    }
    let file = get(u.as_str())?["url"].as_str().map(str::to_string).ok_or_else(|| anyhow!("SoundCloud sent no address"))?;
    if pick["format"]["protocol"] == "progressive" {
        return Ok(Source::File(file));
    }
    let list = net::client().get(&file).send()?.error_for_status()?.text()?;
    let base = url::Url::parse(&file)?;
    let mut out = vec![];
    for l in list.lines() {
        if let Some(m) = between(l, "#EXT-X-MAP:URI=\"", "\"") {
            out.push(base.join(m)?.to_string());
        } else if !l.is_empty() && !l.starts_with('#') {
            out.push(base.join(l)?.to_string());
        }
    }
    Ok(Source::Pieces(out))
}

fn hydrated(u: &str, kind: &str) -> Option<Value> {
    let page = net::client().get(u).send().ok()?.text().ok()?;
    let j: Value = serde_json::from_str(between(&page, "window.__sc_hydration = ", ";</script>")?).ok()?;
    j.as_array()?.iter().find(|x| x["hydratable"] == kind).map(|x| x["data"].clone())
}

fn resolve(u: &str) -> Result<Value> {
    get(url::Url::parse_with_params(&format!("{API}/resolve"), &[("url", u)])?.as_str())
}

// A playlist, a user's likes, a user's songs or one song.
pub fn import(link: &str) -> Result<(String, Vec<Track>)> {
    let mut u = url::Url::parse(link)?;
    // Short links lead to the full address.
    if !matches!(u.host_str(), Some("soundcloud.com" | "www.soundcloud.com" | "m.soundcloud.com")) {
        u = net::client().get(u).send()?.url().clone();
    }
    u.set_host(Some("soundcloud.com"))?;
    u.set_query(None);
    u.set_fragment(None);
    let u = u.to_string();
    let u = u.trim_end_matches('/');
    let secret = u.split('/').next_back().filter(|s| s.starts_with("s-")).unwrap_or("");
    if let Some(user) = u.strip_suffix("/likes") {
        let who = hydrated(u, "user").map(Ok).unwrap_or_else(|| resolve(user))?;
        let mut next = format!("{API}/users/{}/likes?limit=200", who["id"]);
        let mut out = vec![];
        for _ in 0..25 {
            let j = get(&next)?;
            out.extend(j["collection"].as_array().into_iter().flatten().filter_map(|x| track(&x["track"])));
            match j["next_href"].as_str() {
                Some(n) => next = n.into(),
                None => break,
            }
        }
        return Ok((format!("{} - Likes", who["username"].as_str().unwrap_or("SoundCloud")), out));
    }
    let kind = if u.contains("/sets/") { "playlist" } else { "sound" };
    let j = hydrated(u, kind).map(Ok).unwrap_or_else(|| resolve(u))?;
    let empty = || anyhow!("No songs were found at this link");
    if j["kind"] == "track" {
        let t = track(&j).ok_or_else(empty)?;
        return Ok((t.title.clone(), vec![t]));
    }
    if j["kind"] == "user" {
        let l = get(&format!("{API}/users/{}/tracks?limit=200", j["id"]))?;
        return Ok((j["username"].as_str().unwrap_or("SoundCloud").into(), l["collection"].as_array().into_iter().flatten().filter_map(track).collect()));
    }
    // Long playlists name only the first songs; the rest come by number.
    let all = j["tracks"].as_array().cloned().ok_or_else(empty)?;
    let missing: Vec<String> = all.iter().filter(|t| t["title"].is_null()).map(|t| t["id"].to_string()).collect();
    let mut more = std::collections::HashMap::new();
    for part in missing.chunks(50) {
        let mut a = format!("{API}/tracks?ids={}", part.join(","));
        if !secret.is_empty() {
            a.push_str(&format!("&playlistId={}&playlistSecretToken={secret}", j["id"]));
        }
        for t in get(&a)?.as_array().into_iter().flatten() {
            more.insert(t["id"].to_string(), t.clone());
        }
    }
    let out = all.iter().filter_map(|t| track(if t["title"].is_null() { more.get(&t["id"].to_string())? } else { t })).collect();
    Ok((j["title"].as_str().unwrap_or("SoundCloud playlist").into(), out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn titles_are_tidied() {
        assert_eq!(tidy("Daft Punk - One More Time (Official Video)", "some channel"), ("One More Time".into(), "Daft Punk".into()));
        assert_eq!(tidy("Song [Live]", "Band - Topic"), ("Song [Live]".into(), "Band".into()));
        assert_eq!(tidy("Night (Remix) (Lyrics)", ""), ("Night (Remix)".into(), "Unknown artist".into()));
    }

    #[test]
    #[ignore]
    fn live_search_and_source() {
        let l = search("lofi", 10).unwrap();
        println!("{:?}", l[0]);
        match source(&l[0]).unwrap() {
            Source::File(u) => println!("file {}", &u[..60]),
            Source::Pieces(p) => println!("{} pieces, {}", p.len(), &p[0][..60]),
        }
        let (n, t) = import(&l[0].url).unwrap();
        assert_eq!(t.len(), 1);
        println!("one song: {n}");
        let user = l[0].url.rsplit_once('/').unwrap().0;
        for u in [user.to_string(), format!("{user}/likes")] {
            match import(&u) {
                Ok((n, t)) => println!("{n}: {} songs", t.len()),
                Err(e) => println!("{u}: {e:#}"),
            }
        }
    }
}
