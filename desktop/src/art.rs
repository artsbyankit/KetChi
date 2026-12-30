//! KetChi's own drawings. They are the phone's files, so both always look alike.

use std::collections::HashMap;

use eframe::egui::{self, vec2, Color32, ColorImage, Rect, TextureHandle, TextureOptions, Ui};
use resvg::{tiny_skia, usvg};

macro_rules! drawings {
    ($($name:literal),* $(,)?) => {
        const DRAWINGS: &[(&str, &str)] = &[$(($name, include_str!(concat!("../../app/src/main/res/drawable/", $name, ".xml")))),*];
    };
}

drawings!(
    "back", "bubbles", "carry_on", "chapters", "chevron", "close", "close_small", "heart", "logo", "pause", "pen", "picture_size",
    "pin", "play", "say", "secret", "send", "set_about", "set_chat", "set_dark", "set_delete", "set_partner", "set_subtitles",
    "settings", "subtitles", "volume",
);

fn value<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let begin = tag.find(&format!("android:{name}=\""))? + name.len() + 10;
    tag[begin..].split('"').next()
}

/// Android writes #ARGB, and the web #RGBA.
fn colour(value: &str, ink: &str) -> (String, f32) {
    match value {
        "@color/heart" | "@color/icon" => ("#7CCBF5".into(), 1.0),
        "@color/blue" => ("#93B6E7".into(), 1.0),
        "@color/pink" => ("#F9B8B9".into(), 1.0),
        _ if value.starts_with('@') => (ink.into(), 1.0),
        _ if value.len() == 9 => {
            let alpha = u8::from_str_radix(&value[1..3], 16).unwrap_or(255);
            (format!("#{}", &value[3..]), f32::from(alpha) / 255.0)
        }
        _ => (value.into(), 1.0),
    }
}

/// Turns one of Android's drawings into the kind that every computer knows. `ink` is the colour of words.
fn to_svg(xml: &str, ink: &str) -> String {
    let size = value(xml, "viewportWidth").unwrap_or("24");
    let mut svg = format!("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 {size} {size}\" width=\"{size}\" height=\"{size}\">");
    for path in xml.split("<path").skip(1) {
        let path = path.split("/>").next().unwrap_or(path);
        let Some(line) = value(path, "pathData") else { continue };
        let (fill, clear) = value(path, "fillColor").map_or(("none".into(), 1.0), |fill| colour(fill, ink));
        let (stroke, faint) = value(path, "strokeColor").map_or(("none".into(), 1.0), |stroke| colour(stroke, ink));
        let wide = value(path, "strokeWidth").unwrap_or("1");
        svg += &format!(
            "<path d=\"{line}\" fill=\"{fill}\" fill-opacity=\"{clear}\" stroke=\"{stroke}\" stroke-opacity=\"{faint}\" \
             stroke-width=\"{wide}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>"
        );
    }
    svg + "</svg>"
}

fn draw(svg: &str, side: u32) -> ColorImage {
    let mut picture = tiny_skia::Pixmap::new(side.max(1), side.max(1)).expect("the size isn't zero");
    if let Ok(tree) = usvg::Tree::from_data(svg.as_bytes(), &usvg::Options::default(), &usvg::Resolvers::default()) {
        let scale = side as f32 / tree.size().width();
        resvg::render(&tree, tiny_skia::Transform::from_scale(scale, scale), &mut picture.as_mut());
    }
    ColorImage::from_rgba_premultiplied([picture.width() as usize, picture.height() as usize], picture.data())
}

/// For the window's title and the dock.
pub fn app_icon(side: u32) -> egui::IconData {
    let picture = draw(include_str!("../../brand/ketchi-app-icon-dark.svg"), side);
    let rgba = picture.pixels().iter().flat_map(|pixel| pixel.to_srgba_unmultiplied()).collect();
    egui::IconData { rgba, width: side, height: side }
}

/// For packaging: the icon as a file. A TIFF without any compression, as that is easy to write and `sips` reads it.
pub fn write_icon(file: &std::path::Path) -> std::io::Result<()> {
    let icon = app_icon(1024);
    let entries: [(u16, u16, u32, u32); 11] = [
        (256, 4, 1, icon.width),
        (257, 4, 1, icon.height),
        (258, 3, 1, 8),
        (259, 3, 1, 1),
        (262, 3, 1, 2),
        (273, 4, 1, 146),
        (277, 3, 1, 4),
        (278, 4, 1, icon.height),
        (279, 4, 1, icon.rgba.len() as u32),
        (284, 3, 1, 1),
        (338, 3, 1, 2),
    ];
    let mut tiff = b"II*\0\x08\0\0\0".to_vec();
    tiff.extend((entries.len() as u16).to_le_bytes());
    for (tag, kind, count, value) in entries {
        tiff.extend(tag.to_le_bytes());
        tiff.extend(kind.to_le_bytes());
        tiff.extend(count.to_le_bytes());
        tiff.extend(value.to_le_bytes());
    }
    tiff.extend([0; 4]);
    tiff.extend(&icon.rgba);
    std::fs::write(file, tiff)
}

/// Every drawing is made once for each size.
#[derive(Default)]
pub struct Art {
    made: HashMap<(&'static str, u32, bool), TextureHandle>,
}

impl Art {
    /// `tint` colours the white ones. White leaves a drawing as it is.
    pub fn paint(&mut self, ui: &Ui, name: &'static str, area: Rect, tint: Color32) {
        let side = (area.width() * ui.ctx().pixels_per_point()).round() as u32;
        let dark = ui.visuals().dark_mode;
        let texture = self.made.entry((name, side, dark)).or_insert_with(|| {
            let xml = DRAWINGS.iter().find(|(known, _)| *known == name).map_or("", |(_, xml)| xml);
            // Only the logo's eyes follow light and dark. The others get their colour from `tint`.
            let ink = if name == "logo" && !dark { "#141414" } else { "#FFFFFF" };
            ui.ctx().load_texture(name, draw(&to_svg(xml, ink), side), TextureOptions::LINEAR)
        });
        let whole = Rect::from_min_size(egui::Pos2::ZERO, vec2(1.0, 1.0));
        ui.painter().image(texture.id(), area, whole, tint);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_drawing_shows_something() {
        for (name, xml) in DRAWINGS {
            let picture = draw(&to_svg(xml, "#FFFFFF"), 48);
            let seen = picture.pixels().iter().filter(|pixel| pixel.a() > 100).count();
            assert!(seen > 40, "{name} has only {seen} visible points");
        }
    }
}
