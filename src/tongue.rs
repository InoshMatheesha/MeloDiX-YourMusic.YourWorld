// Interface languages: the app's own words are translated once and kept on disk.
use crate::{net, store, util};
use std::borrow::Cow;
use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};

include!(concat!(env!("OUT_DIR"), "/words.rs"));

// Languages written from right to left are left out: the text engine cannot order them yet.
pub const LANGS: &[(&str, &str)] = &[
    ("en", "English"), ("si", "Sinhala"), ("ta", "Tamil"), ("af", "Afrikaans"), ("sq", "Albanian"), ("am", "Amharic"), ("hy", "Armenian"), ("as", "Assamese"), ("ay", "Aymara"), ("az", "Azerbaijani"), ("bm", "Bambara"),
    ("eu", "Basque"), ("be", "Belarusian"), ("bn", "Bengali"), ("bho", "Bhojpuri"), ("bs", "Bosnian"), ("bg", "Bulgarian"), ("ca", "Catalan"), ("ceb", "Cebuano"), ("ny", "Chichewa"), ("zh-CN", "Chinese (Simplified)"),
    ("zh-TW", "Chinese (Traditional)"), ("co", "Corsican"), ("hr", "Croatian"), ("cs", "Czech"), ("da", "Danish"), ("doi", "Dogri"), ("nl", "Dutch"), ("eo", "Esperanto"), ("et", "Estonian"), ("ee", "Ewe"),
    ("tl", "Filipino"), ("fi", "Finnish"), ("fr", "French"), ("fy", "Frisian"), ("gl", "Galician"), ("ka", "Georgian"), ("de", "German"), ("el", "Greek"), ("gn", "Guarani"), ("gu", "Gujarati"), ("ht", "Haitian Creole"),
    ("ha", "Hausa"), ("haw", "Hawaiian"), ("hi", "Hindi"), ("hmn", "Hmong"), ("hu", "Hungarian"), ("is", "Icelandic"), ("ig", "Igbo"), ("ilo", "Ilocano"), ("id", "Indonesian"), ("ga", "Irish"), ("it", "Italian"),
    ("ja", "Japanese"), ("jw", "Javanese"), ("kn", "Kannada"), ("kk", "Kazakh"), ("km", "Khmer"), ("rw", "Kinyarwanda"), ("gom", "Konkani"), ("ko", "Korean"), ("kri", "Krio"), ("ku", "Kurdish (Kurmanji)"), ("ky", "Kyrgyz"),
    ("lo", "Lao"), ("la", "Latin"), ("lv", "Latvian"), ("ln", "Lingala"), ("lt", "Lithuanian"), ("lg", "Luganda"), ("lb", "Luxembourgish"), ("mk", "Macedonian"), ("mai", "Maithili"), ("mg", "Malagasy"), ("ms", "Malay"),
    ("ml", "Malayalam"), ("mt", "Maltese"), ("mi", "Maori"), ("mr", "Marathi"), ("lus", "Mizo"), ("mn", "Mongolian"), ("my", "Myanmar (Burmese)"), ("ne", "Nepali"), ("no", "Norwegian"), ("or", "Odia (Oriya)"), ("om", "Oromo"),
    ("pl", "Polish"), ("pt", "Portuguese"), ("pa", "Punjabi"), ("qu", "Quechua"), ("ro", "Romanian"), ("ru", "Russian"), ("sm", "Samoan"), ("sa", "Sanskrit"), ("gd", "Scots Gaelic"), ("sr", "Serbian"), ("st", "Sesotho"),
    ("sn", "Shona"), ("sk", "Slovak"), ("sl", "Slovenian"), ("so", "Somali"), ("es", "Spanish"), ("su", "Sundanese"), ("sw", "Swahili"), ("sv", "Swedish"), ("tg", "Tajik"), ("tt", "Tatar"), ("te", "Telugu"), ("th", "Thai"),
    ("ti", "Tigrinya"), ("ts", "Tsonga"), ("tr", "Turkish"), ("tk", "Turkmen"), ("ak", "Twi (Akan)"), ("uk", "Ukrainian"), ("uz", "Uzbek"), ("vi", "Vietnamese"), ("cy", "Welsh"), ("xh", "Xhosa"), ("yo", "Yoruba"), ("zu", "Zulu"),
];

pub fn known(code: &str) -> bool {
    LANGS.iter().any(|l| l.0 == code)
}

#[derive(Default)]
struct Shared {
    lang: String,
    words: HashMap<String, String>,
    wanted: Vec<&'static str>,
    failed: u32,
}

static SHARED: Mutex<Option<Shared>> = Mutex::new(None);
static STEP: AtomicU64 = AtomicU64::new(0);
static BUSY: AtomicBool = AtomicBool::new(false);

#[derive(Default)]
struct Local {
    step: u64,
    lang: String,
    words: HashMap<String, String>,
    all: HashMap<String, (&'static str, bool)>,
    asked: HashSet<&'static str>,
}

thread_local! {
    static L: RefCell<Local> = RefCell::new(Local::default());
}

// Switches the language; call it from the interface thread.
pub fn set(lang: &str) {
    let lang = if known(lang) { lang } else { "en" };
    L.with(|l| {
        let mut l = l.borrow_mut();
        if l.lang == lang || (l.lang.is_empty() && lang == "en") {
            return;
        }
        if l.all.is_empty() {
            // Headings are drawn in capitals, so those are known too.
            for w in WORDS {
                l.all.entry(w.to_uppercase()).or_insert((w, true));
            }
            for w in WORDS {
                l.all.insert(w.to_string(), (w, false));
            }
        }
        l.lang = lang.into();
        l.asked.clear();
        l.words = std::fs::read(file(lang)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        *SHARED.lock().unwrap() = Some(Shared { lang: lang.into(), words: l.words.clone(), ..Default::default() });
    });
}

fn file(lang: &str) -> std::path::PathBuf {
    store::sub_dir("i18n").join(format!("{lang}.json"))
}

// The text in the chosen language, or as it is while the translation is on its way.
pub fn say(s: &str) -> Cow<'_, str> {
    L.with(|l| {
        let mut l = l.borrow_mut();
        if l.lang.is_empty() || l.lang == "en" || s.len() < 2 {
            return Cow::Borrowed(s);
        }
        let now = STEP.load(Relaxed);
        if now != l.step {
            l.step = now;
            if let Some(g) = SHARED.lock().unwrap().as_ref().filter(|g| g.lang == l.lang) {
                l.words = g.words.clone();
            }
        }
        let Some(&(key, loud)) = l.all.get(s) else { return Cow::Borrowed(s) };
        if let Some(t) = l.words.get(key) {
            return Cow::Owned(if loud && key != s { t.to_uppercase() } else { t.clone() });
        }
        if l.asked.insert(key)
            && let Some(g) = SHARED.lock().unwrap().as_mut()
        {
            g.wanted.push(key);
        }
        Cow::Borrowed(s)
    })
}

// Sends the words that were missing on screen; only text of the app itself ever leaves.
pub fn pump(ctx: &egui::Context) {
    if BUSY.load(Relaxed) {
        return;
    }
    let (lang, list) = {
        let mut g = SHARED.lock().unwrap();
        let Some(g) = g.as_mut().filter(|g| !g.wanted.is_empty() && g.failed < 3) else { return };
        let n = g.wanted.len().min(50);
        (g.lang.clone(), g.wanted.drain(..n).collect::<Vec<_>>())
    };
    BUSY.store(true, Relaxed);
    let ctx = ctx.clone();
    util::go(move || {
        let lines: Vec<String> = list.iter().map(|s| s.to_string()).collect();
        let got = net::translate_from("en", &lines, &lang);
        let mut save = None;
        if let Some(g) = SHARED.lock().unwrap().as_mut().filter(|g| g.lang == lang) {
            match got {
                Ok(t) if t.len() == list.len() => {
                    for (k, v) in list.iter().zip(t) {
                        if !v.is_empty() {
                            g.words.insert(k.to_string(), v);
                        }
                    }
                    g.failed = 0;
                    save = serde_json::to_vec_pretty(&g.words).ok();
                    STEP.fetch_add(1, Relaxed);
                }
                other => {
                    if let Err(e) = other {
                        log::warn!("language: {e:#}");
                    }
                    g.failed += 1;
                    g.wanted.extend(list);
                }
            }
        }
        if let Some(b) = save {
            let _ = std::fs::write(file(&lang), b);
        } else {
            std::thread::sleep(std::time::Duration::from_secs(4));
        }
        BUSY.store(false, Relaxed);
        ctx.request_repaint();
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn the_word_list_has_the_interface_but_no_code() {
        for w in ["Interface", "UI scale", "Search tracks, artists, or albums...", "Clear queue"] {
            assert!(super::WORDS.contains(&w), "{w}");
        }
        assert!(super::WORDS.len() > 250);
        assert!(!super::WORDS.iter().any(|w| w.contains('{') || w.contains("://") || w.starts_with("set-")));
    }
}
