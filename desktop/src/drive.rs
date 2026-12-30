//! For trying the window without a hand on the mouse, in debug builds only. Set `KETCHI_DRIVE` and type `invite`,
//! `join CODE`, `yes`, `open FILE`, `theirs`, `watch`, `play`, `pause`, `seek MS`, `say WORDS`, `leave`, `quit`, `state`
//! or `shot FILE.bmp`. `click X Y`, `down X Y`, `up X Y`, `move X Y`, `type WORDS` and `key NAME` do what a hand would.

use std::io::BufRead;

use std::sync::Mutex;

use eframe::egui;
use ketchi_desktop::core::{Command, Remote};

static EVENTS: Mutex<Vec<egui::Event>> = Mutex::new(Vec::new());

/// One at a time, as a click needs a frame between pressing and letting go.
pub fn next_event() -> Option<egui::Event> {
    let mut events = EVENTS.lock().unwrap();
    (!events.is_empty()).then(|| events.remove(0))
}

fn events(word: &str, rest: &str) -> Vec<egui::Event> {
    let modifiers = egui::Modifiers::NONE;
    let numbers: Vec<f32> = rest.split(' ').filter_map(|number| number.parse().ok()).collect();
    let button = |pressed| egui::Event::PointerButton {
        pos: egui::pos2(numbers[0], numbers[1]),
        button: egui::PointerButton::Primary,
        pressed,
        modifiers,
    };
    match (word, numbers.as_slice()) {
        ("move", [x, y]) => vec![egui::Event::PointerMoved(egui::pos2(*x, *y))],
        ("click", [x, y]) => vec![egui::Event::PointerMoved(egui::pos2(*x, *y)), button(true), button(false)],
        ("down", [_, _]) => vec![button(true)],
        ("up", [_, _]) => vec![button(false)],
        ("type", _) => vec![egui::Event::Text(rest.into())],
        ("key", _) => {
            let key = |pressed, key| egui::Event::Key { key, physical_key: None, pressed, repeat: false, modifiers };
            egui::Key::from_name(rest).map_or(Vec::new(), |name| vec![key(true, name), key(false, name)])
        }
        _ => Vec::new(),
    }
}

pub fn start(remote: Remote, ctx: egui::Context) {
    if std::env::var_os("KETCHI_DRIVE").is_none() {
        return;
    }
    std::thread::spawn(move || {
        for line in std::io::stdin().lock().lines().map_while(Result::ok) {
            let (word, rest) = line.split_once(' ').unwrap_or((&line, ""));
            let command = match word {
                "invite" => Command::Invite,
                "join" => Command::Join(rest.into()),
                "yes" => Command::Answer(true),
                "open" => Command::Choose(rest.into()),
                "theirs" => Command::ChooseTheirs,
                "watch" => Command::Watch,
                "play" => Command::Playing(true),
                "pause" => Command::Playing(false),
                "seek" => Command::Seek(rest.parse().unwrap_or(0)),
                "say" => Command::Say(rest.into()),
                "leave" => Command::Leave,
                "light" => Command::Look(Some(false)),
                "dark" => Command::Look(Some(true)),
                "next" => Command::NextAdd(rest.into()),
                "date" => Command::Date(rest.parse().unwrap_or(0)),
                "pin" => Command::Pin(rest.into()),
                "carry" => Command::CarryOn,
                "hide" => {
                    let (at, words) = rest.split_once(' ').unwrap_or((rest, ""));
                    Command::Hide { at: at.parse().unwrap_or(0), words: words.into() }
                }
                "quit" => {
                    ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                    ctx.request_repaint();
                    continue;
                }
                "state" => {
                    let view = remote.view();
                    let clock = std::time::SystemTime::now().checked_sub(view.seen.elapsed()).unwrap();
                    let clock = clock.duration_since(std::time::UNIX_EPOCH).unwrap().as_millis();
                    println!(
                        "{clock} {:?} {:?} {:?} known={:?} said={:?} next={:?} pinned={:?} carry={:?} note={:?} chapters={}",
                        view.link, view.watching, view.now, view.known, view.lines.last(), view.next, view.pinned, view.carry_on, view.note,
                        view.chapters.len()
                    );
                    continue;
                }
                "shot" => {
                    shoot(&ctx, rest.to_owned());
                    continue;
                }
                _ => {
                    for event in events(word, rest) {
                        // Also while the window is covered. The wish has to be known a frame before it counts.
                        ctx.send_viewport_cmd(egui::ViewportCommand::RequestPaintWhileHidden);
                        ctx.request_repaint();
                        std::thread::sleep(std::time::Duration::from_millis(60));
                        EVENTS.lock().unwrap().push(event);
                        ctx.request_repaint();
                        std::thread::sleep(std::time::Duration::from_millis(60));
                    }
                    continue;
                }
            };
            remote.send(command);
        }
    });
}

fn shoot(ctx: &egui::Context, file: String) {
    ctx.request_screenshot(move |picture| {
        let [width, height] = picture.resolution();
        let row = (width * 3).div_ceil(4) * 4;
        let mut bmp = b"BM".to_vec();
        bmp.extend(((54 + row * height) as u32).to_le_bytes());
        bmp.extend([0; 4]);
        bmp.extend(54_u32.to_le_bytes());
        bmp.extend(40_u32.to_le_bytes());
        bmp.extend((width as i32).to_le_bytes());
        bmp.extend((height as i32).to_le_bytes());
        bmp.extend([1, 0, 24, 0]);
        bmp.extend([0; 24]);
        for y in (0..height).rev() {
            let begin = bmp.len();
            for pixel in &picture.pixels()[y * width..(y + 1) * width] {
                bmp.extend([pixel.b(), pixel.g(), pixel.r()]);
            }
            bmp.resize(begin + row, 0);
        }
        println!("shot: {:?}", std::fs::write(&file, bmp));
    });
    ctx.request_repaint();
}
