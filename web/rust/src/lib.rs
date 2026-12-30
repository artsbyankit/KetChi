//! KetChi in a browser: the encrypted connection to the partner's phone, and staying in step.
//!
//! A browser can't be called, so it always types the code and the phone always runs the relay.
//! Everything travels on the same connection as between two phones; see `rust/link`.
//! JavaScript only draws the screens. It hears from here through one function: `event(kind, content)`.

mod link;
mod pair;
mod party;

use std::rc::Rc;

use js_sys::{Function, Promise, Uint8Array};
use sha2::{Digest, Sha256};
use wasm_bindgen::prelude::*;
use wasm_bindgen_futures::future_to_promise;

use link::{Link, Trouble};
use party::Party;

pub(crate) type Failure = Box<dyn std::error::Error + Send + Sync>;

#[wasm_bindgen]
pub struct KetChi {
    link: Rc<Link>,
    party: Option<Party>,
}

#[wasm_bindgen]
impl KetChi {
    /// `saved` is what the last `save` event contained, or empty the first time.
    #[wasm_bindgen(constructor)]
    pub fn new(saved: &str, event: Function) -> KetChi {
        KetChi {
            link: Link::start(saved, event),
            party: None,
        }
    }

    /// Where we are with the partner, as JSON.
    pub fn state(&self) -> String {
        self.link.state()
    }

    /// The room the two share, once they are paired.
    pub fn room(&self) -> Option<String> {
        self.link.partner().map(|partner| partner.room)
    }

    #[wasm_bindgen(js_name = clientId)]
    pub fn client_id(&self) -> String {
        self.link.client_id()
    }

    pub fn join(&self, code: &str) {
        self.link.join(code);
    }

    pub fn cancel(&self) {
        self.link.cancel();
    }

    pub fn forget(&mut self) {
        self.party = None;
        self.link.forget();
    }

    /// The page is visible again, or the network has changed.
    pub fn wake(&self) {
        self.link.wake();
        if let Some(party) = &self.party {
            party.wake();
        }
    }

    /// Asks the relay on the partner's phone. Fails with "offline" or with the relay's status.
    pub fn request(&self, method: String, path: String, body: String) -> Promise {
        let link = self.link.clone();
        future_to_promise(async move {
            match link.request(&method, &path, body.as_bytes(), 40).await {
                Ok(answer) => Ok(Uint8Array::from(answer.as_slice()).into()),
                Err(Trouble::Offline) => Err("offline".into()),
                Err(Trouble::Status(status)) => Err(status.to_string().into()),
            }
        })
    }

    /// Enters the movie. Leaves the one before, if any.
    pub fn enter(&mut self) {
        self.party = Party::enter(&self.link);
    }

    pub fn leave(&mut self) {
        if let Some(party) = self.party.take() {
            party.leave();
        }
    }

    pub fn opened(&self, duration: f64, position: f64) {
        if let Some(party) = &self.party {
            party.opened(duration as i64, position as i64);
        }
    }

    pub fn acted(&self, playing: bool, position: f64) {
        if let Some(party) = &self.party {
            party.viewer_acted(playing, position as i64);
        }
    }

    /// What the player should do: playing (-1 for as it is), where to jump (-1 for nowhere), speed, status.
    pub fn tick(&self, position: f64, buffering: bool) -> Vec<f64> {
        match &self.party {
            Some(party) => party.tick(position as i64, buffering).to_vec(),
            None => vec![-1.0, -1.0, 1.0, 0.0],
        }
    }

    /// The latest news from the room, as JSON.
    pub fn snapshot(&self) -> Option<String> {
        self.party.as_ref()?.snapshot()
    }

    /// Another action for the room, as JSON, such as a pinned message.
    pub fn act(&self, action: &str) {
        if let (Some(party), Ok(action)) = (&self.party, serde_json::from_str(action)) {
            party.act(action);
        }
    }

    pub fn signal(&self, text: String) {
        if let Some(party) = &self.party {
            party.signal(text);
        }
    }
}

/// Recognises a movie by 64 parts of it. Gives the same answer as `fingerprint` in `rust/client`.
#[wasm_bindgen]
pub struct Fingerprint(Sha256);

#[wasm_bindgen]
impl Fingerprint {
    #[wasm_bindgen(constructor)]
    pub fn new(size: f64) -> Fingerprint {
        Fingerprint(Sha256::new_with_prefix((size as u64).to_le_bytes()))
    }

    pub fn add(&mut self, part: &[u8]) {
        self.0.update(part);
    }

    pub fn finish(self) -> String {
        let hash = self.0.finalize();
        hash.iter().map(|byte| format!("{byte:02x}")).collect()
    }
}
