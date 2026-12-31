// The pages in the middle panel.
use crate::gfx::*;
use crate::kit::*;
use crate::liquid::*;
use crate::model::*;
use crate::player::*;
use crate::shell::*;
use crate::store;
use crate::theme::*;
use egui::*;

impl View {
    pub fn main_panel(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let r = l.main;
        fill(ui.painter(), r, 34.0, self.t.panel);
        // Keeps clicks on the panel from reaching anything else.
        ui.interact(r, ui.scope_id().with("main"), Sense::click());
        let key = match &self.page {
            Page::Home => "home".to_string(),
            Page::Playlist(id) => format!("pl-{id}"),
            Page::Settings => format!("set-{}", self.set_tab),
            p => format!("{p:?}").to_lowercase(),
        };
        let page = self.page.clone();
        let mut c = ui.new_child(UiBuilder::new().max_rect(r).id_salt("page"));
        c.set_clip_rect(r);
        let ui = &mut c;
        match page {
            // These two handle their own scrolling.
            Page::Album => self.album_page(ui, core, l),
            Page::Settings => self.settings_page(ui, core, l),
            page => {
                let hero = page == Page::Artist;
                let area = Rect::from_min_max(pos2(r.left() + 36.0, r.top() + if hero { 0.0 } else { 28.0 }), pos2(r.right() - 41.0, r.bottom()));
                self.scrolled(ui, area, r, &key, Some(r.right() - 5.0), |v, ui, y| {
                    let a = Rect::from_min_max(pos2(area.left(), y), pos2(area.right(), y));
                    match page {
                        Page::Home => v.home(ui, core, a),
                        Page::Search => v.search_page(ui, core, a),
                        Page::Queue => v.queue_page(ui, core, a),
                        Page::Downloads => v.downloads_page(ui, core, a),
                        Page::Liked => v.liked_page(ui, core, a),
                        Page::Local => v.local_page(ui, core, a),
                        Page::Albums => v.albums_page(ui, core, a),
                        Page::Wrapped => v.wrapped_page(ui, core, a),
                        Page::Radio => v.radio_page(ui, core, a),
                        Page::Playlist(id) => v.playlist_page(ui, core, a, &id),
                        Page::Artist => v.artist_page(ui, core, a, l),
                        _ => 0.0,
                    }
                });
            }
        }
        let low = Rect::from_min_max(pos2(r.left() + 34.0, r.bottom() - 32.0), pos2(r.right() - 34.0, r.bottom()));
        edge_fade(ui.painter(), low, self.t.panel, false);
        let cut = self.page == Page::Artist || self.page == Page::Album;
        if cut {
            self.corners(ui, core, l, r, 34.0);
        }
    }

    // Draws the rows that can be seen; answers the height and what was pressed.
    fn rows(&mut self, ui: &mut Ui, core: &Core, at: Pos2, w: f32, list: &[Track], first: usize, h: f32, o: &RowLook) -> (f32, Option<(usize, Hit)>) {
        let clip = ui.clip_rect();
        let mut out = None;
        for (i, t) in list.iter().enumerate() {
            let r = rr(at.x, at.y + i as f32 * (h + 4.0), w, h);
            if r.bottom() < clip.top() || r.top() > clip.bottom() {
                continue;
            }
            let x = self.row(ui, core, r, first + i, t, o);
            if x != Hit::None {
                out = Some((i, x));
            }
        }
        (list.len() as f32 * (h + 4.0), out)
    }

    // The same, and each row can be dragged to another place: answers (from, to) after a drop.
    #[allow(clippy::type_complexity)]
    fn rows_free(&mut self, ui: &mut Ui, core: &Core, at: Pos2, w: f32, list: &[Track], name: &str, scroll: &str, lock: usize, o: &RowLook) -> (f32, Option<(usize, Hit)>, Option<(usize, usize)>) {
        let (h, clip) = (64.0, ui.clip_rect());
        let l = Rail { key: name, scroll, n: list.len(), step: h + 4.0, top: at.y, lock, clip };
        if let Some((y, k)) = self.row_gap(ui, &l) {
            let g = rr(at.x, y, w, h);
            fill(ui.painter(), g, 20.0, fade(self.t.primary, 0.06 * k));
            stroke(ui.painter(), g, 20.0, 1.0, fade(self.t.primary, 0.22 * k));
        }
        let mut out = None;
        for i in self.rows_of(&l) {
            let r = rr(at.x, self.row_y(&l, i), w, h);
            if !r.intersects(clip) && self.lifted(name) != Some(i) {
                continue;
            }
            let o = RowLook { rail: Some((l, i)), ..o.clone() };
            let x = self.row(ui, core, r, i + 1, &list[i], &o);
            if x != Hit::None {
                out = Some((i, x));
            }
        }
        let moved = self.rows_settle(ui, &l, |i| list[i].key());
        (l.n as f32 * l.step, out, moved)
    }

    // ---------- home ----------

    pub fn head(&mut self, ui: &Ui, x: f32, y: f32, ic: &str, title: &str, extra: &str) {
        let p = ui.painter();
        icon(p, ic, pos2(x + 10.0, y + 16.0), 20.0, self.t.on);
        let r = text(p, pos2(x + 30.0, y + 16.0), Align2::LEFT_CENTER, title, st(22.0, 700, self.t.on));
        if !extra.is_empty() {
            text_dots(p, pos2(r.right() + 6.0, r.top()), 420.0, extra, st(22.0, 700, self.t.primary));
        }
    }

    fn home(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let (x, w) = (a.left() + 32.0, a.width() - 64.0);
        let mut y = a.top() + 8.0;
        let lib = &core.lib;

        self.head(ui, x, y, "h-wave", "For you", "");
        let busy = core.mixes_busy || core.wave_busy;
        let b = rr(x + w - 120.0, y, 32.0, 32.0);
        if busy {
            self.spinner(ui, b.center(), 8.0, self.t.primary);
        } else if self.round(ui, b, "regen", "refresh", 16.0, self.t.raised(), self.t.on_var).on_hover_text(crate::tongue::say("New mixes")).clicked() {
            self.core(|c| c.refresh_home(true));
        }
        self.arrows(ui, "made", x + w, y + 16.0, w);
        let row = rr(x, y + 46.0, w, 227.0);
        let n = 1 + lib.mixes.len();
        self.shelf(ui, "made", row, n, 176.0, 16.0, |v, ui, r, i| {
            if i == 0 {
                let art = lib.wave.tracks.first().or(lib.history.first()).map(|t| t.thumbnail.clone()).unwrap_or_default();
                let (x, go) = v.card(ui, r, ("made", 0), &[art], "For you", "Based on your taste", 1);
                if x.clicked() || go {
                    let l = lib.wave.tracks.clone();
                    if l.is_empty() {
                        v.core(|c| c.say(Tone::Info, "Play a few songs first, then this fills up"));
                    } else {
                        v.acts.push(Act::Play(l, 0));
                    }
                }
                return;
            }
            let m = &lib.mixes[i - 1];
            let arts: Vec<String> = m.tracks.iter().take(4).map(|t| t.thumbnail.clone()).collect();
            let (x, go) = v.card(ui, r, ("made", i), &arts, &m.title, &m.artists.join(", "), 1);
            if go {
                v.acts.push(Act::Play(m.tracks.clone(), 0));
            } else if x.clicked() {
                v.open_list(&m.title, &m.artists.join(", "), m.tracks.clone());
            }
        });
        y = row.bottom() + 30.0;

        // Quick tiles.
        self.head(ui, x, y, "h-home", "Home", "");
        let tw = (w - 16.0) / 3.0;
        let quick: Vec<Track> = lib.history.iter().filter(|t| !core.hidden(t)).take(5).cloned().collect();
        for i in 0..=quick.len() {
            let r = rr(x + (i % 3) as f32 * (tw + 8.0), y + 43.5 + (i / 3) as f32 * 72.0, tw, 64.0);
            let hx = hit(ui, r, ("quick", i));
            let p = ui.painter().clone();
            let h = ui.ctx().animate_bool_with_time(hx.id.with("h"), hx.hovered(), 0.15);
            fill(&p, r, 12.0, self.t.raised());
            fill(&p, r, 12.0, self.t.veil(0.06 * h));
            let art = Rect::from_min_size(r.min, vec2(64.0, 64.0));
            let tx = r.left() + 76.0;
            let width = tw - 86.0;
            if i == 0 {
                p.rect_filled(art, CornerRadius { nw: 12, sw: 12, ne: 0, se: 0 }, mix(self.t.panel, self.t.primary, 0.2));
                icon(&p, "heart-fill", art.center(), 24.0, self.t.primary);
                text(&p, pos2(tx, r.center().y), Align2::LEFT_CENTER, "Liked songs", st(15.4, 600, self.t.on));
                if hx.clicked() {
                    self.acts.push(Act::Open(Page::Liked));
                }
                continue;
            }
            let t = &quick[i - 1];
            if let Some((id, a, _)) = pic(p.ctx(), &t.thumbnail, Look::Square(px(p.ctx(), 64.0))) {
                let uv = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
                p.add(epaint::RectShape::filled(art, CornerRadius { nw: 12, sw: 12, ne: 0, se: 0 }, white(a)).with_texture(id, uv));
            }
            let now = core.current().is_some_and(|c| c.same(t));
            text_fade(&p, pos2(tx, r.top() + 14.5), width, 24.0, &t.title, st(15.4, 600, if now { self.t.primary } else { self.t.on }));
            text_fade(&p, pos2(tx, r.top() + 34.0), width, 24.0, &t.artist, st(13.0, 400, self.t.on_var));
            if hx.clicked() {
                self.acts.push(Act::Radio(t.clone()));
            } else if hx.secondary_clicked() {
                self.open_track_menu(ui.ctx().pointer_interact_pos().unwrap_or(r.center()), t, From::Other);
            }
        }
        y += 43.5 + (quick.len() / 3 + 1) as f32 * 72.0 + 24.0;

        if let Some(s) = lib.shelves.get("sp-because").filter(|s| !s.tracks.is_empty()) {
            let name = s.seed.split('|').next().unwrap_or("");
            let title = lib.history.iter().find(|t| t.key() == s.seed).map(|t| t.title.clone()).unwrap_or(name.to_string());
            self.songs(ui, core, &mut y, x, w, "sp-because", "h-note", "Because you listened to", &title, &s.tracks, false);
        }
        self.songs(ui, core, &mut y, x, w, "trend", "h-fire", "Trending in Sri Lanka", "", &lib.trending.tracks, false);
        for ((id, _, title), ic) in SHELVES.iter().zip(["h-fire", "h-note", "h-spark", "h-globe", "h-heart", "h-moon", "h-spark"]) {
            if let Some(s) = lib.shelves.get(*id) {
                self.songs(ui, core, &mut y, x, w, id, ic, title, "", &s.tracks, false);
            }
        }
        self.artists(ui, core, &mut y, x, w);
        let rep = core.on_repeat();
        self.songs(ui, core, &mut y, x, w, "repeat", "h-repeat", "On repeat", "", &rep, true);
        self.albums(ui, &mut y, x, w, "played", "h-disc", "Albums you've played", &core.played_albums());
        if let Some(s) = lib.shelves.get("sp-newrel") {
            self.albums(ui, &mut y, x, w, "newrel", "h-star", "New releases", &s.albums);
        }
        if core.shelves_busy {
            self.spinner(ui, pos2(a.center().x, y + 20.0), 11.0, self.t.primary);
            y += 60.0;
        }
        y - a.top() + 30.0
    }

    fn songs(&mut self, ui: &mut Ui, core: &Core, y: &mut f32, x: f32, w: f32, key: &str, ic: &str, title: &str, extra: &str, list: &[Track], as_list: bool) {
        if list.is_empty() {
            return;
        }
        let clip = ui.clip_rect();
        let view = rr(x, *y + 45.5, w, 223.0);
        if *y < clip.bottom() && view.bottom() > clip.top() {
            self.head(ui, x, *y, ic, title, extra);
        }
        self.shelf(ui, key, view, list.len(), 176.0, 16.0, |v, ui, r, i| {
            let t = &list[i];
            let (x, go) = v.card(ui, r, (key, i), std::slice::from_ref(&t.thumbnail), &t.title, &t.artist, 1);
            if x.clicked() || go {
                v.acts.push(if as_list { Act::Play(list.to_vec(), i) } else { Act::Radio(t.clone()) });
            } else if x.secondary_clicked() {
                v.open_track_menu(ui.ctx().pointer_interact_pos().unwrap_or(r.center()), t, From::Other);
            }
            if core.current().is_some_and(|c| c.same(t)) {
                stroke(ui.painter(), Rect::from_min_size(r.min, vec2(176.0, 176.0)), 14.0, 2.0, v.t.primary);
            }
        });
        if *y < clip.bottom() && *y + 40.0 > clip.top() {
            self.arrows(ui, key, x + w, *y + 16.0, w);
        }
        *y = view.bottom() + 36.0;
    }

    fn albums(&mut self, ui: &mut Ui, y: &mut f32, x: f32, w: f32, key: &str, ic: &str, title: &str, list: &[Album]) {
        if list.is_empty() {
            return;
        }
        let view = rr(x, *y + 46.0, w, 262.0);
        let clip = ui.clip_rect();
        if *y < clip.bottom() && view.bottom() > clip.top() {
            self.head(ui, x, *y, ic, title, "");
        }
        self.shelf(ui, key, view, list.len(), 176.0, 16.0, |v, ui, r, i| {
            let (x, go) = v.card(ui, r, (key, i), std::slice::from_ref(&list[i].cover), &list[i].title, &list[i].artist, 2);
            if x.clicked() || go {
                v.acts.push(Act::OpenAlbum(list[i].clone()));
            }
        });
        if *y < clip.bottom() && *y + 40.0 > clip.top() {
            self.arrows(ui, key, x + w, *y + 16.0, w);
        }
        *y = view.bottom() + 32.0;
    }

    fn artists(&mut self, ui: &mut Ui, core: &Core, y: &mut f32, x: f32, w: f32) {
        let list = core.top_artists("all", 20);
        if list.len() < 3 {
            return;
        }
        let view = rr(x, *y + 46.0, w, 184.0);
        self.head(ui, x, *y, "h-user", "Your top artists", "");
        self.shelf(ui, "artists", view, list.len(), 164.0, 20.0, |v, ui, r, i| {
            let (name, _, _, thumb) = &list[i];
            let avatar = core.lib.artists.get(&name.trim().to_lowercase()).map(|m| unproxy(&m.avatar)).filter(|a| !a.is_empty()).unwrap_or(thumb.clone());
            if v.face(ui, rr(r.left() + 6.0, r.top(), 152.0, 152.0), ("fav", i), &avatar, name) {
                v.acts.push(Act::OpenArtist(name.clone(), String::new()));
            }
        });
        self.arrows(ui, "artists", x + w, *y + 16.0, w);
        *y = view.bottom() + 36.0;
    }

    // Round artist picture with the name under it.
    fn face(&mut self, ui: &Ui, r: Rect, key: impl Named, url: &str, name: &str) -> bool {
        let x = hit(ui, r, key);
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.2);
        let p = ui.painter();
        shadow(p, r, r.width() / 2.0, 8.0, 22.0, -6.0, black(0.4 * h));
        cover(p, url, r, r.width() / 2.0, &self.t);
        fill(p, r, r.width() / 2.0, black(0.35 * h));
        icon(p, "right", r.center(), 30.0, white(h));
        let g = lay(p, name, &st(14.0, 600, self.t.on), r.width() + 8.0, 1, None, Align::Center);
        p.galley(pos2(r.center().x, r.bottom() + 10.0), g, self.t.on);
        x.clicked()
    }

    // A list made here (mix, shelf) shown with the album page.
    pub fn open_list(&mut self, title: &str, by: &str, tracks: Vec<Track>) {
        let a = Album { id: "mix".into(), title: title.into(), artist: by.into(), ..Default::default() };
        self.core(move |c| c.detail = Some(Detail { what: Opened::Album(a, tracks), busy: false, error: String::new() }));
        self.to_top("album-tracks");
        self.acts.push(Act::Open(Page::Album));
    }

    // ---------- search ----------

    fn search_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let f = &core.found;
        let mut x = a.left();
        let mut y = a.top();
        let names = ["All", "Songs", "Artists", "Albums"];
        let chips = names.map(|s| {
            let w = line(ui.painter(), s, &st(13.0, 600, self.t.on)).size().x + 30.0;
            x += w + 8.0;
            rr(x - w - 8.0, y, w, 32.0)
        });
        for (i, r) in chips.iter().enumerate() {
            let q = hit(ui, *r, ("chip", i));
            fill(ui.painter(), *r, 16.0, self.t.raised());
            fill(ui.painter(), *r, 16.0, self.t.veil(if q.hovered() { 0.06 } else { 0.0 }));
            stroke(ui.painter(), *r, 16.0, 1.0, self.t.line);
            if q.clicked() {
                self.chip = i;
            }
        }
        let drop = self.water(ui, "chips", Some((self.chip, chips[self.chip])), chips[0].union(chips[3]), Water::Tint);
        for (r, s) in chips.iter().zip(names) {
            text(ui.painter(), r.center(), Align2::CENTER_CENTER, s, st(13.0, 600, mix(self.t.on_var, self.t.primary, drop.over(*r))));
        }
        y += 46.0;
        let chip = self.chip;
        let w = a.width();
        if chip == 0
            && core.lib.settings.search_artists
            && let Some(ar) = f.artists.first()
        {
            let r = rr(a.left(), y, w, 88.0);
            let q = hit(ui, r, "best");
            let h = ui.ctx().animate_bool_with_time(q.id.with("h"), q.hovered(), 0.15);
            fill(ui.painter(), r, 28.0, self.t.veil(0.012 + 0.04 * h));
            cover(ui.painter(), &ar.avatar, rr(r.left() + 20.0, r.top() + 12.0, 64.0, 64.0), 32.0, &self.t);
            text(ui.painter(), pos2(r.left() + 100.0, r.top() + 34.0), Align2::LEFT_CENTER, &ar.name, st(19.0, 700, self.t.on));
            text(ui.painter(), pos2(r.left() + 100.0, r.top() + 57.5), Align2::LEFT_CENTER, "Artist", st(14.25, 500, self.t.on_var));
            if q.clicked() {
                self.acts.push(Act::OpenArtist(ar.name.clone(), ar.id.clone()));
            }
            y += 104.0;
        }
        if chip == 0 && !f.albums.is_empty() {
            text(ui.painter(), pos2(a.left(), y + 13.5), Align2::LEFT_CENTER, "Albums", st(22.2, 700, self.t.on));
            let view = rr(a.left(), y + 31.0, w, 187.0);
            self.shelf(ui, "found-albums", view, f.albums.len(), 140.0, 16.0, |v, ui, r, i| v.album_card(ui, r, &f.albums[i], i));
            side_fade(ui.painter(), Rect::from_min_max(pos2(view.right() - 36.0, view.top()), view.max), self.t.panel);
            self.arrows(ui, "found-albums", a.right(), y + 13.5, w);
            y += 252.0;
        }
        if chip == 3 || chip == 2 {
            let (cw, ch) = if chip == 3 { (150.0, 205.0) } else { (150.0, 190.0) };
            let n = ((w + 16.0) / (cw + 16.0)).floor().max(1.0);
            let gap = (w - n * cw) / (n - 1.0).max(1.0);
            let count = if chip == 3 { f.albums.len() } else { f.artists.len() };
            for i in 0..count {
                let r = rr(a.left() + (i as f32 % n) * (cw + gap), y + (i as f32 / n).floor() * (ch + 10.0), cw, ch);
                if !r.intersects(ui.clip_rect()) {
                    continue;
                }
                if chip == 3 {
                    self.album_card(ui, r, &f.albums[i], i);
                } else if self.face(ui, rr(r.left() + 5.0, r.top(), 140.0, 140.0), ("ar", i), &f.artists[i].avatar, &f.artists[i].name) {
                    self.acts.push(Act::OpenArtist(f.artists[i].name.clone(), f.artists[i].id.clone()));
                }
            }
            y += (count as f32 / n).ceil() * (ch + 10.0);
        }
        if chip < 2 && !f.songs.is_empty() {
            let (h, x) = self.rows(ui, core, pos2(a.left(), y), w, &f.songs, 1, 64.0, &RowLook::new(1, From::Other));
            if let Some((i, Hit::Play)) = x {
                self.acts.push(Act::Radio(f.songs[i].clone()));
            }
            y += h;
        }
        if f.busy && f.songs.is_empty() {
            // The logo breathes while results are on the way. It runs on the real clock, not the
            // decoration one, so it still moves in Performance mode: it says the search is working.
            let t = self.time as f32;
            let k = 0.5 + 0.5 * (t * 3.2).sin();
            let size = if self.calm { 106.0 } else { 100.0 + 10.0 * k };
            let c = pos2(a.center().x, y + 120.0);
            let p = ui.painter();
            shadow(p, Rect::from_center_size(c, vec2(60.0 + 30.0 * k, 30.0 + 10.0 * k)), 14.0, 0.0, 44.0, 0.0, fade(NEON[1], 0.25 + 0.35 * k));
            mark(p, Rect::from_center_size(c, Vec2::splat(size)), t * 0.7);
            let dots = ".".repeat(1 + (t * 2.5) as usize % 3);
            let w = line(p, "Searching...", &st(14.0, 500, self.t.on_var)).size().x;
            text(p, pos2(c.x - w / 2.0, c.y + 82.0), Align2::LEFT_CENTER, &format!("Searching{dots}"), st(14.0, 500, fade(self.t.on_var, 0.6 + 0.4 * k)));
            ui.ctx().request_repaint();
            y += 260.0;
        } else if !f.busy && f.songs.is_empty() && f.albums.is_empty() {
            let (t, s) = if f.error.is_empty() { ("Nothing found", format!("No results for \"{}\"", f.query)) } else { ("Search did not work", f.error.clone()) };
            self.empty(ui, rr(a.left(), y, w, 300.0), "search", t, &s);
            y += 300.0;
        }
        y - a.top() + 40.0
    }

    fn albums_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let l = &core.lib.albums;
        if l.is_empty() {
            self.empty(ui, a, "disc", "No saved albums yet", "Save albums from the album view.");
            return 320.0;
        }
        self.head(ui, a.left(), a.top(), "h-disc", "Albums", "");
        let (cw, ch) = (150.0, 205.0);
        let n = ((a.width() + 16.0) / (cw + 16.0)).floor().max(1.0);
        let gap = (a.width() - n * cw) / (n - 1.0).max(1.0);
        for (i, al) in l.iter().enumerate() {
            let r = rr(a.left() + (i as f32 % n) * (cw + gap), a.top() + 48.0 + (i as f32 / n).floor() * (ch + 10.0), cw, ch);
            if r.intersects(ui.clip_rect()) {
                self.album_card(ui, r, al, i);
            }
        }
        48.0 + (l.len() as f32 / n).ceil() * (ch + 10.0) + 40.0
    }

    fn album_card(&mut self, ui: &mut Ui, r: Rect, al: &Album, i: usize) {
        let by = if al.year.is_empty() { al.artist.clone() } else { format!("{} · {}", al.artist, al.year) };
        let x = hit(ui, r, ("found-al", i));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.2);
        let art = Rect::from_min_size(r.min, Vec2::splat(r.width()));
        let p = ui.painter();
        shadow(p, art, 16.0, 8.0, 22.0, -6.0, black(0.4 * h));
        cover(p, &al.cover, art, 16.0, &self.t);
        fill(p, art, 16.0, black(0.15 * h));
        text_dots(p, pos2(r.left(), art.bottom() + 8.0), r.width(), &al.title, st(15.44, 600, self.t.on));
        text_dots(p, pos2(r.left(), art.bottom() + 29.0), r.width(), &by, st(14.25, 400, self.t.on_var));
        if x.clicked() {
            self.acts.push(Act::OpenAlbum(al.clone()));
        }
    }

    // ---------- lists ----------

    fn queue_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let l = &core.lib;
        if l.queue.is_empty() {
            self.empty(ui, a, "queue", "Queue is empty", "Play something and it will show up here");
            return 320.0;
        }
        if self.button_right(ui, "clear-queue", a.right(), a.top() + 20.0, "Clear queue", 16.625, Btn::Soft).0.clicked() {
            self.core(|c| c.clear_queue());
        }
        let from = l.queue_pos.min(l.queue.len() - 1);
        let o = RowLook { extra: "close", from: From::Other, ..RowLook::new(2, From::Other) };
        // The playing song stays on top.
        let (h, x, moved) = self.rows_free(ui, core, pos2(a.left(), a.top() + 56.0), a.width(), &l.queue[from..], "queue", "queue", 1, &o);
        if let Some((a, b)) = moved {
            self.core(move |c| c.move_item(from + a, from + b));
        }
        match x {
            Some((0, Hit::Play)) => self.core(|c| c.toggle()),
            Some((i, Hit::Play)) => self.core(move |c| c.jump(from + i)),
            Some((i, Hit::Extra)) => self.core(move |c| c.remove_at(from + i)),
            _ => {}
        }
        h + 96.0
    }

    fn find_box(&mut self, ui: &mut Ui, r: Rect, key: &str) {
        fill(ui.painter(), r, r.height() / 2.0, self.t.raised());
        fill(ui.painter(), r, r.height() / 2.0, self.t.veil(0.012));
        icon(ui.painter(), "search", pos2(r.left() + 24.0, r.center().y), 16.0, self.t.outline);
        let mut s = std::mem::take(&mut self.local_query);
        self.field(ui, Rect::from_min_max(pos2(r.left() + 42.0, r.top()), pos2(r.right() - 16.0, r.bottom())), key, &mut s, "Search...", 15.4, 400);
        self.local_query = s;
    }

    fn filtered(&self, l: &[Track]) -> Vec<Track> {
        let q = self.local_query.trim().to_lowercase();
        l.iter().filter(|t| q.is_empty() || t.title.to_lowercase().contains(&q) || t.artist.to_lowercase().contains(&q)).cloned().collect()
    }

    fn liked_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        self.find_box(ui, rr(a.left(), a.top() + 16.0, a.width(), 35.0), "find-liked");
        let l = self.filtered(&core.lib.liked);
        if l.is_empty() {
            let s = if core.lib.liked.is_empty() { "No favorites yet. Use the heart on a track to save it here." } else { "Nothing matches your search." };
            text(ui.painter(), pos2(a.center().x, a.top() + 108.0), Align2::CENTER_CENTER, s, st(15.44, 400, self.t.outline));
            return 200.0;
        }
        let (h, x) = self.rows(ui, core, pos2(a.left(), a.top() + 67.0), a.width(), &l, 1, 64.0, &RowLook::new(3, From::Other));
        if let Some((i, Hit::Play)) = x {
            self.acts.push(Act::Play(l, i));
        }
        h + 110.0
    }

    fn downloads_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let mut y = a.top();
        for (t, k) in &core.downloading {
            let r = rr(a.left(), y, a.width(), 64.0);
            let p = ui.painter();
            fill(p, r, 20.0, self.t.veil(0.03));
            cover(p, &t.thumbnail, rr(r.left() + 14.0, y + 10.0, 44.0, 44.0), 22.0, &self.t);
            text_dots(p, pos2(r.left() + 74.0, y + 10.0), a.width() - 180.0, &t.title, st(16.0, 500, self.t.on));
            let bar = rr(r.left() + 74.0, y + 42.0, a.width() - 180.0, 4.0);
            fill(p, bar, 2.0, self.t.track());
            fill(p, Rect::from_min_size(bar.min, vec2(bar.width() * k.max(0.01), 4.0)), 2.0, NEON[1]);
            text(p, pos2(r.right() - 24.0, r.center().y), Align2::RIGHT_CENTER, &format!("{:.0}%", k * 100.0), st(14.25, 500, self.t.on_var));
            y += 68.0;
        }
        let l = &core.lib.downloads;
        if l.is_empty() && core.downloading.is_empty() {
            self.empty(ui, a, "download", "No downloads yet", "Use the download button on a song to keep it on this computer");
            return 320.0;
        }
        let o = RowLook { extra: "trash", ..RowLook::new(4, From::Downloads) };
        let (h, x) = self.rows(ui, core, pos2(a.left(), y), a.width(), l, 1, 64.0, &o);
        match x {
            Some((i, Hit::Play)) => self.acts.push(Act::Play(l.clone(), i)),
            Some((i, Hit::Extra)) => self.ask(Dialog::DeleteFile(Box::new(l[i].clone()))),
            _ => {}
        }
        y + h - a.top() + 40.0
    }

    fn local_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let none = core.lib.local.is_empty();
        // The same pair of buttons sits on top and in the empty page.
        let pair = |v: &mut View, right: f32, y: f32, key: u8| {
            let f = rr(right - 143.9, y, 143.9, 40.0);
            let g = rr(f.left() - 149.5, y, 139.5, 40.0);
            for (r, label, ic, kind, what) in [(g, "Add files", "note", Btn::Primary, 0u8), (f, "Add folder", "folder-plus", Btn::Soft, 1)] {
                let c = if what == 0 { v.t.on_primary } else { v.t.on_var };
                let x = v.button(ui, r, ("local", key, what), "", 16.625, kind);
                let w = line(ui.painter(), label, &st(16.625, 500, c)).size().x;
                let left = r.center().x - (w + 24.0) / 2.0;
                icon(ui.painter(), ic, pos2(left + 8.0, r.center().y), 16.0, c);
                text(ui.painter(), pos2(left + 24.0, r.center().y), Align2::LEFT_CENTER, label, st(16.625, 500, c));
                if x.clicked() {
                    v.acts.push(Act::Pick(what));
                }
            }
        };
        pair(self, a.right(), a.top(), 0);
        if core.scanning {
            self.spinner(ui, pos2(a.left() + 14.0, a.top() + 20.0), 9.0, self.t.primary);
            text(ui.painter(), pos2(a.left() + 34.0, a.top() + 20.0), Align2::LEFT_CENTER, "Scanning folders...", st(14.25, 400, self.t.on_var));
        } else if !none {
            text(ui.painter(), pos2(a.left() + 4.0, a.top() + 20.0), Align2::LEFT_CENTER, &format!("{} tracks", core.lib.local.len()), st(14.25, 400, self.t.on_var));
        }
        if none {
            text(ui.painter(), pos2(a.center().x, a.top() + 148.5), Align2::CENTER_CENTER, "No local tracks in library yet.", st(15.44, 400, self.t.outline));
            pair(self, a.center().x + 146.7, a.top() + 170.0, 1);
        }
        self.find_box(ui, rr(a.left(), a.top() + 56.0, a.width(), 35.0), "find-local");
        let l = self.filtered(&core.lib.local);
        let o = RowLook { extra: "close", ..RowLook::new(5, From::Local) };
        let (h, x) = self.rows(ui, core, pos2(a.left(), a.top() + 107.0), a.width(), &l, 1, 64.0, &o);
        match x {
            Some((i, Hit::Play)) => self.acts.push(Act::Play(l, i)),
            Some((i, Hit::Extra)) => {
                let path = l[i].path.clone();
                self.core(move |c| {
                    c.lib.local.retain(|t| t.path != path);
                    c.touch();
                });
            }
            _ => {}
        }
        h + 150.0
    }

    fn playlist_page(&mut self, ui: &mut Ui, core: &Core, a: Rect, id: &str) -> f32 {
        let Some(pl) = core.lib.playlists.iter().find(|p| p.id == id) else {
            self.acts.push(Act::Open(Page::Home));
            return 0.0;
        };
        let p = ui.painter().clone();
        let art = rr(a.left(), a.top(), 168.0, 168.0);
        shadow(&p, art, 20.0, 10.0, 30.0, -6.0, black(0.45));
        self.collage(&p, art, 20.0, &pl.tracks, "");
        let tx = art.right() + 24.0;
        text(&p, pos2(tx, a.top() + 34.0), Align2::LEFT_CENTER, "PLAYLIST", st(13.0, 700, self.t.on_var).gap(1.0));
        text_dots(&p, pos2(tx, a.top() + 46.0), a.right() - tx, &pl.name, st(36.0, 700, self.t.on));
        let secs: f64 = pl.tracks.iter().map(|t| t.duration).sum();
        text(&p, pos2(tx, a.top() + 104.0), Align2::LEFT_CENTER, &format!("{} tracks · {}", pl.tracks.len(), human_time(secs)), st(14.25, 400, self.t.on_var));
        let y = a.top() + 146.0;
        let mut x = tx;
        for (i, (label, kind)) in [("Play", Btn::Primary), ("Shuffle", Btn::Soft), ("Rename", Btn::Soft), ("Delete", Btn::Soft)].into_iter().enumerate() {
            let w = self.btn_w(ui, label, 16.625);
            if self.button(ui, rr(x, y - 20.0, w, 40.0), ("pl", i), label, 16.625, kind).clicked() {
                match i {
                    0 | 1 if !pl.tracks.is_empty() => {
                        let n = pl.tracks.len();
                        let at = if i == 1 { rand::random_range(0..n) } else { 0 };
                        self.core(move |c| c.lib.settings.shuffle = i == 1);
                        self.acts.push(Act::Play(pl.tracks.clone(), at));
                    }
                    2 => self.ask(Dialog::RenamePlaylist(pl.id.clone(), pl.name.clone())),
                    3 => self.ask(Dialog::DeletePlaylist(pl.id.clone())),
                    _ => {}
                }
            }
            x += w + 8.0;
        }
        let top = a.top() + 196.0;
        if pl.tracks.is_empty() {
            text(&p, pos2(a.center().x, top + 60.0), Align2::CENTER_CENTER, "This playlist is empty. Right-click a song to add it.", st(15.44, 400, self.t.outline));
            return 320.0;
        }
        let o = RowLook { extra: "close", ..RowLook::new(6, From::Playlist(pl.id.clone())) };
        let key = format!("pl-{id}");
        let (h, x, moved) = self.rows_free(ui, core, pos2(a.left(), top), a.width(), &pl.tracks, &key, &key, 0, &o);
        if let Some((a, b)) = moved {
            let id = pl.id.clone();
            self.core(move |c| c.move_in_list(&id, a, b));
        }
        match x {
            Some((i, Hit::Play)) => self.acts.push(Act::Play(pl.tracks.clone(), i)),
            Some((i, Hit::Extra)) => {
                let id = pl.id.clone();
                self.core(move |c| {
                    if let Some(p) = c.lib.playlists.iter_mut().find(|p| p.id == id) {
                        p.tracks.remove(i);
                        c.touch();
                    }
                });
            }
            _ => {}
        }
        h + 240.0
    }

    // Four covers in one square, or a single one.
    pub fn collage(&self, p: &Painter, r: Rect, round: f32, tracks: &[Track], one: &str) {
        let mut arts: Vec<&str> = vec![];
        for t in tracks {
            if !t.thumbnail.is_empty() && !arts.contains(&t.thumbnail.as_str()) {
                arts.push(&t.thumbnail);
            }
        }
        if !one.is_empty() || arts.len() < 4 {
            cover(p, if one.is_empty() { arts.first().copied().unwrap_or("") } else { one }, r, round, &self.t);
            return;
        }
        let g = 3.0;
        let s = (r.width() - g) / 2.0;
        for (i, a) in arts.iter().take(4).enumerate() {
            cover(p, a, rr(r.left() + (i % 2) as f32 * (s + g), r.top() + (i / 2) as f32 * (s + g), s, s), 8.0, &self.t);
        }
    }

    // ---------- album ----------

    fn album_page(&mut self, ui: &mut Ui, core: &Core, l: &Lay) {
        let r = l.main;
        let p = ui.painter().clone();
        let Some(Detail { what: Opened::Album(al, tracks), busy, error }) = &core.detail else { return };
        let mix_page = al.id == "mix";
        let art_url = if al.cover.is_empty() { tracks.first().map(|t| t.thumbnail.as_str()).unwrap_or("") } else { &al.cover };
        // The whole page is washed in the cover's colors.
        if let Some((id, a, _)) = pic(p.ctx(), art_url, Look::Ambient) {
            tex(&p, id, r, 34.0, Rect::from_min_max(pos2(0.1, 0.2), pos2(0.9, 0.8)), white(0.55 * a));
            vgrad(&p, r, 34.0, &[(0.0, fade(self.t.panel, 0.15)), (0.6, fade(self.t.panel, 0.45)), (1.0, fade(self.t.panel, 0.95))]);
        }
        if self.round(ui, rr(r.left() + 36.0, r.top() + 28.0, 40.0, 40.0), "al-back", "back", 20.0, Color32::TRANSPARENT, self.t.on).clicked() {
            self.acts.push(Act::Back);
        }
        let side = 360f32.min(r.width() * 0.372).min(r.height() * 0.48).max(160.0);
        let x = r.left() + 68.0;
        let art = rr(x, r.top() + 84.0, side, side);
        shadow(&p, art, 20.0, 14.0, 40.0, -8.0, black(0.5));
        self.collage(&p, art, 20.0, tracks, &al.cover);
        let mut y = art.bottom() + 12.0;
        let g = lay(&p, &al.title, &st(36.0, 700, self.t.on), side + 20.0, 2, Some(42.0), Align::LEFT);
        let gh = g.size().y;
        p.galley(pos2(x, y), g, self.t.on);
        y += gh + 4.0;
        let g = lay(&p, &al.artist, &st(18.0, 600, self.t.primary), side, if r.height() > 640.0 { 4 } else { 2 }, Some(22.0), Align::LEFT);
        let ar = Rect::from_min_size(pos2(x, y), g.size());
        p.galley(ar.min, g, self.t.primary);
        if !mix_page && hit(ui, ar, "al-artist").clicked() {
            self.acts.push(Act::OpenArtist(al.artist.clone(), String::new()));
        }
        y = ar.bottom() + 12.0;
        let kind = if mix_page { "Daily Mix".to_string() } else if al.year.is_empty() { "Album".into() } else { al.year.clone() };
        text(&p, pos2(x, y + 9.0), Align2::LEFT_CENTER, &format!("{kind} · {} tracks", tracks.len()), st(14.0, 400, self.t.on_var));
        y += 34.0;
        if !tracks.is_empty() && y + 40.0 < r.bottom() - 10.0 {
            let mut bx = x;
            for (i, (label, k)) in [("Play", Btn::Primary), ("Shuffle", Btn::Soft), ("Save", Btn::Soft)].into_iter().enumerate() {
                let w = self.btn_w(ui, label, 16.625);
                if self.button(ui, rr(bx, y, w, 40.0), ("al", i), label, 16.625, k).clicked() {
                    let t = tracks.clone();
                    if i < 2 {
                        let at = if i == 1 { rand::random_range(0..t.len()) } else { 0 };
                        self.core(move |c| c.lib.settings.shuffle = i == 1);
                        self.acts.push(Act::Play(t, at));
                    } else {
                        let name = al.title.clone();
                        self.core(move |c| {
                            let id = c.new_playlist(&name, None);
                            c.lib.playlists.last_mut().filter(|p| p.id == id).unwrap().tracks = t;
                            c.say(Tone::Good, format!("Saved as playlist: {name}"));
                        });
                    }
                }
                bx += w + 8.0;
            }
            // The heart keeps the album in the Albums tab.
            if !mix_page {
                let on = core.has_album(al);
                let (ic, c) = if on { ("heart-fill", self.t.primary) } else { ("heart", self.t.on_var) };
                let tip = if on { "Remove from Albums" } else { "Save to Albums" };
                if self.round(ui, rr(bx, y, 40.0, 40.0), "al-keep", ic, 18.0, self.t.raised(), c).on_hover_text(crate::tongue::say(tip)).clicked() {
                    let a = Album { cover: if al.cover.is_empty() { art_url.to_string() } else { al.cover.clone() }, ..al.clone() };
                    self.core(move |c| c.keep_album(&a));
                }
            }
        }

        let lx = art.right() + 48.0;
        let area = Rect::from_min_max(pos2(lx, r.top() + 84.0), pos2(r.right() - 48.0, r.bottom()));
        if *busy {
            self.spinner(ui, area.center(), 16.0, self.t.primary);
            return;
        }
        if tracks.is_empty() {
            let s = if error.is_empty() { "No tracks here" } else { error };
            text(&p, area.center(), Align2::CENTER_CENTER, s, st(15.4, 400, self.t.on_var));
            return;
        }
        let clip = Rect::from_min_max(pos2(lx, r.top() + 60.0), pos2(r.right(), r.bottom() - 16.0));
        self.scrolled(ui, area, clip, "album-tracks", Some(r.right() - 5.0), |v, ui, y| {
            let o = RowLook { thumb: 0.0, ..RowLook::new(7, From::Other) };
            let (h, x) = v.rows(ui, core, pos2(lx, y), area.width(), tracks, 1, 62.0, &o);
            if let Some((i, Hit::Play)) = x {
                v.acts.push(Act::Play(tracks.clone(), i));
            }
            h + 30.0
        });
    }

    // ---------- artist ----------

    fn artist_page(&mut self, ui: &mut Ui, core: &Core, a: Rect, l: &Lay) -> f32 {
        let Some(Detail { what: Opened::Artist(ar), busy, error }) = &core.detail else { return 0.0 };
        let r = l.main;
        let p = ui.painter().clone();
        let x = r.left() + 32.0;
        let hh = 438.8f32.min(r.height() * 0.66);
        let hero = rr(r.left(), a.top(), r.width(), hh);
        let img = if ar.banner.is_empty() { &ar.avatar } else { &ar.banner };
        let ask = Look::Wide(1200, (1200.0 * hh / r.width()) as u32 / 40 * 40);
        if let Some((id, al, _)) = pic(p.ctx(), img, ask) {
            tex(&p, id, hero, if a.top() >= r.top() - 1.0 { 34.0 } else { 0.0 }, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), Color32::from_gray(204).gamma_multiply(al));
        }
        edge_fade(&p, Rect::from_min_max(pos2(hero.left(), hero.bottom() - hh * 0.72), hero.max), self.t.panel, false);
        edge_fade(&p, Rect::from_min_size(hero.min, vec2(hero.width(), 60.0)), black(0.35), true);
        if self.round(ui, rr(r.left() + 24.0, a.top() + 20.0, 40.0, 40.0), "ar-back", "back", 20.0, black(0.25), Color32::WHITE).clicked() {
            self.acts.push(Act::Back);
        }
        // A long name gets a smaller size instead of a second line.
        let mut size = 72.0;
        let room = r.width() - 280.0;
        let w = line(&p, &ar.name, &st(size, 700, Color32::WHITE).gap(-1.4)).size().x;
        if w > room {
            size = (size * room / w).max(34.0);
        }
        let ny = hero.bottom() - 136.0;
        let n = text(&p, pos2(x, ny), Align2::LEFT_CENTER, &ar.name, st(size, 700, Color32::WHITE).gap(-1.44));
        let follow = core.lib.followed.contains(&ar.name);
        let blocked = core.lib.blocked_artists.iter().any(|b| b.eq_ignore_ascii_case(&ar.name));
        let mut bx = n.right() + 12.0;
        for (i, (label, c)) in [(if follow { "Following" } else { "Follow" }, Color32::WHITE), ("Radio", Color32::WHITE), (if blocked { "Unblock" } else { "Block" }, self.t.error)].into_iter().enumerate() {
            let w = line(&p, label, &st(13.0, 600, c)).size().x + 30.0;
            let b = rr(bx, ny - 17.0, w, 34.0);
            let q = hit(ui, b, ("ar-b", i));
            fill(&p, b, 17.0, fade(self.t.high, if q.hovered() { 0.6 } else { 0.35 }));
            text(&p, b.center(), Align2::CENTER_CENTER, label, st(13.0, 600, c));
            if i == 1 {
                icon(&p, "radio", pos2(b.left() + 17.0, b.center().y), 15.0, c);
            }
            if q.clicked() && i == 1 {
                let seeds: Vec<Track> = ar.tracks.iter().filter(|t| !core.hidden(t)).take(5).cloned().collect();
                self.acts.push(Act::Tune(crate::model::Station::artist(&ar.name, seeds)));
            } else if q.clicked() {
                let name = ar.name.clone();
                self.core(move |c| if i == 0 { c.follow(&name) } else { c.block_artist(&name) });
            }
            bx += w + 12.0;
        }
        if !ar.listeners.is_empty() {
            text(&p, pos2(x, hero.bottom() - 83.0), Align2::LEFT_CENTER, &ar.listeners, st(14.0, 500, white(0.9)));
        }

        let mut y = hero.bottom() - 28.0;
        let c = r.center().x;
        let tab = |i: usize| rr(c - 176.0 + i as f32 * 184.0, y, 168.0, 70.0);
        let drop = self.water(ui, "artist", Some((self.artist_tab, tab(self.artist_tab))), tab(0).union(tab(1)), Water::Clear);
        for (i, (label, ic)) in [("Tracks", "note"), ("Albums", "grid")].into_iter().enumerate() {
            let b = tab(i);
            let q = hit(ui, b, ("ar-tab", i));
            let wet = drop.over(b);
            if q.hovered() {
                fill(&p, b, 35.0, self.t.veil(0.04 * (1.0 - wet)));
            }
            let col = mix(self.t.on_var, self.t.on, wet);
            icon(&p, ic, pos2(b.center().x, b.top() + 22.0), 20.0, col);
            text(&p, pos2(b.center().x, b.top() + 48.0), Align2::CENTER_CENTER, label, st(15.4, 600, col));
            if q.clicked() {
                self.artist_tab = i;
            }
        }
        y += 112.0;
        if *busy {
            self.spinner(ui, pos2(c, y + 60.0), 16.0, self.t.primary);
            return y + 160.0 - a.top();
        }
        if !error.is_empty() {
            text(&p, pos2(c, y + 50.0), Align2::CENTER_CENTER, error, st(15.4, 400, self.t.on_var));
            return y + 140.0 - a.top();
        }
        if self.artist_tab == 0 {
            text(&p, pos2(x, y + 13.0), Align2::LEFT_CENTER, "Popular Songs", st(22.0, 700, self.t.on));
            let o = RowLook { thumb: 56.0, square: true, plain: true, extra: "more", ..RowLook::new(8, From::Other) };
            let (h, hit) = self.rows(ui, core, pos2(x, y + 39.0), r.width() - 64.0, &ar.tracks, 1, 72.0, &o);
            match hit {
                Some((i, Hit::Play)) => self.acts.push(Act::Play(ar.tracks.clone(), i)),
                Some((i, Hit::Extra)) => {
                    let at = ui.ctx().pointer_interact_pos().unwrap_or_default();
                    self.open_track_menu(at, &ar.tracks[i], From::Other);
                }
                _ => {}
            }
            return y + 39.0 + h + 40.0 - a.top();
        }
        let w = r.width() - 64.0;
        let n = ((w + 18.0) / 178.0).floor().max(1.0);
        let cw = (w - (n - 1.0) * 18.0) / n;
        for (i, al) in ar.albums.iter().enumerate() {
            let b = rr(x + (i as f32 % n) * (cw + 18.0), y + (i as f32 / n).floor() * (cw + 66.0), cw, cw + 50.0);
            if b.intersects(ui.clip_rect()) {
                self.album_card(ui, b, al, i);
            }
        }
        y + (ar.albums.len() as f32 / n).ceil() * (cw + 66.0) + 30.0 - a.top()
    }

    // ---------- wrapped ----------

    fn wrapped_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let p = ui.painter().clone();
        let period = ["today", "month", "year", "all"][self.wrapped_tab.min(3)];
        let (yr, mo, d, ..) = store::local_date();
        const MONTHS: [&str; 12] = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
        let month = MONTHS[(mo.max(1) as usize - 1) % 12];
        let label = match self.wrapped_tab {
            0 => format!("{month} {d}, {yr}"),
            1 => format!("{month} {yr}"),
            2 => yr.to_string(),
            _ => "All time".into(),
        };
        let r = rr(a.left(), a.top(), a.width(), 153.0);
        fill(&p, r, 24.0, self.t.container);
        radial(&p, r, 24.0, vec2(0.15, 0.0), vec2(0.9, 1.2), 0.8, fade(self.t.primary, 0.3));
        radial(&p, r, 24.0, vec2(1.0, 1.0), vec2(0.7, 1.2), 0.8, fade(self.t.primary, 0.1));
        stroke(&p, r, 24.0, 1.0, self.t.veil(0.08));
        rim(&p, r, 24.0, self.t.veil(0.14));
        text(&p, pos2(r.left() + 29.0, r.top() + 37.5), Align2::LEFT_CENTER, &label.to_uppercase(), st(13.06, 700, mix(self.t.primary, self.t.on, 0.2)).gap(1.1));
        text(&p, pos2(r.left() + 29.0, r.top() + 75.5), Align2::LEFT_CENTER, "Wrapped", st(45.125, 700, self.t.on).gap(-0.8));
        text_dots(&p, pos2(r.left() + 29.0, r.top() + 105.0), r.width() - 200.0, "A running picture of what you have been playing in Melodix.", st(15.44, 400, self.t.on_var));
        if self.button_right(ui, "reset-stats", r.right() - 29.0, r.top() + 104.0, "Reset stats", 16.625, Btn::Soft).0.clicked() {
            self.ask(Dialog::ResetStats);
        }

        let tabs = rr(a.left(), r.bottom() + 16.0, 440.0, 44.0);
        fill(&p, tabs, 22.0, self.t.veil(0.02));
        let tab = |i: usize| rr(tabs.left() + 4.0 + i as f32 * 109.0, tabs.top() + 4.0, 105.0, 36.0);
        let drop = self.water(ui, "wrapped", Some((self.wrapped_tab, tab(self.wrapped_tab.min(3)))), tab(0).union(tab(3)), Water::Tint);
        for (i, s) in ["Today", "Month", "Year", "All time"].iter().enumerate() {
            let b = tab(i);
            let q = hit(ui, b, ("wt", i));
            let c = mix(if q.hovered() { self.t.on } else { self.t.on_var }, self.t.primary, drop.over(b));
            text(&p, b.center(), Align2::CENTER_CENTER, s, st(15.44, 600, c));
            if q.clicked() {
                self.wrapped_tab = i;
            }
        }

        let rows = core.top_rows(period);
        let artists = core.top_artists(period, usize::MAX);
        let plays: u64 = rows.iter().map(|r| r.1).sum();
        let secs: f64 = rows.iter().map(|r| r.2).sum();
        let cw = (a.width() - 36.0) / 4.0;
        let y = tabs.bottom() + 24.0;
        for (i, (v, s)) in [(plays.to_string(), "Tracks played"), (human_time(secs), "Time listened"), (rows.len().to_string(), "Unique tracks"), (artists.len().to_string(), "Unique artists")].iter().enumerate() {
            let b = rr(a.left() + i as f32 * (cw + 12.0), y, cw, 93.0);
            fill(&p, b, 18.0, self.t.veil(0.012));
            stroke(&p, b, 18.0, 1.0, self.t.veil(0.07));
            text(&p, pos2(b.left() + 21.0, b.top() + 36.0), Align2::LEFT_CENTER, v, st(30.875, 700, self.t.on).gap(-0.5));
            text(&p, pos2(b.left() + 21.0, b.top() + 65.5), Align2::LEFT_CENTER, s, st(13.66, 500, self.t.outline).gap(0.3));
        }
        let y = y + 117.0;
        let y = y + self.account_invite(ui, core, a, y);
        let pw = (a.width() - 16.0) / 2.0;
        let n = 10;
        let h = 56.0 + n as f32 * 62.0 + 20.0;
        for (side, title) in ["Top tracks", "Top artists"].iter().enumerate() {
            let b = rr(a.left() + side as f32 * (pw + 16.0), y, pw, h);
            fill(&p, b, 20.0, self.t.veil(0.012));
            stroke(&p, b, 20.0, 1.0, self.t.veil(0.07));
            text(&p, pos2(b.left() + 21.0, b.top() + 31.5), Align2::LEFT_CENTER, title, st(16.625, 600, self.t.on).gap(0.2));
            let count = if side == 0 { rows.len() } else { artists.len() }.min(n);
            if count == 0 {
                text(&p, pos2(b.center().x, b.top() + 120.0), Align2::CENTER_CENTER, "Nothing played yet", st(15.4, 400, self.t.outline));
            }
            for i in 0..count {
                let (name, sub, art, c) = if side == 0 {
                    let r = &rows[i];
                    (r.3.clone(), r.4.clone(), r.5.clone(), r.1)
                } else {
                    let r = &artists[i];
                    let av = core.lib.artists.get(&r.0.trim().to_lowercase()).map(|m| unproxy(&m.avatar)).filter(|a| !a.is_empty()).unwrap_or(r.3.clone());
                    (r.0.clone(), human_time(r.2), av, r.1)
                };
                let q = rr(b.left() + 21.0, b.top() + 56.0 + i as f32 * 62.0, pw - 42.0, 60.0);
                if !q.intersects(ui.clip_rect()) {
                    continue;
                }
                let x = hit(ui, q, ("wr", side, i));
                if x.hovered() {
                    fill(&p, q, 12.0, self.t.veil(0.04));
                }
                text(&p, pos2(q.left() + 18.0, q.center().y), Align2::CENTER_CENTER, &(i + 1).to_string(), st(15.44, 700, self.t.outline));
                cover(&p, &art, rr(q.left() + 40.0, q.top() + 8.0, 44.0, 44.0), if side == 0 { 9.0 } else { 22.0 }, &self.t);
                let cr = text(&p, pos2(q.right() - 8.0, q.center().y), Align2::RIGHT_CENTER, &format!("{c} plays"), st(14.25, 600, self.t.primary));
                let w = cr.left() - 12.0 - (q.left() + 96.0);
                text_dots(&p, pos2(q.left() + 96.0, q.top() + 10.0), w, &name, st(16.03, 500, self.t.on));
                text_dots(&p, pos2(q.left() + 96.0, q.top() + 32.0), w, &sub, st(13.66, 400, self.t.outline));
                if x.clicked() {
                    if side == 1 {
                        self.acts.push(Act::OpenArtist(name, String::new()));
                    } else if let Some(t) = core.find_track(&rows[i].0) {
                        self.acts.push(Act::Radio(t));
                    } else {
                        self.go_search(format!("{name} {sub}"));
                    }
                }
            }
        }
        y + h + 40.0 - a.top()
    }
}
