// The larger pop-up cards: Last.fm sign in, playlist imports and the banner of one song.
use crate::gfx::*;
use crate::imports;
use crate::imports::Service;
use crate::kit::*;
use crate::media;
use crate::model::*;
use crate::player::*;
use crate::theme::*;
use egui::*;
use std::path::PathBuf;

#[derive(Default)]
pub struct FmForm {
    user: String,
    pass: String,
    key: String,
    secret: String,
    more: bool,
}

pub struct ImportForm {
    svc: Service,
    tab: usize,
    link: String,
    // 0 keeps the name, 1 makes a new list, then the lists of the library.
    into: usize,
    pub files: Vec<PathBuf>,
    liked: bool,
    lists: bool,
    client: String,
    // Takes a link from any service and works out which one it is.
    quick: bool,
}

pub enum Sheet {
    Fm(FmForm),
    Import(ImportForm),
    Banner(Box<Track>),
    // The optional account (account.rs).
    Account(crate::account::Form),
}

impl Sheet {
    pub fn fm(l: &Lastfm) -> Sheet {
        Sheet::Fm(FmForm { key: l.key.clone(), secret: l.secret.clone(), ..Default::default() })
    }
    pub fn import(svc: Service) -> Sheet {
        Sheet::Import(ImportForm { svc, tab: 0, link: String::new(), into: 0, files: vec![], liked: true, lists: true, client: String::new(), quick: false })
    }
    // One box for a playlist link of any service.
    pub fn quick() -> Sheet {
        let mut s = Sheet::import(Service::Spotify);
        if let Sheet::Import(f) = &mut s {
            f.quick = true;
        }
        s
    }
    // Used by the screenshot tour.
    #[cfg(feature = "tour")]
    pub fn tab(mut self, n: usize) -> Sheet {
        if let Sheet::Import(f) = &mut self {
            f.tab = n;
        }
        self
    }
    #[cfg(feature = "tour")]
    pub fn link(mut self, s: &str) -> Sheet {
        if let Sheet::Import(f) = &mut self {
            f.link = s.into();
        }
        self
    }
}

const W: f32 = 440.0;
const PAD: f32 = 24.0;

// Walks down the card.
pub struct Pen {
    pub x: f32,
    pub w: f32,
    pub y: f32,
}

impl Pen {
    pub fn take(&mut self, h: f32, gap: f32) -> Rect {
        let r = rr(self.x, self.y, self.w, h);
        self.y += h + gap;
        r
    }
}

impl View {
    pub fn sheets(&mut self, ctx: &Context, core: &Core, w: f32, h: f32) {
        let Some(mut s) = self.sheet.take() else { return };
        let mem = Id::unique("sheet-h");
        // The height is known after the first frame, which stays hidden.
        let last = ctx.data(|d| d.get_temp::<f32>(mem));
        let r = Rect::from_center_size(pos2(w / 2.0, h / 2.0), vec2(W.min(w - 40.0), last.unwrap_or(300.0)));
        let mut close = false;
        let mut end = r.bottom();
        let all = rr(0.0, 0.0, w, h);
        layer(ctx, "sheet", Order::Foreground, all, |ui| {
            let p = ui.painter().clone();
            p.rect_filled(all, 0.0, black(0.55));
            if ui.interact(all, ui.scope_id().with("scrim"), Sense::click()).clicked() && !ui.rect_contains_pointer(r) && self.menu.is_none() {
                close = true;
            }
            ui.interact(r, ui.scope_id().with("body"), Sense::click());
            shadow(&p, r, 28.0, 24.0, 70.0, 0.0, black(0.5));
            fill(&p, r, 28.0, self.t.container);
            stroke(&p, r, 28.0, 1.0, self.t.veil(0.07));
            if last.is_none() {
                ui.set_opacity(0.0);
            }
            let mut pen = Pen { x: r.left() + PAD, w: r.width() - PAD * 2.0, y: r.top() + PAD };
            match &mut s {
                Sheet::Fm(f) => close |= self.fm_sheet(ui, core, &mut pen, f),
                Sheet::Import(f) => close |= self.import_sheet(ui, core, &mut pen, f),
                Sheet::Banner(t) => close |= self.banner_sheet(ui, core, &mut pen, t),
                Sheet::Account(f) => close |= self.account_sheet(ui, core, &mut pen, f),
            }
            end = pen.y + PAD;
            if ui.input(|i| i.key_pressed(Key::Escape)) {
                close = true;
            }
        });
        let need = end - r.top();
        if last.is_none_or(|l| (l - need).abs() > 0.5) {
            ctx.data_mut(|d| d.insert_temp(mem, need));
            ctx.request_repaint();
        }
        if close {
            ctx.data_mut(|d| d.remove::<f32>(mem));
            self.menu = None;
            self.core(|c| {
                c.drop_bring();
                c.fm_stop();
                c.cloud_stop();
            });
        } else {
            self.sheet = Some(s);
        }
    }

    pub fn sheet_head(&self, ui: &Ui, pen: &mut Pen, ic: &str, color: Color32, title: &str) -> bool {
        let r = pen.take(32.0, 18.0);
        let mut x = r.left();
        if !ic.is_empty() {
            icon(ui.painter(), ic, pos2(x + 11.0, r.center().y), 22.0, color);
            x += 34.0;
        }
        text(ui.painter(), pos2(x, r.center().y), Align2::LEFT_CENTER, title, st(22.0, 700, self.t.on));
        self.round(ui, rr(r.right() - 32.0, r.top(), 32.0, 32.0), "sh-x", "close", 14.0, self.t.raised(), self.t.on_var).clicked()
    }

    // A rounded field with an optional icon; true when Enter was pressed.
    fn sheet_field(&self, ui: &mut Ui, pen: &mut Pen, key: &str, s: &mut String, hint: &str, ic: &str, dots: bool) -> bool {
        let b = pen.take(44.0, 12.0);
        fill(ui.painter(), b, 22.0, self.t.veil(0.05));
        stroke(ui.painter(), b, 22.0, 1.0, self.t.veil(0.08));
        let lead = if ic.is_empty() { 18.0 } else { 44.0 };
        if !ic.is_empty() {
            icon(ui.painter(), ic, pos2(b.left() + 24.0, b.center().y), 17.0, self.t.on_var);
        }
        let x = self.field_with(ui, Rect::from_min_max(pos2(b.left() + lead, b.top()), pos2(b.right() - 16.0, b.bottom())), key, s, hint, 15.4375, 400, dots);
        x.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter))
    }

    pub fn sheet_note(&self, ui: &Ui, pen: &mut Pen, s: &str, c: Color32) {
        let g = lay(ui.painter(), s, &st(14.25, 400, c), pen.w, 0, Some(20.0), Align::LEFT);
        let r = pen.take(g.size().y, 14.0);
        ui.painter().galley(r.min, g, c);
    }

    // Buttons at the bottom right; answers which one was pressed.
    pub fn sheet_foot(&self, ui: &Ui, pen: &mut Pen, no: &str, yes: &str, busy: bool) -> Option<bool> {
        pen.y += 8.0;
        let r = pen.take(42.0, 0.0);
        let mut out = None;
        let mut x = r.right();
        if !yes.is_empty() {
            let yw = self.btn_w(ui, yes, 16.625) + 8.0;
            let b = rr(x - yw, r.top(), yw, 42.0);
            if busy {
                fill(ui.painter(), b, 21.0, self.t.raised());
                self.spinner(ui, b.center(), 9.0, self.t.primary);
            } else if self.button(ui, b, "sh-yes", yes, 16.625, Btn::Primary).clicked() {
                out = Some(true);
            }
            x = b.left() - 8.0;
        }
        let nw = self.btn_w(ui, no, 16.625);
        if self.button(ui, rr(x - nw, r.top(), nw, 42.0), "sh-no", no, 16.625, Btn::Soft).clicked() {
            out = Some(false);
        }
        out
    }

    // ---------- Last.fm ----------

    fn fm_sheet(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, f: &mut FmForm) -> bool {
        let red = Color32::from_rgb(0xd5, 0x10, 0x07);
        if self.sheet_head(ui, pen, "lastfm", red, "Last.fm Scrobbling") {
            return true;
        }
        let l = &core.lib.settings.lastfm;
        if !l.session.is_empty() {
            let r = pen.take(64.0, 14.0);
            fill(ui.painter(), r, 18.0, self.t.veil(0.05));
            text(ui.painter(), pos2(r.left() + 18.0, r.top() + 22.0), Align2::LEFT_CENTER, &format!("@{}", l.user), st(16.625, 600, self.t.on));
            text_dots(ui.painter(), pos2(r.left() + 18.0, r.top() + 34.0), r.width() - 36.0, &core.fm_state(), st(14.25, 400, self.t.on_var));
            self.sheet_note(ui, pen, "Songs are sent to Last.fm after half of them, or four minutes, have been played.", self.t.on_var);
            return match self.sheet_foot(ui, pen, "Disconnect", "Done", false) {
                Some(true) => true,
                Some(false) => {
                    self.core(|c| c.fm_out());
                    false
                }
                None => false,
            };
        }
        let b = pen.take(42.0, 10.0);
        if core.fm.busy {
            fill(ui.painter(), b, 21.0, self.t.raised());
            text(ui.painter(), b.center(), Align2::CENTER_CENTER, "Waiting for Last.fm...", st(16.625, 500, self.t.on_var));
            self.spinner(ui, pos2(b.left() + 30.0, b.center().y), 9.0, self.t.primary);
        } else if self.button(ui, b, "fm-web", "Connect in browser (1-click)", 16.625, Btn::Primary).clicked() {
            let (k, s) = (f.key.clone(), f.secret.clone());
            self.core(move |c| c.fm_browser(k, s));
        }
        let r = pen.take(20.0, 8.0);
        text(ui.painter(), r.center(), Align2::CENTER_CENTER, "or sign in with Last.fm credentials", st(13.0625, 400, self.t.on_var));
        let mut go = self.sheet_field(ui, pen, "fm-user", &mut f.user, "Last.fm username", "", false);
        go |= self.sheet_field(ui, pen, "fm-pass", &mut f.pass, "Last.fm password", "", true);
        let r = pen.take(24.0, 10.0);
        let x = hit(ui, r.with_max_x(r.left() + 230.0), "fm-more");
        icon(ui.painter(), if f.more { "chev" } else { "right" }, pos2(r.left() + 8.0, r.center().y), 13.0, self.t.on_var);
        text(ui.painter(), pos2(r.left() + 22.0, r.center().y), Align2::LEFT_CENTER, "Custom API key (optional)", st(14.25, 500, self.t.on));
        if x.clicked() {
            f.more ^= true;
        }
        if f.more {
            self.sheet_field(ui, pen, "fm-key", &mut f.key, "API key", "", false);
            self.sheet_field(ui, pen, "fm-secret", &mut f.secret, "Shared secret", "", true);
        }
        if !core.fm.error.is_empty() {
            self.sheet_note(ui, pen, &core.fm.error, Color32::from_rgb(255, 120, 110));
        }
        match self.sheet_foot(ui, pen, "Cancel", "Sign in", core.fm.busy) {
            Some(false) => return true,
            Some(true) => go = true,
            None => {}
        }
        if go && !core.fm.busy {
            let (u, p, k, s) = (f.user.clone(), std::mem::take(&mut f.pass), f.key.clone(), f.secret.clone());
            let own = (k.trim().to_string(), s.trim().to_string());
            self.core(move |c| {
                (c.lib.settings.lastfm.key, c.lib.settings.lastfm.secret) = own;
                c.fm_password(u, p, k, s);
            });
        }
        false
    }

    // ---------- imports ----------

    fn sheet_tabs(&self, ui: &Ui, pen: &mut Pen, names: &[&str], sel: &mut usize) {
        let r = pen.take(44.0, 18.0);
        fill(ui.painter(), r, 22.0, self.t.veil(0.04));
        let w = (r.width() - 8.0) / names.len() as f32;
        let tab = |i: usize| rr(r.left() + 4.0 + i as f32 * w, r.top() + 4.0, w, 36.0);
        let drop = self.water(ui, "sheet", Some((*sel, tab(*sel))), tab(0).union(tab(names.len() - 1)), crate::liquid::Water::Tint);
        for (i, n) in names.iter().enumerate() {
            let b = tab(i);
            let x = hit(ui, b, ("sh-tab", i));
            text(ui.painter(), b.center(), Align2::CENTER_CENTER, n, st(15.4375, 600, mix(self.t.on_var, self.t.primary, drop.over(b))));
            if x.clicked() {
                *sel = i;
            }
        }
    }

    fn sheet_into(&mut self, ui: &Ui, core: &Core, pen: &mut Pen, name: &str, into: &mut usize) {
        let r = pen.take(20.0, 8.0);
        text(ui.painter(), r.left_center(), Align2::LEFT_CENTER, "Import into", st(15.4375, 600, self.t.on));
        let mut items = vec![format!("New playlist ({name} name)"), "Create new playlist".to_string()];
        items.extend(core.lib.playlists.iter().map(|p| p.name.clone()));
        let b = pen.take(44.0, 12.0);
        if let Some(i) = self.dropdown(ui, b, "sh-into", &items, (*into).min(items.len() - 1)) {
            *into = i;
        }
    }

    fn sheet_check(&self, ui: &Ui, pen: &mut Pen, label: &str, on: &mut bool) {
        let r = pen.take(28.0, 6.0);
        let x = hit(ui, r, ("sh-check", label));
        let b = Rect::from_center_size(pos2(r.left() + 11.0, r.center().y), Vec2::splat(20.0));
        if *on {
            fill(ui.painter(), b, 6.0, self.t.primary);
            icon(ui.painter(), "check", b.center(), 13.0, self.t.on_primary);
        } else {
            stroke(ui.painter(), b, 6.0, 1.5, self.t.outline);
        }
        text(ui.painter(), pos2(r.left() + 32.0, r.center().y), Align2::LEFT_CENTER, label, st(15.4375, 500, self.t.on));
        if x.clicked() {
            *on ^= true;
        }
    }

    fn import_sheet(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, f: &mut ImportForm) -> bool {
        if core.bring.done {
            return true;
        }
        let quick = f.quick;
        let found = if quick { imports::detect(&f.link) } else { Some(f.svc) };
        let svc = found.unwrap_or(f.svc);
        let name = if found.is_some() { svc.name() } else { "original" };
        let (ic, title) = match svc {
            _ if found.is_none() => ("link", "Import a playlist"),
            Service::Spotify => ("spotify", "Import from Spotify"),
            Service::YouTube => ("youtube", "Import from YouTube"),
            Service::YtMusic => ("yt-music", "Import from YouTube Music"),
            Service::SoundCloud => ("soundcloud", "Import from SoundCloud"),
            Service::Apple => ("apple", "Import from Apple Music"),
            Service::Yandex => ("yandex", "Import from Yandex Music"),
        };
        if self.sheet_head(ui, pen, ic, self.t.on, title) {
            return true;
        }
        match svc {
            _ if quick => {}
            Service::Spotify => self.sheet_tabs(ui, pen, &["Playlist link", "Export files", "Log in"], &mut f.tab),
            Service::Apple => self.sheet_tabs(ui, pen, &["Playlist link", "Export files"], &mut f.tab),
            _ => {}
        }
        let busy = core.bring.busy;
        let into = match f.into {
            0 => Goal::Named,
            1 => Goal::New,
            n => core.lib.playlists.get(n - 2).map(|p| Goal::List(p.id.clone())).unwrap_or(Goal::Named),
        };
        let mut go = false;
        let mut yes = "Import";
        match f.tab {
            0 => {
                let hint = match svc {
                    _ if quick => "Paste a playlist link",
                    Service::Spotify => "Paste a Spotify playlist link",
                    Service::YouTube => "Paste a YouTube playlist or video link",
                    Service::YtMusic => "Paste a YouTube Music playlist link",
                    Service::SoundCloud => "Paste a SoundCloud playlist or track link",
                    Service::Apple => "Paste an Apple Music playlist link",
                    Service::Yandex => "Paste a Yandex Music playlist link",
                };
                go |= self.sheet_field(ui, pen, "sh-link", &mut f.link, hint, "link", false);
                if quick {
                    let (s, c) = match found {
                        _ if f.link.trim().is_empty() => ("Works with Spotify, YouTube, YouTube Music, SoundCloud, Apple Music and Yandex Music links.", self.t.on_var),
                        Some(Service::Spotify) => ("Spotify link", self.t.primary),
                        Some(Service::YouTube) => ("YouTube link", self.t.primary),
                        Some(Service::YtMusic) => ("YouTube Music link", self.t.primary),
                        Some(Service::SoundCloud) => ("SoundCloud link", self.t.primary),
                        Some(Service::Apple) => ("Apple Music link", self.t.primary),
                        Some(Service::Yandex) => ("Yandex Music link", self.t.primary),
                        None => ("This link is not from a service Melodix can import from.", Color32::from_rgb(255, 120, 110)),
                    };
                    self.sheet_note(ui, pen, s, c);
                }
                self.sheet_into(ui, core, pen, name, &mut f.into);
            }
            1 => {
                let help = if svc == Service::Spotify {
                    "Spotify -> Account -> Privacy -> Download your data. When the email arrives, unpack it and pick Playlist1.json and YourLibrary.json here. CSV files from Exportify work too."
                } else {
                    "Music app or iTunes -> File -> Library -> Export Library or Export Playlist. Pick the XML, TXT or M3U file here."
                };
                self.sheet_note(ui, pen, help, self.t.on_var);
                let r = pen.take(42.0, 12.0);
                let w = self.btn_w(ui, "Choose files", 15.4375);
                if self.button(ui, rr(r.left(), r.top(), w, 40.0), "sh-files", "Choose files", 15.4375, Btn::Soft).clicked() {
                    self.acts.push(Act::Pick(8));
                }
                let s = match f.files.as_slice() {
                    [] => "No file chosen".to_string(),
                    [a] => a.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
                    l => format!("{} files", l.len()),
                };
                text_dots(ui.painter(), pos2(r.left() + w + 14.0, r.top() + 10.0), r.width() - w - 14.0, &s, st(14.25, 400, self.t.on_var));
                self.sheet_check(ui, pen, "Liked songs", &mut f.liked);
                self.sheet_check(ui, pen, "Playlists", &mut f.lists);
                pen.y += 6.0;
                self.sheet_into(ui, core, pen, name, &mut f.into);
            }
            _ if imports::connected() => {
                self.sheet_note(ui, pen, "Connected to Spotify. Choose what to bring over.", self.t.on_var);
                self.sheet_check(ui, pen, "Liked songs", &mut f.liked);
                self.sheet_check(ui, pen, "Playlists", &mut f.lists);
                let r = pen.take(40.0, 6.0);
                let w = self.btn_w(ui, "Disconnect Spotify", 14.25);
                if !busy && self.button(ui, rr(r.left(), r.top() + 4.0, w, 36.0), "sp-out", "Disconnect Spotify", 14.25, Btn::Soft).clicked() {
                    imports::log_out();
                }
            }
            _ => {
                yes = "Log in";
                self.sheet_note(ui, pen, "Spotify needs a free app of your own: open developer.spotify.com/dashboard, create an app, add the redirect address below and paste its Client ID.", self.t.on_var);
                let r = pen.take(40.0, 12.0);
                fill(ui.painter(), r, 14.0, self.t.veil(0.05));
                let back = imports::redirect();
                text_dots(ui.painter(), pos2(r.left() + 14.0, r.top() + 11.0), r.width() - 60.0, &back, st(13.0625, 500, self.t.on));
                if self.round(ui, rr(r.right() - 38.0, r.top() + 4.0, 32.0, 32.0), "sp-copy", "link", 15.0, Color32::TRANSPARENT, self.t.on_var).on_hover_text(crate::tongue::say("Copy")).clicked() {
                    ui.ctx().copy_text(back);
                    self.core(|c| c.say(Tone::Good, "Address copied"));
                }
                go |= self.sheet_field(ui, pen, "sp-client", &mut f.client, "Client ID", "", false);
                let r = pen.take(36.0, 8.0);
                let w = self.btn_w(ui, "Open the dashboard", 14.25);
                if self.button(ui, rr(r.left(), r.top(), w, 36.0), "sp-dash", "Open the dashboard", 14.25, Btn::Soft).clicked() {
                    let _ = open::that_detached("https://developer.spotify.com/dashboard");
                }
            }
        }
        if busy {
            let s = if f.tab == 2 && !imports::connected() { "Waiting for Spotify in the browser..." } else { "Reading the songs, long playlists take a moment..." };
            self.sheet_note(ui, pen, s, self.t.on_var);
        } else if !core.bring.error.is_empty() {
            self.sheet_note(ui, pen, &core.bring.error, Color32::from_rgb(255, 120, 110));
        }
        match self.sheet_foot(ui, pen, "Cancel", yes, busy) {
            Some(false) => return true,
            Some(true) => go = true,
            None => {}
        }
        if go && !busy {
            let (tab, link, files, liked, lists, client) = (f.tab, f.link.clone(), f.files.clone(), f.liked, f.lists, f.client.clone());
            let from = if svc == Service::Apple { "apple" } else { "spotify" };
            self.core(move |c| {
                c.bring(into, move || match tab {
                    0 => match if quick { imports::detect(&link) } else { Some(svc) } {
                        Some(s) => imports::by_link(s, &link).map(|x| vec![x]),
                        None if link.trim().is_empty() => Err(anyhow::anyhow!("Paste a link first")),
                        None => Err(anyhow::anyhow!("This link is not from Spotify, YouTube, YouTube Music, SoundCloud, Apple Music or Yandex Music")),
                    },
                    1 => imports::files(&files, from, liked, lists),
                    _ => {
                        if !imports::connected() {
                            imports::log_in(&client)?;
                        }
                        imports::account(liked, lists)
                    }
                })
            });
        }
        false
    }

    // ---------- banner of one song ----------

    fn banner_sheet(&mut self, ui: &mut Ui, core: &Core, pen: &mut Pen, t: &Track) -> bool {
        if self.sheet_head(ui, pen, "c-banners", self.t.on, "Change banner") {
            return true;
        }
        let s = &core.lib.settings;
        let b = core.lib.banners.get(&t.key()).cloned().unwrap_or_default();
        // A preview of what the song panel shows.
        let r = pen.take(150.0, 14.0);
        fill(ui.painter(), r, 20.0, self.t.veil(0.05));
        let file = if b.path.is_empty() { &s.banner_media } else { &b.path };
        if !file.is_empty() {
            if let Some((id, size)) = media::show(ui.ctx(), "preview", file, 0.0) {
                let (q, uv) = media::place(r, size, "zoom");
                tex(ui.painter(), id, q, 20.0, uv, Color32::WHITE);
            }
        } else if let Some((id, a, _)) = pic(ui.ctx(), &t.thumbnail, Look::Square(544)) {
            let uv = Rect::from_center_size(pos2(0.5, 0.5), vec2(1.0, r.height() / r.width()));
            tex(ui.painter(), id, r, 20.0, uv, white(a));
        }
        vgrad(ui.painter(), r, 20.0, &[(0.0, Color32::TRANSPARENT), (0.5, Color32::TRANSPARENT), (1.0, black(0.6))]);
        let state = if !b.path.is_empty() {
            "Custom banner"
        } else if !s.banner_media.is_empty() {
            "Global banner"
        } else {
            "Default art"
        };
        text_dots(ui.painter(), pos2(r.left() + 16.0, r.bottom() - 44.0), r.width() - 32.0, &t.title, st(15.4375, 600, Color32::WHITE));
        text(ui.painter(), pos2(r.left() + 16.0, r.bottom() - 15.0), Align2::LEFT_CENTER, state, st(13.0625, 400, white(0.75)));

        let r = pen.take(40.0, 14.0);
        let w = self.btn_w(ui, "Choose file", 15.4375);
        if self.button(ui, rr(r.left(), r.top(), w, 40.0), "bn-pick", "Choose file", 15.4375, Btn::Primary).clicked() {
            self.acts.push(Act::Pick(7));
        }
        let w2 = self.btn_w(ui, "Reset", 15.4375);
        if !b.path.is_empty() && self.button(ui, rr(r.left() + w + 8.0, r.top(), w2, 40.0), "bn-reset", "Reset", 15.4375, Btn::Soft).clicked() {
            let t = t.clone();
            self.core(move |c| c.set_banner(&t, |b| b.path.clear()));
        }

        let r = pen.take(32.0, 10.0);
        text(ui.painter(), r.left_center(), Align2::LEFT_CENTER, "Custom banner effects", st(15.4375, 500, self.t.on));
        if self.switch(ui, pos2(r.right() - 52.0, r.top()), "bn-fx", b.fx.is_some()) {
            let t = t.clone();
            self.core(move |c| c.set_banner(&t, |b| b.fx = if b.fx.is_some() { None } else { Some([3.0, 100.0, 100.0]) }));
        }
        if let Some(fx) = b.fx {
            for (i, (name, lo, hi, unit)) in [("Blur", 0.0, 20.0, "px"), ("Opacity", 10.0, 100.0, "%"), ("Fade", 10.0, 100.0, "%")].into_iter().enumerate() {
                let r = pen.take(48.0, 8.0);
                text(ui.painter(), pos2(r.left(), r.top() + 8.0), Align2::LEFT_CENTER, name, st(14.25, 400, self.t.on_var));
                text(ui.painter(), pos2(r.right(), r.top() + 8.0), Align2::RIGHT_CENTER, &format!("{:.0}{unit}", fx[i]), st(14.25, 500, self.t.on));
                if let Some(k) = self.slider(ui, rr(r.left(), r.top() + 20.0, r.width(), 28.0), ("bn", i), (fx[i] - lo) / (hi - lo), &Default::default()) {
                    let (t, v) = (t.clone(), (lo + k * (hi - lo)).round());
                    self.core(move |c| {
                        c.set_banner(&t, |b| {
                            if let Some(fx) = &mut b.fx {
                                fx[i] = v;
                            }
                        })
                    });
                }
            }
        }
        self.sheet_foot(ui, pen, "Done", "", false).is_some()
    }
}
