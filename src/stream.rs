// Turns a track into playable bytes: yt-dlp finds the stream, a disk cache keeps it.
use crate::model::*;
use crate::{cloud, net, store};
use anyhow::{Context, Result, anyhow, bail};
use std::collections::HashMap;
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Condvar, Mutex, OnceLock};
use std::time::{Duration, Instant};

const FORMAT: &str = "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/best[ext=mp4]";

// A file that may still be downloading; readers wait for the bytes they need.
pub struct Blob {
    pub path: PathBuf,
    st: Mutex<State>,
    cv: Condvar,
}

#[derive(Default)]
struct State {
    have: u64,
    total: Option<u64>,
    done: bool,
    err: Option<String>,
}

impl Blob {
    fn whole(path: PathBuf) -> Result<Arc<Blob>> {
        let n = std::fs::metadata(&path)?.len();
        Ok(Arc::new(Blob { path, st: Mutex::new(State { have: n, total: Some(n), done: true, err: None }), cv: Condvar::new() }))
    }
    fn set(&self, f: impl FnOnce(&mut State)) {
        f(&mut self.st.lock().unwrap());
        self.cv.notify_all();
    }
    // Waits for the first bytes.
    pub fn ready(&self) -> Result<()> {
        let mut g = self.st.lock().unwrap();
        loop {
            if let Some(e) = &g.err {
                bail!("{e}");
            }
            if g.have > 0 || g.done {
                return Ok(());
            }
            g = self.cv.wait_timeout(g, Duration::from_millis(200)).unwrap().0;
        }
    }
    // The size, once everything is here; only then can the decoder jump around.
    pub fn whole_len(&self) -> Option<u64> {
        let g = self.st.lock().unwrap();
        g.total.filter(|_| g.done)
    }
    #[cfg(test)]
    fn progress(&self) -> f32 {
        let g = self.st.lock().unwrap();
        g.total.map(|t| g.have as f32 / t.max(1) as f32).unwrap_or(0.0)
    }
    pub fn failed(&self) -> Option<String> {
        self.st.lock().unwrap().err.clone()
    }
    pub fn reader(self: &Arc<Self>) -> Result<BlobReader> {
        self.ready()?;
        Ok(BlobReader { file: File::open(&self.path).with_context(|| format!("opening {}", self.path.display()))?, blob: self.clone(), pos: 0 })
    }
}

pub struct BlobReader {
    file: File,
    blob: Arc<Blob>,
    pos: u64,
}

impl Read for BlobReader {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        let start = Instant::now();
        let avail = {
            let mut g = self.blob.st.lock().unwrap();
            loop {
                if g.have > self.pos {
                    break g.have - self.pos;
                }
                if g.done || g.total.is_some_and(|t| self.pos >= t) {
                    return Ok(0);
                }
                if let Some(e) = &g.err {
                    return Err(std::io::Error::other(e.clone()));
                }
                if start.elapsed() > Duration::from_secs(45) {
                    return Err(std::io::Error::other("The stream stopped sending data"));
                }
                g = self.blob.cv.wait_timeout(g, Duration::from_millis(250)).unwrap().0;
            }
        };
        let n = buf.len().min(avail as usize);
        self.file.seek(SeekFrom::Start(self.pos))?;
        let got = self.file.read(&mut buf[..n])?;
        self.pos += got as u64;
        Ok(got)
    }
}

impl Seek for BlobReader {
    fn seek(&mut self, to: SeekFrom) -> std::io::Result<u64> {
        let end = self.blob.st.lock().unwrap().total.unwrap_or(0);
        let p = match to {
            SeekFrom::Start(p) => p as i64,
            SeekFrom::End(d) => end as i64 + d,
            SeekFrom::Current(d) => self.pos as i64 + d,
        };
        if p < 0 {
            return Err(std::io::Error::other("seek before the start"));
        }
        self.pos = p as u64;
        Ok(self.pos)
    }
}

// ---------- tools ----------

pub fn tool(name: &str) -> Option<PathBuf> {
    let exe = format!("{name}.exe");
    [store::data_dir().join("bin").join(&exe), store::old_dir().join("bin").join(&exe)]
        .into_iter()
        .chain(std::env::var_os("PATH").into_iter().flat_map(|p| std::env::split_paths(&p).map(|d| d.join(&exe)).collect::<Vec<_>>()))
        .find(|p| p.is_file())
}

// Fetches yt-dlp from its official releases and checks the published hash.
fn ensure_ytdlp() -> Result<PathBuf> {
    static LOCK: Mutex<()> = Mutex::new(());
    let _g = LOCK.lock().unwrap();
    match tool("yt-dlp") {
        Some(p) => Ok(p),
        None => get_ytdlp(),
    }
}

fn get_ytdlp() -> Result<PathBuf> {
    let base = "https://github.com/yt-dlp/yt-dlp/releases/latest/download";
    let sums = net::client().get(format!("{base}/SHA2-256SUMS")).send()?.error_for_status()?.text()?;
    let want = sums.lines().find(|l| l.ends_with(" yt-dlp.exe")).and_then(|l| l.split_whitespace().next()).ok_or_else(|| anyhow!("yt-dlp checksum not found"))?.to_string();
    let bytes = net::slow_client().get(format!("{base}/yt-dlp.exe")).send()?.error_for_status()?.bytes()?;
    if crate::util::sha256_hex(&bytes) != want {
        bail!("The yt-dlp download is damaged");
    }
    let out = store::sub_dir("bin").join("yt-dlp.exe");
    let part = out.with_extension("part");
    std::fs::write(&part, &bytes)?;
    std::fs::rename(&part, &out)?;
    Ok(out)
}

// Percent of the ffmpeg download, or 255 when nothing is being fetched.
pub static TOOLS: std::sync::atomic::AtomicU8 = std::sync::atomic::AtomicU8::new(255);

// Newest yt-dlp, and ffmpeg when it is missing; both are checked against their published hash.
pub fn get_tools(tell: impl Fn()) -> Result<()> {
    use std::sync::atomic::Ordering::Relaxed;
    if TOOLS.swap(0, Relaxed) != 255 {
        return Ok(());
    }
    let r = get_ytdlp().and_then(|_| if tool("ffmpeg").is_some() { Ok(()) } else { get_ffmpeg(&tell) });
    TOOLS.store(255, Relaxed);
    r
}

fn get_ffmpeg(tell: &impl Fn()) -> Result<()> {
    // The hash comes from the author's site, the file from the faster GitHub mirror.
    let site = "https://www.gyan.dev/ffmpeg/builds";
    let text = |u: String| -> Result<String> { Ok(net::client().get(u).send()?.error_for_status()?.text()?.trim().to_string()) };
    let ver = text(format!("{site}/release-version"))?;
    let want = text(format!("{site}/packages/ffmpeg-{ver}-essentials_build.zip.sha256"))?;
    let base = format!("https://github.com/GyanD/codexffmpeg/releases/download/{ver}/ffmpeg-{ver}-essentials_build.zip");
    let dir = store::sub_dir("bin");
    let zip = dir.join("ffmpeg.zip.part");
    let got = (|| -> Result<()> {
        let mut r = net::slow_client().get(&base).send()?.error_for_status()?;
        let total = r.content_length().unwrap_or(0).max(1);
        let (mut f, mut sha) = (File::create(&zip)?, crate::util::Sha256::new());
        let (mut buf, mut at) = (vec![0u8; 1 << 16], 0u64);
        loop {
            let n = r.read(&mut buf)?;
            if n == 0 {
                break;
            }
            f.write_all(&buf[..n])?;
            sha.update(&buf[..n]);
            at += n as u64;
            let p = (at * 100 / total).min(100) as u8;
            if TOOLS.swap(p, std::sync::atomic::Ordering::Relaxed) != p {
                tell();
            }
        }
        drop(f);
        if !sha.finish().eq_ignore_ascii_case(&want) {
            bail!("The ffmpeg download is damaged");
        }
        // Windows has its own unpacker.
        let tar = std::env::var_os("SystemRoot").map(PathBuf::from).unwrap_or("C:\\Windows".into()).join("System32\\tar.exe");
        let mut c = Command::new(tar);
        c.arg("-xf").arg(&zip).arg("-C").arg(&dir).args(["--strip-components", "2", "*/bin/ffmpeg.exe"]);
        crate::util::no_window(&mut c);
        if !c.status()?.success() || !dir.join("ffmpeg.exe").is_file() {
            bail!("ffmpeg could not be unpacked");
        }
        Ok(())
    })();
    let _ = std::fs::remove_file(&zip);
    got
}

fn command(exe: &Path) -> Command {
    let mut c = Command::new(exe);
    for v in ["HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"] {
        c.env_remove(v);
    }
    c.args(["--no-config", "--no-warnings", "--proxy", ""]).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped());
    crate::util::no_window(&mut c);
    c
}

pub const GONE: &str = "This song is not available";
const BOT: &str = "YouTube asked for a sign-in check. Try again in a moment.";

// Turns a yt-dlp error into one readable line.
fn explain(err: &str) -> String {
    let line = err.lines().rev().find(|l| l.contains("ERROR")).unwrap_or("The stream could not be opened").trim_start_matches("ERROR: ");
    let low = line.to_lowercase();
    if low.contains("not a bot") || low.contains("sign in to confirm") || low.contains("429") {
        BOT.into()
    } else if low.contains("requested format") || low.contains("player url") || low.contains("drm") {
        // Only this way of asking got no usable stream; another way may.
        "No audio stream was found".into()
    } else if low.contains("not available") || low.contains("unavailable") || low.contains("private video") || low.contains("removed") {
        GONE.into()
    } else {
        line.chars().take(140).collect()
    }
}

// YouTube checks for bots per address: a VPN's shared IPv4 address is often
// stopped while its IPv6 one is not, and the clients yt-dlp tries by default
// can all be stopped while the Android VR one gets through. So each lookup
// walks these ways, starting with the one that worked last.
const WAYS: [(&str, Option<&str>); 4] = [
    ("--force-ipv4", None),
    ("--force-ipv6", None),
    ("--force-ipv4", Some("youtube:player_client=android_vr")),
    ("--force-ipv6", Some("youtube:player_client=android_vr")),
];
static LAST_WAY: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

fn ways() -> impl Iterator<Item = usize> {
    let first = LAST_WAY.load(std::sync::atomic::Ordering::Relaxed) % WAYS.len();
    (0..WAYS.len()).map(move |i| (first + i) % WAYS.len())
}

// Runs one yt-dlp job each way until one works; a song that is gone stops it at once.
fn each_way<T>(mut job: impl FnMut(Command) -> Result<T>) -> Result<T> {
    let exe = ensure_ytdlp()?;
    let mut last: Option<anyhow::Error> = None;
    for i in ways() {
        let (family, client) = WAYS[i];
        let mut c = command(&exe);
        c.arg(family);
        if let Some(a) = client {
            c.args(["--extractor-args", a]);
        }
        match job(c) {
            Ok(v) => {
                LAST_WAY.store(i, std::sync::atomic::Ordering::Relaxed);
                return Ok(v);
            }
            Err(e) if e.to_string() == GONE => return Err(e),
            Err(e) => {
                log::info!("yt-dlp {family} {client:?}: {e}");
                // A sign-in check explains more than "no stream", so it is the one kept.
                if last.as_ref().is_none_or(|l| l.to_string() != BOT) {
                    last = Some(e);
                }
            }
        }
    }
    Err(last.unwrap_or_else(|| anyhow!("The stream could not be opened")))
}

fn run(mut c: Command, limit: Duration) -> Result<String> {
    let mut child = c.spawn().context("yt-dlp could not start")?;
    let (mut out, mut err) = (child.stdout.take().unwrap(), child.stderr.take().unwrap());
    let a = std::thread::spawn(move || {
        let mut s = vec![];
        let _ = out.read_to_end(&mut s);
        String::from_utf8_lossy(&s).into_owned()
    });
    let b = std::thread::spawn(move || {
        let mut s = vec![];
        let _ = err.read_to_end(&mut s);
        String::from_utf8_lossy(&s).into_owned()
    });
    let t = Instant::now();
    let status = loop {
        if let Some(s) = child.try_wait()? {
            break s;
        }
        if t.elapsed() > limit {
            let _ = child.kill();
            let _ = child.wait();
            bail!("Finding the stream took too long");
        }
        std::thread::sleep(Duration::from_millis(40));
    };
    let (out, err) = (a.join().unwrap_or_default(), b.join().unwrap_or_default());
    if status.success() { Ok(out) } else { Err(anyhow!(explain(&err))) }
}

fn stream_url(id: &str) -> Result<String> {
    each_way(|mut c| {
        c.args(["--no-playlist", "-f", FORMAT, "--get-url", "--"]).arg(format!("https://www.youtube.com/watch?v={id}"));
        let out = run(c, Duration::from_secs(30))?;
        out.lines().find(|l| l.starts_with("https://")).map(str::to_string).ok_or_else(|| anyhow!("No audio stream was found"))
    })
}

// What yt-dlp knows about a link: one video, or a list with its titles.
pub fn describe(url: &str) -> Result<serde_json::Value> {
    each_way(|mut c| {
        c.args(["--flat-playlist", "--dump-single-json", "--"]).arg(url);
        Ok(serde_json::from_str(&run(c, Duration::from_secs(120))?)?)
    })
}

// ---------- cache ----------

fn cache_dir() -> PathBuf {
    store::sub_dir("audio")
}

fn live() -> &'static Mutex<HashMap<String, Arc<Blob>>> {
    static L: OnceLock<Mutex<HashMap<String, Arc<Blob>>>> = OnceLock::new();
    L.get_or_init(Default::default)
}

// Returns at once when the song is on disk; otherwise starts fetching it.
// The decoder does not know Opus, so ffmpeg turns such a file into a cached FLAC.
fn from_opus(p: &Path) -> Result<PathBuf> {
    let out = cache_dir().join(format!("opus-{}.flac", &crate::util::sha1_hex(p.to_string_lossy().to_lowercase().as_bytes())[..16]));
    let date = |p: &Path| std::fs::metadata(p).and_then(|m| m.modified()).ok();
    if date(&out).is_some_and(|a| date(p).is_none_or(|b| a >= b)) {
        return Ok(out);
    }
    let ff = tool("ffmpeg").ok_or_else(|| anyhow!("Opus files need ffmpeg: Settings, Storage, Required tools"))?;
    let part = out.with_extension(format!("{}.part", std::process::id()));
    let mut c = Command::new(ff);
    c.args(["-y", "-v", "error", "-i"]).arg(p).args(["-vn", "-sample_fmt", "s16", "-f", "flac"]).arg(&part).stdin(Stdio::null());
    crate::util::no_window(&mut c);
    if !c.status()?.success() {
        let _ = std::fs::remove_file(&part);
        bail!("This file cannot be played");
    }
    std::fs::rename(&part, &out)?;
    Ok(out)
}

pub fn open(t: &Track, local: Option<String>) -> Result<Arc<Blob>> {
    if let Some(p) = local {
        let p = if p.to_lowercase().ends_with(".opus") { from_opus(Path::new(&p))?.to_string_lossy().into_owned() } else { p };
        return Blob::whole(PathBuf::from(&p)).with_context(|| format!("The file is missing: {p}"));
    }
    let id = if cloud::is(t) { t.id.clone() } else { net::video_id(t)? };
    let path = cache_dir().join(format!("{id}.m4a"));
    let mut map = live().lock().unwrap();
    if let Some(b) = map.get(&id)
        && b.failed().is_none()
    {
        return Ok(b.clone());
    }
    if path.exists() {
        // A fresh date keeps songs in use from being trimmed.
        if let Ok(f) = OpenOptions::new().append(true).open(&path) {
            let _ = f.set_modified(std::time::SystemTime::now());
        }
        return Blob::whole(path);
    }
    let part = cache_dir().join(format!("{id}.part"));
    File::create(&part)?;
    let blob = Arc::new(Blob { path: part, st: Mutex::new(State::default()), cv: Condvar::new() });
    map.insert(id.clone(), blob.clone());
    drop(map);
    let (b, t) = (blob.clone(), t.clone());
    crate::util::go(move || {
        if let Err(e) = if cloud::is(&t) { fetch_cloud(&t, &b) } else { fetch(&|| stream_url(&id), &b) } {
            log::warn!("stream {id}: {e:#}");
            b.set(|s| s.err = Some(format!("{e}")));
            live().lock().unwrap().remove(&id);
            return;
        }
        // Readers keep the .part open, so the finished copy gets the final name.
        if std::fs::copy(&b.path, &path).is_err() {
            let _ = std::fs::remove_file(&path);
        }
        live().lock().unwrap().remove(&id);
    });
    Ok(blob)
}

// SoundCloud hands out one file or a list of pieces.
fn fetch_cloud(t: &Track, b: &Blob) -> Result<()> {
    let list = match cloud::source(t)? {
        cloud::Source::File(_) => {
            return fetch(
                &|| match cloud::source(t)? {
                    cloud::Source::File(u) => Ok(u),
                    _ => bail!("SoundCloud changed the stream"),
                },
                b,
            );
        }
        cloud::Source::Pieces(p) => p,
    };
    let get = |u: &String| -> Result<Vec<u8>> {
        let mut last = anyhow!("The stream ended early");
        for n in 0..3 {
            match net::slow_client().get(u).timeout(Duration::from_secs(30)).send().and_then(|r| r.error_for_status()).and_then(|r| r.bytes()) {
                Ok(b) => return Ok(b.to_vec()),
                Err(e) => last = e.into(),
            }
            std::thread::sleep(Duration::from_millis(400 * (n + 1)));
        }
        Err(last)
    };
    // The pieces are small, so a few are fetched side by side.
    let mut f = OpenOptions::new().write(true).open(&b.path)?;
    let mut at = 0;
    for part in list.chunks(8) {
        let got: Vec<Result<Vec<u8>>> = std::thread::scope(|s| {
            let h: Vec<_> = part.iter().map(|u| s.spawn(|| get(u))).collect();
            h.into_iter().map(|t| t.join().unwrap_or_else(|_| Err(anyhow!("The stream ended early")))).collect()
        });
        for d in got {
            let d = d?;
            f.write_all(&d)?;
            at += d.len() as u64;
        }
        f.flush()?;
        b.set(|s| s.have = at);
    }
    if at == 0 {
        bail!("The stream is empty");
    }
    b.set(|s| (s.have, s.total, s.done) = (at, Some(at), true));
    Ok(())
}

fn fetch(find: &dyn Fn() -> Result<String>, b: &Blob) -> Result<()> {
    const STEP: u64 = 1 << 20;
    let mut url = find()?;
    let mut f = OpenOptions::new().write(true).open(&b.path)?;
    let (mut at, mut total, mut tries) = (0u64, None::<u64>, 0);
    while total.is_none_or(|t| at < t) {
        // The first piece is small so sound starts sooner.
        let end = at + if at == 0 { STEP / 4 } else { STEP } - 1;
        let end = total.map(|t| end.min(t - 1)).unwrap_or(end);
        let step = || -> Result<(Vec<u8>, Option<u64>)> {
            let r = net::slow_client().get(&url).header("Range", format!("bytes={at}-{end}")).timeout(Duration::from_secs(30)).send()?.error_for_status()?;
            let t = r.headers().get("content-range").and_then(|v| v.to_str().ok()).and_then(|v| v.rsplit('/').next()).and_then(|v| v.parse().ok());
            let t = t.or(if r.status().as_u16() == 200 { r.content_length() } else { None });
            Ok((r.bytes()?.to_vec(), t))
        };
        match step() {
            Ok((data, t)) if !data.is_empty() => {
                f.write_all(&data)?;
                f.flush()?;
                at += data.len() as u64;
                total = total.or(t).or(Some(at));
                b.set(|s| {
                    s.have = at;
                    s.total = total;
                });
                tries = 0;
            }
            other => {
                tries += 1;
                if tries > 3 {
                    other?;
                    bail!("The stream ended early");
                }
                std::thread::sleep(Duration::from_millis(400 * tries));
                // An expired link needs a new one.
                if tries == 2 {
                    url = find()?;
                }
            }
        }
    }
    b.set(|s| s.done = true);
    Ok(())
}

// Removes leftovers and the oldest songs once the cache is over its limit.
pub fn trim_cache(limit_mb: f32) {
    let mut all: Vec<(std::time::SystemTime, u64, PathBuf)> = vec![];
    for e in std::fs::read_dir(cache_dir()).into_iter().flatten().flatten() {
        let p = e.path();
        let Ok(m) = e.metadata() else { continue };
        if p.extension().is_some_and(|x| x == "part") {
            let busy = live().lock().unwrap().values().any(|b| b.path == p);
            if !busy {
                let _ = std::fs::remove_file(&p);
            }
            continue;
        }
        all.push((m.modified().unwrap_or(std::time::UNIX_EPOCH), m.len(), p));
    }
    all.sort();
    let mut sum: u64 = all.iter().map(|a| a.1).sum();
    for (_, n, p) in all {
        if sum <= (limit_mb as u64) << 20 {
            break;
        }
        if std::fs::remove_file(p).is_ok() {
            sum -= n;
        }
    }
}

pub fn dir_size(d: &Path) -> u64 {
    std::fs::read_dir(d).into_iter().flatten().flatten().map(|e| if e.path().is_dir() { dir_size(&e.path()) } else { e.metadata().map(|m| m.len()).unwrap_or(0) }).sum()
}

// ---------- downloads ----------

pub fn safe_name(s: &str) -> String {
    let n: String = s.chars().map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { ' ' } else { c }).collect();
    let n = n.split_whitespace().collect::<Vec<_>>().join(" ");
    let n: String = n.trim_end_matches(['.', ' ']).chars().take(120).collect();
    if n.is_empty() { "track".into() } else { n }
}

// Finds out before the download starts whether songs can be saved here.
fn check_dir(dir: &Path) -> Result<()> {
    let test = dir.join(".melodix-check");
    match std::fs::create_dir_all(dir).and_then(|_| std::fs::write(&test, b"")) {
        Ok(()) => {
            let _ = std::fs::remove_file(test);
            Ok(())
        }
        Err(e) => bail!(blocked(dir, &e)),
    }
}

// Controlled folder access answers "not found" or "denied", which explains nothing.
fn blocked(dir: &Path, e: &std::io::Error) -> String {
    use std::io::ErrorKind::*;
    match e.kind() {
        NotFound | PermissionDenied => format!("Windows does not let Melodix save in {}. Pick another folder in Settings, Storage", dir.display()),
        StorageFull => "The disk is full".into(),
        _ => format!("Could not save in {}: {e}", dir.display()),
    }
}

pub fn download(t: &Track, dir: &Path, format: &str, progress: impl Fn(f32)) -> Result<PathBuf> {
    let link = if cloud::is(t) { t.url.clone() } else { format!("https://www.youtube.com/watch?v={}", net::video_id(t)?) };
    check_dir(dir)?;
    let base = safe_name(&format!("{} - {}", t.artist, t.title));
    let ff = tool("ffmpeg");
    // Without ffmpeg the original m4a is saved as it is.
    let ext = if ff.is_none() { "m4a" } else { format };
    // The work happens in our own folder; only the finished file moves over.
    let desk = store::sub_dir("saving").join(&crate::util::sha1_hex(t.key().as_bytes())[..16]);
    let _ = std::fs::remove_dir_all(&desk);
    std::fs::create_dir_all(&desk).context("The download could not start")?;
    let got = save_song(&link, cloud::is(t), &desk, ext, ff.as_deref(), progress).and_then(|p| {
        tag(&p, t);
        let mut out = dir.join(format!("{base}.{ext}"));
        let mut n = 2;
        while out.exists() {
            out = dir.join(format!("{base} ({n}).{ext}"));
            n += 1;
        }
        // Moving does not work from one drive to another.
        if std::fs::rename(&p, &out).is_err()
            && let Err(e) = std::fs::copy(&p, &out)
        {
            let _ = std::fs::remove_file(&out);
            bail!(blocked(dir, &e));
        }
        Ok(out)
    });
    let _ = std::fs::remove_dir_all(&desk);
    got
}

fn save_song(link: &str, cloud: bool, desk: &Path, ext: &str, ff: Option<&Path>, progress: impl Fn(f32)) -> Result<PathBuf> {
    ensure_ytdlp().context("yt-dlp could not be fetched")?;
    each_way(|c| {
        // Leftovers from a way that failed must not be taken for the song.
        let _ = std::fs::remove_dir_all(desk);
        std::fs::create_dir_all(desk)?;
        save_once(c, link, cloud, desk, ext, ff, &progress)
    })
}

fn save_once(mut c: Command, link: &str, cloud: bool, desk: &Path, ext: &str, ff: Option<&Path>, progress: &impl Fn(f32)) -> Result<PathBuf> {
    let kind = if cloud { "bestaudio/best" } else { FORMAT };
    c.args(["--no-playlist", "--newline", "--progress", "-f", kind, "-o"]).arg(desk.join("song.%(ext)s"));
    if let Some(ff) = ff {
        c.arg("--ffmpeg-location").arg(ff).args(["-x", "--audio-format", ext, "--audio-quality", "0", "--embed-metadata", "--embed-thumbnail"]);
    }
    c.arg("--").arg(link);
    let mut child = c.spawn().context("yt-dlp could not start")?;
    let mut err = child.stderr.take().unwrap();
    let e = std::thread::spawn(move || {
        let mut s = vec![];
        let _ = err.read_to_end(&mut s);
        String::from_utf8_lossy(&s).into_owned()
    });
    for l in std::io::BufRead::lines(std::io::BufReader::new(child.stdout.take().unwrap())).map_while(std::result::Result::ok) {
        if let Some(p) = l.split('%').next().and_then(|x| x.split_whitespace().last()).and_then(|x| x.parse::<f32>().ok())
            && l.contains("[download]")
        {
            progress(p / 100.0);
        }
    }
    if !child.wait()?.success() {
        bail!(explain(&e.join().unwrap_or_default()));
    }
    let out = desk.join(format!("song.{ext}"));
    if !out.exists() {
        bail!("The file was not written");
    }
    Ok(out)
}

// Our own names are cleaner than the video's, so they win.
fn tag(p: &Path, t: &Track) {
    use lofty::prelude::*;
    let Ok(mut f) = lofty::read_from_path(p) else { return };
    if f.primary_tag().is_none() {
        f.insert_tag(lofty::tag::Tag::new(f.primary_tag_type()));
    }
    if let Some(g) = f.primary_tag_mut() {
        g.set_title(t.title.clone());
        g.set_artist(t.artist.clone());
        if !t.album.is_empty() {
            g.set_album(t.album.clone());
        }
        let _ = g.save_to_path(p, lofty::config::WriteOptions::default());
    }
}

pub fn read_file(p: &Path) -> Option<Track> {
    use lofty::prelude::*;
    let ext = p.extension()?.to_str()?.to_lowercase();
    if !["mp3", "m4a", "flac", "wav", "ogg", "opus", "aac", "mp4"].contains(&ext.as_str()) {
        return None;
    }
    let stem = p.file_stem()?.to_string_lossy().to_string();
    let path = p.to_string_lossy().to_string();
    let (mut title, mut artist, mut album, mut duration, mut art) = (String::new(), String::new(), String::new(), 0.0, false);
    if let Ok(f) = lofty::read_from_path(p) {
        duration = f.properties().duration().as_secs_f64();
        if let Some(g) = f.primary_tag().or(f.first_tag()) {
            title = g.title().unwrap_or_default().to_string();
            artist = g.artist().unwrap_or_default().to_string();
            album = g.album().unwrap_or_default().to_string();
            art = !g.pictures().is_empty();
        }
    }
    if title.is_empty() {
        match stem.split_once(" - ") {
            Some((a, b)) => {
                title = b.trim().into();
                if artist.is_empty() {
                    artist = a.trim().into();
                }
            }
            None => title = stem,
        }
    }
    Some(Track {
        id: format!("local-{}", &crate::util::sha1_hex(path.to_lowercase().as_bytes())[..16]),
        title,
        artist: if artist.is_empty() { "Unknown artist".into() } else { artist },
        album,
        duration,
        thumbnail: if art { format!("file-art:{path}") } else { String::new() },
        platform: "local".into(),
        path,
        ..Default::default()
    })
}

pub fn scan(dir: &Path, out: &mut Vec<Track>, depth: u32) {
    for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let p = e.path();
        if p.is_dir() {
            if depth < 6 {
                scan(&p, out, depth + 1);
            }
        } else if let Some(t) = read_file(&p) {
            out.push(t);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn names_are_safe() {
        assert_eq!(safe_name("AC/DC: T.N.T?"), "AC DC T.N.T");
        assert_eq!(safe_name("..."), "track");
    }
    #[test]
    fn errors_are_explained() {
        let e = |s: &str| explain(&format!("[debug] x\nERROR: [youtube] abc: {s}"));
        assert_eq!(e("Sign in to confirm you’re not a bot. Use --cookies"), BOT);
        assert_eq!(e("Unable to download webpage: HTTP Error 429: Too Many Requests"), BOT);
        // Another way may still find a stream, so this is not "gone".
        assert_eq!(e("Requested format is not available. Use --list-formats"), "No audio stream was found");
        assert_eq!(e("Video unavailable. This video has been removed by the uploader"), GONE);
        assert_eq!(e("Private video. Sign in if you've been granted access"), GONE);
    }
    #[test]
    fn ways_start_with_the_last_good_one() {
        LAST_WAY.store(2, std::sync::atomic::Ordering::Relaxed);
        assert_eq!(ways().collect::<Vec<_>>(), [2, 3, 0, 1]);
        LAST_WAY.store(0, std::sync::atomic::Ordering::Relaxed);
        assert_eq!(ways().collect::<Vec<_>>(), [0, 1, 2, 3]);
    }
    #[test]
    fn reader_waits_for_bytes() {
        let p = std::env::temp_dir().join(format!("melodix-blob-{}", std::process::id()));
        std::fs::write(&p, [7u8; 100]).unwrap();
        let b = Arc::new(Blob { path: p.clone(), st: Mutex::new(State { have: 10, total: Some(100), ..Default::default() }), cv: Condvar::new() });
        let mut r = b.reader().unwrap();
        let mut buf = [0u8; 64];
        assert_eq!(r.read(&mut buf).unwrap(), 10);
        let c = b.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(50));
            c.set(|s| {
                s.have = 100;
                s.done = true;
            });
        });
        assert_eq!(r.read(&mut buf).unwrap(), 64);
        assert_eq!(r.seek(SeekFrom::End(0)).unwrap(), 100);
        assert_eq!(r.read(&mut buf).unwrap(), 0);
        drop(r);
        let _ = std::fs::remove_file(p);
    }
}

#[cfg(test)]
mod live {
    // cargo test live_stream -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_stream() {
        let t = crate::model::Track { id: "tmwMm6vWiD4".into(), platform: "youtube".into(), title: "x".into(), ..Default::default() };
        let t0 = std::time::Instant::now();
        let b = super::open(&t, None).unwrap();
        b.ready().unwrap();
        println!("first bytes after {:.1}s", t0.elapsed().as_secs_f32());
        while b.progress() < 1.0 && b.failed().is_none() {
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        std::thread::sleep(std::time::Duration::from_millis(500));
        println!("done after {:.1}s err {:?}", t0.elapsed().as_secs_f32(), b.failed());
    }

    // Fresh lookups, past the cache: each must give a stream that answers.
    // cargo test live_lookups -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_lookups() {
        use std::sync::atomic::Ordering::Relaxed;
        super::LAST_WAY.store(0, Relaxed);
        for id in ["kJQP7kiw5Fk", "dQw4w9WgXcQ", "JGwWNGJdvx8", "fJ9rUzIMcZQ", "60ItHLz5WEA", "OPf0YbXqDm0"] {
            let t0 = std::time::Instant::now();
            let url = super::stream_url(id).unwrap_or_else(|e| panic!("{id}: {e}"));
            let r = crate::net::slow_client().get(&url).header("Range", "bytes=0-65535").send().unwrap();
            println!("{id}: way {} in {:.1}s, HTTP {}", super::LAST_WAY.load(Relaxed), t0.elapsed().as_secs_f32(), r.status());
            assert!(r.status().is_success(), "{id}: {}", r.status());
            assert_eq!(r.bytes().unwrap().len(), 65536);
        }
    }

    // cargo test live_tools -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_tools() {
        super::get_tools(|| {}).unwrap();
        for t in ["yt-dlp", "ffmpeg"] {
            let p = super::tool(t).unwrap();
            let o = std::process::Command::new(&p).arg(if t == "ffmpeg" { "-version" } else { "--version" }).output().unwrap();
            println!("{} {}", p.display(), String::from_utf8_lossy(&o.stdout).lines().next().unwrap());
        }
    }

    #[test]
    fn a_blocked_folder_is_explained() {
        let free = ('A'..='Z').map(|c| format!("{c}:\\")).find(|d| !std::path::Path::new(d).exists()).unwrap();
        let t = crate::model::Track { id: "tmwMm6vWiD4".into(), platform: "youtube".into(), ..Default::default() };
        let e = super::download(&t, &std::path::Path::new(&free).join("Melodix"), "mp3", |_| {}).unwrap_err().to_string();
        assert!(e.contains("Windows does not let Melodix save in") && !e.contains("os error"), "{e}");
    }

    // cargo test live_download -- --ignored --nocapture
    #[test]
    #[ignore]
    fn live_download() {
        let t = crate::model::Track { id: "tmwMm6vWiD4".into(), platform: "youtube".into(), title: "Test: song".into(), artist: "Artist".into(), ..Default::default() };
        let dir = std::env::temp_dir().join(format!("melodix-dl-{}", std::process::id()));
        for f in ["mp3", "m4a"] {
            let p = super::download(&t, &dir, f, |_| {}).unwrap();
            println!("{} {} bytes", p.display(), std::fs::metadata(&p).unwrap().len());
        }
        let _ = std::fs::remove_dir_all(dir);
    }
}
