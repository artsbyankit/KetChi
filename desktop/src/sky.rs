//! The soft sky behind the first screen: the same clouds, wind and colours as on the phone, painted by the graphics chip.

use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use eframe::egui::{self, Color32, Rect, Ui};
use eframe::egui_glow;
use eframe::glow::{self, HasContext};

/// GradientView.kt has the same, in Android's own dialect.
const CLOUDS: &str = r"
uniform vec2 size;
uniform vec2 corner;
uniform float time;
uniform vec3 top;
uniform vec3 middle;
uniform vec4 pale;
uniform vec4 deep;
uniform vec3 end;
out vec4 shown;

float mixed(float n) { return mod((n * 34.0 + 1.0) * n, 289.0); }
float chance(vec2 cell) { return mixed(mixed(mod(cell.x, 289.0)) + mod(cell.y, 289.0)) / 289.0; }

float soft(vec2 p) {
    vec2 cell = floor(p);
    vec2 f = fract(p);
    f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    return mix(mix(chance(cell), chance(cell + vec2(1, 0)), f.x),
               mix(chance(cell + vec2(0, 1)), chance(cell + vec2(1, 1)), f.x), f.y);
}

float cloud(vec2 p) { return soft(p) * 0.80 + soft(p * 1.9 + 7.1) * 0.20; }

void main() {
    vec2 at = vec2(gl_FragCoord.x - corner.x, size.y - (gl_FragCoord.y - corner.y));
    vec2 p = at / size;
    if (p.y > 0.66) { shown = vec4(end, 1.0); return; }
    vec2 q = vec2(p.x * 1.05, p.y * 1.9) + 40.0;
    q.x -= time * 0.035 + 0.12 * sin(time * 0.11);
    vec2 bend = vec2(cloud(q + vec2(0, time * 0.030)), cloud(q + vec2(5.2, 1.3 - time * 0.024)));
    float c = cloud(q + 1.7 * (bend - 0.5) + vec2(time * 0.012, 0));
    vec3 colour = mix(top, middle, min(p.y / 0.7, 1.0));
    colour = mix(colour, deep.rgb, deep.a * smoothstep(0.62, 0.18, c));
    colour = mix(colour, pale.rgb, pale.a * smoothstep(0.42, 0.88, c));
    float hide = smoothstep(0.24, 0.66, p.y);
    float grain = (chance(floor(at)) - 0.5) / 160.0;
    shown = vec4(mix(colour, end, hide) + vec3(grain * (1.0 - hide)), 1.0);
}";

const CORNERS: &str = r"
void main() {
    vec2 at = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    gl_Position = vec4(at, 0.0, 1.0);
}";

/// How far the hue has turned at the end of each equal part of half an hour, as in SkyColour.kt.
const TURNS: [f32; 13] = [0.0, 25.0, 50.0, 74.0, 96.0, 114.0, 126.0, 133.0, 294.0, 306.0, 324.0, 345.0, 360.0];
const ROUND_MS: u128 = 30 * 60_000;

/// It goes by the clock, so both of them have the same sky at the same moment, wherever they are.
fn turned(now: u128) -> f32 {
    let part = (now % ROUND_MS) as f32 / ROUND_MS as f32 * 12.0;
    let step = (part as usize).min(11);
    TURNS[step] + (TURNS[step + 1] - TURNS[step]) * (part - step as f32)
}

fn brightness([r, g, b]: [f32; 3]) -> f32 {
    let linear = |part: f32| if part <= 0.04045 { part / 12.92 } else { ((part + 0.055) / 1.055).powf(2.4) };
    0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b) + 0.02
}

fn from_hsv(hue: f32, saturation: f32, value: f32) -> [f32; 3] {
    let part = |n: f32| {
        let k = (n + hue / 60.0) % 6.0;
        value - value * saturation * k.min(4.0 - k).clamp(0.0, 1.0)
    };
    [part(5.0), part(3.0), part(1.0)]
}

/// The colour with its hue turned, and about as bright to the eye as before, so words on it stay as readable.
fn turn(colour: Color32, by: f32) -> [f32; 3] {
    let [r, g, b, _] = colour.to_srgba_unmultiplied().map(|part| f32::from(part) / 255.0);
    let (most, least) = (r.max(g).max(b), r.min(g).min(b));
    let range = most - least;
    if by == 0.0 || most == 0.0 || range / most < 0.02 {
        return [r, g, b];
    }
    let hue = if most == r {
        60.0 * ((g - b) / range).rem_euclid(6.0)
    } else if most == g {
        60.0 * ((b - r) / range + 2.0)
    } else {
        60.0 * ((r - g) / range + 4.0)
    };
    let hue = (hue + by) % 360.0;
    // Strong colours look harsh in anything but blue.
    let saturation = range / most * (1.0 - 0.32 * (by.min(360.0 - by) / 60.0).min(1.0));
    let bright = brightness(from_hsv(hue, saturation, most));
    let limit = brightness([r, g, b]) * 1.35;
    let value = if bright > limit { most * (limit / bright).powf(1.0 / 2.2) } else { most };
    from_hsv(hue, saturation, value)
}

pub struct Sky {
    /// Made with the first picture. `None` inside means that this computer can't.
    program: Arc<Mutex<Option<Option<(glow::Program, glow::VertexArray)>>>>,
}

impl Sky {
    pub fn new() -> Sky {
        Sky { program: Arc::default() }
    }

    /// `reach` is how much of the height the colours take up.
    pub fn paint(&self, ui: &Ui, area: Rect, reach: f32, end: Color32) {
        ui.painter().rect_filled(area, 0, end);
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis());
        let by = turned(now);
        let rgb = |r, g, b| Color32::from_rgb(r, g, b);
        let (top, middle, pale, deep) = if ui.visuals().dark_mode {
            (rgb(0x19, 0x51, 0xFC), rgb(0x0B, 0x2C, 0xB1), (rgb(0x93, 0xB6, 0xE7), 0.55), (rgb(0x0B, 0x2C, 0xB1), 0.95))
        } else {
            (rgb(0x37, 0x81, 0xFC), rgb(0x2E, 0x9B, 0xE8), (rgb(0xCB, 0xE9, 0xFD), 0.85), (rgb(0x19, 0x51, 0xFC), 0.95))
        };
        let (top, middle) = (turn(top, by), turn(middle, by));
        let (pale, deep) = ((turn(pale.0, by), pale.1), (turn(deep.0, by), deep.1));
        let end = turn(end, 0.0);
        // Starts over after some hours, as large numbers would make it jerk.
        let time = (now % 7_200_000) as f32 / 1_000.0;
        let program = self.program.clone();
        let paint = egui_glow::CallbackFn::new(move |info, painter| {
            let gl = painter.gl();
            let mut program = program.lock().unwrap();
            let Some((program, corners)) = program.get_or_insert_with(|| build(gl)) else { return };
            let view = info.viewport_in_pixels();
            // SAFETY: egui has made the window's OpenGL context current, and the program belongs to it.
            unsafe {
                let place = |name| gl.get_uniform_location(*program, name);
                gl.use_program(Some(*program));
                gl.uniform_2_f32(place("size").as_ref(), view.width_px as f32, view.height_px as f32 * reach);
                let below = view.from_bottom_px as f32 + view.height_px as f32 * (1.0 - reach);
                gl.uniform_2_f32(place("corner").as_ref(), view.left_px as f32, below);
                gl.uniform_1_f32(place("time").as_ref(), time);
                for (name, [r, g, b]) in [("top", top), ("middle", middle), ("end", end)] {
                    gl.uniform_3_f32(place(name).as_ref(), r, g, b);
                }
                for (name, ([r, g, b], alpha)) in [("pale", pale), ("deep", deep)] {
                    gl.uniform_4_f32(place(name).as_ref(), r, g, b, alpha);
                }
                gl.disable(glow::BLEND);
                gl.bind_vertex_array(Some(*corners));
                gl.draw_arrays(glow::TRIANGLES, 0, 3);
                gl.bind_vertex_array(None);
                gl.enable(glow::BLEND);
            }
        });
        ui.painter().add(egui::PaintCallback { rect: area, callback: Arc::new(paint) });
    }
}

fn build(gl: &glow::Context) -> Option<(glow::Program, glow::VertexArray)> {
    let head = if gl.version().is_embedded { "#version 300 es\nprecision highp float;\n" } else { "#version 140\n" };
    // SAFETY: as in `paint`.
    unsafe {
        let program = gl.create_program().ok()?;
        for (kind, text) in [(glow::VERTEX_SHADER, CORNERS), (glow::FRAGMENT_SHADER, CLOUDS)] {
            let shader = gl.create_shader(kind).ok()?;
            gl.shader_source(shader, &format!("{head}{text}"));
            gl.compile_shader(shader);
            if !gl.get_shader_compile_status(shader) {
                eprintln!("no clouds on this computer: {}", gl.get_shader_info_log(shader));
                return None;
            }
            gl.attach_shader(program, shader);
            gl.delete_shader(shader);
        }
        gl.link_program(program);
        gl.get_program_link_status(program).then_some(())?;
        Some((program, gl.create_vertex_array().ok()?))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_sky_goes_round_and_never_gets_much_brighter() {
        assert_eq!((turned(0), turned(ROUND_MS)), (0.0, 0.0));
        let blue = Color32::from_rgb(0x19, 0x51, 0xFC);
        let before = turn(blue, 0.0);
        for minute in 0..30 {
            let now = turn(blue, turned(minute * 60_000));
            assert!(now.iter().all(|part| (0.0..=1.0).contains(part)), "{now:?}");
            assert!(brightness(now) < brightness(before) * 1.45, "minute {minute}: {now:?}");
        }
    }
}
