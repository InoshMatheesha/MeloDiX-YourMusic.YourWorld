// The optional account: the circle on Home, the sign-in sheet, the first sync and leaving.
// The account itself is a tab of Settings (settings.rs). A build without Google sign-in
// (sync.rs) shows none of it.
use crate::gfx::*;
use crate::kit::*;
use crate::player::*;
use crate::sheets::{Pen, Sheet};
use crate::shell::ease;
use crate::store;
use crate::sync::{self, Account, Report, Trouble};
use crate::theme::*;
use egui::*;

#[derive(Default)]
pub struct Form {
    // Asked before: signing out, deleting the synced data.
    sure: Option<Leave>,
    again: bool,
    begun: bool,
}

#[derive(Clone, Copy, PartialEq)]
pub enum Leave {
    SignOut,
    Delete,
}

impl Form {
    // Asks before leaving.
    pub fn sure(l: Leave) -> Form {
        Form { sure: Some(l), ..Default::default() }
    }

    // Google wants the same account to sign in once more.
    pub fn again() -> Form {
        Form { again: true, ..Default::default() }
    }
}

pub const PHONE: Color32 = Color32::from_rgb(0xae, 0xd8, 0xff);
pub const PC: Color32 = Color32::from_rgb(0xff, 0xb5, 0x9c);
pub const RED: Color32 = Color32::from_rgb(255, 120, 110);
const INK: Color32 = Color32::from_rgb(0x1f, 0x1f, 0x1f);

pub fn tint(kind: &str) -> Color32 {
    if kind == "phone" { PHONE } else { PC }
}

pub fn problem(t: &Trouble) -> &'static str {
    match t {
        Trouble::Offline => "No connection. Syncing goes on when you're back online.",
        Trouble::SignInAgain => "Google asks you to sign in again.",
        Trouble::DriveFull => "Your Google Drive is full. Free some space, then sync again.",
        Trouble::NewerApp => "Another device has a newer Melodix. Update this one to sync everything.",
        Trouble::NotAllowed => "Google didn't get your OK for the Melodix folder. Try again and allow it.",
        _ => "That didn't work. Try again in a moment.",
    }
}

pub fn ago(at: i64) -> String {
    let min = (store::now_ms() as i64 - at) / 60_000;
    let s = |n: i64, one: &str| if n == 1 { format!("1 {one} ago") } else { format!("{n} {one}s ago") };
    match min {
        ..2 => "just now".into(),
        2..60 => s(min, "minute"),
        60..1440 => s(min / 60, "hour"),
        _ => s(min / 1440, "day"),
    }
}

fn many(n: usize, one: &str) -> String {
    format!("{n} {one}{}", if n == 1 { "" } else { "s" })
}

impl View {
    // The user's picture, or the first letter of the name.
    pub fn portrait(&self, p: &Painter, c: Pos2, rad: f32, a: &Account, alpha: f32) {
        let r = Rect::from_center_size(c, Vec2::splat(rad * 2.0));
        fill(p, r, rad, fade(self.t.primary, alpha));
        let first = a.name.chars().next().unwrap_or('M').to_uppercase().to_string();
        text(p, c, Align2::CENTER_CENTER, &first, st(rad * 0.95, 700, fade(self.t.on_primary, alpha)));
        if let Some((id, k, _)) = pic(p.ctx(), &a.photo, Look::Square(px(p.ctx(), rad * 2.0))) {
            tex(p, id, r, rad, UV, white(k * alpha));
        }
    }

    // Beside the search box on Home: the only place that hints at an account.
    pub fn account_circle(&mut self, ui: &Ui, core: &Core, c: Pos2, a: f32) {
        if a < 0.05 {
            return;
        }
        let r = Rect::from_center_size(c, Vec2::splat(44.0));
        let x = hit(ui, r, "account");
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.16);
        let k = press(ui, &x);
        let p = ui.painter();
        match core.cloud.state.account.as_ref() {
            Some(me) => {
                self.portrait(p, c, 20.0 * k, me, a);
                p.circle_stroke(c, 22.0 * k, Stroke::new(1.5, fade(self.t.primary, a * (0.35 + 0.4 * h))));
                if core.cloud.trouble.as_ref().is_some_and(|t| *t != Trouble::Offline) {
                    p.circle(c + vec2(15.0, -15.0), 5.0, fade(RED, a), Stroke::new(2.0, self.t.panel));
                }
            }
            None => {
                let b = Rect::from_center_size(c, Vec2::splat(44.0 * k));
                fill(p, b, 22.0, fade(self.t.high, 0.72 * a));
                stroke(p, b, 22.0, 1.0, fade(self.t.on, (0.1 + 0.1 * h) * a));
                icon(p, "person", c, 20.0, fade(mix(self.t.on_var, self.t.on, h), a));
            }
        }
        if a > 0.5 && x.clicked() {
            if core.cloud.signed_in() {
                self.open_account();
            } else {
                self.sheet = Some(Sheet::Account(Form::default()));
            }
        }
    }

    // In Wrapped, once: "Not now" means it never comes back. Answers with the room it takes.
    pub fn account_invite(&mut self, ui: &Ui, core: &Core, a: Rect, y: f32) -> f32 {
        if !sync::available() || core.cloud.signed_in() || core.cloud.state.invited || core.lib.stats.is_empty() {
            return 0.0;
        }
        let p = ui.painter();
        let r = rr(a.left(), y, a.width(), 88.0);
        fill(p, r, 20.0, self.t.container);
        hgrad(p, r, 20.0, &[(0.0, fade(PHONE, 0.13)), (0.5, fade(PC, 0.07)), (1.0, fade(PC, 0.0))]);
        stroke(p, r, 20.0, 1.0, self.t.veil(0.08));
        disc(p, r.left_center() + vec2(43.0, 0.0), 22.0, PHONE, self.time as f32);
        disc(p, r.left_center() + vec2(69.0, 0.0), 22.0, PC, self.time as f32);
        ui.ctx().request_repaint();
        let (yes, x) = self.button_right(ui, "invite-yes", r.right() - 20.0, r.center().y, "Join them", 15.4375, Btn::Primary);
        let (no, x) = self.button_right(ui, "invite-no", x - 8.0, r.center().y, "Not now", 15.4375, Btn::Soft);
        let left = r.left() + 111.0;
        text_dots(p, pos2(left, r.top() + 21.0), x - 16.0 - left, "Do you listen on your phone too?", st(17.8125, 600, self.t.on));
        text_dots(p, pos2(left, r.top() + 47.0), x - 16.0 - left, "Sign in and both count in one Wrapped.", st(14.25, 400, self.t.on_var));
        if yes.clicked() {
            self.sheet = Some(Sheet::Account(Form::default()));
        }
        if no.clicked() {
            self.core(|c| c.cloud_no_invite());
        }
        r.height() + 24.0
    }

    // True when the sheet should close.
    pub fn account_sheet(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, f: &mut Form) -> bool {
        let c = &core.cloud;
        // The sign-in starts after this sheet is first drawn.
        let first = !std::mem::replace(&mut f.begun, true);
        match (&c.state.account, f.sure) {
            // The synced data is deleted: the Account tab says the rest.
            (None, Some(_)) => true,
            (None, None) => self.sign_in(ui, core, pen),
            (Some(_), Some(l)) => self.leave(ui, core, pen, l),
            (Some(_), None) if c.joining || c.report.is_some() => self.join_show(ui, core, pen, c.report.as_ref()),
            (Some(_), None) if f.again && (first || c.signing || c.trouble.is_some()) => self.sign_in(ui, core, pen),
            (Some(_), None) => {
                self.open_account();
                true
            }
        }
    }

    pub fn google_button(&self, ui: &Ui, b: Rect, busy: bool) -> bool {
        let x = hit(ui, b, "google");
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.16);
        let b = Rect::from_center_size(b.center(), b.size() * press(ui, &x));
        let p = ui.painter();
        fill(p, b, b.height() / 2.0, mix(Color32::WHITE, Color32::from_rgb(0xe8, 0xf0, 0xfe), h));
        // White on a light page needs an edge.
        if self.t.light {
            stroke(p, b, b.height() / 2.0, 1.0, Color32::from_rgb(0xc9, 0xcd, 0xd4));
        }
        let label = if busy { "Waiting for Google..." } else { "Continue with Google" };
        let w = line(p, label, &st(16.625, 600, INK)).size().x;
        let left = b.center().x - (w + 30.0) / 2.0;
        let at = pos2(left + 10.0, b.center().y);
        if busy {
            self.spinner(ui, at, 8.0, Color32::from_rgb(0x42, 0x85, 0xf4));
        } else {
            for (part, c) in [("google-1", 0xEA4335u32), ("google-2", 0x4285F4), ("google-3", 0xFBBC05), ("google-4", 0x34A853)] {
                icon(p, part, at, 20.0, Color32::from_rgb((c >> 16) as u8, (c >> 8) as u8, c as u8));
            }
        }
        text(p, pos2(left + 30.0, b.center().y), Align2::LEFT_CENTER, label, st(16.625, 600, INK));
        x.clicked() && !busy
    }

    fn sign_in(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen) -> bool {
        if self.sheet_head(ui, pen, "", self.t.on, "Your music, on every device") {
            return true;
        }
        let p = ui.painter().clone();
        if core.cloud.gone {
            self.sheet_note(ui, pen, "The synced data was deleted from another device, so syncing stopped here. Your music is still on this computer.", self.t.on_var);
        }
        for (ic, s, on) in [("heart", "Liked songs and playlists", true), ("clock", "History and Wrapped", true), ("download", "Downloads stay on each device", false)] {
            let r = pen.take(44.0, 4.0);
            let c = r.left_center() + vec2(20.0, 0.0);
            p.circle_filled(c, 20.0, if on { fade(self.t.primary, 0.14) } else { self.t.veil(0.04) });
            icon(&p, ic, c, 18.0, if on { self.t.primary } else { self.t.outline });
            text(&p, pos2(r.left() + 54.0, r.center().y), Align2::LEFT_CENTER, s, st(16.625, 500, if on { self.t.on } else { self.t.outline }));
            if on {
                icon(&p, "check", r.right_center() - vec2(12.0, 0.0), 15.0, self.t.primary);
            }
        }
        pen.y += 10.0;
        self.sheet_note(ui, pen, "It is kept in a hidden folder in your own Google Drive. Melodix can't see your other files.", self.t.on_var);
        if let Some(t) = &core.cloud.trouble {
            self.sheet_note(ui, pen, problem(t), RED);
        }
        let b = pen.take(48.0, 10.0);
        if self.google_button(ui, b, core.cloud.signing) {
            self.core(|c| c.cloud_sign_in());
        }
        let no = if core.cloud.signed_in() { "Not now" } else { "Keep using without an account" };
        self.button(ui, pen.take(48.0, 0.0), "guest", no, 16.625, Btn::Soft).clicked()
    }

    // Two records, the phone's and this computer's, become one.
    fn join_show(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, r: Option<&Report>) -> bool {
        let first = r.is_some_and(|r| r.others.is_empty());
        let title = match r {
            None => "Bringing your music together",
            Some(_) if first => "You're signed in",
            Some(_) => "Your music is together",
        };
        if self.sheet_head(ui, pen, "", self.t.on, title) {
            return true;
        }
        let p = ui.painter().clone();
        let area = pen.take(150.0, 14.0);
        let k = ease(ui.ctx().animate_bool_with_time(Id::unique("join"), r.is_some(), 1.1));
        let apart = egui::lerp(76.0..=0.0, k) + (self.time as f32 * 1.6).sin() * 5.0 * (1.0 - k);
        p.circle_filled(area.center(), 74.0, fade(mix(PHONE, PC, 0.5), 0.10 * k));
        if !first || k < 0.5 {
            disc(&p, area.center() + vec2(apart, 0.0), 58.0, PC, self.time as f32);
        }
        disc(&p, area.center() - vec2(if first { apart * (1.0 - k) } else { apart }, 0.0), 58.0, if first { PC } else { PHONE }, self.time as f32);
        if !first && k > 0.9 {
            // One record now, its label half of each.
            half(&p, area.center(), 58.0 * 0.4, self.time as f32 * 1.4, PC, (k - 0.9) * 10.0);
        }
        ui.ctx().request_repaint();
        let Some(r) = r else {
            self.sheet_note(ui, pen, "Nothing is deleted from either device.", self.t.on_var);
            return self.sheet_foot(ui, pen, "Hide", "", false).is_some();
        };
        if first {
            self.sheet_note(ui, pen, "Now open Melodix on your phone and sign in with the same Google account. It joins by itself.", self.t.on_var);
            return self.sheet_foot(ui, pen, "", "Continue", false).is_some();
        }
        let there = match r.others.as_slice() {
            [one] if one == "phone" => "liked on your phone",
            _ => "liked on other devices",
        };
        let row = pen.take(82.0, 14.0);
        let w = (row.width() - 12.0) / 2.0;
        for (i, (n, s, c)) in [(r.there, there, PHONE), (r.here, "liked on this computer", PC)].into_iter().enumerate() {
            let b = rr(row.left() + i as f32 * (w + 12.0), row.top(), w, row.height());
            fill(&p, b, 18.0, fade(c, 0.10));
            text(&p, b.left_top() + vec2(18.0, 30.0), Align2::LEFT_CENTER, &n.to_string(), st(30.875, 700, if self.t.light { self.t.on } else { c }));
            text_dots(&p, b.left_top() + vec2(18.0, 52.0), w - 30.0, s, st(14.25, 400, self.t.on_var));
        }
        let both = (r.here + r.there).saturating_sub(r.now);
        let l = pen.take(26.0, 2.0);
        text(&p, l.left_center(), Align2::LEFT_CENTER, &format!("{} and {}, everywhere", many(r.now, "liked song"), many(r.lists, "playlist")), st(16.625, 600, self.t.on));
        if both > 0 {
            let s = if both == 1 { "1 was on both, so it counts once.".into() } else { format!("{both} were on both, so they count once.") };
            self.sheet_note(ui, pen, &s, self.t.on_var);
        }
        self.sheet_note(ui, pen, "Nothing was deleted from either device.", self.t.on_var);
        if core.cloud.trouble.is_some() {
            return true;
        }
        self.sheet_foot(ui, pen, "", "Continue", false).is_some()
    }

    // Phones and computers as parts of one bar.
    pub fn year_bar(&self, p: &Painter, bar: Rect, l: &[(String, String, i64, f64)]) {
        let all: f64 = l.iter().map(|d| d.3).sum();
        let round = bar.height() / 2.0;
        let parts: Vec<_> = ["phone", "pc"].iter().map(|k| (tint(k), l.iter().filter(|d| (d.1 == "phone") == (*k == "phone")).map(|d| d.3).sum::<f64>())).filter(|x| x.1 > 0.0).collect();
        if parts.is_empty() {
            fill(p, bar, round, self.t.veil(0.08));
        }
        let room = bar.width() - 4.0 * parts.len().saturating_sub(1) as f32;
        let mut x = bar.left();
        for (i, (c, n)) in parts.iter().enumerate() {
            let w = if i + 1 == parts.len() { bar.right() - x } else { (room * (n / all) as f32).clamp(10.0, room - 10.0) };
            fill(p, rr(x, bar.top(), w, bar.height()), round, *c);
            x += w + 4.0;
        }
    }

    fn leave(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, l: Leave) -> bool {
        let (title, s, yes) = match l {
            Leave::SignOut => ("Sign out?", "Your songs, playlists and history stay on this computer. They stop syncing, and Wrapped counts this computer only.", "Sign out"),
            Leave::Delete => ("Delete the synced data?", "The hidden Melodix folder in your Google Drive is emptied and all your devices stop syncing. Each device keeps the music it has. This cannot be undone.", "Delete"),
        };
        if self.sheet_head(ui, pen, "", self.t.on, title) {
            return true;
        }
        self.sheet_note(ui, pen, s, self.t.on_var);
        if let Some(t) = &core.cloud.trouble {
            self.sheet_note(ui, pen, problem(t), RED);
        }
        match self.sheet_foot(ui, pen, "Cancel", yes, core.cloud.busy) {
            Some(false) => return true,
            Some(true) if l == Leave::SignOut => {
                self.core(|c| c.cloud_sign_out());
                return true;
            }
            // Stays open until the folder is empty.
            Some(true) => self.core(|c| c.cloud_delete()),
            None => {}
        }
        false
    }
}

fn half(p: &Painter, c: Pos2, rad: f32, turn: f32, tint: Color32, a: f32) {
    let pts = (0..=32).map(|n| c + Vec2::angled(turn + n as f32 / 32.0 * std::f32::consts::PI) * rad).collect();
    p.add(Shape::convex_polygon(pts, fade(tint, a), Stroke::NONE));
    p.circle_filled(c, rad * 0.175, Color32::from_rgb(0x14, 0x15, 0x1a));
}

// A small spinning record with a coloured label.
pub fn disc(p: &Painter, c: Pos2, rad: f32, tint: Color32, time: f32) {
    p.circle(c, rad, Color32::from_rgb(0x14, 0x15, 0x1a), Stroke::new(1.0, white(0.16)));
    for k in [0.88, 0.76, 0.64, 0.52] {
        p.circle_stroke(c, rad * k, Stroke::new(rad * 0.016, white(0.07)));
    }
    // Two glints turn with it.
    for i in 0..2 {
        let a = time * 1.4 + i as f32 * std::f32::consts::PI;
        let pts: Vec<Pos2> = (0..12).map(|n| c + Vec2::angled(a + n as f32 * 0.045) * rad * 0.7).collect();
        p.add(Shape::line(pts, Stroke::new(rad * 0.46, white(0.05))));
    }
    p.circle_filled(c, rad * 0.4, tint);
    p.circle_filled(c + Vec2::angled(time * 1.4) * rad * 0.26, rad * 0.045, black(0.35));
    p.circle_filled(c, rad * 0.07, Color32::from_rgb(0x14, 0x15, 0x1a));
}
