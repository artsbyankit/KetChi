//! Finds the chapters inside MKV, WebM, MP4 and MOV files, without reading the movie itself.

use std::io::{self, Read, Seek, SeekFrom};

use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Chapter {
    pub start: i64,
    /// Empty if the file doesn't name it.
    pub name: String,
}

/// More than this is a damaged file.
const MAX_CHAPTERS: usize = 500;
/// Chapters and tables are small, so anything larger isn't read into memory.
const MAX_BLOCK: u64 = 32 * 1024 * 1024;
const MAX_STEPS: usize = 10_000;

/// The chapters in order. Empty if there are none, or if this kind of file isn't known.
pub fn chapters(mut file: impl Read + Seek) -> io::Result<Vec<Chapter>> {
    let mut start = [0; 8];
    file.seek(SeekFrom::Start(0))?;
    file.read_exact(&mut start)?;
    let mut found = if start[..4] == [0x1A, 0x45, 0xDF, 0xA3] {
        matroska(&mut file)?
    } else {
        mp4(&mut file)?
    };
    found.retain(|chapter| chapter.start >= 0);
    found.sort_by_key(|chapter| chapter.start);
    found.dedup_by_key(|chapter| chapter.start);
    found.truncate(MAX_CHAPTERS);
    // One chapter is the whole movie.
    Ok(if found.len() < 2 { Vec::new() } else { found })
}

fn block(file: &mut (impl Read + Seek), at: u64, size: u64) -> io::Result<Vec<u8>> {
    if size > MAX_BLOCK {
        return Err(io::ErrorKind::InvalidData.into());
    }
    file.seek(SeekFrom::Start(at))?;
    let mut content = Vec::new();
    file.take(size).read_to_end(&mut content)?;
    Ok(content)
}

// ---- MKV and WebM ----

const SEGMENT: u64 = 0x1853_8067;
const SEEK_HEAD: u64 = 0x114D_9B74;
const SEEK: u64 = 0x4DBB;
const SEEK_ID: u64 = 0x53AB;
const SEEK_POSITION: u64 = 0x53AC;
const CLUSTER: u64 = 0x1F43_B675;
const CHAPTERS: u64 = 0x1043_A770;
const EDITION: u64 = 0x45B9;
const ATOM: u64 = 0xB6;
const ATOM_START: u64 = 0x91;
const ATOM_HIDDEN: u64 = 0x98;
const DISPLAY: u64 = 0x80;
const DISPLAY_NAME: u64 = 0x85;

/// A number whose first byte tells its length. Returns it with that length.
fn number(bytes: &[u8], keep_marker: bool) -> Option<(u64, usize)> {
    let first = *bytes.first()?;
    let length = first.leading_zeros() as usize + 1;
    if length > 8 || bytes.len() < length {
        return None;
    }
    let mask = if keep_marker {
        0xFF
    } else {
        (0xFF_u16 >> length) as u8
    };
    let value = bytes[1..length]
        .iter()
        .fold(u64::from(first & mask), |value, byte| {
            value << 8 | u64::from(*byte)
        });
    let unknown = !keep_marker && value == (1 << (7 * length)) - 1;
    Some((if unknown { u64::MAX } else { value }, length))
}

fn elements(mut bytes: &[u8]) -> Vec<(u64, &[u8])> {
    let mut found = Vec::new();
    while let Some((id, id_length)) = number(bytes, true) {
        let Some((size, size_length)) = number(&bytes[id_length..], false) else {
            break;
        };
        let content = &bytes[id_length + size_length..];
        let size = usize::try_from(size)
            .unwrap_or(usize::MAX)
            .min(content.len());
        found.push((id, &content[..size]));
        bytes = &content[size..];
    }
    found
}

fn unsigned(bytes: &[u8]) -> u64 {
    bytes
        .iter()
        .take(8)
        .fold(0, |value, byte| value << 8 | u64::from(*byte))
}

fn text(bytes: &[u8]) -> String {
    let text = String::from_utf8_lossy(bytes);
    text.trim_matches(|c: char| c == '\0' || c.is_whitespace())
        .to_owned()
}

fn matroska(file: &mut (impl Read + Seek)) -> io::Result<Vec<Chapter>> {
    let end = file.seek(SeekFrom::End(0))?;
    let mut at = 0;
    let mut segment = None;
    for _ in 0..MAX_STEPS {
        if at >= end {
            break;
        }
        let head = block(file, at, 12)?;
        let Some((id, id_length)) = number(&head, true) else {
            break;
        };
        let Some((size, size_length)) = number(&head[id_length..], false) else {
            break;
        };
        let content = at + (id_length + size_length) as u64;
        match id {
            SEGMENT => {
                segment = Some(content);
                at = content;
                continue;
            }
            SEEK_HEAD => {
                let places = block(file, content, size)?;
                for (_, seek) in elements(&places).into_iter().filter(|(id, _)| *id == SEEK) {
                    let fields = elements(seek);
                    let field = |wanted| {
                        fields
                            .iter()
                            .find(|(id, _)| *id == wanted)
                            .map(|(_, v)| unsigned(v))
                    };
                    let (Some(CHAPTERS), Some(place), Some(segment)) =
                        (field(SEEK_ID), field(SEEK_POSITION), segment)
                    else {
                        continue;
                    };
                    let Some(place) = place.checked_add(segment).filter(|place| *place < end)
                    else {
                        continue;
                    };
                    let head = block(file, place, 12)?;
                    if let Some((CHAPTERS, id_length)) = number(&head, true) {
                        if let Some((size, size_length)) = number(&head[id_length..], false) {
                            let content = place + (id_length + size_length) as u64;
                            return Ok(editions(&block(file, content, size)?));
                        }
                    }
                }
            }
            CHAPTERS => return Ok(editions(&block(file, content, size)?)),
            CLUSTER => break, // from here on it's the movie
            _ => {}
        }
        let Some(next) = content.checked_add(size) else {
            break;
        };
        at = next;
    }
    Ok(Vec::new())
}

fn editions(bytes: &[u8]) -> Vec<Chapter> {
    let all = elements(bytes);
    let Some((_, edition)) = all.iter().find(|(id, _)| *id == EDITION) else {
        return Vec::new();
    };
    let atoms = elements(edition).into_iter().filter(|(id, _)| *id == ATOM);
    atoms
        .filter_map(|(_, atom)| {
            let fields = elements(atom);
            let field = |wanted| {
                fields
                    .iter()
                    .find(|(id, _)| *id == wanted)
                    .map(|(_, value)| *value)
            };
            if field(ATOM_HIDDEN).is_some_and(|hidden| unsigned(hidden) == 1) {
                return None;
            }
            let name = field(DISPLAY).and_then(|display| {
                let parts = elements(display);
                parts
                    .iter()
                    .find(|(id, _)| *id == DISPLAY_NAME)
                    .map(|(_, name)| text(name))
            });
            Some(Chapter {
                start: (unsigned(field(ATOM_START)?) / 1_000_000) as i64,
                name: name.unwrap_or_default(),
            })
        })
        .collect()
}

// ---- MP4 and MOV ----

fn boxes(mut bytes: &[u8]) -> Vec<([u8; 4], &[u8])> {
    let mut found = Vec::new();
    while bytes.len() >= 8 {
        let kind = [bytes[4], bytes[5], bytes[6], bytes[7]];
        let (size, head) = match unsigned(&bytes[..4]) {
            0 => (bytes.len() as u64, 8),
            1 if bytes.len() >= 16 => (unsigned(&bytes[8..16]), 16),
            size => (size, 8),
        };
        let size = usize::try_from(size).unwrap_or(usize::MAX).min(bytes.len());
        if size < head {
            break;
        }
        found.push((kind, &bytes[head..size]));
        bytes = &bytes[size..];
    }
    found
}

fn inside<'a>(bytes: &'a [u8], path: &[&[u8; 4]]) -> Option<&'a [u8]> {
    path.iter().try_fold(bytes, |bytes, wanted| {
        boxes(bytes)
            .into_iter()
            .find(|(kind, _)| kind == *wanted)
            .map(|(_, content)| content)
    })
}

/// Numbers of `size` bytes from place `at`.
fn numbers(bytes: &[u8], at: usize, size: usize) -> Vec<u64> {
    bytes
        .get(at..)
        .unwrap_or_default()
        .chunks_exact(size)
        .map(unsigned)
        .collect()
}

fn mp4(file: &mut (impl Read + Seek)) -> io::Result<Vec<Chapter>> {
    let end = file.seek(SeekFrom::End(0))?;
    let mut at = 0;
    for _ in 0..MAX_STEPS {
        if at + 8 > end {
            break;
        }
        let head = block(file, at, 16)?;
        let (size, length) = match unsigned(&head[..4]) {
            0 => (end - at, 8),
            1 if head.len() == 16 => (unsigned(&head[8..]), 16),
            size => (size, 8),
        };
        if size < length {
            break;
        }
        if &head[4..8] == b"moov" {
            let moov = block(file, at + length, size - length)?;
            let listed = inside(&moov, &[b"udta", b"chpl"])
                .map(list)
                .unwrap_or_default();
            return if listed.len() > 1 {
                Ok(listed)
            } else {
                chapter_track(file, &moov)
            };
        }
        let Some(next) = at.checked_add(size) else {
            break;
        };
        at = next;
    }
    Ok(Vec::new())
}

/// Nero's list, which most tools write.
fn list(chpl: &[u8]) -> Vec<Chapter> {
    let start = if chpl.first() == Some(&1) { 8 } else { 4 };
    let Some(mut rest) = chpl.get(start + 1..) else {
        return Vec::new();
    };
    let mut found = Vec::new();
    for _ in 0..chpl[start] {
        let Some(length) = rest.get(8).map(|length| usize::from(*length)) else {
            break;
        };
        let Some(name) = rest.get(9..9 + length) else {
            break;
        };
        found.push(Chapter {
            start: (unsigned(&rest[..8]) / 10_000) as i64,
            name: text(name),
        });
        rest = &rest[9 + length..];
    }
    found
}

/// Apple's way: a hidden track of texts that the movie's track points to.
fn chapter_track(file: &mut (impl Read + Seek), moov: &[u8]) -> io::Result<Vec<Chapter>> {
    let tracks: Vec<&[u8]> = boxes(moov)
        .into_iter()
        .filter(|(kind, _)| kind == b"trak")
        .map(|(_, t)| t)
        .collect();
    let wanted = tracks
        .iter()
        .find_map(|track| inside(track, &[b"tref", b"chap"]));
    let Some(wanted) = wanted.and_then(|ids| numbers(ids, 0, 4).first().copied()) else {
        return Ok(Vec::new());
    };
    let id = |track: &&&[u8]| {
        let head = inside(track, &[b"tkhd"])?;
        let at = if head.first() == Some(&1) { 20 } else { 12 };
        numbers(head, at, 4).first().copied()
    };
    let Some(track) = tracks.iter().find(|track| id(track) == Some(wanted)) else {
        return Ok(Vec::new());
    };
    let table = |name| inside(track, &[b"mdia", b"minf", b"stbl", name]);
    let scale = inside(track, &[b"mdia", b"mdhd"]).and_then(|head| {
        let at = if head.first() == Some(&1) { 20 } else { 12 };
        numbers(head, at, 4).first().copied()
    });
    let (Some(scale @ 1..), Some(times), Some(sizes)) = (scale, table(b"stts"), table(b"stsz"))
    else {
        return Ok(Vec::new());
    };
    let chunks = match (table(b"stco"), table(b"co64")) {
        (Some(chunks), _) => numbers(chunks, 8, 4),
        (_, Some(chunks)) => numbers(chunks, 8, 8),
        _ => return Ok(Vec::new()),
    };
    let same_size = numbers(sizes, 4, 4).first().copied().unwrap_or(0);
    let count = numbers(sizes, 8, 4).first().copied().unwrap_or(0);
    let sizes = if same_size > 0 {
        vec![same_size; count.min(MAX_CHAPTERS as u64) as usize]
    } else {
        numbers(sizes, 12, 4)
    };
    let durations = numbers(times, 8, 4)
        .as_chunks::<2>()
        .0
        .iter()
        .flat_map(|run| std::iter::repeat_n(run[1], run[0].min(MAX_CHAPTERS as u64) as usize))
        .collect::<Vec<_>>();
    // How many texts each chunk holds.
    let runs = numbers(table(b"stsc").unwrap_or_default(), 8, 4);
    let per_chunk = |chunk: u64| {
        let run = runs
            .as_chunks::<3>()
            .0
            .iter()
            .take_while(|run| run[0] <= chunk)
            .last();
        run.map_or(1, |run| run[1])
    };

    let mut found = Vec::new();
    let mut time = 0;
    let mut sample = 0;
    for (index, place) in chunks.into_iter().enumerate() {
        let mut at = place;
        for _ in 0..per_chunk(index as u64 + 1) {
            let (Some(size), true) = (sizes.get(sample), sample < MAX_CHAPTERS) else {
                return Ok(found);
            };
            let content = block(file, at, (*size).min(64 * 1024))?;
            let length = numbers(&content, 0, 2).first().copied().unwrap_or(0) as usize;
            let name = content.get(2..2 + length).map(text).unwrap_or_default();
            found.push(Chapter {
                start: (time * 1000 / scale) as i64,
                name,
            });
            time += durations.get(sample).copied().unwrap_or(0);
            at += size;
            sample += 1;
        }
    }
    Ok(found)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn chapter(start: i64, name: &str) -> Chapter {
        Chapter {
            start,
            name: name.to_owned(),
        }
    }

    fn element(id: &[u8], content: &[u8]) -> Vec<u8> {
        let size = (0x1000_0000 | content.len() as u32).to_be_bytes();
        [id, &size, content].concat()
    }

    fn atom(start_ms: u64, name: &str, hidden: bool) -> Vec<u8> {
        let display = element(&[0x80], &element(&[0x85], name.as_bytes()));
        let start = element(&[0x91], &(start_ms * 1_000_000).to_be_bytes());
        element(
            &[0xB6],
            &[start, element(&[0x98], &[u8::from(hidden)]), display].concat(),
        )
    }

    fn mkv(seek_head: bool) -> Vec<u8> {
        let atoms = [
            atom(60_000, "Paris", false),
            atom(0, "The start", false),
            atom(9, "Hidden", true),
        ]
        .concat();
        let chapters = element(&[0x10, 0x43, 0xA7, 0x70], &element(&[0x45, 0xB9], &atoms));
        let cluster = element(&[0x1F, 0x43, 0xB6, 0x75], &[7; 500]);
        let content = if seek_head {
            // The place is filled in with a fixed size, so the head is as long either way.
            let head = |place: u32| {
                let id = element(&[0x53, 0xAB], &[0x10, 0x43, 0xA7, 0x70]);
                let position = element(&[0x53, 0xAC], &place.to_be_bytes());
                element(
                    &[0x11, 0x4D, 0x9B, 0x74],
                    &element(&[0x4D, 0xBB], &[id, position].concat()),
                )
            };
            let place = head(0).len() + cluster.len();
            [head(place as u32), cluster, chapters].concat()
        } else {
            [chapters, cluster].concat()
        };
        [
            element(&[0x1A, 0x45, 0xDF, 0xA3], b"webm"),
            element(&[0x18, 0x53, 0x80, 0x67], &content),
        ]
        .concat()
    }

    fn part(kind: &[u8; 4], content: &[u8]) -> Vec<u8> {
        [
            &(content.len() as u32 + 8).to_be_bytes(),
            &kind[..],
            content,
        ]
        .concat()
    }

    fn words(numbers: &[u32]) -> Vec<u8> {
        numbers.iter().flat_map(|n| n.to_be_bytes()).collect()
    }

    #[test]
    fn mkv_chapters_are_found_before_and_after_the_movie() {
        let expected = [chapter(0, "The start"), chapter(60_000, "Paris")];
        assert_eq!(chapters(Cursor::new(mkv(false))).unwrap(), expected);
        assert_eq!(chapters(Cursor::new(mkv(true))).unwrap(), expected);
    }

    #[test]
    fn mp4_lists_are_read() {
        let mut list = vec![1, 0, 0, 0, 0, 0, 0, 0, 2];
        for (start, name) in [(0_u64, "Début"), (90_000, "End")] {
            list.extend((start * 10_000).to_be_bytes());
            list.push(name.len() as u8);
            list.extend(name.as_bytes());
        }
        let moov = part(b"moov", &part(b"udta", &part(b"chpl", &list)));
        let file = [part(b"ftyp", b"isom"), part(b"mdat", &[1; 300]), moov].concat();
        assert_eq!(
            chapters(Cursor::new(file)).unwrap(),
            [chapter(0, "Début"), chapter(90_000, "End")]
        );
    }

    #[test]
    fn mp4_chapter_tracks_are_read() {
        let texts = [&[0, 3][..], b"One", &[0, 3], b"Two"].concat();
        let start = part(b"ftyp", b"M4V ");
        let place = start.len() as u32 + 8;
        let table = [
            part(b"stts", &words(&[0, 2, 1, 5_000, 1, 7_000])),
            part(b"stsz", &words(&[0, 0, 2, 5, 5])),
            part(b"stsc", &words(&[0, 1, 1, 2, 1])),
            part(b"stco", &words(&[0, 1, place])),
        ]
        .concat();
        let media = [
            part(b"mdhd", &words(&[0, 0, 0, 1000, 12_000])),
            part(b"minf", &part(b"stbl", &table)),
        ]
        .concat();
        let movie = [
            part(b"tkhd", &words(&[0, 0, 0, 1])),
            part(b"tref", &part(b"chap", &words(&[2]))),
        ]
        .concat();
        let text = [part(b"tkhd", &words(&[0, 0, 0, 2])), part(b"mdia", &media)].concat();
        let moov = part(
            b"moov",
            &[part(b"trak", &movie), part(b"trak", &text)].concat(),
        );
        let file = [start, part(b"mdat", &texts), moov].concat();
        assert_eq!(
            chapters(Cursor::new(file)).unwrap(),
            [chapter(0, "One"), chapter(5_000, "Two")]
        );
    }

    #[test]
    fn damaged_files_do_no_harm() {
        for whole in [mkv(false), mkv(true)] {
            for end in 8..whole.len() {
                let _ = chapters(Cursor::new(&whole[..end]));
            }
            for at in 0..whole.len() {
                let mut broken = whole.clone();
                broken[at] = 0xFF;
                let _ = chapters(Cursor::new(broken));
            }
        }
        assert!(chapters(Cursor::new([0; 64])).unwrap().is_empty());
    }
}
