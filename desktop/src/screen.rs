//! The first screen and its pages, laid out like the phone's.

use std::path::PathBuf;
use std::sync::mpsc::{channel, Receiver};
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use eframe::egui::{self, pos2, vec2, Align2, Color32, CornerRadius, Key, Rect, Sense, Ui, Vec2};
use eframe::glow;
use ketchi_core::{Match, Plan};
use ketchi_desktop::core::{Command, Remote, View};
use ketchi_desktop::mpv::Picture;
use ketchi_desktop::planner::Known;
use ketchi_desktop::watch::{WordsLook, WordsSize};
use ketchi_desktop::words::{clock, code_in, title_of};
use ketchi_link::{Reach, Reason, State};

use crate::art::Art;
use crate::dates;
use crate::look::{self, HEART, ON_PASTEL, WHITE};
use crate::player::Movie;
use crate::sky::Sky;
use crate::talk::Talk;

const COLUMN: f32 = 440.0;
const MOVIES: [&str; 14] = ["mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "3gp", "wmv", "flv", "mpg", "mpeg", "ogv"];
const SUBTITLES: [&str; 4] = ["srt", "vtt", "ass", "ssa"];

#[derive(Clone, Debug, PartialEq)]
enum Page {
    Connect,
    Forget,
    Settings,
    Movie,
    Date,
    PickDate(i64),
    Next,
    Watched(String, String),
    Words,
    Brightness,
    DeleteMessages,
    About,
}

enum Wanted {
    Movie,
    Subtitles,
}

pub struct Screen {
    remote: Remote,
    thread: Option<JoinHandle<()>>,
    art: Art,
    sky: Sky,
    talk: Talk,
    movie: Movie,
    pages: Vec<Page>,
    code: String,
    title: String,
    dialog: Option<(Wanted, Receiver<Option<PathBuf>>)>,
    copied: Option<Instant>,
    watched: bool,
    /// How much room the first screen needs at least.
    tall: f32,
}

/// What to say on the first screen, and what comes next.
struct Step {
    heading: &'static str,
    words: String,
    primary: (&'static str, Next),
    secondary: Option<(&'static str, Next)>,
}

#[derive(Clone, Copy)]
enum Next {
    Choose,
    Theirs,
    Connect,
    Watch,
    CallOver,
}

impl Screen {
    pub fn new(context: &eframe::CreationContext<'_>, remote: Remote, thread: JoinHandle<()>, picture: Picture) -> Screen {
        look::dress(&context.egui_ctx);
        Screen {
            remote,
            thread: Some(thread),
            art: Art::default(),
            sky: Sky::new(),
            talk: Talk::default(),
            movie: Movie::new(picture),
            pages: Vec::new(),
            code: String::new(),
            title: String::new(),
            dialog: None,
            copied: None,
            watched: false,
            tall: 560.0,
        }
    }

    fn send(&self, command: Command) {
        self.remote.send(command);
    }

    // ---- Files ----

    /// The system's own window for files. It runs beside ours, so the movie and the messages go on.
    fn choose_file(&mut self, ui: &Ui, frame: &eframe::Frame, wanted: Wanted) {
        if self.dialog.is_some() {
            return;
        }
        let dialog = rfd::AsyncFileDialog::new().set_parent(frame);
        let dialog = match wanted {
            Wanted::Movie => dialog.set_title("Choose a movie").add_filter("Movies", &MOVIES).add_filter("All files", &["*"]),
            Wanted::Subtitles => dialog.set_title("Choose subtitles").add_filter("Subtitles", &SUBTITLES),
        };
        let (sender, receiver) = channel();
        self.dialog = Some((wanted, receiver));
        let ctx = ui.ctx().clone();
        // macOS wants it to begin on this thread; waiting for the answer can happen anywhere.
        let answer = dialog.pick_file();
        std::thread::spawn(move || {
            let _ = sender.send(wait_for(answer).map(|file| file.path().to_owned()));
            ctx.request_repaint();
        });
    }

    fn take_files(&mut self, ui: &Ui, watching: bool) {
        if let Some(chosen) = self.dialog.as_ref().and_then(|(_, dialog)| dialog.try_recv().ok()) {
            let wanted = self.dialog.take().map(|(wanted, _)| wanted);
            match (wanted, chosen) {
                (Some(Wanted::Movie), Some(file)) => {
                    self.pages.clear();
                    self.send(Command::Choose(file));
                }
                (Some(Wanted::Subtitles), Some(file)) => self.send(Command::Subtitles(file)),
                _ => {}
            }
        }
        let dropped = ui.input(|input| input.raw.dropped_files.first().map(|file| file.path().to_owned()));
        if let Some(file) = dropped {
            let kind = file.extension().and_then(|kind| kind.to_str()).unwrap_or_default().to_lowercase();
            if watching && SUBTITLES.contains(&kind.as_str()) {
                self.send(Command::Subtitles(file));
            } else if !watching {
                self.pages.clear();
                self.send(Command::Choose(file));
            }
        }
    }

    // ---- The first screen ----

    fn home(&mut self, ui: &mut Ui, frame: &eframe::Frame, view: &View) {
        let area = ui.max_rect();
        let colours = look::colours(ui);
        let plan = plan(view);
        let paired = matches!(view.link, State::Paired { .. });
        self.sky.paint(ui, area, 1.0, colours.sheet);
        self.wind(ui);

        let step = step(view, plan);
        // What stays free goes around the logo, as on the phone, and a little below everything.
        let free = (area.height() - self.tall).max(0.0);
        let column = Rect::from_center_size(area.center(), vec2(COLUMN.min(area.width() - 48.0), area.height()));
        ui.scope_builder(egui::UiBuilder::new().max_rect(column), |ui| {
            let bars = egui::scroll_area::ScrollBarVisibility::AlwaysHidden;
            egui::ScrollArea::vertical().scroll_bar_visibility(bars).auto_shrink(false).show(ui, |ui| {
                let begin = ui.cursor().top();
                ui.add_space(38.0 + free * 0.42);
                let side = if area.height() < 640.0 { 84.0 } else { 116.0 };
                let (tile, _) = ui.allocate_exact_size(vec2(ui.available_width(), side), Sense::hover());
                let tile = Rect::from_center_size(tile.center(), Vec2::splat(side));
                ui.painter().rect_filled(tile, CornerRadius::same((side * 0.26) as u8), colours.popup);
                self.art.paint(ui, "logo", tile.shrink(side * 0.145), WHITE);
                ui.add_space(16.0 + free * 0.36);

                let known = plan.is_some_and(|plan| plan.partner.is_some());
                if paired && (known || matches!(view.link, State::Paired { reach } if reach != Reach::Offline)) {
                    self.partner(ui, view, plan);
                    ui.add_space(12.0);
                }
                look::heading(ui, step.heading);
                ui.add_space(6.0);
                look::quiet(ui, &step.words);
                ui.add_space(18.0);
                self.rows(ui, frame, view, plan, paired);
                ui.add_space(14.0);
                if look::primary(ui, step.primary.0) {
                    self.go(ui, frame, step.primary.1);
                }
                if let Some((words, next)) = step.secondary {
                    ui.add_space(4.0);
                    if look::secondary(ui, words) {
                        self.go(ui, frame, next);
                    }
                }
                ui.add_space(14.0);
                let tall = ui.cursor().top() - begin - free * 0.78;
                if (tall - self.tall).abs() > 0.5 {
                    self.tall = tall;
                    ui.ctx().request_repaint();
                }
            });
        });

        let top = Rect::from_min_size(pos2(area.right() - 116.0, area.top() + 12.0), vec2(104.0, 48.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(top).layout(egui::Layout::right_to_left(egui::Align::Center)), |ui| {
            if look::icon(ui, &mut self.art, "settings", 48.0, 24.0, WHITE, "Settings").clicked() {
                self.pages.push(Page::Settings);
            }
            if paired && look::icon(ui, &mut self.art, "say", 48.0, 24.0, WHITE, "Our messages").clicked() {
                self.talk.toggle();
            }
        });
    }

    /// The clouds move while somebody looks. Behind another window they rest.
    fn wind(&self, ui: &Ui) {
        let looks = ui.input(|input| input.viewport().focused.unwrap_or(true));
        ui.ctx().request_repaint_after(Duration::from_millis(if looks { 50 } else { 2_000 }));
    }

    /// Whether they are here, as on their side. Large and blue while they wait for us.
    fn partner(&mut self, ui: &mut Ui, view: &View, plan: Option<&Plan>) {
        let online = plan.is_some_and(|plan| plan.online);
        let waits = plan.is_some_and(|plan| plan.watching);
        let words = match () {
            () if waits => "Your bunny is waiting for you",
            () if online => "Your bunny is here",
            () if matches!(view.link, State::Paired { reach: Reach::Offline }) => "Your bunny hopped off for now",
            () => "Connected to your bunny",
        };
        let colours = look::colours(ui);
        let (fill, ink, size) = if waits { (HEART, ON_PASTEL, 17.0) } else { (colours.pill, colours.text, 14.0) };
        let galley = ui.painter().layout_no_wrap(words.into(), look::font(size, waits), ink);
        let online = online && !waits; // a light blue heart can't be seen on light blue
        let heart = if online { 24.0 } else { 0.0 };
        let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), galley.size().y + 18.0), Sense::hover());
        let pill = Rect::from_center_size(row.center(), vec2(galley.size().x + 34.0 + heart, row.height()));
        ui.painter().rect_filled(pill, 20, fill);
        if online {
            let at = pos2(pill.left() + 25.0, pill.center().y);
            self.art.paint(ui, "heart", Rect::from_center_size(at, Vec2::splat(18.0)), WHITE);
        }
        ui.painter().galley(pill.min + vec2(17.0 + heart, 9.0), galley, ink);
    }

    fn rows(&mut self, ui: &mut Ui, frame: &eframe::Frame, view: &View, plan: Option<&Plan>, paired: bool) {
        look::line(ui);
        if let Some(movie) = &view.carry_on {
            let left = ((movie.duration - movie.position + 30_000) / 60_000).max(1);
            let left = if left < 60 { format!("{left} min") } else { format!("{} h {} min", left / 60, left % 60) };
            let words = format!("{} · {left} left", title_of(&movie.name));
            if look::row(ui, &mut self.art, None, "Hop back in", &words, Some("carry_on")) {
                if paired {
                    self.send(Command::CarryOn);
                } else {
                    self.pages.push(Page::Connect);
                }
            }
            look::line(ui);
        }
        let movie = match &view.movie {
            _ if view.theirs => "From your bunny".to_owned(),
            Some(movie) => title_of(&movie.file_name().unwrap_or_default().to_string_lossy()),
            None => "Not chosen yet".to_owned(),
        };
        if look::row(ui, &mut self.art, None, "Movie", &movie, Some("chevron")) {
            if paired {
                self.pages.push(Page::Movie);
            } else {
                self.choose_file(ui, frame, Wanted::Movie);
            }
        }
        look::line(ui);
        if !paired {
            return;
        }
        let zone = plan.and_then(|plan| plan.partner.as_ref()).map(|partner| partner.zone.as_str());
        let date = date(plan).map(|date| format!("{}\n{}", dates::describe(date, zone), dates::countdown(date)));
        if look::row(ui, &mut self.art, None, "Movie date", date.as_deref().unwrap_or("Pick a day and time"), Some("chevron")) {
            self.pages.push(Page::Date);
        }
        look::line(ui);
        let next = match view.next.as_slice() {
            [] => "Your shared list of movies".into(),
            [one] => one.title.clone(),
            [one, more @ ..] => format!("{} and {} more", one.title, more.len()),
        };
        if look::row(ui, &mut self.art, None, "Watch next", &next, Some("chevron")) {
            self.pages.push(Page::Next);
        }
    }

    fn go(&mut self, ui: &Ui, frame: &eframe::Frame, next: Next) {
        match next {
            Next::Choose => self.choose_file(ui, frame, Wanted::Movie),
            Next::Theirs => self.send(Command::ChooseTheirs),
            Next::Connect => self.pages.push(Page::Connect),
            Next::Watch => self.send(Command::Watch),
            Next::CallOver => {
                ui.ctx().copy_text("I'm waiting for you in KetChi, bunny 🩵 Open it and we can start!".into());
                self.copied = Some(Instant::now());
            }
        }
    }

    // ---- Pages ----

    /// A page: a little sky, and a sheet with round corners.
    fn page(&mut self, ui: &mut Ui, frame: &eframe::Frame, view: &View, page: &Page) {
        let area = ui.max_rect();
        let colours = look::colours(ui);
        self.sky.paint(ui, area, 0.55, colours.sheet);
        self.wind(ui);
        // It comes up from a little below.
        let come = ui.ctx().animate_bool_with_time_and_easing(
            ui.scope_id().with(("page", format!("{page:?}").split('(').next())), true, 0.25, egui::emath::easing::cubic_out,
        );
        let top = area.top() + 92.0 + 40.0 * (1.0 - come);
        let round = CornerRadius { nw: 32, ne: 32, sw: 0, se: 0 };
        ui.painter().rect_filled(Rect::from_min_max(pos2(area.left(), top), area.max), round, colours.sheet);
        let back = Rect::from_min_size(area.min + vec2(12.0, 22.0), Vec2::splat(48.0));
        let mut leave = false;
        ui.scope_builder(egui::UiBuilder::new().max_rect(back), |ui| {
            leave = look::icon(ui, &mut self.art, "back", 48.0, 24.0, WHITE, "Back").clicked();
        });
        if leave || ui.input(|input| input.key_pressed(Key::Escape)) {
            self.back(view);
            return;
        }
        let column = Rect::from_min_max(pos2(area.center().x - COLUMN.min(area.width() - 48.0) / 2.0, top), pos2(area.center().x + COLUMN.min(area.width() - 48.0) / 2.0, area.bottom()));
        ui.scope_builder(egui::UiBuilder::new().max_rect(column), |ui| {
            ui.set_opacity(come);
            let bars = egui::scroll_area::ScrollBarVisibility::AlwaysHidden;
            egui::ScrollArea::vertical().scroll_bar_visibility(bars).auto_shrink(false).show(ui, |ui| {
                ui.add_space(30.0);
                match page {
                    Page::Connect => self.connect(ui, view),
                    Page::Forget => self.forget(ui),
                    Page::Settings => self.settings(ui, view),
                    Page::Movie => self.movie_page(ui, frame, view),
                    Page::Date => self.date_page(ui, view),
                    Page::PickDate(date) => self.pick_date(ui, view, *date),
                    Page::Next => self.next_page(ui, view),
                    Page::Watched(id, title) => {
                        title_and(ui, title, "");
                        for words in ["We watched it", "Take it off the list"] {
                            if look::row(ui, &mut self.art, None, words, "", None) {
                                self.send(Command::NextRemove(id.clone()));
                                self.pages.pop();
                            }
                        }
                    }
                    Page::Words => self.words_page(ui, view),
                    Page::Brightness => {
                        title_and(ui, "Light or dark", "");
                        for (words, dark) in [("Like this computer", None), ("Always light", Some(false)), ("Always dark", Some(true))] {
                            let now = if view.dark == dark { "Your choice" } else { "" };
                            if look::row(ui, &mut self.art, None, words, now, None) {
                                self.send(Command::Look(dark));
                            }
                        }
                    }
                    Page::DeleteMessages => {
                        title_and(ui, "Delete our messages", "Only from this computer. Your bunny keeps theirs.");
                        if look::primary(ui, "Delete them") {
                            self.send(Command::DeleteMessages);
                            self.pages.pop();
                        }
                        if look::secondary(ui, "Keep them") {
                            self.pages.pop();
                        }
                    }
                    Page::About => about(ui),
                }
                ui.add_space(24.0);
            });
        });
    }

    fn back(&mut self, view: &View) {
        if self.pages.pop() == Some(Page::Connect) && !matches!(view.link, State::Alone | State::Paired { .. }) {
            self.send(Command::Cancel);
        }
    }

    fn settings(&mut self, ui: &mut Ui, view: &View) {
        title_and(ui, "Settings", "");
        look::section(ui, "You two bunnies");
        let partner = match &view.link {
            State::Paired { reach: Reach::Offline } => "Your bunny doesn't have KetChi open right now.",
            State::Paired { reach: Reach::Helper } => "Connected through a helper, encrypted. Streaming a movie would be too slow.",
            State::Paired { reach: Reach::Direct } => "Straight from you to your bunny, encrypted.",
            _ => "Invite them, or type in their code",
        };
        if look::row(ui, &mut self.art, Some("set_partner"), "Your bunny", partner, None) {
            self.pages.push(if matches!(view.link, State::Paired { .. }) { Page::Forget } else { Page::Connect });
        }
        if look::row(ui, &mut self.art, Some("set_chat"), "Our messages", "Every sweet thing you two wrote", None) {
            self.pages.clear();
            self.talk.open = true;
        }
        look::section(ui, "Movies");
        let words = format!("{}, {}", words_name(view.words.0).0, size_name(view.words.1).to_lowercase());
        if look::row(ui, &mut self.art, Some("set_subtitles"), "How subtitles look", &words, None) {
            self.pages.push(Page::Words);
        }
        look::section(ui, "This computer");
        let dark = match view.dark {
            None => "Like this computer",
            Some(false) => "Always light",
            Some(true) => "Always dark",
        };
        if look::row(ui, &mut self.art, Some("set_dark"), "Light or dark", dark, None) {
            self.pages.push(Page::Brightness);
        }
        if look::row(ui, &mut self.art, Some("set_delete"), "Delete our messages", "", None) {
            self.pages.push(Page::DeleteMessages);
        }
        let version = concat!("Version ", env!("CARGO_PKG_VERSION"), ", an early test");
        if look::row(ui, &mut self.art, Some("set_about"), "About KetChi", version, None) {
            self.pages.push(Page::About);
        }
    }

    fn movie_page(&mut self, ui: &mut Ui, frame: &eframe::Frame, view: &View) {
        title_and(ui, "Your movies", "");
        let theirs = plan(view).and_then(|plan| plan.partner.as_ref()?.movie.as_ref());
        let name = theirs.map(|movie| title_of(&movie.name));
        let words = name.map_or("Watch it straight from them".into(), |name| format!("Watch {name} straight from them"));
        if look::row(ui, &mut self.art, None, "My bunny has it", &words, Some("chevron")) {
            self.send(Command::ChooseTheirs);
            self.pages.pop();
        }
        look::line(ui);
        if look::row(ui, &mut self.art, None, "Choose a movie", "From this computer. You can also drop it into the window.", Some("chevron")) {
            self.choose_file(ui, frame, Wanted::Movie);
        }
    }

    fn words_page(&mut self, ui: &mut Ui, view: &View) {
        title_and(ui, "How subtitles look", "");
        let (look_now, size_now) = view.words;
        for look in [WordsLook::Soft, WordsLook::Cloud, WordsLook::Cream, WordsLook::Sky] {
            let (name, about) = words_name(look);
            let about = if look == look_now { format!("{about}. Your choice") } else { about.into() };
            if look::row(ui, &mut self.art, None, name, &about, None) {
                self.send(Command::Words(look, size_now));
            }
        }
        look::section(ui, "Size");
        for size in [WordsSize::Small, WordsSize::Medium, WordsSize::Large] {
            if look::row(ui, &mut self.art, None, size_name(size), if size == size_now { "Your choice" } else { "" }, None) {
                self.send(Command::Words(look_now, size));
            }
        }
    }

    fn date_page(&mut self, ui: &mut Ui, view: &View) {
        let plan = plan(view);
        let zone = plan.and_then(|plan| plan.partner.as_ref()).map(|partner| partner.zone.clone());
        if let Some(date) = date(plan) {
            title_and(ui, "Movie date", &dates::describe(date, zone.as_deref()));
            if look::row(ui, &mut self.art, None, "Change the date", "", Some("chevron")) {
                self.pages.push(Page::PickDate(date));
            }
            if look::row(ui, &mut self.art, None, "Remove the date", "", None) {
                self.send(Command::Date(0));
                self.pages.pop();
            }
            return;
        }
        title_and(ui, "Movie date", "KetChi shows the time for both of you, even in different countries.");
        let days = dates::suggestions();
        for (name, at) in &days {
            if look::row(ui, &mut self.art, None, name, &dates::describe(*at, zone.as_deref()), None) {
                self.send(Command::Date(*at));
                self.pages.pop();
            }
        }
        if look::row(ui, &mut self.art, None, "Another day and time", "", Some("chevron")) {
            self.pages.push(Page::PickDate(days.first().map_or_else(dates::now, |(_, at)| *at)));
        }
    }

    fn pick_date(&mut self, ui: &mut Ui, view: &View, date: i64) {
        let zone = plan(view).and_then(|plan| plan.partner.as_ref()).map(|partner| partner.zone.clone());
        title_and(ui, "Another day and time", &dates::describe(date, zone.as_deref()));
        let mut now = date;
        for (name, days, minutes) in [("Day", 1, 0), ("Hour", 0, 60), ("Minutes", 0, 5)] {
            let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 60.0), Sense::hover());
            ui.painter().text(row.left_center() + vec2(8.0, 0.0), Align2::LEFT_CENTER, name, look::font(17.0, false), look::colours(ui).text);
            for (sign, by, right) in [("−", -1, 104.0), ("+", 1, 48.0)] {
                let place = Rect::from_center_size(pos2(row.right() - right + 24.0, row.center().y), Vec2::splat(44.0));
                let button = ui.interact(place, ui.scope_id().with((name, sign)), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
                let fill = if button.hovered() { HEART.gamma_multiply(0.5) } else { look::colours(ui).field };
                ui.painter().circle_filled(place.center(), 22.0, fill);
                ui.painter().text(place.center(), Align2::CENTER_CENTER, sign, look::font(22.0, false), look::colours(ui).text);
                if button.clicked() {
                    now = dates::moved(now, days * by, minutes * by);
                }
            }
            look::line(ui);
        }
        if let Some(last) = self.pages.last_mut() {
            *last = Page::PickDate(now);
        }
        ui.add_space(16.0);
        if date < dates::now() {
            look::quiet(ui, "That time has already passed.");
        } else if look::primary(ui, "Save the date") {
            self.send(Command::Date(date));
            self.pages.retain(|page| !matches!(page, Page::Date | Page::PickDate(_)));
        }
    }

    fn next_page(&mut self, ui: &mut Ui, view: &View) {
        let words = if view.next.is_empty() {
            "Collect the movies you two bunnies want to watch. You both see this list."
        } else {
            "You both see this list. Click a movie when you've watched it."
        };
        title_and(ui, "Watch next", words);
        for movie in &view.next {
            let whose = if movie.ours { "Your idea" } else { "Your bunny's idea" };
            if look::row(ui, &mut self.art, None, &movie.title, whose, None) {
                self.pages.push(Page::Watched(movie.id.clone(), movie.title.clone()));
            }
            look::line(ui);
        }
        ui.add_space(16.0);
        let field = look::field(ui, &mut self.title, "Name of a movie", 100);
        let enter = field.lost_focus() && ui.input(|input| input.key_pressed(Key::Enter));
        ui.add_space(12.0);
        if (look::primary(ui, "Add to our list") || enter) && !self.title.trim().is_empty() {
            let title = std::mem::take(&mut self.title);
            self.send(Command::NextAdd(title));
        }
    }

    // ---- Connecting ----

    fn connect(&mut self, ui: &mut Ui, view: &View) {
        match &view.link {
            State::Inviting { code } => {
                title_and(ui, "Your code", "Copy it and send it to your bunny. Keep this page open until they have typed it.");
                let galley = ui.painter().layout_no_wrap(format!("{} {}", &code[..4], &code[4..]), look::font(48.0, true), look::colours(ui).text);
                let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 84.0), Sense::hover());
                ui.painter().rect_filled(row, 16, look::colours(ui).field);
                ui.painter().galley(row.center() - galley.size() / 2.0, galley, WHITE);
                ui.add_space(18.0);
                let copied = self.copied.is_some_and(|at| at.elapsed() < Duration::from_secs(2));
                if look::primary(ui, if copied { "Copied ✓" } else { "Copy it with a download link" }) {
                    // The words are the phone's, so that every KetChi finds the code in them.
                    ui.ctx().copy_text(format!(
                        "Let's snuggle up and watch a movie together on KetChi 🐰🩵\n\nGet the app: \
                         https://github.com/artsbyankit/KetChi/releases/latest/download/KetChi.apk\n\nThen copy this message, open \
                         KetChi and tap \"Connect with your bunny\", then \"Type their code\".\n\nKetChi code: {} {}",
                        &code[..4],
                        &code[4..]
                    ));
                    self.copied = Some(Instant::now());
                }
                if look::secondary(ui, "New code") {
                    self.send(Command::NewCode);
                }
            }
            State::Asked { pictures } => {
                title_and(ui, "Is this your bunny?", "Ask them: do they see the same three pictures? If not, choose No.");
                show_pictures(ui, pictures);
                if look::primary(ui, "Yes, connect us") {
                    self.send(Command::Answer(true));
                }
                if look::secondary(ui, "No") {
                    self.send(Command::Answer(false));
                }
            }
            State::Looking => {
                title_and(ui, "Sniffing out your bunny", "This can take half a minute.");
                hop(ui, &mut self.art);
            }
            State::AwaitingYes { pictures } => {
                title_and(ui, "Found your bunny!", "Your bunny should see the same three pictures. Now they have to tap Yes.");
                show_pictures(ui, pictures);
                hop(ui, &mut self.art);
            }
            State::Failed { reason } => {
                let words = match reason {
                    Reason::NotFound => "KetChi couldn't find that code. Your bunny has to keep the page with the code open.",
                    Reason::Refused => "Your bunny tapped No.",
                    Reason::Lost => "The connection was lost. Please try again.",
                };
                title_and(ui, "That didn't work", words);
                if look::primary(ui, "Try again") {
                    self.send(Command::Cancel);
                }
            }
            State::Alone | State::Paired { .. } => {
                let words = "You only do this once. After that, everything goes straight from you to your bunny, encrypted. Nothing is kept in a cloud.";
                title_and(ui, "Connect with your bunny", words);
                if look::row(ui, &mut self.art, None, "Show my code", "Your bunny types it into their KetChi", Some("chevron")) {
                    self.send(Command::Invite);
                }
                look::line(ui);
                ui.add_space(20.0);
                let field = look::field(ui, &mut self.code, "Or paste your bunny's code or message here", 2_000);
                let found = code_in(&self.code);
                let enter = field.lost_focus() && ui.input(|input| input.key_pressed(Key::Enter));
                ui.add_space(12.0);
                if let Some(code) = found {
                    let words = format!("Connect with {} {}", &code[..4], &code[4..]);
                    if look::primary(ui, &words) || enter {
                        self.code.clear();
                        self.send(Command::Join(code));
                    }
                } else if enter && !self.code.is_empty() {
                    look::quiet(ui, "A code has 8 letters and numbers.");
                }
            }
        }
    }

    fn forget(&mut self, ui: &mut Ui) {
        let words = "Only this computer forgets it, so your bunny should do the same on theirs. You can connect again any time with a new code. Your movies stay.";
        title_and(ui, "Forget this connection?", words);
        if look::primary(ui, "Keep it") {
            self.pages.pop();
        }
        for (words, messages) in [("Forget, keep our messages", false), ("Forget and delete our messages", true)] {
            if look::secondary(ui, words) {
                self.send(Command::Forget { messages });
                self.pages.clear();
            }
        }
    }
}

fn plan(view: &View) -> Option<&Plan> {
    match &view.known {
        Known::Plan(plan) => Some(plan),
        _ => None,
    }
}

/// The next movie date. One from this morning or before is over.
fn date(plan: Option<&Plan>) -> Option<i64> {
    plan?.date.filter(|date| *date > dates::now() - 5 * 60 * 60_000)
}

/// The same steps in the same order as `showNextStep` on the phone.
fn step(view: &View, plan: Option<&Plan>) -> Step {
    let partner = plan.and_then(|plan| plan.partner.as_ref());
    let theirs = partner.and_then(|partner| partner.movie.as_ref());
    let online = plan.is_some_and(|plan| plan.online);
    let chosen = view.movie.is_some() || view.theirs;
    let say = |heading, words: &str, primary, secondary| Step { heading, words: words.into(), primary, secondary };
    let call_over = Some(("Copy a note to call them over", Next::CallOver));
    let start = ("Start watching", Next::Watch);

    if !matches!(view.link, State::Paired { .. }) {
        return say("Find your bunny", "Connect the two of you once, with a short code.", ("Connect with your bunny", Next::Connect), None);
    }
    if view.known == Known::Full {
        let words = "This connection has been used by somebody else. Make a new one to watch together.";
        return say("Two people are already in", words, ("Connect with your bunny", Next::Connect), None);
    }
    match theirs {
        Some(movie) if !chosen => {
            let words = format!("Your bunny chose {}.", title_of(&movie.name));
            return say("Pick a movie, bunnies", &words, ("Watch it from your bunny", Next::Theirs), Some(("Choose a movie", Next::Choose)));
        }
        None if !chosen => {
            let words = "You two snuggle up to it at the same second, wherever you are.";
            return say("Pick a movie, bunnies", words, ("Choose a movie", Next::Choose), None);
        }
        _ => {}
    }
    let different = !view.theirs && view.matching == Some(Match::Different);
    if plan.is_some_and(|plan| plan.watching) && !different {
        return say("Movie time, bunny!", "They're in the movie already. Hop in!", ("Hop in", Next::Watch), None);
    }
    if !online && (view.theirs || theirs.is_none()) {
        let words = "KetChi connects by itself as soon as your bunny opens it too.";
        return say("Waiting for your bunny", words, start, call_over);
    }
    if view.theirs {
        return say("Two bunnies, all ready", "The movie plays from your bunny's KetChi.", start, None);
    }
    let Some(theirs) = theirs else {
        let words = "They don't have the movie yet. They can also watch it straight from your computer.";
        return say("Your bunny is choosing", words, start, None);
    };
    if different {
        let words = format!("Your bunny chose {}.", title_of(&theirs.name));
        return say("You have different movies", &words, ("Choose another movie", Next::Choose), Some(("Start anyway", Next::Watch)));
    }
    if !online {
        return say("The burrow is ready", "You both have the movie. Only your bunny is missing.", start, call_over);
    }
    say("Two bunnies, all ready", "Start whenever you like. Your bunny can hop in at any time.", start, None)
}

pub fn words_name(look: WordsLook) -> (&'static str, &'static str) {
    match look {
        WordsLook::Soft => ("Soft", "White with a gentle shadow"),
        WordsLook::Cloud => ("Cloud", "On a round, see-through cloud"),
        WordsLook::Cream => ("Cream", "Warm, like an old movie"),
        WordsLook::Sky => ("Sky", "Dark on pastel blue"),
    }
}

fn size_name(size: WordsSize) -> &'static str {
    match size {
        WordsSize::Small => "Small",
        WordsSize::Medium => "Medium",
        WordsSize::Large => "Large",
    }
}

fn title_and(ui: &mut Ui, title: &str, words: &str) {
    look::heading(ui, title);
    if !words.is_empty() {
        ui.add_space(8.0);
        look::quiet(ui, words);
    }
    ui.add_space(20.0);
}

fn about(ui: &mut Ui) {
    let words = "Made for long-distance couples. Whenever you want to spend some time together, don't let the distance get in the way. \
                 Free, without ads, and open source.";
    title_and(ui, "About KetChi", words);
    look::section(ui, "Made with the help of");
    ui.add_space(8.0);
    look::quiet(ui, "mpv and FFmpeg (GPL and LGPL), egui, iroh, jiff, resvg and other Rust libraries under the MIT and Apache licences");
}

fn show_pictures(ui: &mut Ui, pictures: &str) {
    let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 96.0), Sense::hover());
    for (index, picture) in pictures.split(' ').enumerate() {
        let at = row.center() + vec2((index as f32 - 1.0) * 84.0, 0.0);
        ui.painter().text(at, Align2::CENTER_CENTER, picture, look::font(48.0, false), look::colours(ui).text);
    }
    ui.add_space(18.0);
}

/// While we wait: a heart that beats.
fn hop(ui: &mut Ui, art: &mut Art) {
    let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 90.0), Sense::hover());
    beat(ui, art, row.center(), 40.0);
}

pub fn beat(ui: &Ui, art: &mut Art, at: egui::Pos2, size: f32) {
    let time = ui.input(|input| input.time) as f32 % 0.9;
    let bump = |middle: f32| (-((time - middle) / 0.07).powi(2)).exp();
    let size = size * (1.0 + bump(0.1) * 0.14 + bump(0.3) * 0.22);
    // A few sizes only, as each one is drawn once and kept.
    art.paint(ui, "heart", Rect::from_center_size(at, Vec2::splat((size / 2.0).round() * 2.0)), WHITE);
    ui.ctx().request_repaint_after(Duration::from_millis(33));
}

/// Waits for one answer, without a whole library for it.
fn wait_for<T>(answer: impl std::future::Future<Output = T>) -> T {
    struct Unpark(std::thread::Thread);
    impl std::task::Wake for Unpark {
        fn wake(self: Arc<Self>) {
            self.0.unpark();
        }
    }
    let waker = Arc::new(Unpark(std::thread::current())).into();
    let mut answer = std::pin::pin!(answer);
    loop {
        match answer.as_mut().poll(&mut std::task::Context::from_waker(&waker)) {
            std::task::Poll::Ready(answer) => return answer,
            std::task::Poll::Pending => std::thread::park(),
        }
    }
}

impl eframe::App for Screen {
    fn ui(&mut self, ui: &mut Ui, frame: &mut eframe::Frame) {
        let view = self.remote.view();
        let watching = view.watching.is_some();
        // Over a movie everything is dark, as on the phone.
        look::follow_theme(ui.ctx(), if watching { Some(true) } else { view.dark });
        if watching != self.watched {
            self.watched = watching;
            self.talk.open = false;
            self.pages.clear();
            self.movie.begin();
        }
        if !matches!(view.link, State::Alone | State::Paired { .. }) && !self.pages.contains(&Page::Connect) {
            self.pages.push(Page::Connect);
        }
        if matches!(view.link, State::Paired { .. }) {
            self.pages.retain(|page| *page != Page::Connect); // it worked
        }
        self.take_files(ui, watching);
        egui::CentralPanel::no_frame().show(ui, |ui| {
            if let Some(status) = view.watching {
                if self.movie.show(ui, frame, &mut self.art, &mut self.talk, &self.remote, &view, status) {
                    self.choose_file(ui, frame, Wanted::Subtitles);
                }
            } else if let Some(page) = self.pages.last().cloned() {
                self.page(ui, frame, &view, &page);
            } else {
                self.home(ui, frame, &view);
                self.talk.show(ui, &mut self.art, &self.remote, &view, false);
            }
            if let (Some(note), false) = (&view.note, watching) {
                let area = ui.max_rect();
                look::pill(ui, pos2(area.center().x, area.top() + 44.0), note, 15.0, Color32::from_black_alpha(0xB3), WHITE, 420.0);
            }
            if self.copied.is_some_and(|at| at.elapsed() < Duration::from_secs(3)) && self.pages.is_empty() && !watching {
                let area = ui.max_rect();
                let words = "Copied. Paste it wherever the two of you chat.";
                look::pill(ui, pos2(area.center().x, area.top() + 44.0), words, 15.0, Color32::from_black_alpha(0xB3), WHITE, 420.0);
                ui.ctx().request_repaint_after(Duration::from_secs(1));
            }
        });
    }

    #[cfg(any(debug_assertions, feature = "drive"))]
    fn raw_input_hook(&mut self, ctx: &egui::Context, input: &mut egui::RawInput) {
        if let Some(event) = crate::drive::next_event() {
            input.events.push(event);
            ctx.request_repaint();
        }
    }

    fn on_exit(&mut self, gl: Option<&glow::Context>) {
        self.movie.close(gl);
        self.send(Command::Quit);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

/// What the position in the movie looks like in words.
pub fn place(at: i64, of: i64) -> String {
    format!("{} / {}", clock(at), clock(of))
}
