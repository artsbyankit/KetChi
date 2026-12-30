//! What the two of them do on the movie: hearts and other small feelings, holding hands, and drawing. The numbers are those of
//! ReactionsView.kt, HandsView.kt and DrawView.kt, so it looks and feels the same on both sides.

use std::time::{Duration, Instant};

use eframe::egui::{self, pos2, vec2, Align2, Color32, Pos2, Rect, Stroke, Ui, Vec2};
use ketchi_desktop::extras::Live;

use crate::art::Art;
use crate::look::{self, BLUE, HEART, ON_PASTEL, PINK, WHITE};

/// Name for the partner, its sign, and what is called out. Without a sign it is a drawing of ours.
pub const REACTIONS: [(&str, &str, &str); 7] = [
    ("LOVE", "", "Love you, bunny"),
    ("HAPPY", "😄", "Happy hops!"),
    ("FUNNY", "😂", "Haha!"),
    ("COOL", "😎", "Nice!"),
    ("SAD", "😢", "Aww…"),
    ("SCARY", "👻", "Boo!"),
    ("BUBBLES", "", ""),
];

const PIECE: f32 = 2.4;
const CALLOUT: f32 = 2.2;
const MOST_PIECES: usize = 60;

struct Piece {
    what: usize,
    x: f32,
    size: f32,
    rise: f32,
    sway: f32,
    turn: f32,
    out: f32,
    starts: Instant,
}

#[derive(Default)]
struct Hand {
    on: bool,
    place: Pos2,
    /// Follows a little behind and so looks soft.
    shown: Pos2,
    light: f32,
}

struct Line {
    ours: bool,
    points: Vec<Pos2>,
    touched: Instant,
    done: bool,
}

pub struct Play {
    seed: u32,
    pieces: Vec<Piece>,
    called: Option<(usize, Instant)>,
    ours: Hand,
    theirs: Hand,
    heard: Instant,
    sent: Instant,
    met: Option<Instant>,
    drawn: Instant,
    lines: Vec<Line>,
    unsent: Vec<f32>,
}

fn fade(part: f32) -> f32 {
    (part / 0.15).min((1.0 - part) / 0.35).clamp(0.0, 1.0)
}

fn inside(place: Pos2, area: Rect) -> Pos2 {
    area.min + vec2(place.x * area.width(), place.y * area.height())
}

impl Play {
    pub fn new() -> Play {
        let now = Instant::now();
        Play {
            seed: 0x9E37_79B9,
            pieces: Vec::new(),
            called: None,
            ours: Hand::default(),
            theirs: Hand::default(),
            heard: now,
            sent: now,
            met: None,
            drawn: now,
            lines: Vec::new(),
            unsent: Vec::new(),
        }
    }

    pub fn clear(&mut self) {
        *self = Play { seed: self.seed, ..Play::new() };
    }

    /// From 0 to 1. Good enough for where a heart goes.
    fn chance(&mut self) -> f32 {
        self.seed ^= self.seed << 13;
        self.seed ^= self.seed >> 17;
        self.seed ^= self.seed << 5;
        (self.seed >> 8) as f32 / 16_777_216.0
    }

    /// Up from the middle of the bottom, and out to the far left and right like a fountain.
    pub fn react(&mut self, name: &str, theirs: bool) {
        let Some(what) = REACTIONS.iter().position(|(known, ..)| *known == name) else { return };
        if self.pieces.len() > MOST_PIECES {
            return; // someone is having a lot of fun
        }
        let bubbles = name == "BUBBLES";
        let now = Instant::now();
        for index in 0..if bubbles { 28 } else { 18 } {
            // Most go far, a few stay nearer, so it opens like a fan.
            let far = 1.0 - self.chance() * self.chance() * 0.75;
            let piece = Piece {
                what,
                x: (self.chance() - 0.5) * 24.0,
                size: if bubbles { 8.0 + self.chance() * 18.0 } else { 20.0 + self.chance() * 16.0 },
                rise: 0.5 + self.chance() * 0.5,
                sway: 4.0 + self.chance() * 8.0,
                turn: self.chance() * std::f32::consts::TAU,
                out: if index % 2 == 0 { -far } else { far },
                starts: now + Duration::from_millis(index * 45),
            };
            self.pieces.push(piece);
        }
        if theirs && !bubbles {
            self.called = Some((what, now));
        }
    }

    /// The partner did something.
    pub fn follow(&mut self, live: Live) {
        match live {
            Live::React(what) => self.react(&what, true),
            Live::Hand(x, y, on) => {
                if on && !self.theirs.on && self.theirs.light < 0.05 {
                    self.theirs.shown = pos2(x, y);
                }
                self.theirs.on = on;
                self.theirs.place = pos2(x, y);
                self.heard = Instant::now();
            }
            Live::Draw(points, ends) => self.add_line(false, &points, ends),
            Live::Count(_) | Live::Secret(_) => {}
        }
    }

    pub fn holds(&self) -> bool {
        self.ours.on
    }

    /// Our finger rests here, or moves here, or has let go. Returns what the partner should know.
    pub fn hold(&mut self, at: Option<Pos2>, area: Rect) -> Option<Live> {
        let Some(at) = at else {
            let was = std::mem::take(&mut self.ours.on);
            return was.then_some(Live::Hand(self.ours.place.x, self.ours.place.y, false));
        };
        let place = pos2((at.x - area.left()) / area.width(), (at.y - area.top()) / area.height()).clamp(Pos2::ZERO, pos2(1.0, 1.0));
        let every = if place != self.ours.place { 60 } else { 500 };
        let begins = !self.ours.on;
        if begins {
            self.ours.shown = place;
        }
        self.ours.on = true;
        self.ours.place = place;
        if !begins && self.sent.elapsed() < Duration::from_millis(every) {
            return None;
        }
        self.sent = Instant::now();
        Some(Live::Hand(place.x, place.y, true))
    }

    /// A new point of our line. Returns what the partner should know.
    pub fn draw(&mut self, at: Pos2, area: Rect, ends: bool) -> Option<Live> {
        let part = [(at.x - area.left()) / area.width(), (at.y - area.top()) / area.height()].map(|part| part.clamp(0.0, 1.0));
        self.add_line(true, &part, ends);
        self.unsent.extend(part);
        if !ends && self.sent.elapsed() < Duration::from_millis(60) {
            return None;
        }
        self.sent = Instant::now();
        Some(Live::Draw(std::mem::take(&mut self.unsent), ends))
    }

    fn add_line(&mut self, ours: bool, points: &[f32], ends: bool) {
        if !self.lines.iter().any(|line| line.ours == ours && !line.done) {
            self.lines.push(Line { ours, points: Vec::new(), touched: Instant::now(), done: false });
        }
        let Some(line) = self.lines.iter_mut().find(|line| line.ours == ours && !line.done) else { return };
        line.points.extend(points.chunks_exact(2).map(|point| pos2(point[0], point[1])));
        line.touched = Instant::now();
        line.done = ends;
        if self.lines.len() > MOST_PIECES {
            self.lines.remove(0);
        }
    }

    /// `picture` is where the movie is in the window.
    pub fn show(&mut self, ui: &Ui, art: &mut Art, area: Rect, picture: Rect) {
        self.show_lines(ui, picture);
        self.show_hands(ui, art, picture);
        self.show_pieces(ui, art, area);
        let hands = self.ours.on || self.theirs.on || self.ours.light > 0.02 || self.theirs.light > 0.02;
        if hands || !self.pieces.is_empty() || !self.lines.is_empty() || self.called.is_some() {
            ui.ctx().request_repaint();
        }
    }

    fn show_pieces(&mut self, ui: &Ui, art: &mut Art, area: Rect) {
        self.pieces.retain(|piece| piece.starts.elapsed().as_secs_f32() < PIECE);
        let painter = ui.painter_at(area);
        for piece in &self.pieces {
            let part = piece.starts.elapsed().as_secs_f32() / PIECE;
            if part <= 0.0 {
                continue;
            }
            let light = fade(part) * 0.92;
            let way = 1.0 - (1.0 - part) * (1.0 - part);
            let sway = (piece.turn + part * 5.0).sin() * piece.sway * (part * 4.0).min(1.0);
            let far = (area.width() / 2.0 - 28.0).max(0.0);
            let x = area.center().x + piece.x + piece.out * far * way + sway;
            let y = area.bottom() - 6.0 - piece.rise * area.height() * part * (0.45 + 0.55 * part);
            let at = pos2(x, y);
            match REACTIONS[piece.what] {
                ("LOVE", ..) => art.paint(ui, "heart", Rect::from_center_size(at, Vec2::splat(piece.size)), WHITE.gamma_multiply(light)),
                ("BUBBLES", ..) => {
                    let round = piece.size / 2.0;
                    painter.circle(at, round, BLUE.gamma_multiply(light * 0.24), Stroke::new(1.2, WHITE.gamma_multiply(light * 0.75)));
                    painter.circle_filled(at - Vec2::splat(round * 0.35), round * 0.16, WHITE.gamma_multiply(light * 0.75));
                }
                (_, sign, _) => {
                    painter.text(at, Align2::CENTER_CENTER, sign, look::font(piece.size, false), WHITE.gamma_multiply(light));
                }
            }
        }
        if let Some((what, at)) = self.called {
            let part = at.elapsed().as_secs_f32() / CALLOUT;
            if part >= 1.0 {
                self.called = None;
            } else {
                let fill = if what == 0 { HEART } else { PINK };
                let light = fade(part);
                let at = pos2(area.center().x, area.bottom() - 150.0);
                look::pill(ui, at, REACTIONS[what].2, 15.0, fill.gamma_multiply(light), ON_PASTEL.gamma_multiply(light), 400.0);
            }
        }
    }

    fn show_lines(&mut self, ui: &Ui, picture: Rect) {
        self.lines.retain(|line| !(line.done || !line.ours) || line.touched.elapsed().as_secs_f32() < 5.2);
        for line in &self.lines {
            let light = 1.0 - ((line.touched.elapsed().as_secs_f32() - 4.0) / 1.2).clamp(0.0, 1.0);
            let colour = if line.ours { HEART } else { PINK };
            let points: Vec<Pos2> = line.points.iter().map(|point| inside(*point, picture)).collect();
            for (wide, colour) in [(9.0, Color32::from_black_alpha((60.0 * light) as u8)), (5.0, colour.gamma_multiply(light))] {
                for end in [points.first(), points.last()].into_iter().flatten() {
                    ui.painter().circle_filled(*end, wide / 2.0, colour);
                }
                ui.painter().add(egui::Shape::line(points.clone(), Stroke::new(wide, colour)));
            }
        }
    }

    fn show_hands(&mut self, ui: &Ui, art: &mut Art, picture: Rect) {
        let passed = self.drawn.elapsed().as_secs_f32().min(0.05);
        self.drawn = Instant::now();
        if self.theirs.on && self.heard.elapsed() > Duration::from_millis(2_500) {
            self.theirs.on = false; // they went away
        }
        for hand in [&mut self.ours, &mut self.theirs] {
            hand.shown += (hand.place - hand.shown) * (1.0 - (-passed / 0.06).exp());
            hand.light += (f32::from(u8::from(hand.on)) - hand.light) * (1.0 - (-passed / 0.12).exp());
        }
        // The same sum on both sides, so they meet on both or on neither.
        let apart = vec2((self.ours.place.x - self.theirs.place.x) * 2.0, self.ours.place.y - self.theirs.place.y).length();
        let meets = self.ours.on && self.theirs.on && apart < if self.met.is_some() { 0.3 } else { 0.2 };
        self.met = meets.then(|| self.met.unwrap_or_else(Instant::now));

        let (ours, theirs) = (inside(self.ours.shown, picture), inside(self.theirs.shown, picture));
        for (at, colour, light) in [(ours, HEART, self.ours.light), (theirs, PINK, self.theirs.light)] {
            if light > 0.02 {
                look::glow(ui.painter(), at, 58.0, colour, light);
            }
        }
        let words = |at: Pos2, words: &str| {
            let above = if at.y - 72.0 > picture.top() + 24.0 { at.y - 72.0 } else { at.y + 84.0 };
            look::pill(ui, pos2(at.x, above), words, 15.0, Color32::from_black_alpha(0x80), WHITE, 360.0);
        };
        if let Some(met) = self.met {
            let since = met.elapsed().as_secs_f32();
            // lub-dub, and a pause
            let bump = |middle: f32| (-((since % 0.9 - middle) / 0.06).powi(2)).exp();
            let swell = bump(0.035) * 0.16 + bump(0.225) * 0.26;
            let side = 60.0 * (1.0 + swell) * (since / 0.25).min(1.0);
            art.paint(ui, "heart", Rect::from_center_size(ours + (theirs - ours) / 2.0, Vec2::splat(side)), WHITE);
        } else if self.theirs.on && !self.ours.on {
            words(theirs, "Press and hold here to hold hands");
        } else if self.ours.on && !self.theirs.on {
            words(ours, "Your bunny sees your finger");
        }
    }
}
