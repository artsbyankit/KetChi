//! Which picture quality a video call should use.

/// From the least a call should look like to the best.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Quality {
    /// The short side of the picture.
    pub height: i32,
    pub fps: i32,
    /// What the connection must carry for this to look good, in kbit/s.
    pub needs: i32,
    /// The most to send. More than `needs`, so the connection can show it has room for the next one.
    pub most: i32,
}

pub const QUALITIES: [Quality; 4] = [
    Quality {
        height: 720,
        fps: 30,
        needs: 1_200,
        most: 3_000,
    },
    Quality {
        height: 720,
        fps: 60,
        needs: 2_200,
        most: 4_200,
    },
    Quality {
        height: 1080,
        fps: 30,
        needs: 3_200,
        most: 6_200,
    },
    Quality {
        height: 1080,
        fps: 60,
        needs: 5_000,
        most: 8_000,
    },
];

/// Checks in a row that must be good before going up. The app checks every two seconds.
const PATIENCE: u32 = 4;
/// And after the phone itself couldn't keep up, so the picture doesn't go back and forth.
const PATIENCE_AFTER_STRAIN: u32 = 30;

/// Goes down at once and up slowly. Below the first quality the video library shrinks the picture
/// by itself, so it never freezes.
#[derive(Debug, Default)]
pub struct QualityChooser {
    step: usize,
    good_checks: u32,
    strained: bool,
}

impl QualityChooser {
    /// `available` is what the connection can carry in kbit/s. `strained` means the phone is too
    /// slow or too warm for the current quality.
    pub fn check(&mut self, available: i32, strained: bool) -> usize {
        // The sound and the streamed movie need some of it too.
        let usable = available * 9 / 10;
        if strained && self.step > 0 {
            self.step -= 1;
            self.good_checks = 0;
            self.strained = true;
            return self.step;
        }
        while self.step > 0 && usable < QUALITIES[self.step].needs * 85 / 100 {
            self.step -= 1;
            self.good_checks = 0;
        }
        let better = QUALITIES.get(self.step + 1);
        if strained || better.is_none_or(|better| usable < better.needs) {
            self.good_checks = 0;
            return self.step;
        }
        self.good_checks += 1;
        let patience = if self.strained {
            PATIENCE_AFTER_STRAIN
        } else {
            PATIENCE
        };
        if self.good_checks >= patience {
            self.step += 1;
            self.good_checks = 0;
            self.strained = false;
        }
        self.step
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn after(chooser: &mut QualityChooser, checks: u32, available: i32) -> usize {
        (0..checks).fold(0, |_, _| chooser.check(available, false))
    }

    #[test]
    fn climbs_one_step_at_a_time_on_a_fast_connection() {
        let mut chooser = QualityChooser::default();
        assert_eq!(after(&mut chooser, 3, 20_000), 0);
        assert_eq!(after(&mut chooser, 1, 20_000), 1);
        assert_eq!(after(&mut chooser, 4, 20_000), 2);
        assert_eq!(after(&mut chooser, 40, 20_000), 3);
    }

    #[test]
    fn every_quality_leaves_room_to_prove_the_next() {
        for pair in QUALITIES.windows(2) {
            assert!(pair[0].most * 9 / 10 >= pair[1].needs, "{pair:?}");
        }
    }

    #[test]
    fn drops_at_once_and_not_for_a_small_dip() {
        let mut chooser = QualityChooser::default();
        after(&mut chooser, 40, 20_000);
        assert_eq!(chooser.check(5_000, false), 3);
        assert_eq!(chooser.check(1_000, false), 0);
    }

    #[test]
    fn a_strained_phone_steps_down_and_waits_before_trying_again() {
        let mut chooser = QualityChooser::default();
        after(&mut chooser, 40, 20_000);
        assert_eq!(chooser.check(20_000, true), 2);
        assert_eq!(after(&mut chooser, 29, 20_000), 2);
        assert_eq!(after(&mut chooser, 1, 20_000), 3);
    }
}
