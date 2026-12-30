//! How a guest with slow internet follows people who don't wait for them.

/// After loading, this long is watched before the next jump, even if it is behind the others.
const WATCHES_MS: i64 = 10_000;
/// Loading that begins this close to the others comes from a slow connection, not from a jump that has yet to happen.
const IN_STEP_MS: i64 = 1_500;
/// The others are this much further away than they were: they have jumped.
const THEY_JUMPED_MS: i64 = 3_000;

#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct Loose {
    loads: bool,
    watches_until: i64,
    behind: i64,
}

impl Loose {
    /// `behind` is how far the others are ahead of us.
    pub fn follow(&mut self, now: i64, buffering: bool, behind: i64) {
        if buffering {
            self.loads |= behind.abs() < IN_STEP_MS;
        } else if self.loads {
            self.loads = false;
            self.watches_until = now + WATCHES_MS;
            self.behind = behind;
        }
    }

    pub fn may_jump(&mut self, now: i64, behind: i64) -> bool {
        now >= self.watches_until || (behind - self.behind).abs() > THEY_JUMPED_MS
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_guest_who_joins_late_jumps_at_once() {
        let mut guest = Loose::default();
        guest.follow(1_000, true, 2_400_000);
        guest.follow(2_000, false, 2_401_000);
        assert!(guest.may_jump(2_000, 2_401_000));
    }

    #[test]
    fn a_slow_guest_watches_a_while_before_catching_up() {
        let mut guest = Loose::default();
        guest.follow(1_000, true, 100);
        guest.follow(7_000, true, 6_100);
        guest.follow(8_000, false, 7_100);
        assert!(!guest.may_jump(8_000, 7_100));
        assert!(!guest.may_jump(17_900, 6_700));
        assert!(guest.may_jump(18_000, 6_700));
    }

    #[test]
    fn a_jump_of_the_others_is_followed_also_then() {
        let mut guest = Loose::default();
        guest.follow(1_000, true, 0);
        guest.follow(3_000, false, 2_000);
        assert!(guest.may_jump(4_000, 602_000));
        assert!(guest.may_jump(4_000, -300_000));
    }
}
