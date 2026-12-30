//! The movie and what lies on it, laid out like the phone's player.

use std::time::{Duration, Instant};

use eframe::egui::{self, pos2, vec2, Align, Align2, Color32, Key, Layout, Pos2, Rect, Sense, Stroke, Ui, Vec2, ViewportCommand};
use eframe::glow::{self, HasContext};
use ketchi_client::Status;
use ketchi_desktop::core::{Command, Remote, View};
use ketchi_desktop::extras::Live;
use ketchi_desktop::mpv::Picture;
use ketchi_desktop::planner::Known;
use ketchi_desktop::watch::Fit;
use ketchi_desktop::words::{clock, title_of};

use crate::art::Art;
use crate::look::{self, HEART, WHITE};
use crate::play::Play;
use crate::screen::{beat, place};
use crate::talk::{Talk, Wish};
use crate::dates;

const HIDE_AFTER: Duration = Duration::from_millis(3_000);
const COUNT_STEP: f32 = 0.85;
const BACK: i64 = 5_000;
const ON: i64 = 15_000;

/// Where mpv draws the movie, before egui puts it into the window.
struct Canvas {
    fbo: glow::Framebuffer,
    texture: glow::Texture,
    shown: egui::TextureId,
    size: [i32; 2],
}

/// A note for a later scene, while it is written.
struct Secret {
    words: String,
    at: i64,
}

pub struct Movie {
    /// Closed before the player ends.
    picture: Option<Picture>,
    canvas: Option<Canvas>,
    play: Play,
    moved: Instant,
    /// When 3, 2, 1 began, and whether it was us.
    count: Option<(Instant, bool)>,
    counted: bool,
    drawing: bool,
    pressed: Option<Instant>,
    secret: Option<Secret>,
    found: Option<String>,
    fit: Fit,
    heard: u64,
    heard_at: Option<Instant>,
    together: bool,
    celebrated: bool,
}

impl Movie {
    pub fn new(picture: Picture) -> Movie {
        Movie {
            picture: Some(picture),
            canvas: None,
            play: Play::new(),
            moved: Instant::now(),
            count: None,
            counted: false,
            drawing: false,
            pressed: None,
            secret: None,
            found: None,
            fit: Fit::Fit,
            heard: 0,
            heard_at: None,
            together: false,
            celebrated: false,
        }
    }

    /// Another visit, or none any more.
    pub fn begin(&mut self) {
        self.play.clear();
        self.moved = Instant::now(); // show the buttons first
        (self.count, self.counted, self.drawing, self.secret, self.found) = (None, false, false, None, None);
        (self.together, self.celebrated) = (false, false);
    }

    /// Returns whether the viewer wants to choose a file with subtitles.
    #[allow(clippy::too_many_arguments)]
    pub fn show(&mut self, ui: &mut Ui, frame: &mut eframe::Frame, art: &mut Art, talk: &mut Talk, remote: &Remote, view: &View, status: Status) -> bool {
        let area = ui.max_rect();
        ui.painter().rect_filled(area, 0, Color32::BLACK);
        if view.now.duration > 0 {
            self.draw_movie(ui, frame, area);
        }
        let picture = self.picture_in(area, view.shape);
        self.together |= status == Status::Together;
        for live in remote.take_live() {
            match live {
                Live::Count(true) => self.count = Some((Instant::now(), false)),
                Live::Count(false) => self.count = None,
                Live::Secret(words) => self.found = Some(words),
                live => self.play.follow(live),
            }
        }

        let playing = view.now.playing && !view.now.ended;
        let movie = ui.interact(area, ui.scope_id().with("movie"), Sense::click_and_drag());
        if ui.input(|input| input.pointer.delta() != Vec2::ZERO || input.pointer.any_pressed() || !input.keys_down.is_empty()) {
            self.moved = Instant::now();
            if view.asks_awake {
                remote.send(Command::Sign);
            }
        }
        let full = ui.input(|input| input.viewport().fullscreen.unwrap_or(false));
        let mut wants_full = self.touch(ui, &movie, remote, view, picture, playing, talk);
        wants_full |= self.keys(ui, remote, view, playing, full, talk);

        let busy = self.count.is_some() || view.now.ended || self.drawing;
        let still = self.moved.elapsed() > HIDE_AFTER && playing && !egui::Popup::is_any_open(ui.ctx());
        let light = ui.ctx().animate_bool_with_time(ui.scope_id().with("controls"), !still && !busy, 0.2);
        let mut wants_file = false;
        if light > 0.0 {
            let over = Rect::from_min_max(area.min, pos2(if talk.open { area.right() - 348.0 } else { area.right() }, area.bottom()));
            ui.scope(|ui| {
                ui.set_opacity(light);
                look::shade(ui, area, 1.0);
                let (full, file) = self.controls(ui, art, talk, remote, view, over, playing);
                wants_full |= full;
                wants_file = file;
            });
            ui.ctx().request_repaint_after(HIDE_AFTER);
        } else if movie.hovered() && !busy {
            ui.ctx().set_cursor_icon(egui::CursorIcon::None);
        }
        if wants_full {
            ui.ctx().send_viewport_cmd(ViewportCommand::Fullscreen(!full));
        }

        self.play.show(ui, art, area, picture);
        self.count_down(ui, remote, area);
        self.words(ui, art, remote, view, status, area, playing, talk.open);
        if view.now.ended {
            self.the_end(ui, remote, view, area);
        } else {
            self.celebrated = false;
        }
        self.sheets(ui, art, remote, view);
        if self.drawing {
            let done = look::pill(ui, pos2(area.center().x, area.top() + 40.0), "Draw with the mouse. Click here when done.", 15.0, Color32::from_black_alpha(0xB3), WHITE, 500.0);
            if ui.interact(done, ui.scope_id().with("done"), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                self.drawing = false;
            }
        }
        match talk.show(ui, art, remote, view, true) {
            Some(Wish::Draw) => {
                self.drawing = true;
                talk.open = false;
            }
            Some(Wish::Secret) if view.now.duration >= 60_000 => {
                let (here, end) = (view.now.position, view.now.duration);
                // Not for right now: that is what messages are for.
                self.secret = Some(Secret { words: String::new(), at: (here + 10 * 60_000).min((here + end) / 2) });
                talk.open = false;
            }
            Some(Wish::React(what)) => self.play.react(what, false),
            _ => {}
        }
        wants_file
    }

    /// Where the movie is in the window, without its black edges.
    fn picture_in(&self, area: Rect, shape: Option<f32>) -> Rect {
        let Some(shape) = shape.filter(|_| self.fit != Fit::Stretch) else { return area };
        let wider = area.width() / area.height() > shape;
        let by_height = if self.fit == Fit::Fit { wider } else { !wider };
        let size = if by_height { vec2(area.height() * shape, area.height()) } else { vec2(area.width(), area.width() / shape) };
        Rect::from_center_size(area.center(), size)
    }

    /// A click plays or pauses, two change the size, and holding still holds hands. Returns whether the size should change.
    #[allow(clippy::too_many_arguments)]
    fn touch(&mut self, ui: &Ui, movie: &egui::Response, remote: &Remote, view: &View, picture: Rect, playing: bool, talk: &mut Talk) -> bool {
        let pointer = ui.input(|input| input.pointer.latest_pos());
        let down = movie.is_pointer_button_down_on();
        if self.drawing {
            if let Some(at) = pointer.filter(|_| down || movie.drag_stopped()) {
                if let Some(live) = self.play.draw(at, picture, !down) {
                    remote.send(Command::Live(live));
                }
                ui.ctx().request_repaint();
            }
            return false;
        }
        self.pressed = if down { self.pressed.or_else(|| Some(Instant::now())) } else { None };
        let holds = self.pressed.is_some_and(|since| since.elapsed() > Duration::from_millis(350));
        let held = self.play.holds();
        if down {
            ui.ctx().request_repaint_after(Duration::from_millis(60));
        }
        if let Some(live) = self.play.hold(pointer.filter(|_| holds), picture) {
            remote.send(Command::Live(live));
        }
        if movie.clicked() && !held && !holds {
            ui.memory_mut(|memory| memory.stop_text_input());
            if talk.open && !movie.double_clicked() {
                talk.open = false;
            } else if !view.now.ended {
                self.set_playing(remote, view, !playing);
            }
        }
        movie.double_clicked()
    }

    fn keys(&mut self, ui: &Ui, remote: &Remote, view: &View, playing: bool, full: bool, talk: &mut Talk) -> bool {
        if ui.ctx().egui_wants_keyboard_input() || self.secret.is_some() {
            return false;
        }
        let pressed = |key| ui.input(|input| input.key_pressed(key));
        if pressed(Key::Space) {
            self.set_playing(remote, view, !playing);
        }
        for (key, by) in [(Key::ArrowLeft, -BACK), (Key::ArrowRight, ON)] {
            if pressed(key) {
                remote.send(Command::Seek(view.now.position + by));
            }
        }
        for (key, by) in [(Key::ArrowUp, 5.0), (Key::ArrowDown, -5.0)] {
            if pressed(key) {
                remote.send(Command::Volume((view.volume + by).clamp(0.0, 100.0)));
            }
        }
        if pressed(Key::C) {
            talk.toggle();
        }
        if pressed(Key::H) {
            self.play.react("LOVE", false);
            remote.send(Command::Live(Live::React("LOVE".into())));
        }
        if self.drawing && pressed(Key::Escape) {
            self.drawing = false;
            return false;
        }
        pressed(Key::F) || full && pressed(Key::Escape)
    }

    /// At the very start, when both are there, it counts down first. Another click stops that again.
    fn set_playing(&mut self, remote: &Remote, view: &View, playing: bool) {
        if self.count.take().is_some() {
            remote.send(Command::Live(Live::Count(false)));
            return;
        }
        if playing && !self.counted && view.watching == Some(Status::Together) && view.now.position <= 1_500 {
            self.count = Some((Instant::now(), true));
            remote.send(Command::Live(Live::Count(true)));
            return;
        }
        remote.send(Command::Playing(playing));
    }

    fn count_down(&mut self, ui: &Ui, remote: &Remote, area: Rect) {
        let Some((since, ours)) = self.count else { return };
        let passed = since.elapsed().as_secs_f32() / COUNT_STEP;
        if passed >= 3.0 {
            self.count = None;
            self.counted = true;
            if ours {
                remote.send(Command::Counted); // the partner follows
            }
            return;
        }
        let part = 1.0 - (1.0 - passed.fract()).powi(2);
        let number = (3 - passed as i32).to_string();
        let font = look::font((120.0 * (1.6 - 0.6 * part)).round(), true);
        ui.painter().text(area.center() + vec2(0.0, 4.0), Align2::CENTER_CENTER, &number, font.clone(), Color32::from_black_alpha(90));
        ui.painter().text(area.center(), Align2::CENTER_CENTER, &number, font, HEART.gamma_multiply(1.0 - 0.2 * part));
        ui.ctx().request_repaint();
    }

    // ---- The buttons ----

    /// Returns whether to change to the full screen or back, and whether to choose a file with subtitles.
    #[allow(clippy::too_many_arguments)]
    fn controls(&mut self, ui: &mut Ui, art: &mut Art, talk: &mut Talk, remote: &Remote, view: &View, area: Rect, playing: bool) -> (bool, bool) {
        let (mut full, mut file) = (false, false);
        let top = Rect::from_min_size(area.min + vec2(16.0, 16.0), vec2(area.width() - 32.0, 48.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(top).layout(Layout::left_to_right(Align::Center)), |ui| {
            if look::icon(ui, art, "close", 48.0, 24.0, WHITE, "Leave the movie").clicked() {
                remote.send(Command::Leave);
                ui.ctx().send_viewport_cmd(ViewportCommand::Fullscreen(false));
            }
            ui.add_space(8.0);
            let name = title(view);
            ui.painter().with_clip_rect(top.with_max_x(top.right() - 110.0)).text(
                pos2(top.left() + 56.0, top.center().y), Align2::LEFT_CENTER, name, look::font(16.0, true), WHITE,
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if look::icon(ui, art, "say", 48.0, 24.0, WHITE, "Our messages").clicked() {
                    talk.toggle();
                }
                full = look::icon(ui, art, "picture_size", 48.0, 24.0, WHITE, "Full screen").clicked();
            });
        });

        let middle = area.center();
        if !view.loading && !view.waits_for_offer {
            for (at, by, says) in [(-108.0, -BACK, "Back 5 seconds"), (108.0, ON, "Forward 15 seconds")] {
                if jump(ui, middle + vec2(at, 0.0), by, says) {
                    remote.send(Command::Seek(view.now.position + by));
                }
            }
            let play = Rect::from_center_size(middle, Vec2::splat(88.0));
            ui.scope_builder(egui::UiBuilder::new().max_rect(play), |ui| {
                let (name, says) = if playing { ("pause", "Pause for both") } else { ("play", "Play for both") };
                if look::icon(ui, art, name, 88.0, 60.0, WHITE, says).clicked() {
                    self.set_playing(remote, view, !playing);
                }
            });
        }

        let bar = Rect::from_min_max(pos2(area.left() + 28.0, area.bottom() - 88.0), pos2(area.right() - 28.0, area.bottom() - 56.0));
        let held = self.timeline(ui, remote, view, bar);
        let bottom = Rect::from_min_max(pos2(area.left() + 28.0, area.bottom() - 56.0), pos2(area.right() - 28.0, area.bottom() - 8.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(bottom).layout(Layout::left_to_right(Align::Center)), |ui| {
            let now = held.unwrap_or(view.now.position);
            let faint = Color32::from_white_alpha(0xB3);
            let mut x = bottom.left() + 8.0;
            let mut say = |words: String, colour| {
                let shown = ui.painter().text(pos2(x, bottom.center().y), Align2::LEFT_CENTER, words, look::font(14.0, false), colour);
                x = shown.right() + 16.0;
            };
            say(place(now, view.now.duration), WHITE);
            if view.now.duration > 0 && playing {
                say(dates::ends_at(view.now.duration - now), faint);
            }
            if let Some(index) = view.chapters.iter().rposition(|chapter| chapter.start <= now) {
                say(chapter_name(view, index), WHITE);
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let settings = look::icon(ui, art, "settings", 48.0, 24.0, WHITE, "Sound and picture");
                egui::Popup::menu(&settings).show(|ui| self.sound_and_picture(ui, art, remote, view));
                let words = look::icon(ui, art, "subtitles", 48.0, 24.0, WHITE, "Subtitles");
                egui::Popup::menu(&words).show(|ui| file |= subtitle_menu(ui, art, remote, view));
                if !view.chapters.is_empty() {
                    let chapters = look::icon(ui, art, "chapters", 48.0, 24.0, WHITE, "Chapters");
                    egui::Popup::menu(&chapters).show(|ui| chapter_menu(ui, art, remote, view, now));
                }
                volume(ui, art, remote, view);
            });
        });
        (full, file)
    }

    /// Returns the place that the mouse is on while it looks for one.
    fn timeline(&mut self, ui: &mut Ui, remote: &Remote, view: &View, area: Rect) -> Option<i64> {
        let length = view.now.duration.max(1) as f32;
        let touch = ui.interact(area, ui.scope_id().with("timeline"), Sense::click_and_drag());
        let bar = Rect::from_center_size(area.center(), vec2(area.width() - 14.0, 4.0));
        let place = |at: Pos2| ((at.x - bar.left()) / bar.width()).clamp(0.0, 1.0);
        let held = touch.interact_pointer_pos().filter(|_| touch.dragged() || touch.is_pointer_button_down_on()).map(place);
        let shown = held.unwrap_or(view.now.position as f32 / length).clamp(0.0, 1.0);
        let x = bar.left() + bar.width() * shown;
        ui.painter().rect_filled(bar, 2, Color32::from_white_alpha(0x40));
        ui.painter().rect_filled(bar.with_max_x(x), 2, WHITE);
        for chapter in view.chapters.iter().skip(1) {
            let at = bar.left() + bar.width() * (chapter.start as f32 / length).min(1.0);
            ui.painter().rect_filled(Rect::from_center_size(pos2(at, bar.center().y), vec2(2.0, 4.0)), 0, Color32::from_black_alpha(0x90));
        }
        let round = ui.ctx().animate_value_with_time(touch.id, if held.is_some() { 11.0 } else { 7.0 }, 0.1);
        ui.painter().circle_filled(pos2(x, bar.center().y), round, WHITE);
        if let Some(over) = touch.hover_pos().map(place).filter(|_| held.is_none()).or(held) {
            let at = bar.left() + bar.width() * over;
            look::pill(ui, pos2(at, bar.top() - 26.0), &clock((over * length) as i64), 13.0, Color32::from_black_alpha(0xB3), WHITE, 200.0);
        }
        if touch.clicked() || touch.drag_stopped() {
            if let Some(at) = touch.interact_pointer_pos() {
                remote.send(Command::Seek((f64::from(place(at)) * view.now.duration as f64) as i64));
            }
        }
        touch.on_hover_cursor(egui::CursorIcon::PointingHand);
        held.map(|held| (held * length) as i64)
    }

    fn sound_and_picture(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View) {
        menu(ui, |ui| {
            let sounds: Vec<_> = view.tracks.iter().filter(|track| !track.subtitles).collect();
            if sounds.len() > 1 {
                look::section(ui, "Sound");
                for track in sounds {
                    if choice(ui, art, &track.name, track.chosen) {
                        remote.send(Command::Track { subtitles: false, id: Some(track.id) });
                    }
                }
            }
            look::section(ui, "Change the picture size");
            for (name, fit) in [("Fit", Fit::Fit), ("Crop", Fit::Crop), ("Stretch", Fit::Stretch)] {
                if choice(ui, art, name, self.fit == fit) {
                    self.fit = fit;
                    remote.send(Command::Fit(fit));
                }
            }
        });
    }

    // ---- Words over the movie ----

    #[allow(clippy::too_many_arguments)]
    fn words(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View, status: Status, area: Rect, playing: bool, talks: bool) {
        let ground = Color32::from_black_alpha(0xB3);
        let words = match status {
            _ if view.waits_for_offer && !matches!(status, Status::Connecting | Status::WaitingForPartner) => {
                "Waiting for your bunny to share the movie…"
            }
            Status::Connecting => "Connecting…",
            Status::WaitingForPartner => "Your bunny can hop in any time.",
            Status::PartnerOpening => "Your bunny is opening the movie…",
            Status::DifferentLengths => "Your movies aren't equally long, so scenes may not match.",
            Status::Together if view.away => "Your bunny left KetChi for a moment",
            Status::Together if view.loading && view.theirs => "Slow internet. A little more, bunny…",
            Status::Together | Status::RoomFull => "",
        };
        if view.now.duration == 0 || view.loading && !view.now.ended {
            beat(ui, art, area.center(), 52.0);
        }
        let recent = self.moved.elapsed() < HIDE_AFTER;
        let mut y = area.top() + 90.0;
        if !words.is_empty() && (!playing || recent) && self.count.is_none() {
            look::pill(ui, pos2(area.center().x, y), words, 15.0, ground, WHITE, 460.0);
            y += 56.0;
        }
        if let Some(note) = &view.note {
            look::pill(ui, pos2(area.center().x, y), note, 15.0, ground, WHITE, 460.0);
            y += 56.0;
        }
        if view.asks_awake {
            look::pill(ui, area.center(), "Still awake, bunny?\nMove the mouse", 18.0, ground, WHITE, 400.0);
        }
        if let Some(pinned) = &view.pinned {
            let shown = look::pill(ui, pos2(area.center().x, y), pinned, 17.0, Color32::from_black_alpha(0x80), WHITE, 420.0);
            // Beside the words, on a ground of its own.
            let close = Rect::from_center_size(shown.right_center() + vec2(26.0, 0.0), Vec2::splat(22.0));
            ui.painter().circle_filled(close.center(), 19.0, Color32::from_black_alpha(0x80));
            art.paint(ui, "close_small", close, WHITE);
            if ui.interact(shown.union(close.expand(8.0)), ui.scope_id().with("pinned"), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                remote.send(Command::Pin(String::new()));
            }
        }
        if view.heard != self.heard {
            self.heard_at = (self.heard != 0 || view.heard == 1).then(Instant::now);
            self.heard = view.heard;
        }
        if talks || self.heard_at.is_none_or(|at| at.elapsed() > Duration::from_secs(5)) {
            return;
        }
        // The partner's words in their own bubble, at the lower left as on the phone.
        if let Some(line) = view.lines.iter().rev().find(|line| !line.ours) {
            let words: String = if line.voice { "🎤 Voice message".into() } else { line.words.chars().take(200).collect() };
            let galley = ui.painter().layout(words, look::font(17.0, false), WHITE, 380.0);
            let body = Rect::from_min_size(pos2(area.left() + 28.0, area.bottom() - 110.0 - galley.size().y), galley.size() + vec2(32.0, 20.0));
            ui.painter().rect_filled(body, 20, Color32::from_rgba_unmultiplied(0x3A, 0x3A, 0x3C, 0xE6));
            ui.painter().galley(body.min + vec2(16.0, 10.0), galley, WHITE);
        }
    }

    fn the_end(&mut self, ui: &mut Ui, remote: &Remote, view: &View, area: Rect) {
        if !std::mem::replace(&mut self.celebrated, true) {
            self.play.react("LOVE", false);
        }
        ui.painter().rect_filled(area, 0, Color32::from_black_alpha(0xB3));
        let inside = Rect::from_center_size(area.center(), vec2(420.0_f32.min(area.width() - 40.0), 250.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(inside), |ui| {
            look::middle(ui, "The end, bunnies 🐰", 34.0, true, WHITE);
            ui.add_space(8.0);
            let name = title(view);
            let words = if self.together {
                format!("You two watched {name} together. Nose boop!")
            } else {
                format!("You watched {name}. Tell your bunny about it.")
            };
            look::middle(ui, &words, 16.0, false, Color32::from_white_alpha(0xCC));
            ui.add_space(22.0);
            for (words, fill, ink, command) in [
                ("One more, please", HEART, look::ON_PASTEL, Command::Leave),
                ("Watch again", Color32::from_black_alpha(0xB3), WHITE, Command::Playing(true)),
            ] {
                let (rect, button) = ui.allocate_exact_size(vec2(ui.available_width(), 52.0), Sense::click());
                button.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, words));
                ui.painter().rect_filled(rect, 26, fill);
                ui.painter().text(rect.center(), Align2::CENTER_CENTER, words, look::font(16.0, true), ink);
                if button.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                    remote.send(command);
                }
                ui.add_space(10.0);
            }
        });
    }

    // ---- Secret notes ----

    fn sheets(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View) {
        if let Some(words) = self.found.clone() {
            let gone = sheet(ui, |ui| {
                let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 56.0), Sense::hover());
                art.paint(ui, "secret", Rect::from_center_size(row.center(), Vec2::splat(44.0)), WHITE);
                look::quiet(ui, "A secret note from your bunny");
                ui.add_space(12.0);
                let colour = look::colours(ui).text;
                look::middle(ui, if words.is_empty() { "🎤 Voice message. You can hear it on the phone." } else { &words }, 20.0, true, colour);
                ui.add_space(18.0);
                look::primary(ui, "Keep it")
            });
            if gone {
                self.found = None;
            }
        }
        let Some(mut secret) = self.secret.take() else { return };
        let mut hide = false;
        let gone = sheet(ui, |ui| {
            look::heading(ui, "Hide a secret note");
            ui.add_space(8.0);
            look::quiet(ui, "It pops up when your bunny gets to that scene. Until then, KetChi keeps quiet about it.");
            ui.add_space(18.0);
            let colours = look::colours(ui);
            look::middle(ui, &format!("Pops up at {}", clock(secret.at)), 16.0, false, colours.text);
            let (area, touch) = ui.allocate_exact_size(vec2(ui.available_width(), 36.0), Sense::click_and_drag());
            let bar = Rect::from_center_size(area.center(), vec2(area.width() - 22.0, 4.0));
            if let Some(at) = touch.interact_pointer_pos() {
                let part = ((at.x - bar.left()) / bar.width()).clamp(0.0, 1.0);
                secret.at = ((part * view.now.duration as f32) as i64).clamp(1_000, view.now.duration - 1_000);
            }
            let x = bar.left() + bar.width() * secret.at as f32 / view.now.duration.max(1) as f32;
            ui.painter().rect_filled(bar, 2, colours.line);
            ui.painter().rect_filled(bar.with_max_x(x), 2, HEART);
            ui.painter().circle_filled(pos2(x, bar.center().y), 9.0, HEART);
            ui.add_space(8.0);
            look::field(ui, &mut secret.words, "Your note", 300);
            ui.add_space(16.0);
            hide = look::primary(ui, "Hide it") && !secret.words.trim().is_empty();
            look::secondary(ui, "Not now")
        });
        if hide {
            remote.send(Command::Hide { at: secret.at, words: secret.words });
        } else if !gone {
            self.secret = Some(secret);
        }
    }

    // ---- The picture ----

    fn draw_movie(&mut self, ui: &Ui, frame: &mut eframe::Frame, area: Rect) {
        let (Some(gl), Some(picture)) = (frame.gl().cloned(), &self.picture) else { return };
        let scale = ui.ctx().pixels_per_point();
        let size = [(area.width() * scale).round().max(1.0) as i32, (area.height() * scale).round().max(1.0) as i32];
        let resized = self.canvas.as_ref().is_none_or(|canvas| canvas.size != size);
        // SAFETY: eframe has made this window's OpenGL context current, and everything here belongs to it.
        unsafe {
            if self.canvas.is_none() {
                let (Ok(texture), Ok(fbo)) = (gl.create_texture(), gl.create_framebuffer()) else { return };
                let shown = frame.register_native_glow_texture(texture);
                self.canvas = Some(Canvas { fbo, texture, shown, size });
            }
            let Some(canvas) = &mut self.canvas else { return };
            if resized {
                canvas.size = size;
                gl.bind_texture(glow::TEXTURE_2D, Some(canvas.texture));
                for (name, value) in [
                    (glow::TEXTURE_MIN_FILTER, glow::LINEAR),
                    (glow::TEXTURE_MAG_FILTER, glow::LINEAR),
                    (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE),
                    (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE),
                ] {
                    gl.tex_parameter_i32(glow::TEXTURE_2D, name, value as i32);
                }
                let nothing = glow::PixelUnpackData::Slice(None);
                gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, size[0], size[1], 0, glow::RGBA, glow::UNSIGNED_BYTE, nothing);
                gl.bind_texture(glow::TEXTURE_2D, None);
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(canvas.fbo));
                gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(canvas.texture), 0);
                gl.bind_framebuffer(glow::FRAMEBUFFER, None);
            }
            // Every time, even if mpv has nothing new: while the window was covered, it went on without telling us again.
            picture.draw(canvas.fbo.0.get(), size[0], size[1]);
            gl.bind_framebuffer(glow::FRAMEBUFFER, None);
            let whole = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
            ui.painter().image(canvas.shown, area, whole, WHITE);
        }
    }

    pub fn close(&mut self, gl: Option<&glow::Context>) {
        self.picture = None; // mpv needs it gone before the player
        if let (Some(canvas), Some(gl)) = (self.canvas.take(), gl) {
            // SAFETY: nothing draws any more.
            unsafe {
                gl.delete_framebuffer(canvas.fbo);
                gl.delete_texture(canvas.texture);
            }
        }
    }
}

fn title(view: &View) -> String {
    let theirs = match &view.known {
        Known::Plan(plan) if view.theirs => plan.partner.as_ref().and_then(|partner| Some(partner.movie.as_ref()?.name.clone())),
        _ => None,
    };
    let ours = || view.movie.as_ref().and_then(|movie| Some(movie.file_name()?.to_string_lossy().into_owned()));
    title_of(&theirs.or_else(ours).unwrap_or_default())
}

fn chapter_name(view: &View, index: usize) -> String {
    match view.chapters[index].name.as_str() {
        "" => format!("Chapter {}", index + 1),
        name => name.chars().take(40).collect(),
    }
}

/// A round arrow with the seconds in it.
fn jump(ui: &mut Ui, at: Pos2, by: i64, says: &str) -> bool {
    let touch = ui.interact(Rect::from_center_size(at, Vec2::splat(56.0)), ui.scope_id().with(says), Sense::click());
    touch.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, says));
    let over = ui.ctx().animate_bool_with_time(touch.id, touch.hovered(), 0.12);
    ui.painter().circle_filled(at, 28.0, WHITE.gamma_multiply(0.14 * over));
    let way = if by < 0 { -1.0 } else { 1.0 };
    let line = Stroke::new(1.9, WHITE);
    // Most of a circle, from the top away from where it points.
    let round: Vec<Pos2> = (0..=36)
        .map(|n| {
            let angle = (n as f32 / 36.0 * 305.0).to_radians();
            at + vec2(-way * angle.sin(), -angle.cos()) * 15.0
        })
        .collect();
    ui.painter().add(egui::Shape::line(round, line));
    let head = [vec2(way * 6.0, -15.0), vec2(-way, -20.5), vec2(-way, -9.5)].map(|corner| at + corner);
    ui.painter().add(egui::Shape::convex_polygon(head.to_vec(), WHITE, Stroke::NONE));
    ui.painter().text(at + vec2(0.0, 0.5), Align2::CENTER_CENTER, (by.abs() / 1_000).to_string(), look::font(12.0, true), WHITE);
    touch.on_hover_cursor(egui::CursorIcon::PointingHand).on_hover_text(says).clicked()
}

fn volume(ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View) {
    let (area, touch) = ui.allocate_exact_size(vec2(96.0, 32.0), Sense::click_and_drag());
    let bar = Rect::from_center_size(area.center(), vec2(80.0, 4.0));
    if let Some(at) = touch.interact_pointer_pos() {
        remote.send(Command::Volume(f64::from(((at.x - bar.left()) / bar.width()).clamp(0.0, 1.0)) * 100.0));
    }
    let x = bar.left() + bar.width() * (view.volume as f32 / 100.0);
    ui.painter().rect_filled(bar, 2, Color32::from_white_alpha(0x40));
    ui.painter().rect_filled(bar.with_max_x(x), 2, WHITE);
    ui.painter().circle_filled(pos2(x, bar.center().y), 6.0, WHITE);
    touch.on_hover_cursor(egui::CursorIcon::PointingHand).on_hover_text("Volume, only here");
    if look::icon(ui, art, "volume", 40.0, 24.0, WHITE, "Sound on or off").clicked() {
        remote.send(Command::Volume(if view.volume > 0.0 { 0.0 } else { 100.0 }));
    }
}

fn menu(ui: &mut Ui, content: impl FnOnce(&mut Ui)) {
    ui.set_width(300.0);
    egui::ScrollArea::vertical().max_height(380.0).show(ui, |ui| {
        content(ui);
        ui.add_space(6.0);
    });
}

fn choice(ui: &mut Ui, art: &mut Art, words: &str, chosen: bool) -> bool {
    let clicked = look::row(ui, art, None, words, if chosen { "Your choice" } else { "" }, None);
    if clicked {
        ui.close();
    }
    clicked
}

/// Returns whether the viewer wants to choose a file.
fn subtitle_menu(ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View) -> bool {
    let mut file = false;
    menu(ui, |ui| {
        look::section(ui, "Subtitles");
        let all: Vec<_> = view.tracks.iter().filter(|track| track.subtitles).collect();
        if choice(ui, art, "No subtitles", !all.iter().any(|track| track.chosen)) {
            remote.send(Command::Track { subtitles: true, id: None });
        }
        for track in all {
            if choice(ui, art, &track.name, track.chosen) {
                remote.send(Command::Track { subtitles: true, id: Some(track.id) });
            }
        }
        file = choice(ui, art, "Choose a file", false);
    });
    file
}

fn chapter_menu(ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View, now: i64) {
    menu(ui, |ui| {
        look::section(ui, "Chapters");
        for (index, chapter) in view.chapters.iter().enumerate() {
            let end = view.chapters.get(index + 1).map_or(view.now.duration, |next| next.start);
            let here = if (chapter.start..end).contains(&now) { ". You are here" } else { "" };
            let about = format!("{}, lasts {}{here}", clock(chapter.start), clock(end - chapter.start));
            if look::row(ui, art, None, &chapter_name(view, index), &about, None) {
                remote.send(Command::Seek(chapter.start));
                ui.close();
            }
        }
    });
}

/// A sheet in the middle, with everything behind it a little darker. Returns whether it should go.
fn sheet(ui: &mut Ui, content: impl FnOnce(&mut Ui) -> bool) -> bool {
    let frame = egui::Frame::NONE.fill(look::colours(ui).popup).corner_radius(32).inner_margin(egui::Margin { left: 24, right: 24, top: 28, bottom: 20 });
    let shown = egui::Modal::new(ui.scope_id().with("sheet")).frame(frame).backdrop_color(Color32::from_black_alpha(0x73)).show(ui.ctx(), |ui| {
        ui.set_width(400.0);
        content(ui)
    });
    shown.inner || shown.should_close()
}
