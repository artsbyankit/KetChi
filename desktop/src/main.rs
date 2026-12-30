#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
//! KetChi's window. What happens behind it is in `ketchi_desktop::core`.

mod art;
mod dates;
#[cfg(any(debug_assertions, feature = "drive"))]
mod drive;
mod look;
mod play;
mod player;
mod screen;
mod sky;
mod talk;

use std::sync::Arc;

use eframe::egui;
use ketchi_desktop::{core, mpv, store};

/// When something needed is missing, a window says so. Somebody who double-clicked KetChi sees no terminal.
fn sorry(words: String) {
    eprintln!("{words}");
    rfd::MessageDialog::new().set_title("KetChi").set_description(words).set_level(rfd::MessageLevel::Warning).show();
}

fn main() {
    let mut arguments = std::env::args().skip(1);
    if let (Some("--icon"), Some(file)) = (arguments.next().as_deref(), arguments.next()) {
        if let Err(error) = art::write_icon(file.as_ref()) {
            eprintln!("{error}");
            std::process::exit(1);
        }
        return;
    }
    let folder = match store::folder() {
        Ok(folder) => folder,
        Err(error) => return sorry(format!("KetChi can't keep anything on this computer: {error}")),
    };
    let _open = match store::only_one(&folder) {
        Ok(Some(open)) => open,
        Ok(None) => return sorry("KetChi is open already.".into()),
        Err(error) => return sorry(format!("KetChi can't keep anything on this computer: {error}")),
    };
    if let Err(problem) = mpv::check() {
        let advice = if cfg!(target_os = "macos") {
            "Install IINA, a free player, from iina.io. KetChi uses the engine inside it."
        } else if cfg!(windows) {
            "Put libmpv-2.dll into the folder that KetChi is in."
        } else {
            "Install it with your system's software app. The package is called libmpv2 or mpv-libs."
        };
        return sorry(format!("{problem}\n\n{advice}"));
    }

    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("KetChi")
            .with_app_id("app.ketchi.desktop")
            .with_icon(Arc::new(art::app_icon(256)))
            .with_inner_size([1120.0, 740.0])
            .with_min_inner_size([660.0, 520.0]),
        renderer: eframe::Renderer::Glow,
        ..Default::default()
    };
    let made = eframe::run_native(
        "KetChi",
        options,
        Box::new(move |context| {
            let engine = mpv::Engine::new(true)?;
            let find = context.get_proc_address.clone().ok_or("there is no OpenGL")?;
            let window = context.egui_ctx.clone();
            let picture = engine.picture(&*find, move || window.request_repaint())?;
            let window = context.egui_ctx.clone();
            let (remote, thread) = core::start(&folder, engine, move || window.request_repaint())?;
            #[cfg(any(debug_assertions, feature = "drive"))]
            drive::start(remote.clone(), context.egui_ctx.clone());
            Ok(Box::new(screen::Screen::new(context, remote, thread, picture)))
        }),
    );
    if let Err(error) = made {
        sorry(format!("KetChi can't open its window: {error}"));
    }
}
