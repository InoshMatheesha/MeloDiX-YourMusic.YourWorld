// Small helpers: hashing without a crate, and a fire-and-forget thread.

pub fn go(f: impl FnOnce() + Send + 'static) {
    let _ = std::thread::Builder::new().name("worker".into()).spawn(f);
}

// Helpers run without a console window flashing up.
pub fn no_window(c: &mut std::process::Command) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000);
    }
    #[cfg(not(windows))]
    let _ = c;
}

// Days since 1970.
pub fn day_number(y: i32, m: u32, d: u32) -> i32 {
    // Counts years from March, so leap days fall at the end.
    let (y, m, d) = (if m <= 2 { y - 1 } else { y }, m as i32, d as i32);
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
}

// Year, month and day of a day number.
pub fn day_date(n: i32) -> (i32, u32, u32) {
    let z = n + 719468;
    let era = z.div_euclid(146097);
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (yoe + era * 400 + (m <= 2) as i32, m as u32, (doy - (153 * mp + 2) / 5 + 1) as u32)
}

// "2026-12-14T10:00:00Z" as milliseconds since 1970, 0 when unreadable.
pub fn iso_ms(s: &str) -> f64 {
    let n = |a: usize, b: usize| s.get(a..b).and_then(|t| t.parse::<i64>().ok());
    let (Some(y), Some(m), Some(d)) = (n(0, 4), n(5, 7), n(8, 10)) else { return 0.0 };
    let days = day_number(y as i32, m as u32, d as u32) as i64;
    let secs = n(11, 13).unwrap_or(0) * 3600 + n(14, 16).unwrap_or(0) * 60 + n(17, 19).unwrap_or(0);
    ((days * 86400 + secs) * 1000) as f64
}

fn pad(data: &[u8]) -> Vec<u8> {
    let mut m = data.to_vec();
    m.push(0x80);
    while m.len() % 64 != 56 {
        m.push(0);
    }
    m.extend_from_slice(&((data.len() as u64) * 8).to_be_bytes());
    m
}

pub fn sha1_hex(data: &[u8]) -> String {
    let mut h: [u32; 5] = [0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0];
    for chunk in pad(data).chunks(64) {
        let mut w = [0u32; 80];
        for i in 0..16 {
            w[i] = u32::from_be_bytes(chunk[i * 4..i * 4 + 4].try_into().unwrap());
        }
        for i in 16..80 {
            w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
        }
        let [mut a, mut b, mut c, mut d, mut e] = h;
        for (i, x) in w.iter().enumerate() {
            let (f, k) = match i {
                0..20 => ((b & c) | (!b & d), 0x5A827999),
                20..40 => (b ^ c ^ d, 0x6ED9EBA1),
                40..60 => ((b & c) | (b & d) | (c & d), 0x8F1BBCDC),
                _ => (b ^ c ^ d, 0xCA62C1D6u32),
            };
            let t = a.rotate_left(5).wrapping_add(f).wrapping_add(e).wrapping_add(k).wrapping_add(*x);
            (e, d, c, b, a) = (d, c, b.rotate_left(30), a, t);
        }
        for (x, y) in h.iter_mut().zip([a, b, c, d, e]) {
            *x = x.wrapping_add(y);
        }
    }
    h.iter().map(|x| format!("{x:08x}")).collect()
}

pub fn sha256(data: &[u8]) -> Vec<u8> {
    let h = sha256_hex(data);
    (0..32).map(|i| u8::from_str_radix(&h[i * 2..i * 2 + 2], 16).unwrap()).collect()
}

// Base64 for addresses, without padding.
pub fn b64url(data: &[u8]) -> String {
    const A: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut out = String::new();
    for c in data.chunks(3) {
        let n = c.iter().enumerate().fold(0u32, |n, (i, b)| n | (*b as u32) << (16 - 8 * i));
        for i in 0..=c.len() {
            out.push(A[(n >> (18 - 6 * i)) as usize & 63] as char);
        }
    }
    out
}

// MD5 is what Last.fm signs its calls with; it guards nothing here.
pub fn md5_hex(data: &[u8]) -> String {
    const S: [[u32; 4]; 4] = [[7, 12, 17, 22], [5, 9, 14, 20], [4, 11, 16, 23], [6, 10, 15, 21]];
    let mut m = data.to_vec();
    m.push(0x80);
    while m.len() % 64 != 56 {
        m.push(0);
    }
    m.extend((data.len() as u64 * 8).to_le_bytes());
    let mut h = [0x67452301u32, 0xefcdab89, 0x98badcfe, 0x10325476];
    for c in m.chunks(64) {
        let w: Vec<u32> = c.chunks(4).map(|b| u32::from_le_bytes(b.try_into().unwrap())).collect();
        let [mut a, mut b, mut c, mut d] = h;
        for i in 0..64 {
            let (f, g) = match i / 16 {
                0 => ((b & c) | (!b & d), i),
                1 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                2 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let k = (((i + 1) as f64).sin().abs() * 4294967296.0) as u32;
            let t = a.wrapping_add(f).wrapping_add(k).wrapping_add(w[g]);
            (a, d, c, b) = (d, c, b, b.wrapping_add(t.rotate_left(S[i / 16][i % 4])));
        }
        for (x, y) in h.iter_mut().zip([a, b, c, d]) {
            *x = x.wrapping_add(y);
        }
    }
    h.iter().flat_map(|x| x.to_le_bytes()).map(|b| format!("{b:02x}")).collect()
}

pub fn sha256_hex(data: &[u8]) -> String {
    let mut s = Sha256::new();
    s.update(data);
    s.finish()
}

// Streaming SHA-256, enough to check a downloaded tool.
pub struct Sha256 {
    h: [u32; 8],
    buf: Vec<u8>,
    len: u64,
    k: [u32; 64],
}

impl Sha256 {
    pub fn new() -> Self {
        // The constants are the fractional parts of square and cube roots of primes.
        let mut primes = vec![];
        let mut n = 2u64;
        while primes.len() < 64 {
            if primes.iter().all(|p| !n.is_multiple_of(*p)) {
                primes.push(n);
            }
            n += 1;
        }
        let root = |p: u64, cube: bool| -> u32 {
            // Integer root of p * 2^64 (square) or p * 2^96 (cube), low 32 bits.
            let target = (p as u128) << if cube { 96 } else { 64 };
            let (mut lo, mut hi) = (0u128, 1u128 << 36);
            while lo + 1 < hi {
                let mid = (lo + hi) / 2;
                let v = if cube { mid * mid * mid } else { mid * mid };
                if v <= target { lo = mid } else { hi = mid }
            }
            lo as u32
        };
        Sha256 { h: std::array::from_fn(|i| root(primes[i], false)), k: std::array::from_fn(|i| root(primes[i], true)), buf: vec![], len: 0 }
    }
    fn block(&mut self, chunk: &[u8]) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes(chunk[i * 4..i * 4 + 4].try_into().unwrap());
        }
        for i in 16..64 {
            let a = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let b = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(a).wrapping_add(w[i - 7]).wrapping_add(b);
        }
        let mut v = self.h;
        for i in 0..64 {
            let s1 = v[4].rotate_right(6) ^ v[4].rotate_right(11) ^ v[4].rotate_right(25);
            let ch = (v[4] & v[5]) ^ (!v[4] & v[6]);
            let t1 = v[7].wrapping_add(s1).wrapping_add(ch).wrapping_add(self.k[i]).wrapping_add(w[i]);
            let s0 = v[0].rotate_right(2) ^ v[0].rotate_right(13) ^ v[0].rotate_right(22);
            let t2 = s0.wrapping_add((v[0] & v[1]) ^ (v[0] & v[2]) ^ (v[1] & v[2]));
            v = [t1.wrapping_add(t2), v[0], v[1], v[2], v[3].wrapping_add(t1), v[4], v[5], v[6]];
        }
        for (x, y) in self.h.iter_mut().zip(v) {
            *x = x.wrapping_add(y);
        }
    }
    pub fn update(&mut self, d: &[u8]) {
        self.len += d.len() as u64;
        self.buf.extend_from_slice(d);
        let full = self.buf.len() / 64 * 64;
        let ready: Vec<u8> = self.buf.drain(..full).collect();
        ready.chunks(64).for_each(|c| self.block(c));
    }
    pub fn finish(mut self) -> String {
        let bits = self.len * 8;
        let mut m = std::mem::take(&mut self.buf);
        m.push(0x80);
        while m.len() % 64 != 56 {
            m.push(0);
        }
        m.extend_from_slice(&bits.to_be_bytes());
        m.chunks(64).for_each(|c| self.block(c));
        self.h.iter().map(|x| format!("{x:08x}")).collect()
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn dates_turn_into_numbers() {
        assert_eq!(super::iso_ms("1970-01-02T00:00:01Z"), 86401000.0);
        assert_eq!(super::iso_ms("2024-02-29T12:00:00Z"), 1709208000000.0);
        assert_eq!(super::iso_ms("soon"), 0.0);
        for n in [-1, 0, 59, 19781, 20816, 20880] {
            let (y, m, d) = super::day_date(n);
            assert_eq!(super::day_number(y, m, d), n);
        }
        assert_eq!(super::day_date(19782), (2024, 2, 29));
    }
    #[test]
    fn known_hashes() {
        assert_eq!(super::sha1_hex(b"abc"), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(super::md5_hex(b"abc"), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(super::md5_hex(&[b'a'; 60]), "cc7ed669cf88f201c3297c6a91e1d18d");
        assert_eq!(super::b64url(b"\xfb\xff\xfea"), "-__-YQ");
        assert_eq!(super::sha256(b"abc")[..2], [0xba, 0x78]);
        assert_eq!(super::sha256_hex(b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
