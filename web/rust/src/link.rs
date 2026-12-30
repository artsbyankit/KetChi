//! The connection to the partner's phone, and requests to the relay that runs there.

use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::time::Duration;

use iroh::endpoint::{presets, Connection, QuicTransportConfig};
use iroh::{Endpoint, EndpointId, SecretKey};
use js_sys::Function;
use n0_future::time::{sleep, timeout};
use serde::{Deserialize, Serialize};
use tokio::sync::{watch, Notify};
use wasm_bindgen::JsValue;
use wasm_bindgen_futures::spawn_local;

use crate::{pair, Failure};

const LINK: &[u8] = b"ketchi/link/1";
const DIAL_FOR: Duration = Duration::from_secs(20);
const DIAL_AGAIN: Duration = Duration::from_secs(3);
const GONE_AFTER: Duration = Duration::from_secs(12);
const WAIT_FOR_LINK: Duration = Duration::from_secs(4);
const MOST_BYTES: usize = 2 * 1024 * 1024;

#[derive(Clone, Serialize, Deserialize)]
struct Saved {
    key: [u8; 32],
    /// How the relay tells the two of us apart.
    client: String,
    partner: Option<Partner>,
}

#[derive(Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Partner {
    pub id: EndpointId,
    pub room: String,
}

/// The same names as in `rust/link`, without those of a phone that shows a code.
#[derive(Clone, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub(crate) enum State {
    Alone,
    Looking,
    AwaitingYes { pictures: String },
    Failed { reason: Reason },
    Paired { reach: &'static str },
}

#[derive(Clone, Copy, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Reason {
    NotFound,
    Refused,
    Lost,
}

#[derive(Debug, PartialEq)]
pub(crate) enum Trouble {
    Offline,
    Status(u16),
}

pub(crate) struct Link {
    saved: RefCell<Saved>,
    pairing: RefCell<Option<State>>,
    /// Goes up with each try to pair, so that an older one ends.
    attempt: Cell<u32>,
    attempts: Notify,
    endpoint: watch::Sender<Option<Endpoint>>,
    connection: watch::Sender<Option<Connection>>,
    changed: Notify,
    event: Function,
}

fn new_client() -> String {
    let random = SecretKey::generate().to_bytes();
    let hex: String = random[..16].iter().map(|b| format!("{b:02x}")).collect();
    let part = |from: usize, to: usize| &hex[from..to];
    let parts = [
        part(0, 8),
        part(8, 12),
        part(12, 16),
        part(16, 20),
        part(20, 32),
    ];
    parts.join("-")
}

impl Link {
    pub fn start(saved: &str, event: Function) -> Rc<Link> {
        let known = serde_json::from_str(saved).ok();
        let new = known.is_none();
        let link = Rc::new(Link {
            saved: RefCell::new(known.unwrap_or_else(|| Saved {
                key: SecretKey::generate().to_bytes(),
                client: new_client(),
                partner: None,
            })),
            pairing: RefCell::default(),
            attempt: Cell::new(0),
            attempts: Notify::new(),
            endpoint: watch::Sender::new(None),
            connection: watch::Sender::new(None),
            changed: Notify::new(),
            event,
        });
        if new {
            link.save();
        }
        spawn_local(link.clone().run());
        link
    }

    pub fn tell(&self, kind: &str, content: &str) {
        let _ = self
            .event
            .call2(&JsValue::NULL, &kind.into(), &content.into());
    }

    fn save(&self) {
        let json = serde_json::to_string(&*self.saved.borrow()).unwrap_or_default();
        self.tell("save", &json);
    }

    pub fn partner(&self) -> Option<Partner> {
        self.saved.borrow().partner.clone()
    }

    pub fn client_id(&self) -> String {
        self.saved.borrow().client.clone()
    }

    pub fn show(&self, state: Option<State>) {
        *self.pairing.borrow_mut() = state;
    }

    pub fn state(&self) -> String {
        let state = self.pairing.borrow().clone().unwrap_or_else(|| {
            if self.partner().is_none() {
                return State::Alone;
            }
            let here = self.connection.borrow();
            let here = here.as_ref().is_some_and(|c| c.close_reason().is_none());
            // Browsers can't open direct connections of this kind.
            let reach = if here { "helper" } else { "offline" };
            State::Paired { reach }
        });
        serde_json::to_string(&state).unwrap_or_default()
    }

    fn next_attempt(&self) -> u32 {
        self.attempt.set(self.attempt.get() + 1);
        self.attempts.notify_waiters();
        self.attempt.get()
    }

    pub fn join(self: &Rc<Self>, code: &str) {
        let attempt = self.next_attempt();
        let (link, code) = (self.clone(), code.to_owned());
        self.show(Some(State::Looking));
        spawn_local(async move {
            let ended = link.attempts.notified();
            let pairing = async {
                let endpoint = link.endpoint().await;
                pair::join(&link, &endpoint, &code).await
            };
            let partner = tokio::select! {
                partner = pairing => partner,
                _ = ended => return,
            };
            if link.attempt.get() != attempt {
                return;
            }
            match partner {
                Ok(partner) => {
                    link.saved.borrow_mut().partner = Some(partner);
                    link.save();
                    link.show(None);
                    link.connection.send_replace(None);
                    link.changed.notify_waiters();
                }
                Err(reason) => link.show(Some(State::Failed { reason })),
            }
        });
    }

    pub fn cancel(&self) {
        self.next_attempt();
        self.show(None);
    }

    pub fn forget(&self) {
        self.cancel();
        self.saved.borrow_mut().partner = None;
        self.save();
        if let Some(old) = self.connection.send_replace(None) {
            old.close(0u32.into(), b"bye");
        }
        self.changed.notify_waiters();
    }

    /// A browser freezes pages it doesn't show, and the connection may not have survived that.
    pub fn wake(self: &Rc<Self>) {
        let link = self.clone();
        spawn_local(async move {
            let endpoint = link.endpoint.borrow().clone();
            if let Some(endpoint) = endpoint {
                endpoint.network_change().await;
            }
            link.changed.notify_waiters();
        });
    }

    async fn endpoint(&self) -> Endpoint {
        let mut endpoint = self.endpoint.subscribe();
        let ready = endpoint.wait_for(|endpoint| endpoint.is_some()).await;
        let ready = ready.expect("we hold the sender").clone();
        ready.expect("checked")
    }

    async fn open(&self) -> Result<Endpoint, Failure> {
        let key = SecretKey::from_bytes(&self.saved.borrow().key);
        let transport = QuicTransportConfig::builder()
            .max_idle_timeout(Some(GONE_AFTER.try_into()?))
            .build();
        Ok(Endpoint::builder(presets::N0)
            .transport_config(transport)
            .secret_key(key)
            .alpns(vec![LINK.to_vec()])
            .bind()
            .await?)
    }

    async fn run(self: Rc<Self>) {
        let endpoint = loop {
            match self.open().await {
                Ok(endpoint) => break endpoint,
                Err(_) => sleep(DIAL_AGAIN).await,
            }
        };
        self.endpoint.send_replace(Some(endpoint.clone()));
        let knocked = Notify::new();
        tokio::join!(
            self.listen_for_knocks(&endpoint, &knocked),
            self.stay_connected(&endpoint, &knocked)
        );
    }

    /// The phone can't use a connection it opens, but opens one to say that it's back.
    async fn listen_for_knocks(&self, endpoint: &Endpoint, knocked: &Notify) {
        while let Some(incoming) = endpoint.accept().await {
            let Ok(Ok(visitor)) = timeout(DIAL_FOR, incoming).await else {
                continue;
            };
            if self
                .partner()
                .is_some_and(|partner| partner.id == visitor.remote_id())
            {
                visitor.close(0u32.into(), b"coming");
                knocked.notify_waiters();
            } else {
                visitor.close(1u32.into(), b"not paired");
            }
        }
    }

    async fn stay_connected(&self, endpoint: &Endpoint, knocked: &Notify) {
        loop {
            let woken = self.changed.notified();
            let Some(partner) = self.partner() else {
                woken.await;
                continue;
            };
            let dial = timeout(DIAL_FOR, endpoint.connect(partner.id, LINK));
            if let Ok(Ok(link)) = dial.await {
                if self.partner().as_ref() == Some(&partner) {
                    self.connection.send_replace(Some(link.clone()));
                    self.hold(&link, &partner, knocked).await;
                }
                link.close(0u32.into(), b"again");
            }
            self.connection.send_replace(None);
            tokio::select! {
                _ = sleep(DIAL_AGAIN) => {}
                _ = self.changed.notified() => {}
                _ = knocked.notified() => {}
            }
        }
    }

    /// Ends when the connection does, or when a new one is needed.
    async fn hold(&self, link: &Connection, partner: &Partner, knocked: &Notify) {
        let since = n0_future::time::Instant::now();
        loop {
            tokio::select! {
                _ = link.closed() => return,
                _ = self.changed.notified() => {
                    if self.partner().as_ref() != Some(partner) {
                        return;
                    }
                }
                _ = knocked.notified() => {
                    // Otherwise it was sent before this connection reached them.
                    if since.elapsed() > Duration::from_secs(5) {
                        return;
                    }
                }
            }
        }
    }

    /// One request to the relay on the partner's phone, on a stream of its own.
    pub async fn request(
        &self,
        method: &str,
        path: &str,
        body: &[u8],
        seconds: u64,
    ) -> Result<Vec<u8>, Trouble> {
        let mut connection = self.connection.subscribe();
        let link = timeout(WAIT_FOR_LINK, connection.wait_for(|link| link.is_some())).await;
        let Ok(Ok(Some(link))) = link.map(|link| link.map(|link| link.clone())) else {
            return Err(Trouble::Offline);
        };
        let ask = async {
            let (mut to, mut from) = link.open_bi().await?;
            let head = format!(
                "{method} {path} HTTP/1.1\r\nHost: ketchi\r\nConnection: close\r\n\
                 Content-Type: application/json\r\nContent-Length: {}\r\n\r\n",
                body.len()
            );
            to.write_all(head.as_bytes()).await?;
            to.write_all(body).await?;
            // The stream stays open until the answer is here: the relay takes an early end for a goodbye.
            let answer = from.read_to_end(MOST_BYTES).await?;
            Ok::<_, Failure>(answer)
        };
        match timeout(Duration::from_secs(seconds), ask).await {
            Ok(Ok(answer)) => read_answer(answer),
            _ => Err(Trouble::Offline),
        }
    }
}

/// The relay always says how long its answer is, so a shorter one was cut off.
fn read_answer(mut answer: Vec<u8>) -> Result<Vec<u8>, Trouble> {
    let end = answer.windows(4).position(|part| part == b"\r\n\r\n");
    let end = end.ok_or(Trouble::Offline)?;
    let head = std::str::from_utf8(&answer[..end]).map_err(|_| Trouble::Offline)?;
    let status = head
        .split(' ')
        .nth(1)
        .and_then(|status| status.parse().ok());
    let status: u16 = status.ok_or(Trouble::Offline)?;
    if !(200..300).contains(&status) {
        return Err(Trouble::Status(status));
    }
    let length: Option<usize> = head.lines().find_map(|line| {
        let (name, value) = line.split_once(':')?;
        let length = name.eq_ignore_ascii_case("content-length");
        length.then(|| value.trim().parse().ok())?
    });
    let body = answer.split_off(end + 4);
    match length {
        Some(length) if body.len() != length => Err(Trouble::Offline),
        _ => Ok(body),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn answers_are_read_whole_or_not_at_all() {
        let read = |text: &str| read_answer(text.as_bytes().to_vec());
        let head = "HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n";
        assert_eq!(read(&format!("{head}null")), Ok(b"null".to_vec()));
        assert_eq!(read(&format!("{head}nu")), Err(Trouble::Offline));
        assert_eq!(
            read("HTTP/1.1 409 Conflict\r\n\r\nfull"),
            Err(Trouble::Status(409))
        );
        assert_eq!(read(""), Err(Trouble::Offline));
    }

    #[test]
    fn our_name_is_one_the_relay_takes() {
        let id = new_client();
        assert!(id.len() == 36 && id.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-'));
    }
}
