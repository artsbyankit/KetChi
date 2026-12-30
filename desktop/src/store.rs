//! What KetChi keeps on this computer: in a folder of its own, and never in a cloud.

use std::fs::{File, TryLockError};
use std::io;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

/// Where everything is kept. `KETCHI_FOLDER` puts it somewhere else, for a second KetChi on the same computer.
pub fn folder() -> io::Result<PathBuf> {
    let from = |name: &str| std::env::var_os(name).filter(|value| !value.is_empty()).map(PathBuf::from);
    let folder = from("KETCHI_FOLDER").or_else(|| {
        if cfg!(target_os = "macos") {
            from("HOME").map(|home| home.join("Library/Application Support/KetChi"))
        } else if cfg!(windows) {
            from("APPDATA").map(|data| data.join("KetChi"))
        } else {
            from("XDG_DATA_HOME").or_else(|| from("HOME").map(|home| home.join(".local/share"))).map(|data| data.join("ketchi"))
        }
    });
    let folder = folder.ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "no home folder"))?;
    std::fs::create_dir_all(&folder)?;
    // The key to the partner's KetChi is in there.
    #[cfg(unix)]
    std::fs::set_permissions(&folder, std::os::unix::fs::PermissionsExt::from_mode(0o700))?;
    Ok(folder)
}

/// Two KetChis with the same key would push each other out of the connection. Keep the file for as long as the app runs.
/// `None` means that another one is open already.
pub fn only_one(folder: &Path) -> io::Result<Option<File>> {
    let file = File::options().create(true).truncate(false).write(true).open(folder.join("open"))?;
    match file.try_lock() {
        Ok(()) => Ok(Some(file)),
        Err(TryLockError::WouldBlock) => Ok(None),
        Err(TryLockError::Error(error)) => Err(error),
    }
}

/// Replacing the file in one step means a crash can't leave half of it.
pub fn write(file: &Path, content: &[u8]) -> io::Result<()> {
    let new = file.with_extension("new");
    std::fs::write(&new, content)?;
    std::fs::rename(new, file)
}

#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Who we are in the room, as the phones have it.
    pub client_id: String,
    /// The room that the waiting letters are for.
    pub room: Option<String>,
    pub volume: Option<f64>,
    pub movie: Option<PathBuf>,
    /// Always dark or always light, if the viewer wants it so.
    pub dark: Option<bool>,
    pub words_look: crate::watch::WordsLook,
    pub words_size: crate::watch::WordsSize,
    /// Where each movie was left, newest last.
    pub places: Vec<(PathBuf, i64)>,
}

const MOST_PLACES: usize = 50;

impl Settings {
    pub fn read(folder: &Path) -> Settings {
        let read = std::fs::read(folder.join("settings.json")).ok();
        let mut settings: Settings = read.and_then(|json| serde_json::from_slice(&json).ok()).unwrap_or_default();
        if settings.client_id.len() != 36 {
            settings.client_id = uuid::Uuid::new_v4().to_string();
            settings.save(folder);
        }
        settings
    }

    /// Without room on the disk, the change only lasts until KetChi is closed.
    pub fn save(&self, folder: &Path) {
        if let Ok(json) = serde_json::to_vec_pretty(self) {
            let _ = write(&folder.join("settings.json"), &json);
        }
    }

    pub fn place(&self, movie: &Path) -> i64 {
        self.places.iter().rev().find(|(path, _)| path == movie).map_or(0, |(_, place)| *place)
    }

    /// A movie that was only begun or is almost over starts from the beginning next time.
    pub fn left(&mut self, movie: &Path, place: i64, duration: i64) {
        self.places.retain(|(path, _)| path != movie);
        if place > 10_000 && place < duration - duration / 50 {
            self.places.push((movie.to_owned(), place));
        }
        if self.places.len() > MOST_PLACES {
            self.places.remove(0);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_survive_a_restart_and_damage() {
        let folder = std::env::temp_dir().join(format!("ketchi-settings-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&folder).unwrap();
        let mut settings = Settings::read(&folder);
        settings.left(Path::new("a.mkv"), 60_000, 600_000);
        settings.left(Path::new("b.mkv"), 599_000, 600_000);
        settings.save(&folder);
        let again = Settings::read(&folder);
        assert_eq!(again.client_id, settings.client_id);
        assert_eq!((again.place(Path::new("a.mkv")), again.place(Path::new("b.mkv"))), (60_000, 0));
        std::fs::write(folder.join("settings.json"), b"{ half").unwrap();
        assert_eq!(Settings::read(&folder).client_id.len(), 36);

        let first = only_one(&folder).unwrap();
        assert!(first.is_some() && only_one(&folder).unwrap().is_none());
        std::fs::remove_dir_all(folder).unwrap();
    }
}
