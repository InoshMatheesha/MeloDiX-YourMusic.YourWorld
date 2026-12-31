use super::*;

fn t(id: &str, title: &str, artist: &str) -> Track {
    Track { id: id.into(), title: title.into(), artist: artist.into(), platform: "youtube".into(), ..Default::default() }
}

fn names(v: &Value) -> Names {
    each(v, |s| s.as_str().map(str::to_string))
}

fn pairs(v: &Value) -> Vec<(String, i64)> {
    v.as_array().unwrap().iter().map(|p| (word(&p[0]), num(&p[1]))).collect()
}

fn texts(v: &Value) -> Vec<String> {
    v.as_array().unwrap().iter().map(word).collect()
}

// The file has no "added" for songs of a playlist, so it is not compared there.
fn plain(mut r: Replica) -> Replica {
    r.lists.values_mut().flat_map(|l| l.songs.values_mut()).for_each(|m| m.added = m.at);
    r
}

// The phone app's rules wrote these (SharedExamplesTest.kt); here the same has to come out.
#[test]
fn both_apps_join_libraries_the_same_way() {
    let l: Vec<Value> = serde_json::from_str(include_str!("../../android/core/data/src/test/resources/sync/examples.json")).unwrap();
    assert_eq!(l.len(), 60);
    for (i, e) in l.iter().enumerate() {
        let (a, b) = (read_replica(&e["a"]), read_replica(&e["b"]));
        let aliases = names(&e["aliases"]);
        let hides = e["hides"] == true;
        let hidden = |names: &Names| {
            let linked: HashSet<String> = names.values().cloned().collect();
            move |k: &str| hides && k.starts_with("name:") && !linked.contains(k)
        };
        let lists: Vec<LocalList> = e["lists"].as_array().unwrap().iter().map(|l| LocalList { id: word(&l["id"]), uid: word(&l["uid"]), name: word(&l["name"]), made: num(&l["made"]), keys: texts(&l["keys"]) }).collect();
        let local = Local { songs: read_replica(e).songs, liked: pairs(&e["liked"]), lists: lists.clone() };
        let mut n = 0;
        let mut uid = || {
            n += 1;
            format!("new{}", n - 1)
        };
        let got = absorb(&a, &local, &aliases, &hidden(&aliases), e["joining"] == true, 60, &mut uid);
        assert_eq!(plain(got.library.clone()), read_replica(&e["absorbed"]), "example {i}");
        assert_eq!(got.aliases, names(&e["absorbedAliases"]), "example {i}");
        assert_eq!(got.uids, names(&e["uids"]), "example {i}");
        let all = merge(&got.library, &b);
        assert_eq!(plain(all.clone()), read_replica(&e["merged"]), "example {i}");
        assert_eq!(plain(merge(&b, &got.library)).lists, plain(all.clone()).lists, "example {i}");
        let hidden = hidden(&got.aliases);
        let (add, remove) = liked_changes(&all, &local.liked, &got.aliases, &hidden);
        assert_eq!((add, remove), (pairs(&e["like"]), texts(&e["unlike"])), "example {i}");
        for (uid, l) in all.lists.iter().filter(|x| x.1.alive()) {
            let now = lists.iter().find(|x| got.uids.get(&x.id).unwrap_or(&x.uid) == uid).map(|x| x.keys.clone()).unwrap_or_default();
            assert_eq!(list_change(l, &now, &got.aliases, &hidden).unwrap_or(now), texts(&e["shown"][uid]), "example {i} {uid}");
        }
        // What is written reads back the same.
        let f = File { device: Device { id: "x".into(), kind: "pc".into(), ..Default::default() }, library: plain(all), days: [(5, [("yt:1".to_string(), (2, 3))].into())].into(), plays: vec![("yt:1".into(), 4, 5)], ..Default::default() };
        assert_eq!(read_file(&write_file(&f)).ok(), Some(f));
    }
}

#[test]
fn songs_keep_their_key() {
    let made = |id: &str, platform: &str, url: &str, path: &str| key_of(&Track { id: id.into(), platform: platform.into(), url: url.into(), path: path.into(), title: " Rain ".into(), artist: "Nadee, Ann - Topic".into(), ..Default::default() });
    assert_eq!(made("tmwMm6vWiD4", "youtube", "", "").as_deref(), Some("yt:tmwMm6vWiD4"));
    // A download is still that song; a file from elsewhere is only here.
    assert_eq!(made("tmwMm6vWiD4", "youtube", "", "C:\\a.m4a").as_deref(), Some("yt:tmwMm6vWiD4"));
    assert_eq!(made("l1", "local", "", "C:\\a.mp3"), None);
    assert_eq!(made("sp-12345678", "spotify", "", "").as_deref(), Some("name:rain|nadee, ann"));
    assert_eq!(made("sp-1234567z", "youtube", "", "").as_deref(), Some("yt:sp-1234567z"));
    assert_eq!(made("", "", "https://music.youtube.com/watch?v=tmwMm6vWiD4&list=x", "").as_deref(), Some("yt:tmwMm6vWiD4"));
    assert_eq!(made("sc-12", "soundcloud", "https://soundcloud.com/ann/rain?si=1", "").as_deref(), Some("sc:ann/rain"));
    let s = Song { title: "Rain".into(), artists: vec!["Ann".into(), "Bob".into()], ms: 5000, ..Default::default() };
    for k in ["yt:tmwMm6vWiD4", "sc:ann/rain", "name:rain|ann, bob", "name:renamed since|ann"] {
        assert_eq!(key_of(&track_of(k, &s)).as_deref(), Some(k));
    }
    assert!(crate::cloud::is(&track_of("sc:ann/rain", &s)));
    // To the shared form and back changes nothing.
    let again = key_of(&t("", "Tyler", "Tyler, The Creator")).unwrap();
    assert_eq!(key_of(&track_of(&again, &song_of(&t("", "Tyler", "Tyler, The Creator")))), Some(again));
}

#[test]
fn old_totals_find_their_days() {
    let (today, month, year) = calendar();
    let mut l = Library::default();
    let x = t("tmwMm6vWiD4", "A", "B");
    l.add_play(&x, 3, 90.0);
    l.liked.push(x);
    (l.days, l.days_made) = (Default::default(), false);
    // Two more in the year, and four from before it.
    l.periods.get_mut("year").unwrap().list.get_mut("a|b").unwrap().0 = 5;
    l.stats.get_mut("a|b").unwrap().count = 9;
    l.make_days();
    let plays = |d: i32| l.days.get(&d).and_then(|s| s.get("a|b")).map_or(0, |s| s.1);
    assert_eq!(l.days.values().flatten().map(|s| s.1.1).sum::<u64>(), 9);
    assert_eq!(plays(month_start(year - 1)), 4);
    assert_eq!(l.days[&today]["a|b"].0, "yt:tmwMm6vWiD4");
    if today != month && month != year {
        assert_eq!((plays(today), plays(year)), (3, 2));
    }
    let before = serde_json::to_string(&l).unwrap();
    l.make_days();
    assert_eq!(before, serde_json::to_string(&l).unwrap());
    let (count, secs) = (l.stats["a|b"].count, l.stats["a|b"].seconds);
    l.recount();
    assert_eq!((l.stats["a|b"].count, l.stats["a|b"].seconds), (count, secs));
}

// ---------- whole syncs, with a folder in memory ----------

struct Pc {
    lib: Library,
    c: Cloud,
}

type Folder = BTreeMap<String, (String, u32)>;

impl Pc {
    fn new() -> Pc {
        let c = Cloud { state: State { device: new_device(), account: Some(Account::default()), ..Default::default() }, ..Default::default() };
        Pc { lib: Library { days_made: true, ..Default::default() }, c }
    }
    fn sync(&mut self, dir: &mut Folder) {
        std::thread::sleep(Duration::from_millis(2));
        let mine = own_name(&self.c.state.device);
        let entries: Vec<Entry> = dir.iter().map(|(n, f)| Entry { id: n.clone(), name: n.clone(), md5: f.1.to_string(), at: String::new() }).collect();
        let joining = !self.c.state.joined || self.c.base.is_none();
        let own = entries.iter().find(|e| e.name == mine).cloned();
        let files = entries.iter().filter(|e| if e.name == mine { joining } else { true }).map(|e| (e.clone(), read_file(&dir[&e.id].0).ok().unwrap())).collect();
        let f = take_in(&mut self.c, &mut self.lib, &Got { entries, own, files, newer: false });
        let text = write_file(&f);
        let old = dir.get(&mine).cloned().unwrap_or_default();
        if old.0 != text {
            dir.insert(mine, (text, old.1 + 1));
        }
    }
    fn liked(&self) -> Vec<&str> {
        self.lib.liked.iter().map(|t| t.title.as_str()).collect()
    }
    fn list(&self, n: usize) -> Vec<&str> {
        self.lib.playlists[n].tracks.iter().map(|t| t.title.as_str()).collect()
    }
}

fn song(n: u32) -> Track {
    t(&format!("aaaaaaaaaa{n}"), &format!("S{n}"), "X")
}

#[test]
fn two_computers_become_one_library() {
    let (mut a, mut b, mut dir) = (Pc::new(), Pc::new(), Folder::new());
    a.lib.liked = vec![song(1), Track { path: "C:\\x.mp3".into(), platform: "local".into(), title: "File".into(), ..Default::default() }, song(2)];
    b.lib.liked = vec![song(2), song(3)];
    a.lib.playlists.push(Playlist { id: "pl1".into(), name: "Gym".into(), tracks: vec![song(1), a.lib.liked[1].clone(), song(2)], ..Default::default() });
    b.lib.playlists.push(Playlist { id: "pl9".into(), name: "gym".into(), tracks: vec![song(4)], ..Default::default() });
    a.sync(&mut dir);
    b.sync(&mut dir);
    a.sync(&mut dir);
    let r = b.c.report.clone().unwrap();
    assert_eq!((r.here, r.there, r.now, r.lists, r.others.len()), (2, 2, 3, 1, 1));
    assert_eq!(a.liked().len(), 4);
    assert_eq!(b.liked().len(), 3);
    assert_eq!(a.list(0), ["S1", "File", "S2", "S4"]);
    assert_eq!(b.list(0), ["S1", "S2", "S4"]);

    // Removing, adding, ordering and deleting travel.
    b.lib.liked.retain(|t| t.title != "S2");
    b.lib.liked.insert(0, song(5));
    b.lib.playlists[0].tracks.reverse();
    b.sync(&mut dir);
    a.sync(&mut dir);
    assert_eq!(a.liked(), ["S5", "S1", "File", "S3"].map(|s| s).to_vec().into_iter().filter(|s| a.liked().contains(s)).collect::<Vec<_>>());
    assert!(!a.liked().contains(&"S2") && a.liked()[0] == "S5");
    assert_eq!(a.list(0).iter().filter(|s| **s != "File").copied().collect::<Vec<_>>(), ["S4", "S2", "S1"]);
    a.lib.playlists.clear();
    a.sync(&mut dir);
    b.sync(&mut dir);
    assert!(b.lib.playlists.is_empty());

    // Nothing new: nothing is written.
    a.sync(&mut dir);
    let was = dir.clone();
    for _ in 0..3 {
        a.sync(&mut dir);
        b.sync(&mut dir);
    }
    assert_eq!(was, dir);
}

#[test]
fn a_library_that_went_back_in_time_joins_again() {
    let (mut a, mut b, mut dir) = (Pc::new(), Pc::new(), Folder::new());
    a.lib.liked = vec![song(1), song(2)];
    a.sync(&mut dir);
    b.sync(&mut dir);
    // The library file was lost, so it no longer belongs to the last sync.
    a.lib = Library { days_made: true, ..Default::default() };
    a.c.base = None;
    a.sync(&mut dir);
    b.sync(&mut dir);
    assert_eq!((a.liked().len(), b.liked().len()), (2, 2));
}

#[test]
fn listening_adds_up_and_resets_travel() {
    let (mut a, mut b, mut dir) = (Pc::new(), Pc::new(), Folder::new());
    a.lib.add_play(&song(1), 2, 60.0);
    a.lib.push_history(&song(1));
    b.lib.add_play(&song(1), 1, 30.0);
    b.lib.push_history(&song(1));
    b.lib.add_play(&song(2), 1, 10.0);
    b.lib.push_history(&song(2));
    for _ in 0..3 {
        a.sync(&mut dir);
        b.sync(&mut dir);
    }
    let row = |p: &Pc, k: &str| p.c.away.rows["year"].get(k).map(|r| (r.0, r.1));
    assert_eq!((row(&a, "s1|x"), row(&a, "s2|x"), row(&b, "s1|x"), row(&b, "s2|x")), (Some((1, 30.0)), Some((1, 10.0)), Some((2, 60.0)), None));
    assert_eq!(a.lib.stats["s1|x"].count, 2);
    assert_eq!(a.lib.history.iter().map(|t| t.title.as_str()).collect::<Vec<_>>(), ["S2", "S1"]);

    // The other one reset the stats and cleared the history.
    b.c.state.reset_at = store::now_ms() as i64 + 1;
    b.c.state.cleared_at = b.c.state.reset_at;
    (b.lib.days, b.lib.heard, b.lib.history) = Default::default();
    b.sync(&mut dir);
    a.sync(&mut dir);
    b.sync(&mut dir);
    assert!(a.lib.stats.is_empty() && a.lib.periods.is_empty() && a.lib.history.is_empty());
    assert!(a.c.away.rows.is_empty() && b.c.away.rows.is_empty());
}

#[test]
fn songs_heard_at_the_same_moment_keep_their_order() {
    let (mut a, mut b, mut dir) = (Pc::new(), Pc::new(), Folder::new());
    for n in 1..4 {
        b.lib.add_play(&song(n), 1, 10.0);
        b.lib.push_history(&song(n));
    }
    let at = store::now_ms() as i64;
    b.lib.heard.iter_mut().for_each(|h| h.at = at);
    b.sync(&mut dir);
    a.sync(&mut dir);
    assert_eq!(a.lib.history.iter().map(|t| t.title.as_str()).collect::<Vec<_>>(), ["S3", "S2", "S1"]);
}

#[test]
fn a_copied_library_is_not_counted_twice() {
    let (mut a, mut b, mut dir) = (Pc::new(), Pc::new(), Folder::new());
    a.lib.add_play(&song(1), 2, 61.234);
    b.lib = a.lib.clone();
    b.lib.add_play(&song(2), 1, 5.0);
    a.sync(&mut dir);
    b.sync(&mut dir);
    assert!(!b.lib.stats.contains_key("s1|x") && b.lib.stats.contains_key("s2|x"));
    assert_eq!(b.c.away.rows["today"]["s1|x"].0, 2);
}

#[test]
fn odd_files_are_refused() {
    assert!(matches!(read_file("<html>"), Err(Unread::Broken)));
    assert!(matches!(read_file("{}"), Err(Unread::Broken)));
    assert!(matches!(read_file(r#"{"format":"melodix-sync","v":2}"#), Err(Unread::Newer)));
    let f = read_file(r#"{"format":"melodix-sync","v":1,"device":{"id":"a"},"songs":{"yt:1":{"t":""},"yt:2":5},"liked":{"yt:1":[1],"yt:2":[1,2]},"plays":[["yt:1"],[1,2,3]],"days":{"x":{},"3":{"yt:1":[-1,2.9]}}}"#).ok().unwrap();
    assert!(f.library.songs.is_empty() && f.plays.is_empty());
    assert_eq!(f.library.liked["yt:2"], Mark { on: true, at: 2, added: 2 });
    assert_eq!(f.days[&3]["yt:1"], (0, 2));
}

#[test]
fn the_browser_brings_the_answer() {
    let port = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let at = port.local_addr().unwrap();
    let ask = move |path: &str| {
        let mut c = std::net::TcpStream::connect(at).unwrap();
        write!(c, "GET {path} HTTP/1.1\r\nHost: x\r\n\r\n").unwrap();
        let mut s = String::new();
        let _ = c.read_to_string(&mut s);
        s
    };
    let t = std::thread::spawn(move || [ask("/favicon.ico"), ask("/?state=other&code=bad"), ask("/?state=mine&code=4%2Fabc")]);
    let got = imports::wait_for_code(port, "/", "mine", "Good", "Bad", || false).unwrap();
    assert_eq!(got.as_deref(), Some("4/abc"));
    let said = t.join().unwrap();
    assert!(said[0].contains("Nothing to see") && said[1].contains("Nothing to see") && said[2].contains("Good"));
    // Closing the sheet stops the wait.
    let port = std::net::TcpListener::bind(("127.0.0.1", 0)).unwrap();
    assert_eq!(imports::wait_for_code(port, "/", "mine", "Good", "Bad", || true).unwrap(), None);
}