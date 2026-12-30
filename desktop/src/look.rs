//! KetChi's look, with the phone's sizes and colours: black and white controls on the sky, and light blue hearts.

use std::sync::Arc;

use eframe::egui::{
    self, pos2, text::LayoutJob, vec2, Align, Align2, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, FontId, Mesh,
    Pos2, Rect, Response, Sense, Shape, Stroke, Ui, Vec2,
};
use egui::epaint::text::{FontTweak, VariationCoords};

use crate::art::Art;

pub const HEART: Color32 = Color32::from_rgb(0x7C, 0xCB, 0xF5);
pub const PINK: Color32 = Color32::from_rgb(0xF9, 0xB8, 0xB9);
pub const BLUE: Color32 = Color32::from_rgb(0x93, 0xB6, 0xE7);
pub const ON_PASTEL: Color32 = Color32::from_rgb(0x26, 0x26, 0x26);
pub const WHITE: Color32 = Color32::WHITE;

/// The colours that differ between light and dark, by their names on the phone.
#[derive(Clone, Copy)]
pub struct Palette {
    pub sheet: Color32,
    pub popup: Color32,
    pub text: Color32,
    pub quiet: Color32,
    pub line: Color32,
    pub field: Color32,
    pub ink: Color32,
    pub on_ink: Color32,
    pub pill: Color32,
    pub hover: Color32,
}

pub fn palette(dark: bool) -> Palette {
    let black = |alpha| Color32::from_rgba_unmultiplied(0x14, 0x14, 0x14, alpha);
    let white = Color32::from_white_alpha;
    if dark {
        Palette {
            sheet: Color32::BLACK,
            popup: Color32::from_rgb(0x16, 0x16, 0x16),
            text: WHITE,
            quiet: white(0xA6),
            line: white(0x24),
            field: white(0x1F),
            ink: WHITE,
            on_ink: black(255),
            pill: black(0x8C),
            hover: white(0x14),
        }
    } else {
        Palette {
            sheet: WHITE,
            popup: WHITE,
            text: black(255),
            quiet: black(0x99),
            line: black(0x14),
            field: black(0x0D),
            ink: black(255),
            on_ink: WHITE,
            pill: white(0xB3),
            hover: black(0x0A),
        }
    }
}

pub fn colours(ui: &Ui) -> Palette {
    palette(ui.visuals().dark_mode)
}

fn medium() -> FontFamily {
    FontFamily::Name("medium".into())
}

/// The phone uses its system's font, and so does KetChi here: each computer's own, in two weights.
fn fonts() -> FontDefinitions {
    let mut fonts = FontDefinitions::default();
    let mut add = |name: &str, file: &str, weight: Option<f32>, family: FontFamily| {
        let Ok(content) = std::fs::read(file) else { return false };
        let mut tweak = FontTweak::default();
        if let Some(weight) = weight {
            tweak.coords = VariationCoords::new([(b"wght", weight)]);
        }
        fonts.font_data.insert(name.into(), Arc::new(FontData::from_owned(content).tweak(tweak)));
        fonts.families.entry(family).or_default().insert(0, name.into());
        true
    };
    let places: &[(&str, Option<f32>, &str, Option<f32>)] = &[
        ("/System/Library/Fonts/SFNS.ttf", Some(400.0), "/System/Library/Fonts/SFNS.ttf", Some(560.0)),
        ("C:/Windows/Fonts/segoeui.ttf", None, "C:/Windows/Fonts/seguisb.ttf", None),
        ("/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/Roboto-Regular.ttf", None, "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/Roboto-Medium.ttf", None),
        ("/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf", None, "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf", None),
        ("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", None, "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", None),
    ];
    for (regular, light, bold, heavy) in places {
        if add("regular", regular, *light, FontFamily::Proportional) {
            if !add("medium", bold, *heavy, medium()) {
                add("medium", regular, *light, medium());
            }
            break;
        }
    }
    // The phone's emojis, on every computer. They come right behind the letters, or the system's own would be taken.
    let emojis = FontData::from_static(include_bytes!("../fonts/Noto-COLRv1.ttf"));
    fonts.font_data.insert("emojis".into(), Arc::new(emojis));
    let all = fonts.families.entry(FontFamily::Proportional).or_default();
    all.insert(all.len().min(1), "emojis".into());
    let others = fonts.families[&FontFamily::Proportional].clone();
    fonts.families.entry(medium()).or_default().extend(others);
    fonts
}

pub fn dress(ctx: &egui::Context) {
    ctx.set_fonts(fonts());
    ctx.all_styles_mut(|style| {
        style.spacing.item_spacing = Vec2::ZERO;
        style.interaction.selectable_labels = false;
        style.visuals.selection.bg_fill = HEART.gamma_multiply(0.45);
        style.visuals.selection.stroke = Stroke::NONE;
        style.visuals.text_cursor.stroke = Stroke::new(2.0, HEART);
        style.visuals.popup_shadow = egui::Shadow::NONE;
        style.visuals.menu_corner_radius = CornerRadius::same(20);
    });
}

/// Like the computer, unless the viewer wants it always dark or always light.
pub fn follow_theme(ctx: &egui::Context, dark: Option<bool>) {
    ctx.set_theme(match dark {
        None => egui::ThemePreference::System,
        Some(true) => egui::ThemePreference::Dark,
        Some(false) => egui::ThemePreference::Light,
    });
}

pub fn font(size: f32, strong: bool) -> FontId {
    FontId::new(size, if strong { medium() } else { FontFamily::Proportional })
}

fn job(words: &str, size: f32, strong: bool, colour: Color32, wide: f32, side: Align) -> LayoutJob {
    let mut job = LayoutJob::simple(words.to_owned(), font(size, strong), colour, wide);
    job.halign = side;
    job.sections.iter_mut().for_each(|section| section.format.line_height = Some(size * 1.3));
    job
}

/// Words in the middle of the column.
pub fn middle(ui: &mut Ui, words: &str, size: f32, strong: bool, colour: Color32) {
    let wide = ui.available_width();
    let galley = ui.painter().layout_job(job(words, size, strong, colour, wide, Align::Center));
    let (rect, response) = ui.allocate_exact_size(vec2(wide, galley.size().y), Sense::hover());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Label, true, words));
    ui.painter().galley(pos2(rect.center().x, rect.top()), galley, colour);
}

pub fn heading(ui: &mut Ui, words: &str) {
    let colour = colours(ui).text;
    middle(ui, words, 28.0, true, colour);
}

pub fn quiet(ui: &mut Ui, words: &str) {
    let colour = colours(ui).quiet;
    middle(ui, words, 16.0, false, colour);
}

/// Gets a little smaller while it is pressed, as on the phone.
fn pressed(ui: &Ui, rect: Rect, response: &Response) -> Rect {
    let down = ui.ctx().animate_bool_with_time(response.id.with("down"), response.is_pointer_button_down_on(), 0.1);
    rect.scale_from_center(1.0 - 0.03 * down)
}

fn hover(ui: &Ui, response: &Response) -> f32 {
    ui.ctx().animate_bool_with_time(response.id.with("hover"), response.hovered() || response.has_focus(), 0.12)
}

fn button(ui: &mut Ui, size: Vec2, name: &str) -> (Rect, Response) {
    let (rect, response) = ui.allocate_exact_size(size, Sense::click());
    response.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, name));
    (rect, response.on_hover_cursor(egui::CursorIcon::PointingHand))
}

/// The one thing to do next: a wide pill.
pub fn primary(ui: &mut Ui, words: &str) -> bool {
    let colours = colours(ui);
    let (rect, response) = button(ui, vec2(ui.available_width(), 56.0), words);
    let rect = pressed(ui, rect, &response);
    let fill = colours.ink.lerp_to_gamma(HEART, 0.18 * hover(ui, &response));
    ui.painter().rect_filled(rect, 28, fill);
    ui.painter().text(rect.center(), Align2::CENTER_CENTER, words, font(17.0, true), colours.on_ink);
    response.clicked()
}

pub fn secondary(ui: &mut Ui, words: &str) -> bool {
    let colours = colours(ui);
    let (rect, response) = button(ui, vec2(ui.available_width(), 48.0), words);
    let rect = pressed(ui, rect, &response);
    ui.painter().rect_filled(rect, 16, colours.hover.gamma_multiply(hover(ui, &response)));
    ui.painter().text(rect.center(), Align2::CENTER_CENTER, words, font(16.0, true), colours.text);
    response.clicked()
}

pub fn line(ui: &mut Ui) {
    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 1.0), Sense::hover());
    ui.painter().rect_filled(rect, 0, colours(ui).line);
}

/// A row of the first screen or of a page: a title, a few quiet words, and perhaps a drawing on either side.
pub fn row(ui: &mut Ui, art: &mut Art, before: Option<&'static str>, title: &str, detail: &str, after: Option<&'static str>) -> bool {
    let colours = colours(ui);
    let left = if before.is_some() { 50.0 } else { 8.0 };
    let wide = ui.available_width() - left - if after.is_some() { 44.0 } else { 8.0 };
    let mut words = LayoutJob::default();
    let format = |size, colour| egui::TextFormat { line_height: Some(size * 1.3), ..egui::TextFormat::simple(font(size, false), colour) };
    words.append(title, 0.0, format(17.0, colours.text));
    if !detail.is_empty() {
        words.append(&format!("\n{detail}"), 0.0, format(14.0, colours.quiet));
    }
    words.wrap = egui::text::TextWrapping { max_width: wide, max_rows: 4, ..Default::default() };
    let galley = ui.painter().layout_job(words);
    let tall = (galley.size().y + 22.0).max(if before.is_some() { 56.0 } else { 68.0 });
    let (rect, response) = button(ui, vec2(ui.available_width(), tall), title);
    ui.painter().rect_filled(rect, 16, colours.hover.gamma_multiply(hover(ui, &response)));
    ui.painter().galley(pos2(rect.left() + left, rect.center().y - galley.size().y / 2.0), galley, colours.text);
    if let Some(name) = before {
        let tint = if ui.visuals().dark_mode { WHITE } else { Color32::from_rgb(0x9A, 0xC2, 0xF0) };
        art.paint(ui, name, Rect::from_center_size(pos2(rect.left() + 20.0, rect.center().y), Vec2::splat(24.0)), tint);
    }
    if let Some(name) = after {
        let tint = if name == "carry_on" { colours.text } else { colours.quiet };
        art.paint(ui, name, Rect::from_center_size(pos2(rect.right() - 20.0, rect.center().y), Vec2::splat(24.0)), tint);
    }
    response.clicked()
}

/// A small heading above the next few rows.
pub fn section(ui: &mut Ui, words: &str) {
    ui.add_space(18.0);
    let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 22.0), Sense::hover());
    ui.painter().text(rect.left_center() + vec2(8.0, 0.0), Align2::LEFT_CENTER, words, font(14.0, true), colours(ui).quiet);
}

/// A round button with one of our drawings.
pub fn icon(ui: &mut Ui, art: &mut Art, name: &'static str, size: f32, drawing: f32, tint: Color32, says: &str) -> Response {
    let (rect, response) = button(ui, Vec2::splat(size), says);
    let over = hover(ui, &response);
    let rect = pressed(ui, rect, &response);
    ui.painter().circle_filled(rect.center(), rect.width() / 2.0, tint.gamma_multiply(0.14 * over));
    art.paint(ui, name, Rect::from_center_size(rect.center(), Vec2::splat(drawing * rect.width() / size)), tint);
    response.on_hover_text(says)
}

/// Words on a rounded ground. Returns its area.
pub fn pill(ui: &Ui, middle: Pos2, words: &str, size: f32, fill: Color32, ink: Color32, widest: f32) -> Rect {
    let galley = ui.painter().layout_job(job(words, size, false, ink, widest, Align::Center));
    let rect = Rect::from_center_size(middle, galley.size() + vec2(40.0, 22.0));
    ui.painter().rect_filled(rect, CornerRadius::same((rect.height() / 2.0).min(26.0) as u8), fill);
    ui.painter().galley(pos2(rect.center().x, rect.top() + 11.0), galley, ink);
    rect
}

pub fn field(ui: &mut Ui, words: &mut String, hint: &str, most: usize) -> Response {
    let colours = colours(ui);
    let edit = egui::TextEdit::singleline(words)
        .hint_text(egui::RichText::new(hint).color(colours.quiet))
        .font(font(17.0, false))
        .text_color(colours.text)
        .char_limit(most)
        .desired_width(f32::INFINITY)
        .frame(egui::Frame::NONE.fill(colours.field).corner_radius(16).inner_margin(egui::Margin::symmetric(20, 16)));
    ui.add(edit)
}

/// A see-through ground that is darker at the edges, so white drawings stay visible on every movie.
pub fn shade(ui: &Ui, area: Rect, light: f32) {
    let mut mesh = Mesh::default();
    let steps = [(0.0, 0x80), (0.5, 0x26), (1.0, 0xB3)];
    for (index, (part, dark)) in steps.into_iter().enumerate() {
        let y = area.top() + area.height() * part;
        let colour = Color32::from_black_alpha((dark as f32 * light) as u8);
        mesh.colored_vertex(pos2(area.left(), y), colour);
        mesh.colored_vertex(pos2(area.right(), y), colour);
        if index > 0 {
            let n = index as u32 * 2;
            mesh.add_triangle(n - 2, n - 1, n);
            mesh.add_triangle(n - 1, n, n + 1);
        }
    }
    ui.painter().add(Shape::mesh(mesh));
}

/// A soft round light, for a finger on the movie.
pub fn glow(painter: &egui::Painter, middle: Pos2, radius: f32, colour: Color32, light: f32) {
    let mut mesh = Mesh::default();
    mesh.colored_vertex(middle, colour.gamma_multiply(0.9 * light));
    const ROUND: u32 = 40;
    for (part, bright) in [(0.45, 0.45), (1.0, 0.0)] {
        for n in 0..ROUND {
            let angle = n as f32 / ROUND as f32 * std::f32::consts::TAU;
            mesh.colored_vertex(middle + Vec2::angled(angle) * radius * part, colour.gamma_multiply(bright * light));
        }
    }
    for n in 0..ROUND {
        let next = (n + 1) % ROUND;
        mesh.add_triangle(0, 1 + n, 1 + next);
        mesh.add_triangle(1 + n, 1 + next, 1 + ROUND + n);
        mesh.add_triangle(1 + next, 1 + ROUND + n, 1 + ROUND + next);
    }
    painter.add(Shape::mesh(mesh));
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Otherwise some computers would show their own for it, and the two of them different pictures.
    #[test]
    fn every_emoji_of_ours_is_in_our_font() {
        let mut only = FontDefinitions::empty();
        let content = include_bytes!("../fonts/Noto-COLRv1.ttf");
        only.font_data.insert("emojis".into(), Arc::new(FontData::from_static(content)));
        only.families.insert(FontFamily::Proportional, vec!["emojis".into()]);
        let mut fonts = egui::epaint::text::Fonts::new(Default::default(), only);
        let used = ketchi_link::PICTURES.concat() + "😄😂😎😢👻🥺🐰🩵📞📱🎤💤🤫";
        for emoji in used.chars().filter(|emoji| *emoji != '\u{FE0F}') {
            assert!(fonts.has_glyph(&FontId::proportional(20.0), emoji), "{emoji}");
        }
    }
}
