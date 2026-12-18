// The Radio page: a tuner dial, the station on air, and stations to tune to.
use crate::gfx::*;
use crate::kit::*;
use crate::model::*;
use crate::player::*;
use crate::theme::*;
use egui::*;

const LOW: f32 = 87.5;
const HIGH: f32 = 108.0;
const RED: Color32 = Color32::from_rgb(0xFF, 0x45, 0x3A);

// Each station gets its own colour from where it sits on the dial.
fn tint(f: f32, s: f32, v: f32) -> Color32 {
    let h = ((f - LOW) / (HIGH - LOW) * 0.85 + 0.55).fract();
    Color32::from(ecolor::Hsva::new(h, s, v, 1.0))
}

fn mood_icon(id: &str) -> &'static str {
    match id {
        "mood:chill" => "h-moon",
        "mood:focus" => "headphones",
        "mood:workout" => "h-fire",
        "mood:throwback" => "clock",
        "mood:love" => "h-heart",
        "mood:sinhala" => "h-globe",
        "discover" => "h-spark",
        "liked" => "heart-fill",
        _ => "radio",
    }
}

impl View {
    pub fn radio_page(&mut self, ui: &mut Ui, core: &Core, a: Rect) -> f32 {
        let (x, w) = (a.left() + 32.0, a.width() - 64.0);
        let mut y = a.top() + 8.0;
        let made = core.made_stations();
        let moods = core.mood_stations();
        let artists = core.artist_stations(10);
        let recent: Vec<Station> = core.lib.stations.clone();
        let on = core.lib.station.clone();

        self.head(ui, x, y, "radio", "Radio", "");
        text(ui.painter(), pos2(x + 30.0, y + 46.0), Align2::LEFT_CENTER, "Stations that never run out, steered by you", st(14.25, 400, self.t.on_var));
        y += 74.0;

        // Everything that can be tuned to, once, for the dial.
        let mut all: Vec<Station> = vec![];
        for s in made.iter().chain(&moods).chain(&artists).chain(&recent).chain(on.iter()) {
            if !all.iter().any(|o| o.id == s.id) {
                all.push(s.clone());
            }
        }
        y += self.tuner(ui, core, rr(x, y, w, 136.0), &all) + 22.0;
        if let Some(sn) = &on {
            y += self.on_air(ui, core, rr(x, y, w, 214.0), sn) + 34.0;
        }
        for (key, ic, title, list) in [("radio-made", "h-wave", "Made for you", &made), ("radio-mood", "h-moon", "Moods & moments", &moods), ("radio-artist", "h-user", "Artist stations", &artists), ("radio-recent", "clock", "Recently tuned", &recent)] {
            if list.is_empty() {
                continue;
            }
            let view = rr(x, y + 46.0, w, 230.0);
            self.head(ui, x, y, ic, title, "");
            self.shelf(ui, key, view, list.len(), 176.0, 16.0, |v, ui, r, i| {
                if v.station_tile(ui, core, r, &list[i], (key, i)) {
                    v.acts.push(Act::Tune(list[i].clone()));
                    v.glide_top("radio");
                }
            });
            self.arrows(ui, key, x + w, y + 16.0, w);
            y = view.bottom() + 30.0;
        }
        y - a.top() + 30.0
    }

    // The dial: a band from 87.5 to 108 MHz with every station on it.
    // Drag the needle or click a station to tune.
    fn tuner(&mut self, ui: &mut Ui, core: &Core, r: Rect, all: &[Station]) -> f32 {
        let t = self.t;
        let p = ui.painter().clone();
        let on = core.lib.station.as_ref();
        fill(&p, r, 26.0, t.raised());
        vgrad(&p, r, 26.0, &[(0.0, t.veil(0.05)), (1.0, t.veil(0.0))]);
        stroke(&p, r, 26.0, 1.0, t.veil(0.07));

        let band = Rect::from_min_max(pos2(r.left() + 238.0, r.top() + 18.0), pos2(r.right() - 26.0, r.bottom() - 18.0));
        let fx = |f: f32| band.left() + (f - LOW) / (HIGH - LOW) * band.width();
        let xf = |x: f32| (LOW + (x - band.left()) / band.width() * (HIGH - LOW)).clamp(LOW, HIGH - 0.1);

        // The needle glides to the station on air, or follows a drag.
        let mut s = self.scroll.get("radio-needle").copied().unwrap_or(Scroll { pos: 94.3, goal: 94.3, max: 0.0 });
        let drag = ui.interact(band.expand2(vec2(8.0, 0.0)), ui.scope_id().with("radio-dial"), Sense::click_and_drag()).on_hover_cursor(CursorIcon::ResizeHorizontal);
        let near = |f: f32| all.iter().min_by(|a, b| (a.freq() - f).abs().total_cmp(&(b.freq() - f).abs())).filter(|s| (s.freq() - f).abs() <= 0.9);
        let mut tune: Option<Station> = None;
        if let Some(q) = drag.interact_pointer_pos().filter(|_| drag.dragged() || drag.is_pointer_button_down_on()) {
            s.goal = (xf(q.x) * 10.0).round() / 10.0;
            s.pos = s.goal;
        } else if let Some(sn) = on.filter(|_| !drag.drag_stopped()) {
            s.goal = sn.freq();
        }
        if (drag.drag_stopped() || drag.clicked())
            && let Some(sn) = near(s.goal)
        {
            s.goal = sn.freq();
            if on.is_none_or(|o| o.id != sn.id) {
                tune = Some(sn.clone());
            }
        }
        glide(ui, &mut s.pos, s.goal, self.dt);
        self.scroll.insert("radio-needle".into(), s);
        let f = s.pos;
        let here = near(f).filter(|sn| (sn.freq() - f).abs() < 0.25);

        // Readout, like the display of a car radio.
        let rx = r.left() + 30.0;
        let num = text(&p, pos2(rx, r.top() + 54.0), Align2::LEFT_CENTER, &format!("{f:.1}"), st(44.0, 700, t.on).gap(-1.0));
        text(&p, pos2(num.right() + 6.0, num.bottom() - 12.0), Align2::LEFT_CENTER, "FM", st(14.25, 700, t.primary));
        let name = match (here, core.tuning) {
            (Some(sn), true) if on.is_some_and(|o| o.id == sn.id) => format!("Tuning to {}", sn.name),
            (Some(sn), _) => sn.name.clone(),
            (None, _) => "Between stations".into(),
        };
        text_fade(&p, pos2(rx, r.top() + 80.0), 190.0, 24.0, &name, st(15.4, 600, if here.is_some() { t.on } else { t.on_var }));
        text(&p, pos2(rx, r.top() + 114.0), Align2::LEFT_CENTER, "Drag the needle to tune", st(12.5, 400, fade(t.on_var, 0.8)));
        fill(&p, rr(band.left() - 26.0, r.top() + 22.0, 1.0, r.height() - 44.0), 0.0, t.veil(0.08));

        // Ticks every 0.5 MHz, numbers every 2.
        let base = band.bottom() - 22.0;
        for k in 0..=41 {
            let fr = LOW + k as f32 * 0.5;
            let x = fx(fr);
            let whole = (fr.fract()).abs() < 0.01;
            let major = whole && (fr as i32) % 2 == 0;
            let hgt = if major { 16.0 } else if whole { 10.0 } else { 6.0 };
            fill(&p, rr(x - 0.5, base - hgt, 1.0, hgt), 0.0, t.veil(if major { 0.32 } else { 0.16 }));
            if major {
                text(&p, pos2(x, base + 12.0), Align2::CENTER_CENTER, &format!("{}", fr as i32), st(11.4, 500, fade(t.on_var, 0.75)));
            }
        }

        // Stations: a dot on the band with the name above, on two rows so they do not collide.
        let mut sorted: Vec<&Station> = all.iter().collect();
        sorted.sort_by(|a, b| a.freq().total_cmp(&b.freq()));
        let mut last_x = [f32::MIN; 2];
        for sn in sorted {
            let x = fx(sn.freq());
            let dot = pos2(x, base - 26.0);
            let live = on.is_some_and(|o| o.id == sn.id);
            let q = hit(ui, Rect::from_center_size(dot - vec2(0.0, 12.0), vec2(26.0, 40.0)), ("radio-dot", &sn.id));
            let hov = ui.ctx().animate_bool_with_time(q.id.with("h"), q.hovered(), 0.15);
            let c = tint(sn.freq(), 0.6, 0.95);
            p.circle_filled(dot, 3.5 + hov * 1.5 + if live { 1.5 } else { 0.0 }, if live { t.primary } else { fade(c, 0.85) });
            if live {
                p.circle_stroke(dot, 8.0, Stroke::new(1.5, fade(t.primary, 0.5)));
            }
            // Artists and songs show their names on hover; the dial keeps its own stations named.
            let named = DIAL.iter().any(|d| d.0 == sn.id);
            if named || hov > 0.0 || live {
                let g = lay(&p, &sn.name, &st(11.4, 600, t.on), 150.0, 1, None, Align::LEFT);
                let gx = (x - g.size().x / 2.0).clamp(band.left() - 6.0, r.right() - 14.0 - g.size().x);
                let row = if gx > last_x[0] + 8.0 { 0 } else { 1 };
                if gx > last_x[row] + 8.0 || hov > 0.0 || live {
                    let ly = dot.y - 16.0 - row as f32 * 16.0;
                    p.galley(pos2(gx, ly - g.size().y / 2.0), g.clone(), if live || hov > 0.0 { t.on } else { fade(t.on_var, 0.85) });
                    last_x[row] = gx + g.size().x;
                }
            }
            if q.on_hover_text(format!("{} \u{b7} {:.1} FM", sn.name, sn.freq())).clicked() && !live {
                tune = Some(sn.clone());
            }
        }

        // The needle.
        let nx = fx(f);
        let nr = rr(nx - 1.0, band.top() - 4.0, 2.0, base - band.top() + 10.0);
        shadow(&p, nr, 1.0, 0.0, 10.0, 0.0, fade(t.primary, 0.7));
        fill(&p, nr, 1.0, t.primary);
        let knob = Rect::from_center_size(pos2(nx, band.top() - 4.0), vec2(14.0, 8.0));
        fill(&p, knob, 4.0, t.primary);
        if let Some(sn) = tune {
            self.acts.push(Act::Tune(sn));
        }
        r.height()
    }

    // The station now playing, with the controls that steer it.
    fn on_air(&mut self, ui: &mut Ui, core: &Core, r: Rect, sn: &Station) -> f32 {
        let t = self.t;
        let p = ui.painter().with_clip_rect(r.expand(2.0).intersect(ui.clip_rect()));
        let c = tint(sn.freq(), 0.6, 0.9);
        shadow(&p, r, 28.0, 10.0, 30.0, -8.0, black(0.25));
        fill(&p, r, 28.0, t.raised());
        radial(&p, r, 28.0, vec2(0.0, 0.5), vec2(0.9, 1.6), 0.7, fade(c, 0.22));
        stroke(&p, r, 28.0, 1.0, fade(c, 0.3));

        // The cover, sending out rings while it plays.
        let o = pos2(r.left() + 30.0 + 76.0, r.center().y);
        let now = self.time as f32;
        for i in 0..3 {
            let k = if core.playing { ((now * 0.45 + i as f32 / 3.0) % 1.0).max(0.0) } else { i as f32 / 3.0 };
            p.circle_stroke(o, 78.0 + k * 46.0, Stroke::new(1.5, fade(c, 0.35 * (1.0 - k))));
        }
        if core.playing {
            ui.ctx().request_repaint();
        }
        let art = core.current().map(|x| x.thumbnail.clone()).or(sn.seeds.first().map(|x| x.thumbnail.clone())).unwrap_or_default();
        let ar = Rect::from_center_size(o, Vec2::splat(152.0));
        shadow(&p, ar, 76.0, 6.0, 22.0, 0.0, black(0.4));
        if art.is_empty() || !cover(&p, &art, ar, 76.0, &t) {
            fill(&p, ar, 76.0, tint(sn.freq(), 0.55, 0.45));
            icon(&p, mood_icon(&sn.id), o, 52.0, white(0.9));
        }
        stroke(&p, ar, 76.0, 1.0, white(0.18));

        // Words.
        let cx = r.left() + 30.0 + 152.0 + 40.0;
        let right = if r.width() > 860.0 { r.right() - 300.0 } else { r.right() - 24.0 };
        let mut y = r.top() + 30.0;
        let (pill, pc) = if core.tuning { ("TUNING", t.primary) } else { ("ON AIR", RED) };
        let g = line(&p, pill, &st(11.4, 700, Color32::WHITE));
        let pr = rr(cx, y, g.size().x + 30.0, 22.0);
        fill(&p, pr, 11.0, fade(pc, 0.9));
        let pulse = 0.55 + 0.45 * (now * 4.0).sin();
        p.circle_filled(pos2(pr.left() + 11.0, pr.center().y), 3.5, white(if core.tuning { 1.0 } else { pulse }));
        p.galley(pos2(pr.left() + 19.0, pr.center().y - g.size().y / 2.0), g, Color32::WHITE);
        text(&p, pos2(pr.right() + 10.0, pr.center().y), Align2::LEFT_CENTER, &format!("{:.1} FM \u{b7} {}", sn.freq(), Station::mode_name(sn.mode)), st(13.0, 600, t.on_var));
        y += 40.0;
        text_fade(&p, pos2(cx, y), right - cx, 30.0, &sn.name, st(28.0, 700, t.on));
        y += 40.0;
        text_fade(&p, pos2(cx, y), right - cx, 30.0, &sn.about, st(14.25, 400, t.on_var));
        y += 26.0;
        if let Some(cur) = core.current() {
            if core.playing && !core.tuning {
                self.eq_bars(ui, pos2(cx + 9.0, y + 10.0), 12.0, t.primary);
            }
            text_fade(&p, pos2(cx + 22.0, y), right - cx - 22.0, 30.0, &format!("{} \u{b7} {}", cur.title, cur.artist), st(14.25, 600, t.on));
        }

        // Steering: how far the station may wander, and feedback on the song.
        let by = r.bottom() - 30.0 - 17.0;
        let seg = 100.0;
        let sr = rr(cx, by, seg * 3.0 + 6.0, 34.0);
        fill(&p, sr, 17.0, t.veil(0.07));
        let tips = ["Close to the seeds, with songs you already love mixed in", "A blend of the seeds and where the music leads", "Only songs you have never played, following where it goes"];
        for i in 0..3u8 {
            let b = rr(sr.left() + 3.0 + i as f32 * seg, by + 3.0, seg, 28.0);
            let q = hit(ui, b, ("radio-mode", i));
            let sel = sn.mode == i;
            if sel {
                fill(&p, b, 14.0, t.primary);
            } else if q.hovered() {
                fill(&p, b, 14.0, t.veil(0.08));
            }
            text(&p, b.center(), Align2::CENTER_CENTER, Station::mode_name(i), st(13.0, 600, if sel { t.on_primary } else { t.on }));
            if q.on_hover_text(crate::tongue::say(tips[i as usize])).clicked() && !sel {
                self.core(move |c| c.station_mode(i));
            }
        }
        let mut bx = sr.right() + 14.0;
        for (i, (ic, tip)) in [("sparkle", "More like this song"), ("block", "Not for this station"), ("close", "Turn the radio off")].into_iter().enumerate() {
            let b = rr(bx, by, 34.0, 34.0);
            if self.round(ui, b, ("radio-act", i), ic, 16.0, t.veil(0.07), t.on_var).on_hover_text(crate::tongue::say(tip)).clicked() {
                match i {
                    0 => self.core(|c| c.station_more()),
                    1 => self.core(|c| c.station_less()),
                    _ => self.core(|c| c.station_off()),
                }
            }
            bx += 42.0;
        }

        // Up next.
        if r.width() > 860.0 {
            let ux = r.right() - 276.0;
            fill(&p, rr(ux - 20.0, r.top() + 26.0, 1.0, r.height() - 52.0), 0.0, t.veil(0.07));
            text(&p, pos2(ux, r.top() + 36.0), Align2::LEFT_CENTER, "UP NEXT", st(11.4, 700, fade(t.on_var, 0.8)));
            let from = core.lib.queue_pos + 1;
            let next: Vec<&Track> = core.lib.queue.iter().skip(from).take(3).collect();
            if next.is_empty() {
                self.spinner(ui, pos2(ux + 12.0, r.top() + 80.0), 8.0, t.primary);
                text(&p, pos2(ux + 30.0, r.top() + 80.0), Align2::LEFT_CENTER, "Finding songs", st(13.0, 400, t.on_var));
            }
            for (i, n) in next.into_iter().enumerate() {
                let rowr = rr(ux, r.top() + 54.0 + i as f32 * 48.0, 256.0, 42.0);
                let q = hit(ui, rowr, ("radio-next", i));
                if q.hovered() {
                    fill(&p, rowr.expand(4.0), 12.0, t.veil(0.05));
                }
                cover(&p, &n.thumbnail, Rect::from_min_size(rowr.min, vec2(42.0, 42.0)), 9.0, &t);
                text_fade(&p, pos2(rowr.left() + 54.0, rowr.top() + 3.0), 200.0, 24.0, &n.title, st(14.0, 600, t.on));
                text_fade(&p, pos2(rowr.left() + 54.0, rowr.top() + 23.0), 200.0, 24.0, &n.artist, st(12.5, 400, t.on_var));
                if q.clicked() {
                    let at = from + i;
                    self.core(move |c| c.jump(at));
                }
            }
        }
        r.height()
    }

    // A station on a shelf: its colour, a record of its songs, and its frequency.
    fn station_tile(&mut self, ui: &mut Ui, core: &Core, r: Rect, sn: &Station, key: impl Named) -> bool {
        let t = self.t;
        let art = Rect::from_min_size(r.min, vec2(r.width(), r.width()));
        let x = hit(ui, r, (&key, "tile"));
        let h = ui.ctx().animate_bool_with_time(x.id.with("h"), x.hovered(), 0.2);
        let p = ui.painter();
        let f = sn.freq();
        let live = core.lib.station.as_ref().is_some_and(|o| o.id == sn.id);
        shadow(p, art, 22.0, 10.0, 26.0, -6.0, black(0.25 + 0.2 * h));
        vgrad(p, art, 22.0, &[(0.0, tint(f, 0.55, 0.5)), (1.0, tint(f + 3.0, 0.75, 0.2))]);
        radial(p, art, 22.0, vec2(0.25, 0.0), vec2(1.2, 1.0), 0.7, white(0.12));
        // Grooves, as on a record.
        let o = art.center() + vec2(0.0, 6.0);
        for k in 0..6 {
            p.circle_stroke(o, 54.0 + k as f32 * 7.0, Stroke::new(1.0, white(0.05)));
        }
        let disc = Rect::from_center_size(o, Vec2::splat(96.0));
        let thumb = sn.seeds.first().map(|s| s.thumbnail.as_str()).unwrap_or("");
        shadow(p, disc, 48.0, 4.0, 14.0, 0.0, black(0.35));
        if thumb.is_empty() || !cover(p, thumb, disc, 48.0, &t) {
            fill(p, disc, 48.0, white(0.12));
            icon(p, mood_icon(&sn.id), o, 38.0, white(0.92));
        } else {
            p.circle_filled(o, 6.0, tint(f + 3.0, 0.75, 0.2));
            p.circle_stroke(o, 6.0, Stroke::new(1.0, white(0.3)));
        }
        p.circle_stroke(o, 48.0, Stroke::new(1.0, white(0.22)));
        // Frequency chip.
        let g = line(p, &format!("{f:.1} FM"), &st(11.4, 700, Color32::WHITE));
        let chip = rr(art.left() + 12.0, art.top() + 12.0, g.size().x + 16.0, 22.0);
        fill(p, chip, 11.0, black(0.32));
        p.galley(chip.center() - g.size() / 2.0, g, Color32::WHITE);
        if live {
            let lr = rr(art.right() - 12.0 - 30.0, art.top() + 12.0, 30.0, 22.0);
            fill(p, lr, 11.0, RED);
            self.eq_bars(ui, pos2(lr.center().x + 2.0, lr.center().y), 10.0, Color32::WHITE);
            stroke(ui.painter(), art, 22.0, 2.0, t.primary);
        }
        let p = ui.painter();
        fill(p, art, 22.0, black(0.15 * h));
        if h > 0.02 {
            let b = Rect::from_center_size(art.right_bottom() - vec2(30.0, 30.0 - 8.0 * (1.0 - h)), vec2(44.0, 44.0));
            shadow(p, b, 22.0, 4.0, 16.0, 0.0, black(0.45 * h));
            fill(p, b, 22.0, fade(t.primary, h));
            icon(p, "radio", b.center(), 19.0, fade(t.on_primary, h));
        }
        text_fade(p, pos2(r.left(), art.bottom() + 9.0), r.width(), 28.0, &sn.name, st(15.0, 600, if live { t.primary } else { t.on }));
        text_fade(p, pos2(r.left(), art.bottom() + 29.0), r.width(), 28.0, &sn.about, st(13.0, 400, t.on_var));
        x.on_hover_text(crate::tongue::say(if live { "On air now" } else { "Tune in" })).clicked() && !live
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stations_sit_on_the_band() {
        for id in ["artist:janana", "song:a|b", "artist:the weeknd", "x"] {
            let f = Station { id: id.into(), ..Default::default() }.freq();
            assert!((LOW..HIGH).contains(&f), "{id} {f}");
            assert!(((f - LOW) * 5.0 - ((f - LOW) * 5.0).round()).abs() < 0.01, "{id} {f} is not on a 0.2 step");
        }
        assert_eq!(Station { id: "you".into(), ..Default::default() }.freq(), 88.1);
        let mut seen: Vec<f32> = DIAL.iter().map(|d| d.1).collect();
        seen.dedup();
        assert_eq!(seen.len(), DIAL.len());
    }
}
