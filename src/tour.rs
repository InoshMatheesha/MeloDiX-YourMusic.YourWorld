// Development aid: walks through the screens and saves a picture of each.
// Build with --features tour and set MELODIX_TOUR to a folder.
use crate::kit::*;
use crate::imports::Service;
use crate::player::*;
use crate::sheets::Sheet;
use egui::*;
use std::sync::{Arc, Mutex};

#[derive(Default)]
pub struct Tour {
    i: usize,
    at: f64,
    asked: bool,
    started: bool,
    got: Arc<Mutex<Option<Arc<ColorImage>>>>,
    took: Vec<f32>,
}

// Clicks waiting to be fed to the app as if a mouse made them.
pub static CLICKS: Mutex<Vec<Event>> = Mutex::new(vec![]);

pub fn click(x: f32, y: f32) {
    let pos = pos2(x, y);
    let b = |pressed| Event::PointerButton { pos, button: PointerButton::Primary, pressed, modifiers: Modifiers::NONE };
    // Taken from the end, one each frame.
    let mut l = CLICKS.lock().unwrap();
    l.extend([b(false), b(true)]);
    l.extend((0..40).map(|i| Event::PointerMoved(pos + vec2((i % 2) as f32, 0.0))));
}

// Presses and keeps the button down.
fn hold(x: f32, y: f32) {
    let pos = pos2(x, y);
    let mut l = CLICKS.lock().unwrap();
    l.push(Event::PointerButton { pos, button: PointerButton::Primary, pressed: true, modifiers: Modifiers::NONE });
    l.extend((0..70).map(|i| Event::PointerMoved(pos + vec2((i % 2) as f32, 0.0))));
}

// Presses, moves there and lets go.
fn drag(x: f32, y: f32, to_x: f32, to_y: f32) {
    let (a, b) = (pos2(x, y), pos2(to_x, to_y));
    let mut l = CLICKS.lock().unwrap();
    l.push(Event::PointerButton { pos: b, button: PointerButton::Primary, pressed: false, modifiers: Modifiers::NONE });
    l.extend((0..60).map(|i| Event::PointerMoved(b + vec2((i % 2) as f32, 0.0))));
    l.extend((0..=20).rev().map(|i| Event::PointerMoved(a + (b - a) * (i as f32 / 20.0))));
    l.push(Event::PointerButton { pos: a, button: PointerButton::Primary, pressed: true, modifiers: Modifiers::NONE });
    l.extend((0..4).map(|i| Event::PointerMoved(a + vec2((i % 2) as f32, 0.0))));
}

type Step = (&'static str, f64, fn(&mut Core, &mut View));

// Release notes as they are written on GitHub.
const NOTES: &str = include_str!("tour_notes.md");

const STEPS: &[Step] = &[
    // The account; needs MELODIX_PRETEND_DRIVE. "acc_" steps in this order sign in for real there.
    ("acc_circle", 3.0, |_, v| {
        v.page = Page::Home;
        scroll(v, "home", 0.0);
    }),
    ("acc_invite", 2.0, |_, v| {
        v.page = Page::Wrapped;
        v.wrapped_tab = 2;
    }),
    ("acc_guest", 1.5, |_, v| v.open_account()),
    ("acc_sheet", 1.5, |_, v| v.sheet = Some(Sheet::Account(Default::default()))),
    ("acc_join", 5.0, |c, _| c.cloud_sign_in()),
    ("acc_page", 3.0, |c, v| {
        c.cloud.seen();
        v.sheet = None;
        v.open_account();
    }),
    ("acc_page2", 1.0, |_, v| scroll(v, "set-9", 99999.0)),
    ("acc_out", 1.0, |_, v| v.sheet = Some(Sheet::Account(crate::account::Form::sure(crate::account::Leave::SignOut)))),
    ("acc_find", 1.0, |_, v| {
        v.sheet = None;
        v.set_query = "account".into();
    }),
    // Google asks for the same account once more: asked, waiting, done, then given up.
    ("acc_again", 1.0, |c, v| {
        v.set_query.clear();
        c.cloud.trouble = Some(crate::sync::Trouble::SignInAgain);
        v.open_account();
    }),
    ("acc_again_wait", 0.7, |_, v| v.sign_in_sheet(crate::account::Form::again())),
    ("acc_again_done", 3.5, |_, _| {}),
    ("acc_again_no", 0.7, |_, v| v.sign_in_sheet(crate::account::Form::again())),
    ("acc_again_left", 1.0, |c, v| {
        v.sheet = None;
        c.cloud_stop();
    }),
    ("acc_wrapped", 1.5, |_, v| {
        v.page = Page::Wrapped;
    }),
    ("acc_home", 2.0, |_, v| v.page = Page::Home),
    ("acc_liked", 2.0, |_, v| v.page = Page::Liked),
    // Changes some music and gives it time to reach the others by itself.
    ("acc_edit", 30.0, |c, v| {
        v.sheet = None;
        v.page = Page::Liked;
        let (gone, new) = (c.lib.liked.iter().find(|t| t.title == "Hello").cloned(), c.lib.playlists.iter().find_map(|p| p.tracks.iter().find(|t| t.title == "Blinding Lights")).cloned());
        for t in gone.iter().chain(&new) {
            c.like(t);
        }
        if let Some(p) = c.lib.playlists.first_mut() {
            p.tracks.reverse();
        }
        c.touch();
    }),
    ("acc_links", 2.0, |_, v| {
        v.page = Page::Settings;
        v.set_tab = 4;
    }),
    ("radio", 4.0, |_, v| v.page = Page::Radio),
    ("radio_on", 14.0, |c, v| {
        scroll(v, "radio", 0.0);
        c.set_volume(0.0);
        if let Some(s) = c.made_stations().into_iter().next().or_else(|| c.mood_stations().into_iter().next()) {
            c.tune(s);
        }
    }),
    ("radio_mood", 14.0, |c, v| {
        scroll(v, "radio", 0.0);
        if let Some(s) = c.mood_stations().into_iter().nth(1) {
            c.tune(s);
        }
    }),
    ("radio_discover", 10.0, |c, _| c.station_mode(2)),
    ("radio_less", 10.0, |c, _| c.station_less()),
    ("radio_dark", 2.0, |c, _| c.lib.settings.preset = "dark".into()),
    ("radio_menu", 1.5, |c, v| {
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(700.0, 300.0), &t, From::Other);
        }
    }),
    ("radio_done", 0.5, |_, v| v.track_menu = None),
    ("upd_new", 2.5, |_, v| {
        v.page = Page::Home;
        crate::updates::pretend(crate::updates::Stage::Available, "3.0.9", NOTES);
    }),
    ("upd_notes", 1.5, |_, v| v.isle.notes = true),
    ("upd_loading", 1.5, |_, v| {
        v.isle.notes = false;
        crate::updates::pretend(crate::updates::Stage::Loading(42), "3.0.9", NOTES);
    }),
    ("upd_card_loading", 1.5, |_, v| v.isle.notes = true),
    ("upd_ready", 1.5, |_, v| {
        v.isle.notes = false;
        crate::updates::pretend(crate::updates::Stage::Ready(Default::default()), "3.0.9", NOTES);
    }),
    ("upd_card_ready", 1.5, |_, v| v.isle.notes = true),
    ("upd_closed", 11.0, |_, v| v.isle.notes = false),
    ("home", 6.0, |_, v| v.page = Page::Home),
    ("home2", 1.5, |_, v| scroll(v, "home", 900.0)),
    ("home3", 1.5, |_, v| scroll(v, "home", 99999.0)),
    ("search", 6.0, |_, v| {
        scroll(v, "home", 0.0);
        v.acts.push(Act::Search("tame impala".into()));
        v.query = "tame impala".into();
    }),
    ("album", 5.0, |c, v| {
        if let Some(a) = c.found.albums.get(1).cloned() {
            v.acts.push(Act::OpenAlbum(a));
        }
    }),
    ("artist", 6.0, |_, v| v.acts.push(Act::OpenArtist("The Weeknd".into(), String::new()))),
    ("playing", 12.0, |c, v| {
        c.set_volume(0.0);
        if let Some(t) = c.found.songs.first().cloned() {
            c.play_radio(t);
        }
        v.page = Page::Queue;
    }),
    ("queue_popup", 1.0, |_, v| v.popup = Float::Queue),
    ("audio0", 1.0, |_, v| v.popup = Float::Audio),
    ("audio1", 0.8, |_, v| v.audio_tab = 1),
    ("audio2", 0.8, |_, v| v.audio_tab = 2),
    ("audio3", 0.8, |_, v| v.audio_tab = 3),
    ("audio4", 0.8, |_, v| v.audio_tab = 4),
    ("liked", 0.8, |_, v| {
        v.popup = Float::None;
        v.page = Page::Liked;
    }),
    ("downloads", 0.8, |_, v| v.page = Page::Downloads),
    ("local", 0.8, |_, v| v.page = Page::Local),
    ("albums", 1.5, |c, v| {
        if c.lib.albums.is_empty() {
            c.lib.albums = c.found.albums.iter().take(9).cloned().collect();
        }
        v.page = Page::Albums;
    }),
    ("wrapped", 1.5, |_, v| {
        v.page = Page::Wrapped;
        v.wrapped_tab = 3;
    }),
    // Liquid glass: the lens on its way and at rest, knobs in the hand, a menu opening and closing.
    ("gl_rest", 2.5, |_, v| v.page = Page::Liked),
    ("gl_go", 0.05, |_, v| v.page = Page::Wrapped),
    ("gl_go2", 0.03, |_, _| {}),
    ("gl_go3", 0.03, |_, _| {}),
    ("gl_go4", 0.1, |_, _| {}),
    ("gl_land", 0.1, |_, _| {}),
    ("gl_land2", 0.1, |_, _| {}),
    ("gl_press", 0.5, |_, _| hold(52.0, 420.0)),
    ("gl_carry", 0.6, |_, _| drag(52.0, 420.0, 52.0, 300.0)),
    ("gl_carried", 1.5, |_, _| {}),
    ("gl_num", 2.0, |_, v| v.page = Page::Queue),
    ("gl_num2", 0.5, |_, _| hold(52.0, 326.0)),
    ("gl_num3", 0.6, |_, _| drag(52.0, 326.0, 52.0, 300.0)),
    ("gl_wide", 2.0, |c, _| c.lib.settings.sidebar_collapsed = false),
    ("gl_wide2", 0.5, |_, _| hold(52.0, 326.0)),
    ("gl_narrow", 1.0, |c, _| c.lib.settings.sidebar_collapsed = true),
    ("gl_seek", 0.45, |_, _| drag(780.0, 1038.5, 900.0, 1038.5)),
    ("gl_vol", 0.45, |_, _| drag(1520.0, 1002.0, 1565.0, 1002.0)),
    ("gl_menu", 0.03, |c, v| {
        v.page = Page::Home;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
        }
    }),
    ("gl_menu2", 0.05, |_, _| {}),
    ("gl_menu3", 1.0, |_, _| {}),
    ("gl_menu4", 0.03, |_, v| v.track_menu = None),
    ("gl_done", 1.0, |_, _| {}),
    ("gl_light", 2.5, |c, v| {
        c.lib.settings.preset = "light".into();
        v.page = Page::Queue;
    }),
    ("gl_light2", 0.45, |_, _| drag(52.0, 326.0, 52.0, 345.0)),
    ("gl_light3", 0.45, |_, _| drag(1520.0, 1002.0, 1565.0, 1002.0)),
    ("gl_light4", 1.0, |c, v| {
        v.page = Page::Home;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
        }
    }),
    ("gl_perf", 2.0, |c, v| {
        v.track_menu = None;
        c.lib.settings.preset = "dark".into();
        c.lib.settings.perf = true;
        v.page = Page::Queue;
    }),
    ("gl_perf2", 1.0, |c, v| {
        v.page = Page::Downloads;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
        }
    }),
    ("gl_calm", 0.1, |c, v| {
        v.track_menu = None;
        c.lib.settings.perf = false;
        c.lib.settings.reduce_motion = true;
        v.page = Page::Queue;
    }),
    ("gl_pick", 1.0, |c, v| {
        c.lib.settings.reduce_motion = false;
        v.page = Page::Home;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
        }
    }),
    ("gl_pick2", 1.2, |_, _| click(593.0, 288.0)),
    ("gl_pick3", 1.0, |c, v| {
        v.track_menu = None;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
        }
    }),
    // The first entry turns the heart on, and the menu closes.
    ("gl_pick4", 1.2, |_, _| click(593.0, 245.0)),
    ("gl_end", 1.0, |c, _| c.lib.settings.reduce_motion = false),
    ("drawer", 0.8, |_, v| v.drawer = true),
    ("menu", 0.8, |c, v| {
        v.drawer = false;
        v.page = Page::Queue;
        if let Some(t) = c.current().cloned() {
            v.open_track_menu(pos2(440.0, 417.0), &t, From::Other);
        }
    }),
    ("set0", 1.0, |_, v| {
        v.track_menu = None;
        v.page = Page::Settings;
        v.set_tab = 0;
    }),
    ("set0b", 0.8, |_, v| scroll(v, "set-0", 600.0)),
    ("set1", 0.8, |_, v| v.set_tab = 1),
    ("set2", 0.8, |_, v| v.set_tab = 2),
    ("set2b", 0.8, |_, v| scroll(v, "set-2", 600.0)),
    ("set3", 0.8, |_, v| v.set_tab = 3),
    ("set3b", 0.8, |_, v| scroll(v, "set-3", 700.0)),
    ("set4", 0.8, |_, v| v.set_tab = 4),
    ("set4b", 0.8, |_, v| scroll(v, "set-4", 99999.0)),
    ("sh_fm", 0.8, |c, v| v.sheet = Some(Sheet::fm(&c.lib.settings.lastfm))),
    ("sh_spot", 0.8, |_, v| v.sheet = Some(Sheet::import(Service::Spotify))),
    ("sh_spot1", 0.8, |_, v| v.sheet = Some(Sheet::import(Service::Spotify).tab(1))),
    ("sh_spot2", 0.8, |_, v| v.sheet = Some(Sheet::import(Service::Spotify).tab(2))),
    ("sh_cloud", 0.8, |_, v| v.sheet = Some(Sheet::import(Service::SoundCloud))),
    ("sh_quick", 0.8, |_, v| v.sheet = Some(Sheet::quick())),
    ("sh_quick1", 0.8, |_, v| v.sheet = Some(Sheet::quick().link("https://music.youtube.com/playlist?list=PL1"))),
    ("sh_banner", 1.2, |c, v| {
        if let Some(t) = c.current().cloned() {
            c.set_banner(&t, |b| b.fx = Some([3.0, 100.0, 100.0]));
            v.sheet = Some(Sheet::Banner(Box::new(t)));
        }
    }),
    ("set5", 0.8, |_, v| {
        v.sheet = None;
        v.set_tab = 5;
    }),
    ("set6", 0.8, |_, v| v.set_tab = 6),
    ("set7", 0.8, |_, v| v.set_tab = 7),
    ("set8", 0.8, |_, v| v.set_tab = 8),
    ("set_drop", 0.1, |_, v| v.set_tab = 1),
    ("set_drop2", 0.5, |_, _| {}),
    ("audio_tempo", 1.2, |_, v| {
        v.page = Page::Settings;
        v.popup = Float::Audio;
        v.audio_tab = 1;
    }),
    ("slider_held", 2.0, |_, _| hold(1478.0, 610.0)),
    ("bar_full", 1.5, |c, v| {
        CLICKS.lock().unwrap().push(Event::PointerButton { pos: pos2(1478.0, 610.0), button: PointerButton::Primary, pressed: false, modifiers: Modifiers::NONE });
        v.popup = Float::None;
        v.page = Page::Home;
        c.lib.settings.bar = "full".into();
        c.lib.sound.speed_pitch = 1.0;
        c.eng.set_sound(&c.lib.sound);
    }),
    ("perf", 2.0, |c, _| {
        c.lib.settings.bar = "float".into();
        c.lib.settings.perf = true;
    }),
    ("dialog", 0.8, |c, v| {
        c.lib.settings.perf = false;
        let t = c.current().cloned();
        v.ask(Dialog::NewPlaylist("My songs".into(), t));
    }),
    ("full", 2.5, |_, v| {
        v.dialog = None;
        v.full = true;
    }),
    ("full_queue", 2.0, |_, v| v.popup = Float::Queue),
    ("full_queue_mid", 0.15, |_, v| v.popup = Float::None),
    ("full_hidden_mid", 0.2, |c, _| c.lib.settings.full_lyrics = false),
    ("full_hidden", 1.5, |_, _| {}),
    ("full_square", 1.5, |c, v| {
        c.lib.settings.cover_shape = "square".into();
        c.lib.settings.full_lyrics = true;
        v.popup = Float::None;
    }),
    ("ring_square", 1.5, |c, v| {
        v.full = false;
        v.page = Page::Home;
        c.seek(c.duration() * 0.6);
    }),
    ("panel_bare", 1.5, |c, _| {
        c.lib.settings.cover_shape = "cookie7".into();
        c.lib.settings.panel_lyrics = false;
    }),
    ("ring_clover", 1.5, |c, _| {
        c.lib.settings.panel_lyrics = true;
        c.lib.settings.cover_shape = "clover".into();
    }),
    ("search_small", 1.0, |_, v| {
        v.query.clear();
        scroll(v, "home", 900.0);
    }),
    ("search_open", 1.0, |_, _| click(867.0, 67.0)),
    ("click_words", 1.6, |_, _| click(1504.0, 876.0)),
    ("click_words2", 1.6, |_, _| click(1504.0, 876.0)),
    ("click_full", 2.2, |_, _| click(1552.0, 876.0)),
    ("click_hide", 1.8, |_, _| click(331.0, 954.0)),
    ("click_art", 1.8, |_, _| click(867.0, 400.0)),
    ("click_queue", 1.8, |_, _| click(430.0, 954.0)),
    ("click_row", 4.0, |_, _| click(885.0, 464.0)),
    ("click_close", 1.0, |_, v| {
        v.full = false;
        v.popup = Float::None;
    }),
    ("toast", 1.0, |c, v| {
        scroll(v, "home", 0.0);
        c.lib.settings.cover_shape = "circle".into();
        c.say(Tone::Bad, "Download failed: Windows does not let Melodix save in C:\\Users\\You\\Music\\Melodix. Pick another folder in Settings, Storage");
    }),
    ("about", 1.5, |c, v| {
        v.full = false;
        v.popup = Float::None;
        c.toasts.clear();
        c.lib.settings.cover_shape = "circle".into();
        v.page = Page::Settings;
        v.set_tab = 8;
        scroll(v, "set-8", 0.0);
    }),
    ("about2", 1.5, |_, v| scroll(v, "set-8", 99999.0)),
    ("viz_liquid", 2.5, |c, v| {
        v.full = false;
        v.page = Page::Home;
        c.lib.settings.viz_style = "liquid".into();
    }),
    ("viz_mirror", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "mirror".into();
    }),
    ("viz_peaks", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "peaks".into();
    }),
    ("viz_led", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "led".into();
    }),
    ("viz_neon", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "neon".into();
    }),
    ("viz_aurora", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "aurora".into();
    }),
    ("viz_orbit", 2.5, |c, v| {
        let _ = v;
        c.lib.settings.viz_style = "orbit".into();
    }),
    ("disc_halo", 3.0, |c, v| {
        v.full = true;
        c.lib.settings.kara_viz = true;
        c.lib.settings.full_lyrics = false;
        c.lib.settings.disc_style = "halo".into();
    }),
    ("disc_aurora", 2.5, |c, _| c.lib.settings.disc_style = "aurora".into()),
    ("disc_sun", 2.5, |c, _| c.lib.settings.disc_style = "sun".into()),
    ("disc_dots", 2.5, |c, _| c.lib.settings.disc_style = "dots".into()),
    ("disc_ripple", 2.5, |c, _| c.lib.settings.disc_style = "ripple".into()),
    ("disc_stardust", 2.5, |c, v| {
        c.lib.settings.disc_style = "stardust".into();
        let _ = v;
    }),
    ("disc_done", 0.5, |c, v| {
        v.full = false;
        c.lib.settings.full_lyrics = true;
        c.lib.settings.disc_style = "halo".into();
    }),
    ("media", 4.0, |c, _| {
        c.lib.settings.viz_style = "bars".into();
        let f = |n: &str| std::env::var(n).unwrap_or_default();
        c.lib.settings.banner_media = f("MELODIX_TOUR_BANNER");
        c.lib.settings.bg_media = f("MELODIX_TOUR_BACK");
        c.lib.settings.bg_opacity = 60.0;
    }),
    ("sinhala", 12.0, |c, v| {
        c.lib.settings.bg_media.clear();
        c.lib.settings.banner_media.clear();
        c.lib.settings.lang = "si".into();
        v.page = Page::Settings;
        v.set_tab = 0;
    }),
    ("packs_sf", 8.0, |c, v| {
        c.lib.settings.lang = "en".into();
        c.lib.settings.icon_pack = "sf".into();
        c.lib.settings.font = "sf".into();
        v.page = Page::Home;
    }),
    ("packs_solar", 2.0, |c, _| {
        c.lib.settings.icon_pack = "solar".into();
        c.lib.settings.font = "system".into();
    }),
    ("cloud", 6.0, |c, v| {
        c.lib.settings.engine = "soundcloud".into();
        v.query = "lofi beats".into();
        v.acts.push(Act::Search("lofi beats".into()));
    }),
    ("cloud_play", 15.0, |c, _| {
        if let Some(t) = c.found.songs.first().cloned() {
            c.play_radio(t);
        }
    }),
    ("light", 2.0, |c, v| {
        c.lib.settings.engine = "all".into();
        c.lib.settings.icon_pack = "material".into();
        c.lib.settings.font = "google".into();
        v.full = false;
        v.page = Page::Home;
        c.lib.settings.preset = "light".into();
    }),
    ("side_open", 1.2, |c, _| {
        c.lib.settings.preset = "dark".into();
        c.lib.settings.sidebar_collapsed = false;
    }),
    ("mini", 1.5, |c, v| {
        c.lib.settings.sidebar_collapsed = true;
        v.acts.push(Act::Mini);
    }),
    ("mini_lyrics", 1.5, |_, v| v.acts.push(Act::MiniLyrics(true))),
    ("back", 1.5, |_, v| v.acts.push(Act::Mini)),
];

fn scroll(v: &mut View, key: &str, to: f32) {
    v.scroll.insert(key.into(), Scroll { pos: to, goal: to, max: to });
}

impl Tour {
    pub fn step(&mut self, ctx: &Context, core: &mut Core, view: &mut View) {
        let Some(dir) = std::env::var_os("MELODIX_TOUR").map(std::path::PathBuf::from) else { return };
        if std::env::var_os("MELODIX_AUDIT").is_some() {
            return;
        }
        // Bench: plays muted and leaves the app alone, to measure its load.
        if std::env::var_os("MELODIX_BENCH").is_some() {
            if !self.started {
                self.started = true;
                core.set_volume(0.0);
                crate::discord::set_enabled(false);
                ctx.send_viewport_cmd(ViewportCommand::InnerSize(vec2(1483.0, 954.0)));
                if !core.playing {
                    core.toggle();
                }
                self.at = view.time + 4.0;
            }
            // "rail" keeps switching pages, "menu" keeps opening the menu, and both tell how long the frames took.
            let what = std::env::var("MELODIX_BENCH").unwrap_or_default();
            let after = view.time - self.at;
            if !matches!(what.as_str(), "rail" | "menu") || after < 0.0 {
                return;
            }
            self.took.push(ctx.input(|i| i.unstable_dt) * 1000.0);
            let turn = (after / 0.6) as usize;
            if turn >= 20 {
                self.took.sort_by(f32::total_cmp);
                let n = self.took.len();
                log::info!("tour: bench {what}: {n} frames, middle {:.1} ms, slow {:.1} ms, worst {:.1} ms", self.took[n / 2], self.took[n * 99 / 100], self.took[n - 1]);
                return ctx.send_viewport_cmd(ViewportCommand::Close);
            }
            if turn != self.i {
                self.i = turn;
                if what == "rail" {
                    view.page = if turn % 2 == 0 { Page::Queue } else { Page::Liked };
                } else if turn % 2 == 0 {
                    view.track_menu = None;
                } else if let Some(t) = core.current().cloned() {
                    view.open_track_menu(pos2(440.0, 217.0), &t, From::Other);
                }
            }
            return;
        }
        let only = std::env::var("MELODIX_ONLY").unwrap_or_default();
        ctx.request_repaint();
        let now = view.time;
        if !self.started {
            self.started = true;
            self.at = now;
            core.set_volume(0.0);
            crate::discord::set_enabled(false);
            // MELODIX_SIZE is another size for the window, like 960x600.
            let size = std::env::var("MELODIX_SIZE").ok().and_then(|s| s.split_once('x').and_then(|(w, h)| Some(vec2(w.parse().ok()?, h.parse().ok()?))));
            ctx.send_viewport_cmd(ViewportCommand::InnerSize(size.unwrap_or(vec2(1483.0, 954.0))));
            ctx.send_viewport_cmd(ViewportCommand::OuterPosition(pos2(10.0, 10.0)));
            // MELODIX_FROM starts the walk at that step.
            if let Ok(from) = std::env::var("MELODIX_FROM") {
                self.i = STEPS.iter().position(|s| s.0 == from).unwrap_or(0);
                self.at += 3.0;
            }
            if let Some(s) = STEPS.get(self.i) {
                (s.2)(core, view);
            }
        }
        // The last picture that was asked for ends the walk early.
        if !only.is_empty() && std::env::var_os("MELODIX_FROM").is_some() && !STEPS[self.i.min(STEPS.len())..].iter().any(|s| only.split(',').any(|o| o == s.0)) {
            return ctx.send_viewport_cmd(ViewportCommand::Close);
        }
        let shot = self.got.lock().unwrap().take();
        if let Some(img) = shot {
            let name = STEPS[self.i].0;
            let rgba: Vec<u8> = img.pixels.iter().flat_map(|c| [c.r(), c.g(), c.b(), 255]).collect();
            let _ = image::save_buffer(dir.join(format!("{name}.png")), &rgba, img.size[0] as u32, img.size[1] as u32, image::ColorType::Rgba8);
            log::info!("tour: {name} {}x{} at {}", img.size[0], img.size[1], ctx.pixels_per_point());
            self.i += 1;
            self.at = now;
            self.asked = false;
            match STEPS.get(self.i) {
                Some(s) => (s.2)(core, view),
                None => ctx.send_viewport_cmd(ViewportCommand::Close),
            }
            return;
        }
        let Some(s) = STEPS.get(self.i) else { return };
        let skip = !only.is_empty() && !only.split(',').any(|o| o == s.0);
        if skip && now - self.at > if s.1 > 4.0 { s.1 } else { 0.2 } {
            self.i += 1;
            self.at = now;
            match STEPS.get(self.i) {
                Some(s) => (s.2)(core, view),
                None => ctx.send_viewport_cmd(ViewportCommand::Close),
            }
        } else if !skip && !self.asked && now - self.at > s.1 {
            self.asked = true;
            let got = self.got.clone();
            ctx.send_viewport_cmd(ViewportCommand::Screenshot(ScreenshotCallback::new(move |i| *got.lock().unwrap() = Some(i))));
        }
    }
}
