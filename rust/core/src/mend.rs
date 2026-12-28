//! Finds the damaged places of an MKV or WebM file, so a player can step over them. The file itself stays as it is: a
//! player only has to read [`Gap::patch`] instead of the first bytes of each gap, and sees an empty element there.
//!
//! The table of contents is usually at the end, so a download that broke off doesn't have it, and without it a player can't
//! jump. Then the last "gap" is a new table that a player finds right behind the end of the file.
//!
//! MP4 files need none of this. Their table of contents is in one place, and a player only stumbles over single pictures.

use std::io::{self, Read, Seek, SeekFrom};

use serde::{Deserialize, Serialize};

/// Something between `at` and `end` can't be read.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Gap {
    pub at: u64,
    pub end: u64,
    /// The start of an empty element that is as long as the gap. For a new table of contents, the table itself, and for the
    /// place that points to it, what has to be there instead.
    pub patch: Vec<u8>,
    /// Where the movie stops before the gap, in milliseconds. -1 if no part of the movie is missing.
    pub from: i64,
    /// Where it goes on. `None` if nothing comes any more.
    pub to: Option<i64>,
}

const HEADER: u64 = 0x1A45_DFA3;
const SEGMENT: u64 = 0x1853_8067;
const INFO: u64 = 0x1549_A966;
const TIME_SCALE: u64 = 0x002A_D7B1;
const CLUSTER: u64 = 0x1F43_B675;
const SEEK_HEAD: u64 = 0x114D_9B74;
const CUES: u64 = 0x1C53_BB6B;
const CUE_POINT: u64 = 0xBB;
const CLUSTER_START: [u8; 4] = [0x1F, 0x43, 0xB6, 0x75];
const TIME: u64 = 0xE7;
const VOID: u8 = 0xEC;
/// Seek head, info, tracks, chapters, attachments, tags, cues, cluster, void and checksum.
const IN_SEGMENT: [u64; 10] = [
    SEEK_HEAD,
    INFO,
    0x1654_AE6B,
    0x1043_A770,
    0x1941_A469,
    0x1254_C367,
    CUES,
    CLUSTER,
    VOID as u64,
    0xBF,
];
/// Time, simple block, block group, size of the one before, position, silent tracks, encrypted block, void and checksum.
const IN_CLUSTER: [u64; 9] = [
    TIME,
    0xA3,
    0xA0,
    0xAB,
    0xA7,
    0x5854,
    0xAF,
    VOID as u64,
    0xBF,
];
/// More damage than this isn't worth watching.
const MAX_GAPS: usize = 2_000;
/// How long a list of places with a single one in it is.
const POINTER_BYTES: u64 = 26;
/// A new table has a place for every second, in nanoseconds.
const CUE_EVERY: i64 = 1_000_000_000;
const PIECE: usize = 256 * 1024;
const LOOK_EVERY: u64 = 2 * 1024 * 1024;

struct Element {
    id: u64,
    /// Where its content begins and ends.
    start: u64,
    end: u64,
}

struct Reader<F> {
    file: F,
    length: u64,
    /// Skips places that were never written. Returns where there is something again.
    next_data: fn(&F, u64) -> u64,
}

impl<F: Read + Seek> Reader<F> {
    fn read(&mut self, at: u64, into: &mut [u8]) -> io::Result<usize> {
        self.file.seek(SeekFrom::Start(at))?;
        let mut done = 0;
        while done < into.len() {
            match self.file.read(&mut into[done..])? {
                0 => break,
                count => done += count,
            }
        }
        Ok(done)
    }

    /// `None` when there is no sensible element, or it doesn't fit before `limit`.
    fn element(&mut self, at: u64, limit: u64) -> io::Result<Option<Element>> {
        let mut bytes = [0; 12];
        let count = self.read(at, &mut bytes)?;
        let bytes = &bytes[..count];
        let Some((id, id_size)) = number(bytes, 4, true) else {
            return Ok(None);
        };
        let Some((size, size_size)) = number(&bytes[id_size..], 8, false) else {
            return Ok(None);
        };
        let start = at + (id_size + size_size) as u64;
        // All ones: whoever made the file didn't know the size yet, as in a live recording.
        let unknown = size == (1 << (7 * size_size)) - 1;
        let end = if unknown {
            limit
        } else {
            start.saturating_add(size)
        };
        Ok((end <= limit).then_some(Element { id, start, end }))
    }

    fn unsigned(&mut self, element: &Element) -> io::Result<i64> {
        let mut bytes = [0; 8];
        let size = (element.end - element.start).min(8) as usize;
        let count = self.read(element.start, &mut bytes[..size])?;
        Ok(bytes[..count]
            .iter()
            .fold(0, |sum, byte| sum << 8 | i64::from(*byte)))
    }

    /// The next place from `at` where a cluster begins, and its time.
    fn next_cluster(&mut self, mut at: u64) -> io::Result<Option<(u64, i64)>> {
        let mut piece = vec![0; PIECE];
        while at < self.length {
            at = (self.next_data)(&self.file, at).max(at);
            let count = self.read(at, &mut piece)?;
            if count < CLUSTER_START.len() {
                break;
            }
            if piece[..count].iter().all(|byte| *byte == 0) {
                at = self.after_nothing(at + count as u64)?;
                continue;
            }
            let mut from = 0;
            while let Some(found) = find(&piece[from..count], &CLUSTER_START) {
                let place = at + (from + found) as u64;
                if let Some(time) = self.cluster_time(place)? {
                    return Ok(Some((place, time)));
                }
                from += found + 1;
            }
            // The four bytes may lie across two pieces.
            at += (count - (CLUSTER_START.len() - 1)) as u64;
        }
        Ok(None)
    }

    /// A download that stopped can have gigabytes of nothing in it. A look now and then is enough to get through quickly,
    /// and small islands in between aren't worth stopping for.
    fn after_nothing(&mut self, from: u64) -> io::Result<u64> {
        let mut at = from;
        let mut look = [0; 4096];
        while at < self.length {
            let count = self.read(at, &mut look)?;
            if look[..count].iter().any(|byte| *byte != 0) {
                // Something begins between the last look and here.
                return Ok(at.saturating_sub(LOOK_EVERY).max(from));
            }
            at += LOOK_EVERY;
        }
        // The end is looked at closely.
        Ok(self.length.saturating_sub(LOOK_EVERY).max(from))
    }

    /// Those four bytes can also turn up inside a picture, so what follows has to make sense too.
    fn cluster_time(&mut self, at: u64) -> io::Result<Option<i64>> {
        let Some(cluster) = self.element(at, self.length)? else {
            return Ok(None);
        };
        let mut at = cluster.start;
        for _ in 0..4 {
            let Some(child) = self.element(at, cluster.end)? else {
                return Ok(None);
            };
            if child.id == TIME {
                return self.unsigned(&child).map(Some);
            }
            if !IN_CLUSTER.contains(&child.id) {
                return Ok(None);
            }
            at = child.end;
        }
        Ok(None)
    }
}

fn find(bytes: &[u8], what: &[u8]) -> Option<usize> {
    let first = what[0];
    let mut from = 0;
    while let Some(at) = bytes[from..].iter().position(|byte| *byte == first) {
        if bytes[from + at..].starts_with(what) {
            return Some(from + at);
        }
        from += at + 1;
    }
    None
}

/// The first byte says how many follow. An id keeps that mark, a size doesn't.
fn number(bytes: &[u8], longest: usize, keep_mark: bool) -> Option<(u64, usize)> {
    let first = *bytes.first()?;
    let size = first.leading_zeros() as usize + 1;
    if size > longest || bytes.len() < size {
        return None;
    }
    let start = if keep_mark {
        u64::from(first)
    } else {
        u64::from(first) & ((1 << (8 - size)) - 1)
    };
    Some((
        bytes[1..size]
            .iter()
            .fold(start, |sum, byte| sum << 8 | u64::from(*byte)),
        size,
    ))
}

/// The start of an empty element that is `size` bytes long in all. There is none with a single byte.
fn void(size: u64) -> Option<Vec<u8>> {
    match size {
        0 | 1 => None,
        2..=100 => Some(vec![VOID, 0x80 | (size - 2) as u8]),
        _ => {
            let mut bytes = vec![VOID, 0x01];
            bytes.extend_from_slice(&(size - 9).to_be_bytes()[1..]);
            Some(bytes)
        }
    }
}

/// The damaged places in order, or nothing if the file is fine or isn't an MKV or WebM file. This reads the start of every
/// block, so do it only when a player has given up, and away from the screen's thread.
pub fn gaps<F: Read + Seek>(mut file: F, next_data: fn(&F, u64) -> u64) -> io::Result<Vec<Gap>> {
    let length = file.seek(SeekFrom::End(0))?;
    let mut file = Reader {
        file,
        length,
        next_data,
    };
    let mut gaps: Vec<Gap> = Vec::new();
    let Some(header) = file.element(0, length)?.filter(|first| first.id == HEADER) else {
        return Ok(gaps);
    };
    // A file that was cut off is shorter than its segment says, so only the start counts.
    let mut bytes = [0; 12];
    let count = file.read(header.end, &mut bytes)?;
    let Some((SEGMENT, id_size)) = number(&bytes[..count], 4, true) else {
        return Ok(gaps);
    };
    let Some((_, size_size)) = number(&bytes[id_size..count], 8, false) else {
        return Ok(gaps);
    };

    let segment = header.end + (id_size + size_size) as u64;
    let mut at = segment;
    let mut scale = 1_000_000;
    let mut last = 0;
    let mut pointer = None;
    let mut has_table = false;
    // The time and place of clusters, for a new table.
    let mut cues: Vec<(i64, u64)> = Vec::new();
    while at < length && gaps.len() < MAX_GAPS {
        let good = file
            .element(at, length)?
            .filter(|element| IN_SEGMENT.contains(&element.id));
        let broken = match &good {
            None => Some(at),
            Some(element) if element.id == CLUSTER => {
                let (broken, time) = broken_in(&mut file, element)?;
                last = time.unwrap_or(last);
                if let Some(time) = time {
                    if cues.last().is_none_or(|(before, _)| {
                        (time - before).saturating_mul(scale) >= CUE_EVERY
                    }) {
                        cues.push((time, at - segment));
                    }
                }
                broken
            }
            Some(element) => {
                if element.id == INFO {
                    scale = time_scale(&mut file, element)?.unwrap_or(scale);
                }
                // The pointer to the table of contents is here, or there is empty room for one.
                let size = element.end - at;
                if (element.id == SEEK_HEAD || element.id == u64::from(VOID) && pointer.is_none())
                    && cues.is_empty()
                    && size >= POINTER_BYTES
                {
                    pointer = Some((at, element.end));
                }
                if element.id == CUES {
                    if is_table(&mut file, element)? {
                        has_table = true;
                    } else if let Some(patch) = void(size) {
                        gaps.push(Gap {
                            at,
                            end: element.end,
                            patch,
                            from: -1,
                            to: Some(-1),
                        });
                    }
                }
                None
            }
        };
        let Some(broken) = broken else {
            at = good.map_or(length, |element| element.end);
            continue;
        };
        let mut next = file.next_cluster(broken + 1)?;
        // An empty element can't be one byte long.
        if next.is_some_and(|(place, _)| place - broken < 2) {
            next = file.next_cluster(broken + 2)?;
        }
        let end = next.map_or(length, |(place, _)| place);
        let milliseconds = |time: i64| time.saturating_mul(scale) / 1_000_000;
        // A damaged cluster still ends where it said, so its empty part must not reach beyond that.
        let inside = good
            .map(|cluster| cluster.end)
            .filter(|inside| *inside < end && inside - broken >= 2 && end - inside >= 2);
        for (at, end) in match inside {
            Some(inside) => vec![(broken, inside), (inside, end)],
            None => vec![(broken, end)],
        } {
            if let Some(patch) = void(end - at) {
                gaps.push(Gap {
                    at,
                    end,
                    patch,
                    from: milliseconds(last),
                    to: next.map(|(_, time)| milliseconds(time)),
                });
            }
        }
        at = end;
    }
    if let (false, false, false, Some((at, end))) =
        (has_table, gaps.is_empty(), cues.is_empty(), pointer)
    {
        gaps.push(Gap {
            at,
            end,
            patch: pointer_to(length - segment, end - at),
            from: -1,
            to: Some(-1),
        });
        let patch = table(&cues);
        gaps.push(Gap {
            at: length,
            end: length + patch.len() as u64,
            patch,
            from: -1,
            to: Some(-1),
        });
    }
    Ok(gaps)
}

/// A list of places that only names the table of contents, and fills `size` bytes.
fn pointer_to(place: u64, size: u64) -> Vec<u8> {
    let rest = size - POINTER_BYTES;
    let mut bytes = vec![0x11, 0x4D, 0x9B, 0x74];
    // An empty element can't fill a single byte, but the length can take one more.
    bytes.extend_from_slice(if rest == 1 { &[0x40, 0x15] } else { &[0x95] });
    bytes.extend_from_slice(&[0x4D, 0xBB, 0x92]);
    bytes.extend_from_slice(&[0x53, 0xAB, 0x84, 0x1C, 0x53, 0xBB, 0x6B]);
    bytes.extend_from_slice(&[0x53, 0xAC, 0x88]);
    bytes.extend_from_slice(&place.to_be_bytes());
    bytes.extend(void(rest).unwrap_or_default());
    bytes
}

fn table(cues: &[(i64, u64)]) -> Vec<u8> {
    let mut bytes = vec![0x1C, 0x53, 0xBB, 0x6B, 0x01];
    bytes.extend_from_slice(&(cues.len() as u64 * 27).to_be_bytes()[1..]);
    for (time, place) in cues {
        bytes.extend_from_slice(&[0xBB, 0x99, 0xB3, 0x88]);
        bytes.extend_from_slice(&time.to_be_bytes());
        bytes.extend_from_slice(&[0xB7, 0x8D, 0xF7, 0x81, 0x01, 0xF1, 0x88]);
        bytes.extend_from_slice(&place.to_be_bytes());
    }
    bytes
}

/// Whether the table of contents arrived in one piece.
fn is_table<F: Read + Seek>(file: &mut Reader<F>, table: &Element) -> io::Result<bool> {
    let mut at = table.start;
    while at < table.end {
        match file.element(at, table.end)? {
            Some(point) if [CUE_POINT, u64::from(VOID), 0xBF].contains(&point.id) => at = point.end,
            _ => return Ok(false),
        }
    }
    Ok(true)
}

/// Where a cluster stops making sense, and its time.
fn broken_in<F: Read + Seek>(
    file: &mut Reader<F>,
    cluster: &Element,
) -> io::Result<(Option<u64>, Option<i64>)> {
    let mut at = cluster.start;
    let mut time = None;
    while at < cluster.end {
        let child = file.element(at, cluster.end)?;
        let Some(child) = child.filter(|child| IN_CLUSTER.contains(&child.id)) else {
            // One of unknown size simply ends where the next thing begins.
            let next = file.element(at, file.length)?;
            let over = cluster.end == file.length
                && next.is_some_and(|next| next.id != VOID as u64 && IN_SEGMENT.contains(&next.id));
            return Ok(((!over).then_some(at), time));
        };
        if child.id == TIME {
            time = Some(file.unsigned(&child)?);
        }
        at = child.end;
    }
    Ok((None, time))
}

fn time_scale<F: Read + Seek>(file: &mut Reader<F>, info: &Element) -> io::Result<Option<i64>> {
    let mut at = info.start;
    while at < info.end {
        let Some(child) = file.element(at, info.end)? else {
            break;
        };
        if child.id == TIME_SCALE {
            return file
                .unsigned(&child)
                .map(|scale| Some(scale).filter(|scale| *scale > 0));
        }
        at = child.end;
    }
    Ok(None)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn element(id: &[u8], content: &[u8]) -> Vec<u8> {
        let mut bytes = id.to_vec();
        bytes.push(0x10 | (content.len() >> 24) as u8);
        bytes.extend_from_slice(&(content.len() as u32).to_be_bytes()[1..]);
        bytes.extend_from_slice(content);
        bytes
    }

    /// Ten clusters of a second each, with twenty blocks of 500 bytes. Returns where each cluster begins as well.
    fn movie() -> (Vec<u8>, Vec<usize>) {
        let mut inside = element(
            &[0x15, 0x49, 0xA9, 0x66],
            &element(&[0x2A, 0xD7, 0xB1], &[0x0F, 0x42, 0x40]),
        );
        let mut places = Vec::new();
        for second in 0..10u16 {
            let mut blocks = element(&[0xE7], &(second * 1_000).to_be_bytes());
            for block in 0..20u8 {
                blocks.extend(element(&[0xA3], &[0x81 ^ block; 500]));
            }
            places.push(inside.len());
            inside.extend(element(&CLUSTER_START, &blocks));
        }
        let mut file = element(&[0x1A, 0x45, 0xDF, 0xA3], &[0x42, 0x86, 0x81, 0x01]);
        let start = file.len() + 8;
        file.extend(element(&[0x18, 0x53, 0x80, 0x67], &inside));
        (file, places.iter().map(|place| place + start).collect())
    }

    fn look(file: &[u8]) -> Vec<Gap> {
        gaps(Cursor::new(file), |_, at| at).unwrap()
    }

    /// With the patches, everything has to make sense from start to end.
    fn mended(file: &[u8]) -> Vec<u8> {
        let mut file = file.to_vec();
        for gap in look(&file) {
            let end = gap.at as usize + gap.patch.len();
            file.resize(file.len().max(end), 0);
            file[gap.at as usize..end].copy_from_slice(&gap.patch);
        }
        file
    }

    #[test]
    fn a_good_file_has_no_gaps() {
        assert_eq!(look(&movie().0), []);
    }

    #[test]
    fn steps_over_a_hole_to_the_next_good_second() {
        let (mut file, places) = movie();
        file[places[3] + 2_000..places[5] + 100].fill(0);
        let found = look(&file);
        assert_eq!(found.first().unwrap().from, 3_000);
        assert_eq!(found.last().unwrap().to, Some(6_000));
        assert_eq!(found.last().unwrap().end, places[6] as u64);
        assert_eq!(look(&mended(&file)), []);
    }

    /// Where the table says that each time is.
    fn read_table(file: &[u8], segment: u64) -> Vec<(i64, u64)> {
        let mut file = Reader {
            file: Cursor::new(file),
            length: file.len() as u64,
            next_data: |_, at| at,
        };
        let head = file.element(segment, file.length).unwrap().unwrap();
        assert_eq!(head.id, SEEK_HEAD);
        let mut place = [0; 8];
        file.read(head.start + 13, &mut place).unwrap();
        let table = file.element(segment + u64::from_be_bytes(place), file.length);
        let table = table.unwrap().unwrap();
        assert_eq!((table.id, table.end), (CUES, file.length));
        let mut cues = Vec::new();
        let mut at = table.start;
        while at < table.end {
            let point = file.element(at, table.end).unwrap().unwrap();
            let time = file.element(point.start, point.end).unwrap().unwrap();
            let track = file.element(time.end, point.end).unwrap().unwrap();
            let number = file.element(track.start, track.end).unwrap().unwrap();
            let place = file.element(number.end, track.end).unwrap().unwrap();
            assert_eq!(
                (point.id, time.id, track.id, place.id),
                (0xBB, 0xB3, 0xB7, 0xF1)
            );
            cues.push((
                file.unsigned(&time).unwrap(),
                file.unsigned(&place).unwrap() as u64,
            ));
            at = point.end;
        }
        cues
    }

    #[test]
    fn writes_a_table_of_contents_that_never_arrived() {
        // Whatever room the old list of places leaves.
        for more in 0..130 {
            let (file, places) = movie();
            let header = 12;
            let list = element(&[0x11, 0x4D, 0x9B, 0x74], &vec![0; 18 + more]);
            let mut inside = list.clone();
            inside.extend_from_slice(&file[header + 8..]);
            let segment = element(&[0x18, 0x53, 0x80, 0x67], &inside);
            let whole = [&file[..header], &segment].concat();
            assert_eq!(look(&whole), []); // plays from start to end, as before

            let cut = &whole[..places[7] + list.len() + 1_234];
            let good = mended(cut);
            assert_eq!(look(&good), []);
            let start = (header + 8) as u64;
            let expected: Vec<_> = (0..7) // the last one was cut in half
                .map(|at| (at as i64 * 1_000, (places[at] + list.len()) as u64 - start))
                .collect();
            assert_eq!(read_table(&good, start), expected);
        }
    }

    #[test]
    fn replaces_a_damaged_table_of_contents() {
        let (file, _) = movie();
        let list = element(&[0x11, 0x4D, 0x9B, 0x74], &[0; 60]);
        let mut whole = [&file[..20], &list, &file[20..]].concat();
        let table_at = whole.len();
        whole.extend(table(&[(0, 0), (1_000, 5), (2_000, 9)]));
        assert_eq!(look(&whole), []);
        whole[table_at + 30..].fill(0);
        let good = mended(&whole);
        assert_eq!(look(&good), []);
        assert_eq!(read_table(&good, 20).len(), 10);
    }

    /// Whatever its length, the next cluster after a long emptiness is found, and without reading all of it.
    #[test]
    fn gets_through_long_emptiness() {
        for extra in [0, 1, 700_001, 2_097_152, 9_000_003] {
            let (file, places) = movie();
            let mut long = file[..places[4] + 300].to_vec();
            long.resize(long.len() + 5_000_000 + extra, 0);
            let next = long.len() as u64;
            long.extend_from_slice(&file[places[7]..]);
            let found = look(&long);
            assert_eq!(found.last().unwrap().end, next);
            assert_eq!(found.last().unwrap().to, Some(7_000));
        }
    }

    #[test]
    fn a_lost_ending_is_told() {
        let (mut file, places) = movie();
        file[places[2]..].fill(0);
        let found = look(&file);
        assert_eq!((found[0].from, found[0].to), (1_000, None));
        assert_eq!(look(&mended(&file)), []);
    }

    #[test]
    fn a_file_that_was_cut_off_plays_until_there() {
        let (file, places) = movie();
        let file = &file[..places[7] + 1_234];
        assert_eq!(look(file).last().unwrap().to, None);
        assert_eq!(look(&mended(file)), []);
    }

    #[test]
    fn random_damage_never_confuses_it() {
        let (good, _) = movie();
        let mut seed = 7u64;
        let mut random = |below: usize| {
            seed = seed
                .wrapping_mul(6_364_136_223_846_793_005)
                .wrapping_add(1_442_695_040_888_963_407);
            (seed >> 33) as usize % below
        };
        for _ in 0..2_000 {
            let mut file = good.clone();
            for _ in 0..1 + random(4) {
                let at = 60 + random(file.len() - 60);
                let size = (1 + random(3_000)).min(file.len() - at);
                let noise = random(2) == 0;
                file[at..at + size]
                    .iter_mut()
                    .for_each(|byte| *byte = if noise { random(256) as u8 } else { 0 });
            }
            let mended = mended(&file);
            assert_eq!(mended.len(), file.len());
            assert_eq!(look(&mended), []);
        }
    }

    #[test]
    fn other_files_are_left_alone() {
        assert_eq!(look(b"\0\0\0\x18ftypmp42 and so on"), []);
        assert_eq!(look(b""), []);
    }
}
