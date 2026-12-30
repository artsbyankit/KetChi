//! Our messages: beside the movie, or in the middle of the first screen. ChatPanel.kt and Bubble.kt look the same.

use std::time::{Duration, Instant};

use eframe::egui::{self, pos2, vec2, Align, Align2, Color32, CornerRadius, Key, Layout, Pos2, Rect, Sense, Shape, Ui, Vec2};
use ketchi_desktop::chat::Line;
use ketchi_desktop::core::{Command, Remote, View};
use ketchi_desktop::extras::Live;

use crate::art::Art;
use crate::look::{self, HEART, ON_PASTEL, WHITE};
use crate::play::REACTIONS;

const CHIPS: [&str; 6] = ["Wait for me 🥺", "Hopping right back 🐰", "I'm here 🩵", "I'm on a call 📞", "Someone's calling me 📱", "Pause a sec? 🐰"];
const PAUSE_MS: i64 = 20 * 60_000;
const TAIL: f32 = 6.0;
const MOST: usize = 2_000;

/// What the panel asks the window for.
#[derive(Clone, Copy, PartialEq)]
pub enum Wish {
    Draw,
    Secret,
    React(&'static str),
}

#[derive(Default)]
pub struct Talk {
    pub open: bool,
    words: String,
    typed: Option<Instant>,
    /// Put the cursor into the field.
    focus: bool,
}

struct Tone {
    words: Color32,
    quiet: Color32,
    theirs: Color32,
    field: Color32,
}

/// A few emojis and nothing else are shown large, without a bubble.
fn only_signs(words: &str) -> bool {
    !words.trim().is_empty() && words.chars().count() <= 6 && !words.chars().any(|c| c.is_alphanumeric() || c.is_ascii_graphic())
}

impl Talk {
    pub fn toggle(&mut self) {
        self.open = !self.open;
        self.focus = self.open;
    }

    pub fn show(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View, movie: bool) -> Option<Wish> {
        let shown = ui.ctx().animate_bool_with_time(ui.scope_id().with("chat"), self.open, 0.22);
        if shown == 0.0 {
            return None;
        }
        let all = ui.max_rect().shrink(8.0);
        let glide = 1.0 - (1.0 - shown).powi(3);
        let area = if movie {
            Rect::from_min_max(pos2(all.right() - 340.0, all.top()), all.max).translate(vec2(40.0 * (1.0 - glide), 0.0))
        } else {
            let wide = all.width().min(560.0);
            Rect::from_center_size(all.center(), vec2(wide, all.height())).translate(vec2(0.0, 60.0 * (1.0 - glide)))
        };
        let dark = movie || ui.visuals().dark_mode;
        let tone = Tone {
            words: if dark { WHITE } else { ON_PASTEL },
            quiet: if dark { Color32::from_white_alpha(0x99) } else { Color32::from_black_alpha(0x99) },
            theirs: if dark { Color32::from_rgb(0x3A, 0x3A, 0x3C) } else { Color32::from_rgb(0xE9, 0xE9, 0xEB) },
            field: if dark { Color32::from_white_alpha(0x26) } else { Color32::from_black_alpha(0x0F) },
        };
        if !movie {
            ui.painter().rect_filled(ui.max_rect(), 0, Color32::from_black_alpha((90.0 * glide) as u8));
        }
        let mut wish = None;
        egui::Area::new(ui.scope_id().with("messages")).order(egui::Order::Foreground).fixed_pos(area.min).constrain(false).show(ui.ctx(), |ui| {
            ui.set_opacity(glide);
            ui.interact(area, ui.scope_id().with("ground"), Sense::click_and_drag()); // clicks don't reach what is behind
            let (ground, round) = match (movie, dark) {
                (true, _) => (Color32::from_rgba_unmultiplied(0x10, 0x10, 0x10, 0xD9), 24),
                (false, true) => (Color32::from_rgb(0x10, 0x10, 0x12), 28),
                (false, false) => (WHITE, 28),
            };
            ui.painter().rect_filled(area, round, ground);
            let mut inside = ui.new_child(egui::UiBuilder::new().max_rect(area.shrink(12.0)).layout(Layout::top_down(Align::Min)));
            wish = self.inside(&mut inside, art, remote, view, movie, &tone);
        });
        wish
    }

    fn inside(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View, movie: bool, tone: &Tone) -> Option<Wish> {
        let mut wish = None;
        let all = ui.max_rect();
        ui.painter().text(all.min + vec2(8.0, 20.0), Align2::LEFT_CENTER, "Our messages", look::font(16.0, true), tone.words);
        let close = Rect::from_min_size(pos2(all.right() - 40.0, all.top()), Vec2::splat(40.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(close), |ui| {
            if look::icon(ui, art, "close_small", 40.0, 24.0, tone.words, "Close messages").clicked() {
                self.open = false;
            }
        });

        let below = 42.0 + 8.0 + 40.0 + 6.0 + if movie { 46.0 } else { 0.0 } + if view.unsent { 24.0 } else { 0.0 };
        let lines = Rect::from_min_max(all.min + vec2(0.0, 44.0), pos2(all.right(), all.bottom() - below));
        ui.scope_builder(egui::UiBuilder::new().max_rect(lines), |ui| self.lines(ui, art, remote, view, tone));

        let bottom = Rect::from_min_max(pos2(all.left(), lines.bottom()), all.max);
        ui.scope_builder(egui::UiBuilder::new().max_rect(bottom), |ui| {
            if view.unsent {
                ui.allocate_ui(vec2(all.width(), 24.0), |ui| {
                    look::middle(ui, "They'll get this as soon as you both have KetChi open.", 13.0, false, tone.quiet);
                });
            }
            strip(ui, "chips", 40.0, |ui| {
                for words in CHIPS {
                    if chip(ui, words, tone).clicked() {
                        remote.send(Command::Say(words.into()));
                    }
                    ui.add_space(6.0);
                }
            });
            if movie {
                strip(ui, "signs", 46.0, |ui| {
                    if look::icon(ui, art, "secret", 44.0, 24.0, WHITE, "Hide a secret note").clicked() {
                        wish = Some(Wish::Secret);
                    }
                    for (name, sign, says) in REACTIONS {
                        let drawing = if name == "LOVE" { "heart" } else { "bubbles" };
                        let tint = if sign.is_empty() { WHITE } else { Color32::TRANSPARENT };
                        let says = if says.is_empty() { "Bubbles" } else { says };
                        let button = look::icon(ui, art, drawing, 38.0, 26.0, tint, says);
                        if !sign.is_empty() {
                            ui.painter().text(button.rect.center(), Align2::CENTER_CENTER, sign, look::font(24.0, false), WHITE);
                        }
                        if button.clicked() {
                            wish = Some(Wish::React(name));
                            remote.send(Command::Live(Live::React(name.into())));
                        }
                    }
                    if look::icon(ui, art, "pen", 44.0, 24.0, WHITE, "Draw on the movie").clicked() {
                        wish = Some(Wish::Draw);
                    }
                });
            }
            ui.add_space(6.0);
            self.write(ui, art, remote, movie, tone);
        });
        wish
    }

    fn write(&mut self, ui: &mut Ui, art: &mut Art, remote: &Remote, movie: bool, tone: &Tone) {
        ui.with_layout(Layout::left_to_right(Align::Center), |ui| {
            let buttons = if movie { 88.0 } else { 46.0 };
            let edit = egui::TextEdit::singleline(&mut self.words)
                .hint_text(egui::RichText::new("Your message").color(tone.quiet))
                .font(look::font(15.0, false))
                .text_color(tone.words)
                .char_limit(MOST)
                .desired_width(ui.available_width() - buttons - 36.0)
                .frame(egui::Frame::NONE.fill(tone.field).corner_radius(20).inner_margin(egui::Margin::symmetric(16, 11)));
            let field = ui.add(edit);
            if std::mem::take(&mut self.focus) {
                field.request_focus();
            }
            if field.changed() && !self.words.trim().is_empty() && self.typed.is_none_or(|at| at.elapsed() > Duration::from_secs(2)) {
                self.typed = Some(Instant::now());
                remote.send(Command::Typing);
            }
            let enter = field.lost_focus() && ui.input(|input| input.key_pressed(Key::Enter));
            let ready = !self.words.trim().is_empty();
            if movie && look::icon(ui, art, "pin", 42.0, 24.0, tone.words, "Keep a message on the screen").clicked() && ready {
                remote.send(Command::Pin(self.take().chars().take(ketchi_core::MAX_SAID).collect()));
            }
            let (rect, send) = ui.allocate_exact_size(Vec2::splat(42.0), Sense::click());
            send.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, "Send message"));
            let grown = ui.ctx().animate_bool_with_time(send.id, ready, 0.15);
            ui.painter().circle_filled(rect.center(), 16.0 + 2.0 * grown, HEART.gamma_multiply(0.45 + 0.55 * grown));
            art.paint(ui, "send", Rect::from_center_size(rect.center(), Vec2::splat(24.0)), ON_PASTEL);
            if (send.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() || enter) && ready {
                let words = self.take();
                remote.send(Command::Say(words));
                self.focus = true;
            } else if enter {
                self.focus = true;
            }
        });
    }

    fn take(&mut self) -> String {
        std::mem::take(&mut self.words)
    }

    fn lines(&self, ui: &mut Ui, art: &mut Art, remote: &Remote, view: &View, tone: &Tone) {
        egui::ScrollArea::vertical().stick_to_bottom(true).auto_shrink(false).show(ui, |ui| {
            if view.lines.is_empty() {
                ui.add_space(ui.available_height() * 0.4);
                look::middle(ui, "Sweet things you send each other are kept here, only with the two of you.", 14.0, false, tone.quiet);
            }
            let mut before: Option<&Line> = None;
            for (index, line) in view.lines.iter().enumerate() {
                let last_at = before.map_or(0, |line| line.at);
                let pause = line.at - last_at > PAUSE_MS;
                if pause {
                    ui.add_space(14.0);
                    look::middle(ui, &crate::dates::when(line.at), 11.0, false, tone.quiet);
                }
                let same = !pause && before.is_some_and(|before| before.ours == line.ours);
                ui.add_space(if same { 2.0 } else { 10.0 });
                // Only the last of several in a row has a tail.
                let next = view.lines.get(index + 1);
                let tail = next.is_none_or(|next| next.ours != line.ours || next.at - line.at > PAUSE_MS);
                bubble(ui, art, remote, line, tail, tone);
                before = Some(line);
            }
            if let (Some(last), false) = (before, view.unsent) {
                if last.ours && !last.id.is_empty() {
                    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 18.0), Sense::hover());
                    ui.painter().text(rect.right_center() - vec2(8.0, 0.0), Align2::RIGHT_CENTER, "Delivered", look::font(11.0, false), tone.quiet);
                }
            }
            if view.typing {
                ui.add_space(8.0);
                typing(ui, tone);
            }
            ui.add_space(8.0);
        });
    }
}

/// A row that can be moved sideways.
fn strip(ui: &mut Ui, name: &str, tall: f32, content: impl FnOnce(&mut Ui)) {
    ui.allocate_ui(vec2(ui.available_width(), tall), |ui| {
        let bars = egui::scroll_area::ScrollBarVisibility::AlwaysHidden;
        egui::ScrollArea::horizontal().id_salt(name).scroll_bar_visibility(bars).auto_shrink(false).show(ui, |ui| {
            ui.with_layout(Layout::left_to_right(Align::Center), |ui| {
                ui.set_height(tall);
                content(ui);
            });
        });
    });
}

fn chip(ui: &mut Ui, words: &str, tone: &Tone) -> egui::Response {
    let galley = ui.painter().layout_no_wrap(words.into(), look::font(14.0, false), tone.words);
    let (rect, response) = ui.allocate_exact_size(vec2(galley.size().x + 28.0, 36.0), Sense::click());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, words));
    let over = ui.ctx().animate_bool_with_time(response.id, response.hovered(), 0.12);
    ui.painter().rect_filled(rect, 18, tone.field);
    ui.painter().rect_filled(rect, 18, tone.words.gamma_multiply(0.08 * over));
    ui.painter().galley(rect.center() - galley.size() / 2.0, galley, tone.words);
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

fn bubble(ui: &mut Ui, art: &mut Art, remote: &Remote, line: &Line, tail: bool, tone: &Tone) {
    let words = if line.voice { "🎤 Voice message. You can hear it on the phone." } else { line.words.as_str() };
    let signs = only_signs(words);
    let ink = if line.ours { ON_PASTEL } else { tone.words };
    let (across, down) = if signs { (4.0, 0.0) } else { (13.0, 8.0) };
    let widest = ui.available_width() - 40.0 - 2.0 * across - TAIL;
    let galley = ui.painter().layout(words.into(), look::font(if signs { 34.0 } else { 16.0 }, false), ink, widest);
    let size = galley.size() + vec2(2.0 * across, 2.0 * down);
    let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), size.y), Sense::hover());
    let left = if line.ours { row.right() - TAIL - size.x } else { row.left() + TAIL };
    let body = Rect::from_min_size(pos2(left, row.top()), size);
    if !signs {
        let fill = if line.ours { HEART } else { tone.theirs };
        ui.painter().rect_filled(body, CornerRadius::same((body.height() / 2.0).min(18.0) as u8), fill);
        if tail {
            paint_tail(ui.painter(), body, line.ours, fill);
        }
    }
    ui.painter().galley(body.min + vec2(across, down), galley, ink);
    if line.id.is_empty() {
        return;
    }
    let touch = ui.interact(body, ui.scope_id().with(("line", &line.id, line.at)), Sense::click());
    let size = ui.ctx().animate_bool_with_time(touch.id, line.loved, 0.2);
    if size > 0.0 {
        let corner = pos2(if line.ours { body.left() + 1.0 } else { body.right() - 1.0 }, body.top() + 1.0);
        ui.painter().circle_filled(corner, 11.0 * size, ON_PASTEL);
        art.paint(ui, "heart", Rect::from_center_size(corner, Vec2::splat(14.0 * size)), WHITE);
    }
    if touch.double_clicked() {
        remote.send(Command::Love(line.id.clone(), !line.loved));
    }
}

/// From the lower part of the side, out to the corner and back under the bubble.
fn paint_tail(painter: &egui::Painter, body: Rect, ours: bool, fill: Color32) {
    let out = if ours { 1.0 } else { -1.0 };
    let edge = if ours { body.right() } else { body.left() };
    let bend = |from: Pos2, over: Pos2, to: Pos2| {
        (0..=8).map(move |n| {
            let t = n as f32 / 8.0;
            from + (over - from) * (2.0 * t * (1.0 - t)) + (to - from) * (t * t)
        })
    };
    let (from, tip) = (pos2(edge, body.bottom() - 16.0), pos2(edge + out * TAIL, body.bottom()));
    let back = pos2(edge - out * 11.0, body.bottom() - 4.0);
    let mut points: Vec<Pos2> = bend(from, pos2(edge, body.bottom() - 4.0), tip).collect();
    points.extend(bend(tip, pos2(edge - out * 3.0, body.bottom() + 0.5), back));
    let mut mesh = egui::Mesh::default();
    for point in points.iter().chain([&pos2(edge - out * 11.0, body.bottom() - 14.0)]) {
        mesh.colored_vertex(*point, fill);
    }
    let middle = points.len() as u32;
    for n in 0..middle - 1 {
        mesh.add_triangle(middle, n, n + 1);
    }
    painter.add(Shape::mesh(mesh));
}

/// Three dots that hop one after the other while the partner writes.
fn typing(ui: &mut Ui, tone: &Tone) {
    let (rect, _) = ui.allocate_exact_size(vec2(58.0, 34.0), Sense::hover());
    ui.painter().rect_filled(rect, 17, tone.theirs);
    let now = ui.input(|input| input.time) as f32;
    for index in 0..3 {
        let hop = (now * 7.0 - index as f32 * 0.9).sin().max(0.0);
        let at = rect.center() + vec2((index as f32 - 1.0) * 12.0, 2.0 - hop * 6.0);
        ui.painter().circle_filled(at, 3.4, tone.words.gamma_multiply(0.43 + 0.57 * hop));
    }
    ui.ctx().request_repaint_after(Duration::from_millis(33));
}
