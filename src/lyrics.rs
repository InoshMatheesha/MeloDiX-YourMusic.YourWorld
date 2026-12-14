// Lyric lines: parsing, gaps between verses and how far each line has been sung.
use crate::{net, store, util};

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Line {
    // Seconds, or -1 when the text has no timing.
    pub time: f64,
    pub text: String,
    pub gap: bool,
    // Start time and character offset of each word, when the file has them.
    pub words: Vec<(f64, usize)>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Lyrics {
    pub lines: Vec<Line>,
    pub synced: bool,
    pub custom: bool,
}

fn stamp(s: &str) -> Option<f64> {
    let (m, r) = s.split_once(':')?;
    let m: f64 = m.trim().parse().ok()?;
    let r: f64 = r.trim().replace(':', ".").parse().ok()?;
    Some(m * 60.0 + r)
}

// Splits "<00:12.30>word" marks out of a line.
fn words(s: &str) -> (String, Vec<(f64, usize)>) {
    let (mut out, mut marks, mut rest) = (String::new(), vec![], s);
    while let Some(i) = rest.find('<') {
        out.push_str(&rest[..i]);
        let Some(j) = rest[i..].find('>') else { break };
        match stamp(&rest[i + 1..i + j]) {
            Some(t) => marks.push((t, out.chars().count())),
            None => out.push_str(&rest[i..=i + j]),
        }
        rest = &rest[i + j + 1..];
    }
    out.push_str(rest);
    (out.trim().to_string(), marks)
}

pub fn parse(src: &str) -> Lyrics {
    let mut lines = vec![];
    let mut offset = 0.0;
    for raw in src.lines() {
        let mut s = raw.trim();
        let mut times = vec![];
        while let Some(r) = s.strip_prefix('[') {
            let Some(e) = r.find(']') else { break };
            if let Some(t) = stamp(&r[..e]) {
                times.push(t);
            } else if let Some(o) = r[..e].strip_prefix("offset:") {
                offset = o.trim().parse::<f64>().unwrap_or(0.0) / 1000.0;
            } else if !r[..e].contains(':') {
                // "[Chorus]" is text, "[ar: name]" is a tag.
                break;
            }
            s = r[e + 1..].trim_start();
        }
        let (text, marks) = words(s);
        if times.is_empty() {
            if !text.is_empty() && !(raw.trim_start().starts_with('[') && text.is_empty()) {
                lines.push(Line { time: -1.0, text, ..Default::default() });
            }
            continue;
        }
        for t in times {
            lines.push(Line { time: (t - offset).max(0.0), text: text.clone(), gap: false, words: marks.clone() });
        }
    }
    let synced = lines.iter().any(|l| l.time >= 0.0);
    if !synced {
        return Lyrics { lines, synced, custom: false };
    }
    lines.retain(|l| l.time >= 0.0);
    lines.sort_by(|a, b| a.time.total_cmp(&b.time));
    for l in &mut lines {
        let t = l.text.to_lowercase();
        l.gap = !t.chars().any(|c| c.is_alphanumeric() || c as u32 > 0x0900) || ["[instrumental]", "(instrumental)", "[music]", "(music)", "instrumental"].contains(&t.as_str());
        if l.gap {
            l.text.clear();
        }
    }
    let mut out: Vec<Line> = vec![];
    if lines[0].time >= 6.0 {
        out.push(Line { gap: true, ..Default::default() });
    }
    for i in 0..lines.len() {
        out.push(lines[i].clone());
        if let Some(n) = lines.get(i + 1)
            && !lines[i].gap
            && !n.gap
        {
            let end = lines[i].words.last().map(|w| w.0).unwrap_or(lines[i].time + 4.0);
            if n.time - end >= 6.0 {
                out.push(Line { time: end, gap: true, ..Default::default() });
            }
        }
    }
    out.dedup_by(|b, a| a.gap && b.gap);
    Lyrics { lines: out, synced, custom: false }
}

impl Lyrics {
    pub fn active(&self, t: f64) -> Option<usize> {
        if !self.synced {
            return None;
        }
        self.lines.iter().rposition(|l| l.time <= t + 0.12)
    }
    // Share of the line already sung, 0..1, by characters.
    pub fn sung(&self, i: usize, t: f64) -> f32 {
        let l = &self.lines[i];
        let n = l.text.chars().count().max(1);
        let next = self.lines.get(i + 1).map(|x| x.time).unwrap_or(l.time + 5.0);
        if l.words.len() > 1 {
            let k = l.words.iter().rposition(|w| w.0 <= t);
            let Some(k) = k else { return 0.0 };
            let (a, from) = l.words[k];
            let (b, to) = l.words.get(k + 1).copied().unwrap_or(((a + 0.6).min(next), n));
            let f = ((t - a) / (b - a).max(0.05)).clamp(0.0, 1.0);
            return ((from as f64 + (to as f64 - from as f64) * f) / n as f64) as f32;
        }
        // Without word times, singing speed is guessed from the line length.
        let guess = (n as f64 * 0.085).clamp(0.9, 7.0);
        let len = ((next - l.time) * 0.92).min(guess.max((next - l.time).min(6.0) * 0.72)).max(0.3);
        ((t - l.time) / len).clamp(0.0, 1.0) as f32
    }
}

fn key(title: &str, artist: &str) -> String {
    util::sha1_hex(format!("{}\0{}", artist.trim().to_lowercase(), title.trim().to_lowercase()).as_bytes())[..16].to_string()
}

pub fn save_custom(title: &str, artist: &str, text: &str) {
    let f = store::sub_dir("custom-lyrics").join(key(title, artist) + ".lrc");
    if text.trim().is_empty() {
        let _ = std::fs::remove_file(f);
    } else {
        let _ = std::fs::write(f, text);
    }
}

// The raw text behind the lyrics view, for the editor.
pub fn raw(title: &str, artist: &str, duration: f64) -> anyhow::Result<(String, bool)> {
    let name = key(title, artist) + ".lrc";
    let read = |p: std::path::PathBuf| std::fs::read_to_string(p).ok().filter(|s| !s.trim().is_empty());
    for d in [store::data_dir().join("custom-lyrics"), store::old_dir().join("custom-lyrics")] {
        if let Some(s) = read(d.join(&name)) {
            return Ok((s, true));
        }
    }
    let mine = store::sub_dir("lyrics").join(&name);
    for p in [mine.clone(), store::old_dir().join("lyrics").join(&name)] {
        if let Some(s) = read(p) {
            return Ok((s, false));
        }
    }
    let s = net::lyrics(title, artist, duration)?;
    if !s.trim().is_empty() {
        let _ = std::fs::write(mine, &s);
    }
    Ok((s, false))
}

pub fn fetch(title: &str, artist: &str, duration: f64) -> anyhow::Result<Lyrics> {
    let (s, custom) = raw(title, artist, duration)?;
    Ok(Lyrics { custom, ..parse(&s) })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reads_times_gaps_and_words() {
        let l = parse("[ar: X]\n[00:10.00]Hello there\n[00:12.50] <00:12.50>One <00:13.00>two\n[00:40.00]End");
        assert!(l.synced);
        assert!(l.lines[0].gap && l.lines[0].time == 0.0);
        assert_eq!(l.lines[1].text, "Hello there");
        assert_eq!(l.lines[2].text, "One two");
        assert!(l.lines[3].gap);
        assert_eq!(l.active(12.6), Some(2));
        assert!((l.sung(2, 13.0) - 4.0 / 7.0).abs() < 0.01);
    }
    #[test]
    fn plain_text_has_no_times() {
        let l = parse("one\n\ntwo\n[Chorus]\nthree");
        assert!(!l.synced);
        assert_eq!(l.lines.len(), 4);
        assert_eq!(l.active(5.0), None);
    }
}
