//! Days and times, as the two of them say them.

use jiff::civil::Weekday;
use jiff::{tz::TimeZone, Timestamp, ToSpan, ZonedDateTime};

const HOUR: i64 = 60 * 60_000;

pub fn now() -> i64 {
    Timestamp::now().as_millisecond()
}

fn at(ms: i64, zone: &TimeZone) -> Option<ZonedDateTime> {
    Some(Timestamp::from_millisecond(ms).ok()?.to_zoned_datetime(zone.clone()))
}

/// Over a few messages: "21:04", or "Sat 2 Jan, 21:04" on another day.
pub fn when(ms: i64) -> String {
    let zone = TimeZone::system();
    let (Some(then), Some(today)) = (at(ms, &zone), at(now(), &zone)) else { return String::new() };
    then.strftime(if then.date() == today.date() { "%H:%M" } else { "%a %-d %b, %H:%M" }).to_string()
}

/// "Sat 2 Jan, 21:00", and what the clock will say for the partner if that's different.
pub fn describe(ms: i64, partner: Option<&str>) -> String {
    let Some(here) = at(ms, &TimeZone::system()) else { return String::new() };
    let mut words = here.strftime("%a %-d %b, %H:%M").to_string();
    let there = partner.and_then(|name| TimeZone::get(name).ok()).and_then(|zone| at(ms, &zone));
    if let Some(there) = there.filter(|there| there.offset() != here.offset()) {
        let format = if there.date() == here.date() { "%H:%M" } else { "%a %H:%M" };
        words += &format!("\n{} for your bunny", there.strftime(format));
    }
    words
}

/// "In 3 days", or that it is time.
pub fn countdown(ms: i64) -> String {
    let left = ms - now();
    let many = |count: i64, one: &str| if count == 1 { format!("In 1 {one}") } else { format!("In {count} {one}s") };
    match left {
        ..60_000 => "It's movie time, bunnies!".into(),
        _ if left < HOUR => many(left / 60_000, "minute"),
        _ if left < 24 * HOUR => many(left / HOUR, "hour"),
        _ => many(left / (24 * HOUR), "day"),
    }
}

/// Nine in the evening, on the days people usually pick.
pub fn suggestions() -> Vec<(String, i64)> {
    let Some(today) = at(now(), &TimeZone::system()) else { return Vec::new() };
    let nine = |day: &ZonedDateTime| day.with().hour(21).minute(0).second(0).subsec_nanosecond(0).build().ok();
    let mut days = Vec::new();
    if let Some(evening) = nine(&today).filter(|evening| *evening > today) {
        days.push(("Tonight".into(), evening.timestamp().as_millisecond()));
    }
    let mut day = today;
    for index in 1..=8 {
        let Some(next) = day.checked_add(1.day()).ok() else { break };
        day = next;
        if index == 1 || day.weekday() == Weekday::Saturday {
            let name = if index == 1 { "Tomorrow".into() } else { "Saturday".into() };
            days.extend(nine(&day).map(|evening| (name, evening.timestamp().as_millisecond())));
        }
        if index > 1 && day.weekday() == Weekday::Saturday {
            break;
        }
    }
    days
}

/// The same time some days, hours or minutes later or earlier, also when the clocks change in between.
pub fn moved(ms: i64, days: i64, minutes: i64) -> i64 {
    let moved = at(ms, &TimeZone::system()).and_then(|at| at.checked_add(days.days().minutes(minutes)).ok());
    moved.map_or(ms, |moved| moved.timestamp().as_millisecond())
}

/// When the movie will be over: "Ends at 23:10".
pub fn ends_at(left: i64) -> String {
    at(now() + left, &TimeZone::system()).map(|end| end.strftime("Ends at %H:%M").to_string()).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates_read_well() {
        assert_eq!(countdown(now() + 3 * 24 * HOUR + 60_000), "In 3 days");
        assert_eq!(countdown(now() + HOUR + 60_000), "In 1 hour");
        assert_eq!(countdown(now()), "It's movie time, bunnies!");
        let days = suggestions();
        assert!(days.len() >= 2 && days.windows(2).all(|two| two[0].1 < two[1].1));
        let there = describe(1_800_000_000_000, Some("Asia/Kathmandu"));
        assert!(there.ends_with("for your bunny") || TimeZone::system().iana_name() == Some("Asia/Kathmandu"), "{there}");
        assert!(!describe(1_800_000_000_000, Some("Nowhere/Land")).contains("bunny"));
    }
}
