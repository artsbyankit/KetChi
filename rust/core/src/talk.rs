//! Whether somebody speaks in a call, so the movie can get quieter.

/// Anything quieter is no voice. Measured on a phone lying in a room, where even a low voice in the call reaches this.
const LEAST: f64 = 0.06;
/// A voice goes on, a cough or a bang in the movie doesn't: so many of the last eight checks have to be loud.
const SURE: u32 = 5;
/// Checks without a voice before the movie comes back, so it stays quiet between two sentences.
const PAUSE: u32 = 8;

/// The last eight checks, one bit each.
#[derive(Debug, Default)]
struct Voice(u8);

impl Voice {
    /// Whoever is already talking needs only one loud check to go on after a pause.
    fn speaks(&mut self, level: f64, already: bool) -> bool {
        let loud = level > LEAST;
        self.0 = self.0 << 1 | u8::from(loud);
        loud && (already || self.0.count_ones() >= SURE)
    }
}

/// Asked about seven times a second with how loud both are, from 0 to 1.
#[derive(Debug, Default)]
pub struct Talk {
    ours: Voice,
    theirs: Voice,
    stays: u32,
}

impl Talk {
    pub fn hear(&mut self, ours: f64, theirs: f64) -> bool {
        // Both have to listen every time.
        let already = self.stays > 0;
        if self.ours.speaks(ours, already) | self.theirs.speaks(theirs, already) {
            self.stays = PAUSE;
        } else {
            self.stays = self.stays.saturating_sub(1);
        }
        self.stays > 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn count(talk: &mut Talk, checks: usize, ours: f64, theirs: f64) -> usize {
        (0..checks).filter(|_| talk.hear(ours, theirs)).count()
    }

    #[test]
    fn either_voice_counts() {
        assert_eq!(count(&mut Talk::default(), 20, 0.3, 0.0), 16);
        assert_eq!(count(&mut Talk::default(), 20, 0.0, 0.3), 16);
    }

    #[test]
    fn a_cough_or_a_bang_does_not() {
        let mut talk = Talk::default();
        for _ in 0..10 {
            assert_eq!(count(&mut talk, 3, 0.9, 0.0), 0);
            assert_eq!(count(&mut talk, 5, 0.0, 0.0), 0);
        }
    }

    #[test]
    fn two_noises_are_not_added_up() {
        let mut talk = Talk::default();
        assert_eq!(count(&mut talk, 4, 0.3, 0.0), 0);
        assert_eq!(count(&mut talk, 4, 0.0, 0.3), 0);
    }

    #[test]
    fn stays_between_words_and_ends_after_them() {
        let mut talk = Talk::default();
        count(&mut talk, 8, 0.3, 0.0);
        for _ in 0..200 {
            assert_eq!(count(&mut talk, 4, 0.0, 0.0), 4);
            assert_eq!(count(&mut talk, 6, 0.3, 0.0), 6);
        }
        assert_eq!(count(&mut talk, 20, 0.0, 0.0), PAUSE as usize - 1);
    }

    #[test]
    fn silence_and_nonsense_are_no_voice() {
        assert_eq!(count(&mut Talk::default(), 50, f64::NAN, 0.0), 0);
    }
}
