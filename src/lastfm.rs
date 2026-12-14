// Last.fm: sign in, now playing and scrobbles.
use crate::cloud;
use crate::model::*;
use crate::player::*;
use crate::{net, util};
use anyhow::{Result, anyhow, bail};
use serde_json::Value;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::time::Duration;

// The same public app key the earlier Melodix versions use.
const KEY: &str = "4b4f73bda181868353f9b438604adf52";
const SECRET: &str = "716cc0a784bb62835de5bd674e65eb57";
// A new attempt ends the one that is still waiting.
static TRY: AtomicU64 = AtomicU64::new(0);

pub enum News {
    In(String, String),
    Failed(String),
    Note(String),
}

// What has been heard of the running song.
#[derive(Default)]
pub struct Beat {
    song: String,
    since: u64,
    heard: f64,
    told: bool,
    sent: bool,
    pub note: String,
    pub busy: bool,
    pub error: String,
}

fn keys(l: &Lastfm) -> (String, String) {
    let (k, s) = (l.key.trim(), l.secret.trim());
    if k.is_empty() || s.is_empty() { (KEY.into(), SECRET.into()) } else { (k.into(), s.into()) }
}

fn sign(p: &[(String, String)], secret: &str) -> String {
    let mut p: Vec<_> = p.iter().collect();
    p.sort();
    let s: String = p.iter().map(|(k, v)| format!("{k}{v}")).collect();
    util::md5_hex((s + secret).as_bytes())
}

fn call(who: &(String, String), p: &[(&str, &str)], post: bool) -> Result<Value> {
    const U: &str = "https://ws.audioscrobbler.com/2.0/";
    let mut p: Vec<(String, String)> = p.iter().map(|(a, b)| (a.to_string(), b.to_string())).collect();
    p.push(("api_key".into(), who.0.clone()));
    p.push(("api_sig".into(), sign(&p, &who.1)));
    p.push(("format".into(), "json".into()));
    let r = if post { net::client().post(U).form(&p) } else { net::client().get(U).query(&p) };
    let j: Value = r.send()?.json()?;
    if let Some(n) = j["error"].as_i64() {
        bail!("{n}: {}", j["message"].as_str().unwrap_or("Last.fm refused the request"));
    }
    Ok(j)
}

fn session(j: &Value) -> Option<News> {
    let s = &j["session"];
    Some(News::In(s["name"].as_str()?.into(), s["key"].as_str()?.into()))
}

// Drops the error number before showing a message.
fn plain(e: anyhow::Error) -> String {
    let s = e.to_string();
    s.split_once(": ").filter(|x| x.0.parse::<i64>().is_ok()).map(|x| x.1.to_string()).unwrap_or(s)
}

// Last.fm wants the bare names, without "(Official Video)" and extra artists.
fn clean(t: &Track) -> (String, String) {
    let (title, artist) = cloud::tidy(&t.title, &t.artist);
    (title, artist.split([',', ';']).next().unwrap_or("").split(" & ").next().unwrap_or("").trim().to_string())
}

impl Core {
    pub fn fm_on(&self) -> bool {
        let l = &self.lib.settings.lastfm;
        l.on && !l.session.is_empty()
    }

    pub fn fm_state(&self) -> String {
        let l = &self.lib.settings.lastfm;
        if l.session.is_empty() {
            "Not connected".into()
        } else if !l.on {
            format!("Paused (@{})", l.user)
        } else if self.fm.note.is_empty() {
            format!("Scrobbling as @{}", l.user)
        } else {
            format!("{} (@{})", self.fm.note, l.user)
        }
    }

    // Opens the browser, then asks until the user has pressed Allow.
    pub fn fm_browser(&mut self, key: String, secret: String) {
        let who = keys(&Lastfm { key, secret, ..Default::default() });
        let n = self.fm_start();
        self.work(move |tx| {
            let r = (|| -> Result<Option<News>> {
                let j = call(&who, &[("method", "auth.getToken")], false)?;
                let token = j["token"].as_str().ok_or_else(|| anyhow!("Last.fm sent no login page"))?.to_string();
                open::that(url::Url::parse_with_params("https://www.last.fm/api/auth/", &[("api_key", who.0.as_str()), ("token", &token)])?.as_str())?;
                for _ in 0..70 {
                    std::thread::sleep(Duration::from_millis(2500));
                    if TRY.load(Relaxed) != n {
                        return Ok(None);
                    }
                    match call(&who, &[("method", "auth.getSession"), ("token", &token)], false) {
                        Ok(j) => return Ok(session(&j)),
                        // 14: the page is still waiting for the user.
                        Err(e) if e.to_string().starts_with("14:") || e.is::<reqwest::Error>() => {}
                        Err(e) => return Err(e),
                    }
                }
                bail!("Last.fm did not answer. Try again.")
            })();
            match r {
                Ok(None) => {}
                Ok(Some(s)) => drop(tx.send(Msg::Fm(n, s))),
                Err(e) => drop(tx.send(Msg::Fm(n, News::Failed(plain(e))))),
            }
        });
    }

    pub fn fm_password(&mut self, user: String, pass: String, key: String, secret: String) {
        let who = keys(&Lastfm { key, secret, ..Default::default() });
        let n = self.fm_start();
        if user.trim().is_empty() || pass.is_empty() {
            self.fm.busy = false;
            self.fm.error = "Enter your username and password".into();
            return;
        }
        self.work(move |tx| {
            let r = call(&who, &[("method", "auth.getMobileSession"), ("username", user.trim()), ("password", &pass)], true);
            let m = r.map(|j| session(&j).unwrap_or(News::Failed("Last.fm sent no login".into()))).unwrap_or_else(|e| News::Failed(plain(e)));
            let _ = tx.send(Msg::Fm(n, m));
        });
    }

    fn fm_start(&mut self) -> u64 {
        self.fm.busy = true;
        self.fm.error.clear();
        TRY.fetch_add(1, Relaxed) + 1
    }

    pub fn fm_stop(&mut self) {
        TRY.fetch_add(1, Relaxed);
        self.fm.busy = false;
        self.fm.error.clear();
    }

    pub fn fm_out(&mut self) {
        let l = &mut self.lib.settings.lastfm;
        (l.user, l.session) = Default::default();
        self.fm.note.clear();
        self.touch();
    }

    pub fn fm_news(&mut self, n: u64, m: News) {
        match m {
            News::Note(s) => self.fm.note = s,
            _ if n != TRY.load(Relaxed) => {}
            News::In(user, key) => {
                self.fm.busy = false;
                self.say(Tone::Good, format!("Last.fm connected as @{user}"));
                let l = &mut self.lib.settings.lastfm;
                (l.user, l.session, l.on) = (user, key, true);
                self.touch();
            }
            News::Failed(e) => {
                self.fm.busy = false;
                self.fm.error = e;
            }
        }
    }

    // Runs while music plays; half the song or four minutes make a scrobble.
    pub fn fm_tick(&mut self, dt: f64) {
        if !self.fm_on() {
            return;
        }
        let Some(t) = self.current().cloned() else { return };
        let song = format!("{}|{}", self.token, t.key());
        let again = self.fm.sent && self.fm.heard > 25.0 && self.position() < 3.0;
        if self.fm.song != song || again {
            let old = std::mem::take(&mut self.fm);
            self.fm = Beat { song, since: (crate::store::now_ms() / 1000.0) as u64, note: old.note, busy: old.busy, error: old.error, ..Default::default() };
        }
        self.fm.heard += dt;
        let d = if self.duration() > 0.0 { self.duration() } else { 180.0 };
        let tell = !self.fm.told && self.fm.heard > 1.5;
        let send = !self.fm.sent && d >= 30.0 && self.fm.heard >= (d * 0.5).clamp(25.0, 240.0);
        if !tell && !send {
            return;
        }
        self.fm.told = true;
        self.fm.sent |= send;
        let (title, artist) = clean(&t);
        if title.is_empty() || artist.is_empty() {
            return;
        }
        let l = self.lib.settings.lastfm.clone();
        let (secs, since) = (format!("{d:.0}"), self.fm.since.to_string());
        self.work(move |tx| {
            let mut p = if send { vec![("method", "track.scrobble"), ("timestamp[0]", since.as_str())] } else { vec![("method", "track.updateNowPlaying")] };
            // A scrobble numbers its songs, now playing does not.
            let names = if send { ["artist[0]", "track[0]", "duration[0]", "album[0]"] } else { ["artist", "track", "duration", "album"] };
            p.extend([("sk", l.session.as_str()), (names[0], &artist), (names[1], &title), (names[2], &secs)]);
            if !t.album.is_empty() {
                p.push((names[3], &t.album));
            }
            match call(&keys(&l), &p, true) {
                Ok(_) => drop(tx.send(Msg::Fm(0, News::Note(format!("{}: {artist} - {title}", if send { "Scrobbled" } else { "Now playing" }))))),
                Err(e) => log::warn!("last.fm: {e:#}"),
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn calls_are_signed_like_the_docs_say() {
        let p = vec![("token".to_string(), "t".to_string()), ("api_key".to_string(), "k".to_string())];
        assert_eq!(sign(&p, "s"), util::md5_hex(b"api_keyktokents"));
    }

    #[test]
    fn names_are_clean() {
        let t = Track { title: "Halo (Official Video)".into(), artist: "Beyonce, Jay-Z".into(), ..Default::default() };
        assert_eq!(clean(&t), ("Halo".into(), "Beyonce".into()));
    }

    #[test]
    #[ignore]
    fn live_signature_is_accepted() {
        let who = (KEY.to_string(), SECRET.to_string());
        assert!(call(&who, &[("method", "auth.getToken")], false).unwrap()["token"].is_string());
        // A made-up session must fail as a bad session (9), not as a bad signature (13).
        let e = call(&who, &[("method", "track.updateNowPlaying"), ("sk", "0"), ("artist", "A"), ("track", "B")], true).unwrap_err();
        println!("{e}");
        assert!(e.to_string().starts_with("9:"));
    }
}
