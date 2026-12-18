// Finds, checks and installs new versions, and draws the update card and island.
use crate::gfx::*;
use crate::kit::*;
use crate::model::Settings;
use crate::shell::ease;
use crate::theme::*;
use crate::{net, store, util};
use anyhow::{Result, anyhow, bail};
use egui::*;
use serde_json::Value;
use std::f32::consts::{FRAC_PI_2, TAU};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Instant;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
const REPO: &str = "InoshMatheesha/MeloDiX-YourMusic.YourWorld";
// The certificate every Melodix installer is signed with.
const SIGNER: &str = "59476EE6B9DD8A52AE39E1075E912ABE2F3956F4";
const GREEN: Color32 = Color32::from_rgb(0x30, 0xD1, 0x58);

#[derive(Clone, Default, Debug)]
pub struct Info {
    pub version: String,
    pub notes: String,
    pub at: f64,
    // The release page, for the full notes.
    page: String,
    url: String,
    name: String,
    sha: String,
}

#[derive(Clone, PartialEq, Debug)]
pub enum Stage {
    Idle,
    Checking,
    Available,
    Loading(u8),
    Ready(PathBuf),
    Failed,
}

#[derive(Clone)]
pub struct Up {
    pub info: Option<Info>,
    pub stage: Stage,
    pub checked: Option<Instant>,
    pub error: String,
}

static UP: Mutex<Up> = Mutex::new(Up { info: None, stage: Stage::Idle, checked: None, error: String::new() });

pub fn state() -> Up {
    UP.lock().unwrap().clone()
}

// Tour pictures: a made-up release in a given stage.
#[cfg(feature = "tour")]
pub fn pretend(stage: Stage, version: &str, notes: &str) {
    let mut u = UP.lock().unwrap();
    u.stage = stage;
    u.error.clear();
    u.info = Some(Info { version: version.into(), notes: notes.into(), at: store::now_ms() - 2.0 * 3600e3, ..Default::default() });
}

fn change(ctx: &Context, f: impl FnOnce(&mut Up)) {
    f(&mut UP.lock().unwrap());
    ctx.request_repaint();
}

// ---------- finding ----------

pub fn newer(a: &str, b: &str) -> bool {
    let n = |s: &str| s.split('.').map(|p| p.chars().take_while(char::is_ascii_digit).collect::<String>().parse::<u64>().unwrap_or(0)).chain(std::iter::repeat(0)).take(4).collect::<Vec<_>>();
    n(a) > n(b)
}

// Releases with only phone files are skipped: they are not for this app.
fn newest(list: &Value) -> Option<Info> {
    let mut best: Option<Info> = None;
    for r in list.as_array()? {
        if r["draft"] == true || r["prerelease"] == true {
            continue;
        }
        let Some(a) = r["assets"].as_array().and_then(|a| a.iter().find(|a| a["name"].as_str().is_some_and(|n| n.ends_with("-setup.exe")))) else { continue };
        let s = |v: &Value| v.as_str().unwrap_or("").to_string();
        let version = s(&r["tag_name"]).trim_start_matches(|c: char| !c.is_ascii_digit()).to_string();
        if best.as_ref().is_none_or(|b| newer(&version, &b.version)) {
            best = Some(Info { version, notes: s(&r["body"]), at: util::iso_ms(&s(&r["published_at"])), page: s(&r["html_url"]), url: s(&a["browser_download_url"]), name: s(&a["name"]), sha: s(&a["digest"]).trim_start_matches("sha256:").to_string() });
        }
    }
    best
}

fn feed() -> String {
    #[cfg(feature = "tour")]
    if let Ok(u) = std::env::var("MELODIX_RELEASES") {
        return u;
    }
    format!("https://api.github.com/repos/{REPO}/releases?per_page=30")
}

// `loud` shows a failure in the card; background checks stay quiet.
pub fn check(ctx: &Context, loud: bool, load: bool) {
    {
        let mut u = UP.lock().unwrap();
        if matches!(u.stage, Stage::Checking | Stage::Loading(_) | Stage::Ready(_)) {
            return;
        }
        u.stage = Stage::Checking;
    }
    let ctx = ctx.clone();
    util::go(move || {
        let r = net::client().get(feed()).send().and_then(|r| r.error_for_status()).and_then(|r| r.json::<Value>());
        match r.map_err(|e| anyhow!(e)).and_then(|v| newest(&v).ok_or_else(|| anyhow!("no Windows release found"))) {
            Ok(i) => {
                let new = newer(&i.version, VERSION);
                change(&ctx, |u| {
                    u.checked = Some(Instant::now());
                    u.stage = if new { Stage::Available } else { Stage::Idle };
                    u.info = new.then_some(i);
                });
                if new && load {
                    download(&ctx);
                }
            }
            Err(e) => {
                log::warn!("update check: {e:#}");
                change(&ctx, |u| u.stage = if u.info.is_some() { Stage::Available } else if loud { Stage::Failed } else { Stage::Idle });
            }
        }
    });
}

// ---------- getting ----------

pub fn download(ctx: &Context) {
    let info = {
        let mut u = UP.lock().unwrap();
        let Some(i) = u.info.clone().filter(|_| u.stage == Stage::Available) else { return };
        u.stage = Stage::Loading(0);
        u.error.clear();
        i
    };
    let ctx = ctx.clone();
    util::go(move || match fetch(&info, |p| change(&ctx, |u| u.stage = Stage::Loading(p))) {
        Ok(p) => change(&ctx, |u| u.stage = Stage::Ready(p)),
        Err(e) => {
            log::warn!("update download: {e:#}");
            change(&ctx, |u| {
                u.stage = Stage::Available;
                u.error = e.to_string();
            });
        }
    });
}

fn fetch(i: &Info, tell: impl Fn(u8)) -> Result<PathBuf> {
    if !i.name.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b)) {
        bail!("The update has an unexpected name");
    }
    if !cfg!(feature = "tour") && !i.url.starts_with("https://github.com/InoshMatheesha/") {
        bail!("The update comes from an unexpected address");
    }
    let dir = store::sub_dir("updates");
    for f in std::fs::read_dir(&dir)?.flatten() {
        let _ = std::fs::remove_file(f.path());
    }
    let (part, done) = (dir.join("update.part"), dir.join(&i.name));
    let mut r = net::slow_client().get(&i.url).send()?.error_for_status()?;
    let total = r.content_length().unwrap_or(0);
    let mut out = std::fs::File::create(&part)?;
    let mut sha = util::Sha256::new();
    let (mut buf, mut got, mut last) = (vec![0u8; 1 << 16], 0u64, 0);
    loop {
        let n = r.read(&mut buf)?;
        if n == 0 {
            break;
        }
        out.write_all(&buf[..n])?;
        sha.update(&buf[..n]);
        got += n as u64;
        let p = (got * 100).checked_div(total).unwrap_or(0).min(100) as u8;
        if p != last {
            last = p;
            tell(p);
        }
    }
    drop(out);
    if total > 0 && got != total {
        bail!("The download stopped early");
    }
    if !i.sha.is_empty() && !sha.finish().eq_ignore_ascii_case(&i.sha) {
        bail!("The update file is damaged");
    }
    std::fs::rename(&part, &done)?;
    if let Err(e) = signed_by_us(&done) {
        let _ = std::fs::remove_file(&done);
        return Err(e);
    }
    Ok(done)
}

// The installer runs silently, so it must carry our own signature.
fn signed_by_us(p: &Path) -> Result<()> {
    let script = format!("$s = Get-AuthenticodeSignature -LiteralPath '{}'; '{{0}}|{{1}}' -f $s.Status, $s.SignerCertificate.Thumbprint", p.to_string_lossy().replace('\'', "''"));
    let exe = std::env::var_os("SystemRoot").map(PathBuf::from).unwrap_or("C:\\Windows".into()).join("System32\\WindowsPowerShell\\v1.0\\powershell.exe");
    let mut c = std::process::Command::new(exe);
    c.args(["-NoProfile", "-NonInteractive", "-Command", &script]);
    util::no_window(&mut c);
    let out = c.output()?;
    let s = String::from_utf8_lossy(&out.stdout);
    let (status, thumb) = s.trim().split_once('|').unwrap_or_default();
    // Windows does not know our own certificate, but still notices a changed file.
    if !thumb.eq_ignore_ascii_case(SIGNER) || status == "HashMismatch" || status == "NotSigned" {
        bail!("The update is not signed by Melodix");
    }
    Ok(())
}

// Starts the silent installer; it waits for this copy to close, then opens the new one.
pub fn install() -> bool {
    let Stage::Ready(p) = state().stage else { return false };
    if signed_by_us(&p).is_err() {
        return false;
    }
    std::process::Command::new(p).args(["/S", "/R"]).spawn().map_err(|e| log::warn!("installer: {e}")).is_ok()
}

// ---------- words ----------

fn ago(ms: f64) -> String {
    let s = (store::now_ms() - ms) / 1000.0;
    match s {
        _ if ms <= 0.0 => "New release".into(),
        s if s < 3600.0 => format!("{}m ago", (s / 60.0).max(1.0) as u64),
        s if s < 86400.0 => format!("{}h ago", (s / 3600.0) as u64),
        s if s < 2592000.0 => format!("{}d ago", (s / 86400.0) as u64),
        s => format!("{}mo ago", (s / 2592000.0) as u64),
    }
}

#[derive(PartialEq, Debug)]
enum Note {
    Head(String),
    Item(String),
    Para(String),
}

// The small part of Markdown that release notes use.
fn notes(md: &str) -> Vec<Note> {
    let mut out = vec![];
    for l in md.lines().map(str::trim) {
        // The checksum block after the line is for the download page.
        if l.len() > 2 && l.bytes().all(|b| b == b'-') {
            break;
        }
        if l.is_empty() || l.starts_with("<img") || l.starts_with("![") {
            continue;
        }
        let h = l.trim_start_matches('#');
        out.push(if h.len() < l.len() && h.starts_with(' ') {
            Note::Head(h.trim().into())
        } else if let Some(i) = l.strip_prefix("- ").or(l.strip_prefix("* ")) {
            Note::Item(i.trim().into())
        } else {
            Note::Para(l.into())
        });
    }
    if out.is_empty() {
        out.push(Note::Para("Bug fixes and improvements.".into()));
    }
    out
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Kind {
    New,
    Fixed,
    Faster,
    Better,
}

impl Kind {
    fn of(head: &str) -> Kind {
        let h = head.to_lowercase();
        if h.contains("fix") {
            Kind::Fixed
        } else if ["fast", "speed", "perform", "quick"].iter().any(|w| h.contains(w)) {
            Kind::Faster
        } else if ["improv", "better", "change", "polish"].iter().any(|w| h.contains(w)) {
            Kind::Better
        } else {
            Kind::New
        }
    }
    fn tag(self) -> &'static str {
        match self {
            Kind::New => "NEW",
            Kind::Fixed => "FIXED",
            Kind::Faster => "FASTER",
            Kind::Better => "IMPROVED",
        }
    }
    fn icon(self) -> &'static str {
        match self {
            Kind::New => "sparkle",
            Kind::Fixed => "check",
            Kind::Faster => "gauge",
            Kind::Better => "h-star",
        }
    }
    fn color(self, accent: Color32) -> Color32 {
        match self {
            Kind::New => accent,
            Kind::Fixed => GREEN,
            Kind::Faster => Color32::from_rgb(0xFF, 0xB3, 0x40),
            Kind::Better => Color32::from_rgb(0x64, 0xD2, 0xFF),
        }
    }
}

// One short line per change: the bold lead of each point, or its first
// sentence. Paragraphs (install tips, checksums) are left out.
fn summary(md: &str) -> Vec<(Kind, String)> {
    let mut kind = Kind::New;
    let mut out = vec![];
    for n in notes(md) {
        match n {
            Note::Head(h) => kind = Kind::of(&h),
            Note::Item(s) => {
                let lead = match s.strip_prefix("**").and_then(|r| r.split_once("**")) {
                    Some((b, _)) => b.to_string(),
                    None => s.split(". ").next().unwrap_or(&s).to_string(),
                };
                let lead = lead.replace(['*', '`'], "");
                let lead = lead.trim().trim_end_matches(['.', ':']).trim_matches('"');
                if !lead.is_empty() {
                    out.push((kind, lead.to_string()));
                }
            }
            Note::Para(_) => {}
        }
    }
    if out.is_empty() {
        out.push((Kind::Better, "Bug fixes and improvements".into()));
    }
    out
}

// "2 fixes · 1 speed-up", for the small capsule.
fn counts(list: &[(Kind, String)]) -> String {
    let n = |k: Kind| list.iter().filter(|x| x.0 == k).count();
    let mut out = vec![];
    for (k, one, many) in [(Kind::New, "new feature", "new features"), (Kind::Fixed, "fix", "fixes"), (Kind::Faster, "speed-up", "speed-ups"), (Kind::Better, "improvement", "improvements")] {
        match n(k) {
            0 => {}
            1 => out.push(format!("1 {one}")),
            c => out.push(format!("{c} {many}")),
        }
    }
    out.join(" \u{b7} ")
}

// ---------- drawing ----------

// The capsule at the top: its size, and until when it stays open.
#[derive(Default)]
pub struct Isle {
    shown: f64,
    size: Vec2,
    until: f64,
    pub notes: bool,
    last: String,
    // When the card last opened, for its rows to come in one by one.
    opened: f64,
    was_full: bool,
}

fn ring(p: &Painter, c: Pos2, rad: f32, w: f32, from: f32, share: f32, col: Color32) {
    if share > 0.0 {
        let pts = (0..=48).map(|i| c + Vec2::angled(from + TAU * share * i as f32 / 48.0) * rad).collect();
        p.add(epaint::PathShape::line(pts, Stroke::new(w, col)));
    }
}

impl View {
    // The card in Settings; answers with its height.
    pub fn update_card(&mut self, ui: &Ui, at: Pos2, w: f32) -> f32 {
        let u = state();
        let t = self.t;
        let ver = u.info.as_ref().map(|i| format!("v{}", i.version)).unwrap_or_default();
        let (title, sub, label) = match &u.stage {
            Stage::Idle => (
                "Melodix is up to date",
                match u.checked.map(|c| c.elapsed().as_secs()) {
                    None => format!("You are on v{VERSION}"),
                    Some(s) if s < 60 => format!("v{VERSION} - Checked just now"),
                    Some(s) if s < 3600 => format!("v{VERSION} - Checked {}m ago", s / 60),
                    Some(s) => format!("v{VERSION} - Checked {}h ago", s / 3600),
                },
                "Check for updates",
            ),
            Stage::Checking => ("Looking for updates", "Asking GitHub for the newest release".into(), "Checking..."),
            Stage::Available => ("A new version is here", if u.error.is_empty() { "Fresh fixes and features are ready to download".into() } else { u.error.clone() }, "Update now"),
            Stage::Loading(p) => ("Downloading update", format!("{ver} - {p}%"), "Downloading..."),
            Stage::Ready(_) => ("Update ready to install", "Restart Melodix to finish - it only takes a moment".into(), "Restart & update"),
            Stage::Failed => ("Could not check for updates", "Check your connection and try again".into(), "Try again"),
        };
        let c = match u.stage {
            Stage::Ready(_) => GREEN,
            Stage::Failed => t.error,
            _ => t.primary,
        };
        let with_notes = matches!(u.stage, Stage::Available | Stage::Loading(_) | Stage::Ready(_));
        let p = ui.painter();
        let bw = self.btn_w(ui, label, 15.4375).max(60.0);
        let nw = if with_notes { self.btn_w(ui, "What's new", 15.4375) + 8.0 } else { 0.0 };
        let iw = w - 103.0 - 18.0 - bw - nw - 21.0;
        let a = lay(p, title, &st(19.0, 700, t.on), iw, 2, None, Align::LEFT);
        let b = lay(p, &sub, &st(14.84, 400, t.on_var), iw, 3, Some(18.0), Align::LEFT);
        let ih = a.size().y + 3.0 + b.size().y + if with_notes { 30.0 } else { 0.0 };
        let h = ih.max(64.0) + 38.0;
        let r = Rect::from_min_size(at, vec2(w, h));
        if with_notes {
            shadow(p, r, 24.0, 0.0, 30.0, 0.0, fade(c, 0.16));
        }
        fill(p, r, 24.0, fade(t.container, 0.2));
        radial(p, r, 24.0, vec2(0.0, 0.5), vec2(0.8, 1.4), 0.6, fade(c, 0.16));
        stroke(p, r, 24.0, 1.0, if with_notes { fade(c, 0.5) } else { t.line });

        // Ring, then a mark that tells the state.
        let o = pos2(r.left() + 53.0, r.center().y);
        p.circle_filled(o, 23.0, fade(c, 0.14));
        p.circle_stroke(o, 28.0, Stroke::new(3.5, fade(c, 0.18)));
        let now = self.time as f32;
        match u.stage {
            Stage::Idle => ring(p, o, 28.0, 3.5, 0.0, 1.0, fade(c, 0.45)),
            Stage::Checking => ring(p, o, 28.0, 3.5, now * TAU, 0.32, c),
            Stage::Loading(n) => ring(p, o, 28.0, 3.5, -FRAC_PI_2, n as f32 / 100.0, c),
            Stage::Ready(_) => ring(p, o, 28.0, 3.5, 0.0, 1.0, c),
            _ => {}
        }
        if let Stage::Loading(n) = u.stage {
            text(p, o, Align2::CENTER_CENTER, &format!("{n}%"), st(15.4375, 700, c));
        } else {
            let name = match u.stage {
                Stage::Idle => "check",
                Stage::Checking => "refresh",
                Stage::Ready(_) => "h-star",
                Stage::Failed => "warn",
                _ => "download",
            };
            icon(p, name, o, 22.0, c);
        }
        if matches!(u.stage, Stage::Checking | Stage::Loading(_)) {
            ui.ctx().request_repaint();
        }

        let x = r.left() + 103.0;
        let mut y = r.center().y - ih / 2.0;
        let ah = a.size().y;
        p.galley(pos2(x, y), a, t.on);
        y += ah + 3.0;
        let bh = b.size().y;
        p.galley(pos2(x, y), b, t.on_var);
        y += bh + 9.0;
        if with_notes {
            let chip = |x: f32, s: &str, bg: Color32, fg: Color32| {
                let g = line(p, s, &st(13.656, 600, fg));
                let q = rr(x, y, g.size().x + 18.0, 21.0);
                fill(p, q, 10.5, bg);
                p.galley(q.center() - g.size() / 2.0, g, fg);
                q.right()
            };
            let e = chip(x, &format!("v{VERSION}"), fade(t.highest, 0.2), t.on_var);
            icon(p, "arrow", pos2(e + 15.0, y + 10.5), 14.0, t.on_var);
            chip(e + 30.0, &ver, fade(c, 0.22), c);
        }

        let mr = rr(r.right() - 21.0 - bw, r.center().y - 18.0, bw, 36.0);
        let idle = !matches!(u.stage, Stage::Checking | Stage::Loading(_));
        let pressed = if matches!(u.stage, Stage::Ready(_)) {
            let x = hit(ui, mr, "upd-main");
            shadow(p, mr, 18.0, 4.0, 18.0, 0.0, fade(GREEN, 0.35));
            fill(p, mr, 18.0, if x.hovered() { mix(GREEN, Color32::WHITE, 0.12) } else { GREEN });
            text(p, mr.center(), Align2::CENTER_CENTER, label, st(15.4375, 500, Color32::from_rgb(4, 0x21, 0x0d)));
            x.clicked()
        } else if idle {
            self.button(ui, mr, "upd-main", label, 15.4375, Btn::Primary).clicked()
        } else {
            fill(p, mr, 18.0, fade(t.primary, 0.45));
            text(p, mr.center(), Align2::CENTER_CENTER, label, st(15.4375, 500, fade(t.on_primary, 0.8)));
            false
        };
        if pressed {
            self.press_update(ui.ctx(), &u.stage);
        }
        if with_notes && self.button(ui, rr(mr.left() - nw, mr.top(), nw - 8.0, 36.0), "upd-notes", "What's new", 15.4375, Btn::Soft).clicked() {
            self.isle.notes = true;
        }
        h
    }

    fn press_update(&mut self, ctx: &Context, s: &Stage) {
        match s {
            Stage::Idle | Stage::Failed => check(ctx, true, false),
            Stage::Available => download(ctx),
            Stage::Ready(_) => self.acts.push(Act::Restart),
            _ => {}
        }
    }

    // Top left, in the empty strip beside the search bar, while an update is
    // on its way: a chip, a pill that slides out, and a Details card that
    // drops down with a short summary of the release, never the whole notes.
    // Folded or open it covers nothing; only the card the listener asks for does.
    pub fn island(&mut self, ctx: &Context, s: &Settings, side: Rect, w: f32) {
        let u = state();
        let news = matches!(u.stage, Stage::Available | Stage::Loading(_) | Stage::Ready(_));
        let Some(info) = u.info.clone().filter(|_| news && (s.update_home || self.isle.notes)) else {
            self.isle = Isle::default();
            return;
        };
        let t = self.t;
        let now = self.time;
        let (c, kind) = match u.stage {
            Stage::Ready(_) => (GREEN, "ready"),
            Stage::Loading(_) => (t.primary, "loading"),
            _ => (t.primary, "new"),
        };
        let part = if let Stage::Loading(n) = u.stage { Some(n as f32 / 100.0) } else { None };
        if self.isle.size.x == 0.0 {
            self.isle.shown = now;
        }
        // It opens by itself whenever something changes.
        if self.isle.last != kind {
            self.isle.last = kind.into();
            self.isle.until = now + if kind == "ready" { 10.0 } else { 6.0 };
        }
        let full = self.isle.notes;
        if full && !self.isle.was_full {
            self.isle.opened = now;
        }
        self.isle.was_full = full;
        let open = full || now < self.isle.until || kind == "loading";
        let list = summary(&info.notes);
        let name = format!("Melodix {}", info.version);
        let (title, sub, act) = match u.stage {
            Stage::Loading(n) => (format!("Downloading {n}%"), format!("{name} \u{b7} keep listening"), ""),
            Stage::Ready(_) => ("Update ready".to_string(), format!("{name} \u{b7} restart to install"), "Restart"),
            _ => ("Update available".to_string(), format!("{name} \u{b7} {}", counts(&list)), "Update"),
        };
        let short = match u.stage {
            Stage::Loading(n) => format!("Updating \u{b7} {n}%"),
            Stage::Ready(_) => "Restart to update".to_string(),
            _ => format!("Melodix {} is here", info.version),
        };
        let p0 = ctx.layer_painter(LayerId::background());
        let g_title = line(&p0, &title, &st(15.4375, 650, Color32::WHITE));
        let g_sub = line(&p0, &sub, &st(12.8, 400, white(0.6)));
        let g_short = line(&p0, &short, &st(14.25, 600, Color32::WHITE));
        let pill_w = |s: &str| line(&p0, s, &st(14.25, 600, Color32::WHITE)).size().x + 30.0;
        let (det_w, act_w) = (pill_w("Details"), if act.is_empty() { 0.0 } else { pill_w(act) });

        // The free strip between the title bar and the panels, beside the search bar.
        let wide = 541f32.min(w - 260.0);
        let (x0, x1) = match s.search_pos.as_str() {
            "left" => (side.right() + 12.0 + wide + 16.0, w - 16.0),
            "right" => (12.0, w - 12.0 - wide - 16.0),
            _ => (12.0, w / 2.0 - wide / 2.0 - 16.0),
        };
        let room = (x1 - x0).max(40.0);
        const MID: f32 = 67.0;

        // ---- the card's contents decide its size ----
        let cw = 430f32.min(w - x0 - 16.0);
        let shown_rows = list.len().min(5);
        let chip_w = |k: Kind| line(&p0, k.tag(), &st(10.7, 700, Color32::WHITE)).size().x + 16.0;
        let text_w = cw - 32.0 - 30.0 - 12.0 - 64.0;
        let rows: Vec<(Kind, std::sync::Arc<Galley>)> = list.iter().take(shown_rows).map(|(k, s)| (*k, lay(&p0, s, &st(15.0, 500, white(0.92)), text_w, 2, Some(20.0), Align::LEFT))).collect();
        let rows_h: f32 = rows.iter().map(|r| r.1.size().y.max(30.0) + 10.0).sum();
        let more = list.len().saturating_sub(shown_rows);
        let card_h = 18.0 + 52.0 + 20.0 + 16.0 + 12.0 + rows_h + if more > 0 { 24.0 } else { 0.0 } + 8.0 + 62.0;

        // The Details button comes along when there is room for it.
        let pill_base = 8.0 + 36.0 + 12.0 + g_title.size().x.max(g_sub.size().x) + 16.0 + if act_w > 0.0 { act_w + 8.0 } else { 6.0 };
        let with_det = pill_base + det_w + 6.0 <= room;
        let goal = if full {
            vec2(cw, card_h.min(side.bottom() - (MID - 26.0)))
        } else if open {
            vec2((pill_base + if with_det { det_w + 6.0 } else { 0.0 }).min(room), 52.0)
        } else {
            vec2((6.0 + 28.0 + 10.0 + g_short.size().x + 16.0).min(room), 40.0)
        };
        let k = 1.0 - (-self.dt * 11.0).exp();
        if self.isle.size.x == 0.0 || s.reduce_motion {
            self.isle.size = goal;
        } else {
            let d = goal - self.isle.size;
            self.isle.size += d * k;
            if d.length() > 0.3 {
                ctx.request_repaint();
            } else {
                self.isle.size = goal;
            }
        }
        // It slides in from the left edge.
        let a = ((now - self.isle.shown) / 0.55).clamp(0.0, 1.0) as f32;
        if a < 1.0 {
            ctx.request_repaint();
        }
        let slide = if s.reduce_motion { 0.0 } else { (1.0 - ease(a)) * -34.0 };
        let size = self.isle.size;
        let top = if full { MID - 26.0 } else { MID - size.y / 2.0 };
        let r = rr(x0 + slide, top, size.x, size.y);
        let round = if full { 26.0 } else { (size.y / 2.0).min(26.0) };
        // Contents wait for the shape to get near its goal, so nothing spills.
        let settled = (1.0 - (goal - size).length() / 60.0).clamp(0.0, 1.0);
        let mut go = false;
        let mut later = false;
        let page = if info.page.is_empty() { format!("https://github.com/{REPO}/releases/latest") } else { info.page.clone() };
        layer(ctx, "island", Order::Tooltip, r, |ui| {
            let p = ui.painter().with_clip_rect(ctx.content_rect());
            // Body: deep glass with a glow of the state's colour.
            shadow(&p, r, round, 16.0, 40.0, 0.0, black(0.55 * a));
            shadow(&p, r, round, 0.0, if full { 34.0 } else { 22.0 }, 0.0, fade(c, (if open { 0.26 } else { 0.14 }) * a));
            fill(&p, r, round, Color32::from_rgb(13, 14, 19).gamma_multiply(a));
            radial(&p, r, round, vec2(0.0, 0.0), vec2(1.1, if full { 0.75 } else { 1.6 }), 0.7, fade(c, 0.2 * a));
            radial(&p, r, round, vec2(1.0, 1.0), vec2(0.9, 0.9), 0.6, white(0.035 * a));
            stroke(&p, r, round, 1.0, white(0.11 * a));
            stroke(&p, r.shrink(1.0), round - 1.0, 0.6, fade(c, 0.18 * a));
            let p = ui.painter().with_clip_rect(r);
            // A lit edge on the side that faces the sidebar.
            if full {
                let strip = rr(r.left() + 7.0, r.top() + round * 0.7, 3.0, r.height() - round * 1.4);
                shadow(&p, strip, 1.5, 0.0, 10.0, 0.0, fade(c, 0.6 * a * settled));
                vgrad(&p, strip, 1.5, &[(0.0, fade(NEON[2], a * settled)), (1.0, fade(c, a * settled))]);
            }
            let main = hit(ui, r, "isle-main");

            // A capsule button in the island's own dark style.
            let pill = |ui: &Ui, b: Rect, key: &str, label: &str, fg: Color32, bg: Color32, hov_bg: Color32| {
                let q = hit(ui, b, key);
                let hv = ui.ctx().animate_bool_with_time(q.id.with("h"), q.hovered(), 0.14);
                fill(&p, b, b.height() / 2.0, mix(bg, hov_bg, hv));
                text(&p, b.center(), Align2::CENTER_CENTER, label, st(14.25, 600, fg));
                q.clicked()
            };
            // The app's own icon, with a badge for the state.
            let tile = |o: Pos2, side: f32| {
                let tr = Rect::from_center_size(o, Vec2::splat(side));
                shadow(&p, tr, side * 0.29, 0.0, side * 0.45, 0.0, fade(c, 0.45 * a));
                logo(&p, &s.app_icon, tr, side * 0.29);
                let bo = tr.right_bottom() - vec2(side * 0.1, side * 0.1);
                let br = (side * 0.2).max(5.0);
                match u.stage {
                    Stage::Ready(_) => {
                        p.circle_filled(bo, br + 1.5, Color32::from_rgb(13, 14, 19));
                        p.circle_filled(bo, br, GREEN);
                        icon(&p, "check", bo, br * 1.3, Color32::from_rgb(4, 0x21, 0x0d));
                    }
                    Stage::Available => {
                        // A soft ping behind a download badge.
                        let ping = ((now * 0.8).fract()) as f32;
                        p.circle_filled(bo, br + 1.5 + ping * br * 1.2, fade(NEON[1], 0.45 * (1.0 - ping) * a));
                        p.circle_filled(bo, br + 1.5, Color32::from_rgb(13, 14, 19));
                        p.circle_filled(bo, br, NEON[1]);
                        icon(&p, "arrow-down", bo, br * 1.35, Color32::WHITE);
                        ui.ctx().request_repaint_after(std::time::Duration::from_millis(33));
                    }
                    _ => {}
                }
            };

            if full {
                let f = settled;
                let x0 = r.left() + 18.0;
                let mut y = r.top() + 18.0;
                // Header: icon, name, when.
                tile(pos2(x0 + 26.0, y + 26.0), 52.0);
                text(&p, pos2(x0 + 68.0, y + 15.0), Align2::LEFT_CENTER, &name, st(20.5, 700, white(f)));
                let when = if info.at > 0.0 { format!("Released {}", ago(info.at)) } else { "New release".into() };
                text(&p, pos2(x0 + 68.0, y + 38.0), Align2::LEFT_CENTER, &format!("{when} \u{b7} you have {VERSION}"), st(13.0, 400, white(0.55 * f)));
                let xb = rr(r.right() - 18.0 - 32.0, y + 2.0, 32.0, 32.0);
                let xq = hit(ui, xb, "isle-close");
                p.circle_filled(xb.center(), 16.0, white(if xq.hovered() { 0.14 } else { 0.07 } * f));
                icon(&p, "close", xb.center(), 14.0, white(0.8 * f));
                if xq.clicked() {
                    later = true;
                }
                y += 52.0 + 20.0;
                // The summary.
                text(&p, pos2(x0, y + 8.0), Align2::LEFT_CENTER, "HIGHLIGHTS", st(11.4, 700, white(0.42 * f)));
                p.hline(x0 + 92.0..=r.right() - 18.0, y + 8.0, Stroke::new(1.0, white(0.07 * f)));
                y += 16.0 + 12.0;
                for (i, (kd, g)) in rows.iter().enumerate() {
                    // Rows come in one after another.
                    let ra = (((now - self.isle.opened) as f32 - 0.12 - i as f32 * 0.06) / 0.28).clamp(0.0, 1.0) * f;
                    if ra < 1.0 && !s.reduce_motion {
                        ui.ctx().request_repaint();
                    }
                    let ra = if s.reduce_motion { f } else { ra };
                    let dx = (1.0 - ease(ra)) * 10.0;
                    let rh = g.size().y.max(30.0);
                    let kc = kd.color(t.primary);
                    let o = pos2(x0 + 15.0 + dx, y + rh / 2.0);
                    p.circle_filled(o, 15.0, fade(kc, 0.16 * ra));
                    icon(&p, kd.icon(), o, 15.0, fade(kc, ra));
                    p.galley(pos2(x0 + 42.0 + dx, y + (rh - g.size().y) / 2.0), g.clone(), white(0.92 * ra));
                    let cw2 = chip_w(*kd);
                    let cr = rr(r.right() - 18.0 - cw2, y + rh / 2.0 - 10.0, cw2, 20.0);
                    fill(&p, cr, 10.0, fade(kc, 0.15 * ra));
                    text(&p, cr.center(), Align2::CENTER_CENTER, kd.tag(), st(10.7, 700, fade(kc, ra)));
                    y += rh + 10.0;
                }
                if more > 0 {
                    text(&p, pos2(x0 + 42.0, y + 8.0), Align2::LEFT_CENTER, &format!("+{more} more in the full notes"), st(13.0, 500, white(0.5 * f)));
                    y += 24.0;
                }
                // Footer: the full notes on GitHub, and what to do now.
                let fy = r.bottom() - 62.0;
                let _ = y;
                p.hline(r.left() + 1.0..=r.right() - 1.0, fy, Stroke::new(1.0, white(0.07 * f)));
                let cy = fy + 31.0;
                let lg = line(&p0, "Full release notes", &st(13.6, 500, Color32::WHITE));
                let lr = Rect::from_min_size(pos2(x0, cy - 11.0), vec2(lg.size().x + 22.0, 22.0));
                let lq = hit(ui, lr, "isle-page");
                let lc = white(if lq.hovered() { 0.92 } else { 0.58 } * f);
                p.galley(pos2(x0, cy - lg.size().y / 2.0), lg, lc);
                icon(&p, "link", pos2(lr.right() - 7.0, cy), 13.0, lc);
                if lq.clicked() {
                    let _ = open::that_detached(&page);
                }
                let mut bx = r.right() - 18.0;
                match (&u.stage, part) {
                    (_, Some(n)) => {
                        let bw = 176.0;
                        let br = rr(bx - bw, cy - 18.0, bw, 36.0);
                        fill(&p, br, 18.0, white(0.08 * f));
                        let done = rr(br.left(), br.top(), (bw * n).max(36.0), 36.0);
                        hgrad(&p, done, 18.0, &[(0.0, fade(c, 0.55 * f)), (1.0, fade(c, 0.95 * f))]);
                        text(&p, br.center(), Align2::CENTER_CENTER, &format!("Downloading {}%", (n * 100.0) as u32), st(14.25, 600, white(f)));
                        ui.ctx().request_repaint_after(std::time::Duration::from_millis(100));
                        bx -= bw + 8.0;
                    }
                    (stage, None) => {
                        let label = if matches!(stage, Stage::Ready(_)) { "Restart now" } else { "Update now" };
                        let bw = pill_w(label) + 10.0;
                        let br = rr(bx - bw, cy - 18.0, bw, 36.0);
                        shadow(&p, br, 18.0, 4.0, 16.0, 0.0, fade(c, 0.4 * f));
                        let dark = Color32::from_rgb(4, 0x21, 0x0d);
                        let fg = if c == GREEN { dark } else { t.on_primary };
                        if pill(ui, br, "isle-go", label, fade(fg, f), fade(c, f), fade(mix(c, Color32::WHITE, 0.16), f)) {
                            go = true;
                        }
                        bx -= bw + 8.0;
                    }
                }
                let lw = pill_w("Later");
                if pill(ui, rr(bx - lw, cy - 18.0, lw, 36.0), "isle-later", "Later", white(0.9 * f), white(0.08 * f), white(0.15 * f)) {
                    later = true;
                }
            } else {
                if open {
                    // Icon, words, and one button; a click on the pill opens the details.
                    let f = settled;
                    let o = pos2(r.left() + 8.0 + 18.0, r.center().y);
                    tile(o, 36.0);
                    let tx = o.x + 18.0 + 12.0;
                    let mut bx = r.right() - 8.0;
                    if !act.is_empty() {
                        bx -= act_w;
                        let fg = if c == GREEN { Color32::from_rgb(4, 0x21, 0x0d) } else { t.on_primary };
                        if pill(ui, rr(bx, r.center().y - 17.0, act_w, 34.0), "isle-act", act, fade(fg, f), fade(c, f), fade(mix(c, Color32::WHITE, 0.16), f)) {
                            go = true;
                        }
                    }
                    if with_det {
                        bx -= det_w + 6.0;
                        if pill(ui, rr(bx, r.center().y - 17.0, det_w, 34.0), "isle-det", "Details", white(0.92 * f), white(0.09 * f), white(0.16 * f)) {
                            self.isle.notes = true;
                        }
                    }
                    let words = p.with_clip_rect(Rect::from_min_max(pos2(tx, r.top()), pos2(bx - 10.0, r.bottom())).intersect(r));
                    words.galley(pos2(tx, r.center().y - 18.0), g_title, white(f));
                    words.galley(pos2(tx, r.center().y + 1.5), g_sub, white(0.6 * f));
                    // Download progress runs along the bottom edge.
                    if let Some(n) = part {
                        let lane = rr(r.left() + round, r.bottom() - 3.0, r.width() - 2.0 * round, 2.0);
                        fill(&p, lane, 1.0, white(0.1));
                        fill(&p, rr(lane.left(), lane.top(), lane.width() * n, 2.0), 1.0, c);
                        ui.ctx().request_repaint_after(std::time::Duration::from_millis(100));
                    }
                } else {
                    let o = pos2(r.left() + 6.0 + 14.0, r.center().y);
                    tile(o, 28.0);
                    let words = p.with_clip_rect(Rect::from_min_max(pos2(o.x + 14.0, r.top()), pos2(r.right() - 10.0, r.bottom())).intersect(r));
                    words.galley(pos2(o.x + 14.0 + 10.0, r.center().y - g_short.size().y / 2.0), g_short, white(a));
                    // Download progress runs along the bottom edge.
                    if let Some(n) = part {
                        let lane = rr(r.left() + round, r.bottom() - 3.0, r.width() - 2.0 * round, 2.0);
                        fill(&p, lane, 1.0, white(0.1));
                        fill(&p, rr(lane.left(), lane.top(), lane.width() * n, 2.0), 1.0, c);
                    }
                }
            }
            if main.clicked() && !full {
                if open {
                    self.isle.notes = true;
                }
                self.isle.until = now + 8.0;
            }
            if ui.rect_contains_pointer(r) && open && !full {
                self.isle.until = self.isle.until.max(now + 2.5);
            }
        });
        if go {
            self.press_update(ctx, &u.stage);
        }
        if later {
            self.isle.notes = false;
            self.isle.until = now;
        }
        // A click elsewhere or Escape folds the card away.
        if full && now > self.isle.opened + 0.1 {
            let away = ctx.input(|i| i.key_pressed(Key::Escape) || i.pointer.any_pressed() && i.pointer.interact_pos().is_some_and(|q| !r.contains(q)));
            if away {
                self.isle.notes = false;
                self.isle.until = now + 2.5;
            }
        }
        if open && !full {
            ctx.request_repaint_after(std::time::Duration::from_millis(250));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn versions_compare_by_number() {
        assert!(newer("3.0.10", "3.0.9") && newer("3.1", "3.0.9"));
        assert!(!newer("3.0.2", "3.0.2") && !newer("2.1.14", "3.0.1"));
    }

    #[test]
    fn phone_releases_are_skipped() {
        let a = |n: &str| json!([{ "name": n, "browser_download_url": "u", "digest": "sha256:ab" }]);
        let l = json!([
            { "tag_name": "android-v9.0.0", "assets": a("Melodix-9.0.0-universal.apk") },
            { "tag_name": "v3.0.2", "assets": a("Melodix_3.0.2_x64-setup.exe"), "published_at": "2026-12-14T10:00:00Z" },
            { "tag_name": "v2.1.14", "assets": a("Melodix_2.1.14_x64-setup.exe") },
            { "tag_name": "v4.0.0", "prerelease": true, "assets": a("Melodix_4.0.0_x64-setup.exe") }
        ]);
        let i = newest(&l).unwrap();
        assert_eq!((i.version.as_str(), i.sha.as_str()), ("3.0.2", "ab"));
        assert!(i.at > 1.7e12);
    }

    #[test]
    fn summary_keeps_one_line_per_change() {
        let md = "## Fixed\n- **Songs skipping** after 15 s. More words.\n- Wrong length on the bar. It was long.\n\n## Faster\n- Songs start about twice as fast\n\nInstall tip\n---\n- **Not this**";
        let s = summary(md);
        assert_eq!(s, vec![(Kind::Fixed, "Songs skipping".into()), (Kind::Fixed, "Wrong length on the bar".into()), (Kind::Faster, "Songs start about twice as fast".into())]);
        assert_eq!(counts(&s), "2 fixes \u{b7} 1 speed-up");
        assert_eq!(summary("Just text"), vec![(Kind::Better, "Bug fixes and improvements".into())]);
    }

    #[test]
    fn notes_stop_at_the_line() {
        let n = notes("## New\r\n- **Fast** start\n\nText\n---\nSHA-256");
        assert_eq!(n, vec![Note::Head("New".into()), Note::Item("**Fast** start".into()), Note::Para("Text".into())]);
    }

    // Reads the real release list.
    #[test]
    #[ignore]
    fn live_newest_release() {
        let v: Value = net::client().get(feed()).send().unwrap().json().unwrap();
        let i = newest(&v).unwrap();
        println!("{} {} {}", i.version, i.name, i.sha);
        assert_eq!(i.sha.len(), 64);
    }

    #[test]
    #[ignore]
    fn live_fetch_is_signed() {
        let v: Value = net::client().get(feed()).send().unwrap().json().unwrap();
        println!("{:?}", fetch(&newest(&v).unwrap(), |p| print!("{p} ")).unwrap());
    }
}
