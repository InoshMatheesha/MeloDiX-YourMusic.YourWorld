//! Discord Rich Presence over Discord's local IPC pipe (no extra crates).
//!
//! The desktop Discord app listens on \\.\pipe\discord-ipc-0 (..9). A frame is
//! [opcode u32 LE][length u32 LE][JSON]. Opcode 0 is the handshake, 1 a
//! command, 2 close, 3/4 ping/pong. One worker thread owns the pipe: the UI
//! sends it messages, it (re)connects on its own, and while a song plays it
//! retries every 15 seconds if Discord is not running yet.

use std::fs::{File, OpenOptions};
use std::io::{Read, Write};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{channel, RecvTimeoutError, Sender};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use serde_json::{json, Value};

/// Discord application whose name shows as "Listening to ...".
const CLIENT_ID: &str = "1577256302546124904";
const RETRY: Duration = Duration::from_secs(15);
const RELEASES_URL: &str = "https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases/latest";

enum Msg {
    Update(Value),
    Clear,
    Enable(bool),
    Reconnect,
}

static TX: OnceLock<Mutex<Sender<Msg>>> = OnceLock::new();
static CONNECTED: AtomicBool = AtomicBool::new(false);
static ENABLED: AtomicBool = AtomicBool::new(true);
static NONCE: AtomicU64 = AtomicU64::new(1);

fn send(msg: Msg) {
    let tx = TX.get_or_init(|| {
        let (tx, rx) = channel::<Msg>();
        std::thread::Builder::new()
            .name("discord-rpc".into())
            .spawn(move || worker(rx))
            .ok();
        Mutex::new(tx)
    });
    if let Ok(tx) = tx.lock() {
        let _ = tx.send(msg);
    }
}

pub fn update(track: Value) {
    send(Msg::Update(track));
}
pub fn clear() {
    send(Msg::Clear);
}
pub fn set_enabled(on: bool) {
    ENABLED.store(on, Ordering::SeqCst);
    send(Msg::Enable(on));
}
pub fn enabled() -> bool {
    ENABLED.load(Ordering::SeqCst)
}
pub fn connected() -> bool {
    CONNECTED.load(Ordering::SeqCst)
}
pub fn reconnect() {
    send(Msg::Reconnect);
}

// ---------- pipe ----------

struct Conn {
    pipe: File,
}

impl Conn {
    fn open() -> Option<Conn> {
        for i in 0..10 {
            let path = format!(r"\\.\pipe\discord-ipc-{i}");
            if let Ok(pipe) = OpenOptions::new().read(true).write(true).open(&path) {
                let mut c = Conn { pipe };
                let hello = json!({ "v": 1, "client_id": CLIENT_ID });
                if c.write(0, &hello).is_ok() {
                    // The first reply is the READY dispatch (or an error/close).
                    if let Ok((op, _)) = c.read() {
                        if op == 1 {
                            return Some(c);
                        }
                    }
                }
            }
        }
        None
    }

    fn write(&mut self, op: u32, body: &Value) -> std::io::Result<()> {
        let data = body.to_string().into_bytes();
        let mut frame = Vec::with_capacity(8 + data.len());
        frame.extend_from_slice(&op.to_le_bytes());
        frame.extend_from_slice(&(data.len() as u32).to_le_bytes());
        frame.extend_from_slice(&data);
        self.pipe.write_all(&frame)?;
        self.pipe.flush()
    }

    fn read(&mut self) -> std::io::Result<(u32, Value)> {
        let mut head = [0u8; 8];
        self.pipe.read_exact(&mut head)?;
        let op = u32::from_le_bytes([head[0], head[1], head[2], head[3]]);
        let len = u32::from_le_bytes([head[4], head[5], head[6], head[7]]) as usize;
        if len > 1 << 20 {
            return Err(std::io::Error::other("frame too large"));
        }
        let mut body = vec![0u8; len];
        self.pipe.read_exact(&mut body)?;
        Ok((op, serde_json::from_slice(&body).unwrap_or(Value::Null)))
    }

    /// Sends a command and waits for its reply (answering pings meanwhile).
    /// Returns the reply, or Err when the pipe broke or Discord closed it.
    fn command(&mut self, activity: Value) -> std::io::Result<Value> {
        let nonce = NONCE.fetch_add(1, Ordering::SeqCst).to_string();
        let cmd = json!({
            "cmd": "SET_ACTIVITY",
            "args": { "pid": std::process::id(), "activity": activity },
            "nonce": nonce,
        });
        self.write(1, &cmd)?;
        loop {
            let (op, body) = self.read()?;
            match op {
                1 if body.get("nonce").and_then(|n| n.as_str()) == Some(nonce.as_str()) => return Ok(body),
                1 => continue, // some other dispatch
                3 => {
                    self.write(4, &body)?;
                }
                2 => return Err(std::io::Error::other("closed by Discord")),
                _ => continue,
            }
        }
    }
}

// ---------- activity ----------

fn clip(s: &str, max: usize) -> String {
    let t: String = s.trim().chars().take(max).collect();
    // Discord rejects 1-character strings.
    if t.chars().count() < 2 { format!("{t:<2}") } else { t }
}

/// The renderer's now-playing payload -> a Discord "Listening to" activity:
/// song title, artist, cover art, a progress bar (start/end), and buttons.
fn activity(track: &Value, with_status_type: bool) -> Value {
    let s = |k: &str| track.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
    let title = s("title");
    let artist = s("artist");
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let start = track.get("startTimestamp").and_then(|v| v.as_i64()).unwrap_or(now);
    let duration = track.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
    let artist_in_status = track.get("artistInStatus").and_then(|v| v.as_bool()).unwrap_or(true);

    let mut timestamps = json!({ "start": start });
    if duration > 0.0 {
        timestamps["end"] = json!(start + duration as i64);
    }
    let mut assets = json!({ "large_text": clip(&format!("{} • Melodix", if title.is_empty() { "Music" } else { &title }), 128) });
    // "melodix" is the logo uploaded to the Melodix Discord app (Rich Presence
    // art assets): a small badge on the cover, or the picture itself when the
    // song has no web cover.
    let thumb = s("thumbnail");
    if thumb.starts_with("https://") && thumb.len() <= 512 {
        assets["large_image"] = json!(thumb);
        assets["small_image"] = json!("melodix");
        assets["small_text"] = json!("Melodix");
    } else {
        assets["large_image"] = json!("melodix");
    }
    let mut buttons = Vec::new();
    let url = s("url");
    if url.starts_with("https://") && url.len() <= 512 {
        buttons.push(json!({ "label": "Listen", "url": url }));
    }
    buttons.push(json!({ "label": "Get Melodix", "url": RELEASES_URL }));

    let mut a = json!({
        "type": 2, // Listening
        "details": clip(if title.is_empty() { "Unknown track" } else { &title }, 128),
        "state": clip(&if artist_in_status { artist.clone() } else { format!("by {artist}") }, 128),
        "timestamps": timestamps,
        "assets": assets,
        "buttons": buttons,
        "instance": false,
    });
    if with_status_type && artist_in_status {
        // Member list shows "Listening to <artist>" instead of the app name.
        a["status_display_type"] = json!(1);
    }
    a
}

// ---------- worker ----------

fn worker(rx: std::sync::mpsc::Receiver<Msg>) {
    let mut conn: Option<Conn> = None;
    let mut current: Option<Value> = None; // what Discord should show
    loop {
        let wait = if current.is_some() && conn.is_none() && enabled() { RETRY } else { Duration::from_secs(3600) };
        match rx.recv_timeout(wait) {
            Ok(Msg::Update(t)) => current = Some(t),
            Ok(Msg::Clear) => current = None,
            Ok(Msg::Enable(on)) => {
                if !on {
                    if let Some(c) = conn.as_mut() {
                        let _ = c.command(Value::Null);
                    }
                    conn = None;
                    CONNECTED.store(false, Ordering::SeqCst);
                    continue;
                }
            }
            Ok(Msg::Reconnect) => {
                conn = None;
                CONNECTED.store(false, Ordering::SeqCst);
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return,
        }
        // Only the newest state matters: drain anything queued behind it.
        while let Ok(m) = rx.try_recv() {
            match m {
                Msg::Update(t) => current = Some(t),
                Msg::Clear => current = None,
                Msg::Enable(_) | Msg::Reconnect => {}
            }
        }
        if !enabled() {
            continue;
        }
        if conn.is_none() {
            if current.is_none() {
                continue; // nothing to show; connect when a song plays
            }
            conn = Conn::open();
            CONNECTED.store(conn.is_some(), Ordering::SeqCst);
        }
        let Some(c) = conn.as_mut() else { continue };
        let result = match &current {
            Some(track) => match c.command(activity(track, true)) {
                // Older Discord builds reject status_display_type: retry without it.
                Ok(reply) if reply.get("evt").and_then(|e| e.as_str()) == Some("ERROR") => c.command(activity(track, false)),
                other => other,
            },
            None => c.command(Value::Null),
        };
        if result.is_err() {
            conn = None; // Discord quit or restarted; retried on the next tick
            CONNECTED.store(false, Ordering::SeqCst);
        }
    }
}

#[cfg(test)]
mod tests {
    // Needs a Discord-like pipe server running (the real app or a stand-in):
    //   cargo test discord -- --ignored --nocapture
    #[test]
    #[ignore]
    fn sends_activity_then_clears() {
        super::update(serde_json::json!({
            "title": "Blinding Lights", "artist": "The Weeknd", "duration": 200,
            "thumbnail": "https://i.ytimg.com/vi/x/hqdefault.jpg", "url": "https://example.com/s",
            "artistInStatus": true, "startTimestamp": 1_700_000_000
        }));
        std::thread::sleep(std::time::Duration::from_secs(3));
        assert!(super::connected(), "did not connect to the pipe");
        super::clear();
        std::thread::sleep(std::time::Duration::from_secs(2));
    }
}
