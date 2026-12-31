// Puts the icon and version details into the exe and collects the words to translate.
use std::collections::BTreeSet;

const SCREENS: [&str; 12] = ["account", "app", "kit", "pages", "packs", "player", "popups", "radio", "settings", "sheets", "shell", "updates"];

// Every plain string in a source file, up to its tests.
fn strings(src: &str) -> Vec<String> {
    let src = src.split("#[cfg(test)]").next().unwrap_or("");
    let c: Vec<char> = src.chars().collect();
    let (mut i, mut out) = (0, vec![]);
    while i < c.len() {
        match c[i] {
            '/' if c.get(i + 1) == Some(&'/') => {
                while i < c.len() && c[i] != '\n' {
                    i += 1;
                }
            }
            '\'' if c.get(i + 2) == Some(&'\'') => i += 2,
            'r' if c.get(i + 1) == Some(&'#') && c.get(i + 2) == Some(&'"') => {
                i += 3;
                while i + 1 < c.len() && !(c[i] == '"' && c[i + 1] == '#') {
                    i += 1;
                }
                i += 1;
            }
            '"' => {
                let mut s = String::new();
                i += 1;
                while i < c.len() && c[i] != '"' {
                    if c[i] == '\\' {
                        i += 1;
                        match c[i] {
                            'n' => s.push('\n'),
                            '"' | '\\' => s.push(c[i]),
                            _ => s.push('\u{0}'),
                        }
                    } else {
                        s.push(c[i]);
                    }
                    i += 1;
                }
                out.push(s);
            }
            _ => {}
        }
        i += 1;
    }
    out
}

// Keeps what reads like interface text: a capital first or several words.
fn shown(s: &str) -> bool {
    let first = s.chars().next().unwrap_or(' ');
    let words = s.split(' ').count();
    s.len() > 2
        && s.len() < 400
        && (first.is_uppercase() || (words > 2 && first.is_lowercase()))
        && s.chars().filter(|c| c.is_lowercase()).count() >= 2
        && !s.contains(['{', '}', '\u{0}', '\n', '<', '\\', '_', '%'])
        && !s.contains("://")
        && !["Melodix", "Spotify", "YouTube", "YouTube Music", "SoundCloud", "Apple Music", "Yandex Music", "MoOdY69", "Opus", "Ctrl", "Music"].contains(&s)
}

fn main() {
    println!("cargo:rerun-if-changed=assets/icon.ico");
    println!("cargo:rerun-if-env-changed=MELODIX_GOOGLE_ID");
    println!("cargo:rerun-if-env-changed=MELODIX_GOOGLE_SECRET");
    let mut all = BTreeSet::new();
    for f in SCREENS {
        println!("cargo:rerun-if-changed=src/{f}.rs");
        let src = std::fs::read_to_string(format!("src/{f}.rs")).unwrap_or_default();
        all.extend(strings(&src).into_iter().filter(|s| shown(s)));
    }
    let out = std::path::Path::new(&std::env::var("OUT_DIR").unwrap()).join("words.rs");
    std::fs::write(out, format!("pub const WORDS: &[&str] = &{:?};\n", all.into_iter().collect::<Vec<_>>())).unwrap();
    #[cfg(windows)]
    {
        let mut r = winresource::WindowsResource::new();
        r.set_icon("assets/icon.ico").set("ProductName", "Melodix").set("FileDescription", "Melodix - Your Music. Your World.").set("CompanyName", "MoOdY69").set("LegalCopyright", "MIT License");
        if let Err(e) = r.compile() {
            println!("cargo:warning=resources: {e}");
        }
    }
}
