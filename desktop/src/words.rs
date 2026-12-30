//! Small things about text.

/// Finds a pairing code in what was typed or pasted, also inside the whole message that a phone sends.
pub fn code_in(typed: &str) -> Option<String> {
    let clean: String = typed.chars().filter(char::is_ascii_alphanumeric).collect();
    if clean.len() == 8 && typed.chars().count() <= 12 {
        return Some(clean.to_uppercase());
    }
    let after = typed.rfind("KetChi code:").map_or(typed, |at| &typed[at + "KetChi code:".len()..]);
    let words: Vec<&str> = after.split(|c: char| !c.is_ascii_alphanumeric()).filter(|word| !word.is_empty()).collect();
    let looks_right = |word: &str, length: usize| {
        word.len() == length && word.bytes().all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
    };
    let mut found = None;
    for (index, word) in words.iter().enumerate() {
        if looks_right(word, 8) {
            found = Some((*word).to_owned());
        } else if looks_right(word, 4) && words.get(index + 1).is_some_and(|next| looks_right(next, 4)) {
            found = Some(format!("{word}{}", words[index + 1]));
        }
        if found.is_some() && after.len() != typed.len() {
            break; // right behind "KetChi code:"
        }
    }
    found
}

/// Many files are called "The.Movie.2026.1080p.x264-Someone.mkv". Gives the title. As in Titles.kt.
pub fn title_of(file: &str) -> String {
    let name = match file.rsplit_once('.') {
        Some((name, kind)) if (2..=4).contains(&kind.len()) && kind.chars().all(|c| c.is_ascii_alphanumeric()) => name,
        _ => file,
    };
    let dotted = name.matches(['.', '_']).count() > name.matches(' ').count();
    let words = if dotted { name.replace(['.', '_'], " ") } else { name.to_owned() };
    let technical = |word: &str| {
        let word = word.trim_matches(|c: char| !c.is_ascii_alphanumeric()).to_ascii_lowercase();
        let first = word.split('-').next().unwrap_or("");
        let lines = first.strip_suffix('p').is_some_and(|lines| (3..=4).contains(&lines.len()) && lines.bytes().all(|b| b.is_ascii_digit()));
        const KNOWN: [&str; 30] = [
            "4k", "uhd", "web", "webdl", "webrip", "bluray", "blu", "brrip", "bdrip", "hdrip", "dvdrip", "dvd", "hdtv", "x264", "x265",
            "h264", "h265", "hevc", "avc", "av1", "10bit", "hdr", "hdr10", "remux", "repack", "aac", "dts", "dd5", "ddp5", "ddp",
        ];
        lines || KNOWN.contains(&first)
    };
    let year = |word: &str| {
        let word = word.trim_matches(['(', ')', '[', ']']);
        word.len() == 4 && (word.starts_with("19") || word.starts_with("20")) && word.bytes().all(|b| b.is_ascii_digit())
    };
    let all: Vec<&str> = words.split_whitespace().collect();
    let end = (1..all.len()).find(|&n| technical(all[n]) || all[n].starts_with(['[', '(']) && !year(all[n])).unwrap_or(all.len());
    let end = (1..end).rev().find(|&n| year(all[n])).unwrap_or(end);
    let title = all[..end].join(" ").trim_matches([' ', '-', '(', '[', '.']).to_owned();
    if title.is_empty() { words } else { title }
}

/// 1:02:03, or 2:03.
pub fn clock(ms: i64) -> String {
    let seconds = ms.max(0) / 1_000;
    let (hours, minutes, seconds) = (seconds / 3_600, seconds / 60 % 60, seconds % 60);
    if hours > 0 {
        format!("{hours}:{minutes:02}:{seconds:02}")
    } else {
        format!("{minutes}:{seconds:02}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_are_found_in_whole_messages() {
        assert_eq!(code_in("abcd 2345").as_deref(), Some("ABCD2345"));
        assert_eq!(code_in("ABCD2345").as_deref(), Some("ABCD2345"));
        let message = "Let's snuggle up on KetChi\n\nGet the app: https://github.com/artsbyankit/KetChi\n\nKetChi code: WXYZ 6789\nSee you";
        assert_eq!(code_in(message).as_deref(), Some("WXYZ6789"));
        assert_eq!(code_in("hello there"), None);
        assert_eq!(code_in(""), None);
    }

    #[test]
    fn titles_lose_their_technical_parts() {
        assert_eq!(title_of("The.Movie.2026.1080p.x264-Someone.mkv"), "The Movie");
        assert_eq!(title_of("Blade Runner 2049 (2017) [1080p].mp4"), "Blade Runner 2049");
        assert_eq!(title_of("1917.mkv"), "1917");
        assert_eq!(title_of("Our holiday.mov"), "Our holiday");
        assert_eq!(title_of("Up_WEB-DL_10bit.mkv"), "Up");
    }

    #[test]
    fn times_are_short() {
        assert_eq!((clock(3_723_000), clock(63_999)), ("1:02:03".into(), "1:03".into()));
    }
}
