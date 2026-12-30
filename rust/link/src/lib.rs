//! Connects two phones to each other, encrypted from end to end, without a server of our own.
//!
//! One phone hosts: it runs the relay for just the two of them. The other one reaches it through
//! a direct connection, or through a public helper that can't read what it passes on. Either way
//! the rest of KetChi simply talks to an address on its own phone.
//!
//! The phones meet once, with a code that one shows and the other types in. From then on they know
//! each other by their keys, which stay on the phones.

mod pair;

use std::io;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use iroh::endpoint::{presets, Connection, LocalTransportAddr, QuicTransportConfig};
use iroh::{Endpoint, EndpointId, SecretKey, TransportAddr};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch};

pub use pair::PICTURES;

const LINK: &[u8] = b"ketchi/link/1";
const DIAL_FOR: Duration = Duration::from_secs(20);
const DIAL_AGAIN: Duration = Duration::from_secs(3);
/// How often a phone that is back says so.
const KNOCKS: usize = 5;
/// When a silent partner counts as gone, so we call again. Phones send a sign of life every five seconds.
const GONE_AFTER: Duration = Duration::from_secs(12);
/// How long a request waits for the connection before it counts as offline.
const WAIT_FOR_LINK: Duration = Duration::from_secs(4);
const GRACE: Duration = Duration::from_secs(6);

pub(crate) type Failure = Box<dyn std::error::Error + Send + Sync>;

/// What a phone has to remember. Losing it means pairing again.
#[derive(Clone, Serialize, Deserialize)]
struct Saved {
    key: [u8; 32],
    partner: Option<Partner>,
    /// Our own code. It stays the same until someone has connected with it.
    #[serde(default)]
    code: Option<String>,
}

#[derive(Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct Partner {
    pub(crate) id: EndpointId,
    /// The name of their room on the relay.
    pub(crate) room: String,
    /// Whether this phone runs the relay for both.
    pub(crate) hosts: bool,
}

/// Where the two phones are with each other. The app shows this.
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(tag = "state", rename_all = "camelCase")]
pub enum State {
    Alone,
    /// Our code is on the screen.
    Inviting {
        code: String,
    },
    /// Someone typed our code. The pictures have to be the same on both phones.
    Asked {
        pictures: String,
    },
    /// We typed a code.
    Looking,
    /// Now the partner has to say yes.
    AwaitingYes {
        pictures: String,
    },
    Failed {
        reason: Reason,
    },
    Paired {
        reach: Reach,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Reason {
    NotFound,
    Refused,
    Lost,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Reach {
    Offline,
    /// Through a helper: enough for everything but streaming a movie.
    Helper,
    Direct,
}

enum Command {
    Invite { new_code: bool },
    Join(String),
    Answer(bool),
    Trust(Partner),
    Cancel,
    Forget,
    NetworkChanged,
    Stop,
}

pub struct Link {
    commands: mpsc::UnboundedSender<Command>,
    shared: Arc<Shared>,
    port: u16,
}

pub(crate) struct Shared {
    file: PathBuf,
    saved: Mutex<Saved>,
    /// Set while pairing. Otherwise the state follows from the partner and the connection.
    pairing: Mutex<Option<State>>,
    connection: watch::Sender<Option<Connection>>,
}

pub(crate) fn lock<T>(value: &Mutex<T>) -> MutexGuard<'_, T> {
    value.lock().unwrap()
}

impl Shared {
    pub(crate) fn show(&self, state: Option<State>) {
        *lock(&self.pairing) = state;
    }

    fn partner(&self) -> Option<Partner> {
        lock(&self.saved).partner.clone()
    }

    fn keep(&self, partner: Option<Partner>) -> io::Result<()> {
        let mut saved = lock(&self.saved);
        saved.partner = partner;
        saved.code = None;
        write(&self.file, &saved)
    }

    /// The code from last time, unless there is none yet or a new one is wanted.
    fn code(&self, new: bool) -> String {
        let mut saved = lock(&self.saved);
        if let (Some(code), false) = (&saved.code, new) {
            return code.clone();
        }
        let code = pair::new_code();
        saved.code = Some(code.clone());
        let _ = write(&self.file, &saved); // without room for it, it only lasts until the restart
        code
    }
}

/// Replacing the file in one step means a crash can't leave half of it.
fn write(file: &Path, saved: &Saved) -> io::Result<()> {
    let new = file.with_extension("new");
    std::fs::write(&new, serde_json::to_vec(saved)?)?;
    std::fs::rename(new, file)
}

fn read(file: &Path) -> io::Result<Saved> {
    match std::fs::read(file) {
        Ok(json) => {
            if let Ok(saved) = serde_json::from_slice(&json) {
                return Ok(saved);
            }
            // Damaged. The two of them can connect again, which they couldn't if this stayed.
            std::fs::rename(file, file.with_extension("damaged"))?;
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error),
    }
    let saved = Saved {
        key: SecretKey::generate().to_bytes(),
        partner: None,
        code: None,
    };
    write(file, &saved)?;
    Ok(saved)
}

impl Link {
    /// Everything it keeps goes into `folder`, which only this app should be able to read.
    pub fn start(folder: &Path) -> io::Result<Link> {
        let file = folder.join("link.json");
        let shared = Arc::new(Shared {
            saved: Mutex::new(read(&file)?),
            file,
            pairing: Mutex::default(),
            connection: watch::Sender::new(None),
        });
        let door = std::net::TcpListener::bind("127.0.0.1:0")?;
        door.set_nonblocking(true)?;
        let port = door.local_addr()?.port();
        let (commands, queue) = mpsc::unbounded_channel();
        let plans = folder.join("plans.json");
        let inside = shared.clone();
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()?;
        std::thread::spawn(move || {
            runtime.block_on(run(inside, door, plans, queue));
            runtime.shutdown_background();
        });
        Ok(Link {
            commands,
            shared,
            port,
        })
    }

    /// Where the rest of KetChi finds the relay.
    pub fn address(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    /// The room the two of them share, once they are paired.
    pub fn room(&self) -> Option<String> {
        self.shared.partner().map(|partner| partner.room)
    }

    /// What others know this device by. No secret: it lets nobody in, it only says whom to let in.
    pub fn id(&self) -> String {
        let key = lock(&self.shared.saved).key;
        SecretKey::from_bytes(&key).public().to_string()
    }

    /// Connects with a device that somebody we already trust has introduced, without a code. Both devices have
    /// to be told, over connections that are encrypted already, and exactly one of them `hosts`. Whether the
    /// person agrees is for the app to ask first.
    pub fn trust(&self, id: &str, room: &str, hosts: bool) -> bool {
        let Ok(id) = id.parse::<EndpointId>() else {
            return false;
        };
        if !pair::is_code(room) || id.to_string() == self.id() {
            return false;
        }
        self.send(Command::Trust(Partner {
            id,
            room: room.to_owned(),
            hosts,
        }));
        true
    }

    pub fn state(&self) -> State {
        if let Some(state) = lock(&self.shared.pairing).clone() {
            return state;
        }
        if self.shared.partner().is_none() {
            return State::Alone;
        }
        let connection = self.shared.connection.borrow().clone();
        let reach = match connection {
            Some(link) if link.close_reason().is_none() => {
                let paths = link.paths();
                if paths.iter().any(|path| path.is_selected() && path.is_ip()) {
                    Reach::Direct
                } else {
                    Reach::Helper
                }
            }
            _ => Reach::Offline,
        };
        State::Paired { reach }
    }

    /// Whether what we send stays in this home network, because the other device is in it too.
    pub fn is_at_home(&self) -> bool {
        let connection = self.shared.connection.borrow().clone();
        connection.is_some_and(|link| {
            link.paths().iter().any(|path| {
                let ours = match path.local_addr() {
                    LocalTransportAddr::Ip(ours) => *ours,
                    _ => None,
                };
                match path.remote_addr() {
                    TransportAddr::Ip(theirs) => path.is_selected() && same_home(theirs.ip(), ours),
                    _ => false,
                }
            })
        })
    }

    /// Shows a code for the partner to type in.
    pub fn invite(&self) {
        self.send(Command::Invite { new_code: false });
    }

    /// Shows a different code from now on.
    pub fn new_code(&self) {
        self.send(Command::Invite { new_code: true });
    }

    pub fn join(&self, code: &str) {
        self.send(Command::Join(code.to_owned()));
    }

    /// Whether the phone that typed our code may connect.
    pub fn answer(&self, yes: bool) {
        self.send(Command::Answer(yes));
    }

    /// Stops inviting, looking or waiting. An existing pairing stays.
    pub fn cancel(&self) {
        self.send(Command::Cancel);
    }

    pub fn forget_partner(&self) {
        self.send(Command::Forget);
    }

    /// Android doesn't tell native code when it moves from Wi-Fi to mobile data.
    pub fn network_changed(&self) {
        self.send(Command::NetworkChanged);
    }

    fn send(&self, command: Command) {
        let _ = self.commands.send(command);
    }
}

impl Drop for Link {
    fn drop(&mut self) {
        self.send(Command::Stop);
    }
}

async fn run(
    shared: Arc<Shared>,
    door: std::net::TcpListener,
    plans: PathBuf,
    mut commands: mpsc::UnboundedReceiver<Command>,
) {
    let Ok(door) = TcpListener::from_std(door) else {
        return;
    };
    let endpoint = loop {
        match open(&shared).await {
            Ok(endpoint) => break endpoint,
            Err(_) => tokio::time::sleep(DIAL_AGAIN).await,
        }
    };
    // The relay is only for ourselves and the partner, so it has its own door.
    let relay = async {
        let inner = TcpListener::bind("127.0.0.1:0").await?;
        let port = inner.local_addr()?.port();
        let plans = ketchi_relay::Plans::kept_in(plans)
            // A damaged file must not keep the two of them apart.
            .unwrap_or_default();
        let app = ketchi_relay::app(ketchi_core::POLL_HOLD, GRACE, plans);
        tokio::spawn(async move { axum::serve(inner, app).await });
        Ok::<_, io::Error>(port)
    };
    let Ok(relay) = relay.await else { return };

    tokio::spawn(let_in(shared.clone(), door, relay));
    let changed = Arc::new(tokio::sync::Notify::new());
    let knocked = Arc::new(tokio::sync::Notify::new());
    tokio::spawn(accept(
        shared.clone(),
        endpoint.clone(),
        relay,
        knocked.clone(),
    ));
    tokio::spawn(knock(shared.clone(), endpoint.clone(), changed.clone()));
    tokio::spawn(stay_connected(
        shared.clone(),
        endpoint.clone(),
        changed.clone(),
        knocked,
    ));

    let mut pairing: Option<tokio::task::JoinHandle<()>> = None;
    let mut answers = None;
    while let Some(command) = commands.recv().await {
        match command {
            Command::Invite { .. } | Command::Join(_) | Command::Cancel => {
                if let Some(task) = pairing.take() {
                    task.abort();
                }
                answers = None;
                shared.show(None);
                let (shared, endpoint, changed) =
                    (shared.clone(), endpoint.clone(), changed.clone());
                if let Command::Invite { new_code } = command {
                    let (sender, receiver) = mpsc::unbounded_channel();
                    answers = Some(sender);
                    pairing = Some(tokio::spawn(async move {
                        let code = shared.code(new_code);
                        let partner =
                            pair::invite(&shared, &endpoint, &code, receiver, &changed).await;
                        finish(&shared, partner, &changed);
                    }));
                } else if let Command::Join(code) = command {
                    pairing = Some(tokio::spawn(async move {
                        let partner = pair::join(&shared, &endpoint, &code).await;
                        finish(&shared, partner, &changed);
                    }));
                }
            }
            Command::Answer(yes) => {
                if let Some(answers) = &answers {
                    let _ = answers.send(yes);
                }
            }
            Command::Trust(partner) => {
                if let Some(task) = pairing.take() {
                    task.abort();
                }
                answers = None;
                if shared.partner().as_ref() != Some(&partner) {
                    finish(&shared, Ok(partner), &changed);
                }
            }
            Command::Forget => {
                let _ = shared.keep(None);
                shared.connection.send_replace(None);
                changed.notify_waiters();
            }
            Command::NetworkChanged => {
                endpoint.network_change().await;
                changed.notify_waiters();
            }
            Command::Stop => break,
        }
    }
    let _ = tokio::time::timeout(Duration::from_secs(2), endpoint.close()).await;
}

/// Addresses that never leave a home, or for IPv6 the same network as ours.
fn same_home(theirs: IpAddr, ours: Option<IpAddr>) -> bool {
    match (theirs.to_canonical(), ours.map(|ours| ours.to_canonical())) {
        (IpAddr::V4(theirs), _) => theirs.is_private() || theirs.is_link_local(),
        (IpAddr::V6(theirs), Some(IpAddr::V6(ours))) => theirs.segments()[..4] == ours.segments()[..4],
        (IpAddr::V6(theirs), _) => theirs.is_unique_local() || theirs.is_unicast_link_local(),
    }
}

async fn open(shared: &Shared) -> Result<Endpoint, Failure> {
    let key = SecretKey::from_bytes(&lock(&shared.saved).key);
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

fn finish(shared: &Shared, partner: Result<Partner, Reason>, changed: &tokio::sync::Notify) {
    match partner {
        Ok(partner) => {
            shared.connection.send_replace(None); // whoever it was before
            let kept = shared.keep(Some(partner));
            shared.show(kept.is_err().then_some(State::Failed {
                reason: Reason::Lost,
            }));
            changed.notify_waiters();
        }
        Err(reason) => shared.show(Some(State::Failed { reason })),
    }
}

/// Takes connections from the partner, and from nobody else.
async fn accept(
    shared: Arc<Shared>,
    endpoint: Endpoint,
    relay: u16,
    knocked: Arc<tokio::sync::Notify>,
) {
    while let Some(incoming) = endpoint.accept().await {
        let (shared, knocked) = (shared.clone(), knocked.clone());
        tokio::spawn(async move {
            let Ok(link) = incoming.await else { return };
            let partner = shared
                .partner()
                .filter(|partner| partner.id == link.remote_id());
            if partner.as_ref().is_some_and(|partner| !partner.hosts) {
                link.close(0u32.into(), b"coming");
                knocked.notify_waiters();
                return;
            }
            let Some(partner) = partner else {
                link.close(1u32.into(), b"not paired");
                return;
            };
            shared.connection.send_replace(Some(link.clone()));
            loop {
                let request = tokio::select! {
                    request = link.accept_bi() => request,
                    // Forgotten means out, also for whoever is connected right now.
                    _ = gone(&shared, &partner) => {
                        link.close(1u32.into(), b"not paired");
                        return;
                    }
                };
                let Ok((to, from)) = request else { return };
                tokio::spawn(async move {
                    if let Ok(inside) = TcpStream::connect(("127.0.0.1", relay)).await {
                        join(inside, tokio::io::join(from, to)).await;
                    }
                });
            }
        });
    }
}

/// The phone that hosts can't call the other one, but after a restart it can say that it's back. Otherwise
/// the other one would wait for the lost connection first.
async fn knock(shared: Arc<Shared>, endpoint: Endpoint, changed: Arc<tokio::sync::Notify>) {
    let alone = || {
        let link = shared.connection.borrow();
        link.as_ref()
            .is_none_or(|link| link.close_reason().is_some())
    };
    loop {
        let woken = changed.notified();
        for _ in 0..KNOCKS {
            let Some(partner) = shared.partner().filter(|partner| partner.hosts) else {
                break;
            };
            if !alone() {
                break;
            }
            if let Ok(Ok(link)) =
                tokio::time::timeout(DIAL_AGAIN, endpoint.connect(partner.id, LINK)).await
            {
                let _ = tokio::time::timeout(DIAL_AGAIN, link.closed()).await;
            }
            tokio::time::sleep(Duration::from_secs(1)).await;
        }
        woken.await;
    }
}

/// The phone that doesn't host keeps calling the one that does.
async fn stay_connected(
    shared: Arc<Shared>,
    endpoint: Endpoint,
    changed: Arc<tokio::sync::Notify>,
    knocked: Arc<tokio::sync::Notify>,
) {
    'calling: loop {
        let woken = changed.notified();
        let Some(partner) = shared.partner().filter(|partner| !partner.hosts) else {
            woken.await;
            continue;
        };
        let dial = tokio::time::timeout(DIAL_FOR, endpoint.connect(partner.id, LINK));
        if let Ok(Ok(link)) = dial.await {
            shared.connection.send_replace(Some(link.clone()));
            let since = tokio::time::Instant::now();
            loop {
                tokio::select! {
                    _ = link.closed() => {}
                    _ = gone(&shared, &partner) => link.close(0u32.into(), b"bye"),
                    _ = knocked.notified() => {
                        // It was sent before this connection reached them.
                        if since.elapsed() < Duration::from_secs(5) {
                            continue;
                        }
                        link.close(0u32.into(), b"again");
                        shared.connection.send_replace(None);
                        continue 'calling;
                    }
                }
                break;
            }
        }
        shared.connection.send_replace(None);
        tokio::select! {
            _ = tokio::time::sleep(DIAL_AGAIN) => {}
            _ = changed.notified() => {}
            _ = knocked.notified() => {}
        }
    }
}

/// Ends when this is no longer our partner.
async fn gone(shared: &Shared, partner: &Partner) {
    while shared.partner().as_ref() == Some(partner) {
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
}

/// Passes requests of our own KetChi on: to the relay here, or to the one on the partner's phone.
async fn let_in(shared: Arc<Shared>, door: TcpListener, relay: u16) {
    loop {
        let Ok((visitor, _)) = door.accept().await else {
            tokio::time::sleep(Duration::from_millis(100)).await;
            continue;
        };
        let shared = shared.clone();
        tokio::spawn(async move {
            let Some(partner) = shared.partner() else {
                return;
            };
            if partner.hosts {
                if let Ok(inside) = TcpStream::connect(("127.0.0.1", relay)).await {
                    join(visitor, inside).await;
                }
                return;
            }
            let mut connection = shared.connection.subscribe();
            let link = connection.wait_for(|link| link.is_some());
            let link = match tokio::time::timeout(WAIT_FOR_LINK, link).await {
                Ok(Ok(link)) => link.clone(),
                _ => None, // offline
            };
            let Some(link) = link else { return };
            if let Ok((to, from)) = link.open_bi().await {
                join(visitor, tokio::io::join(from, to)).await;
            }
        });
    }
}

async fn join(
    mut one: impl AsyncRead + AsyncWrite + Unpin,
    mut other: impl AsyncRead + AsyncWrite + Unpin,
) {
    let _ =
        tokio::io::copy_bidirectional_with_sizes(&mut one, &mut other, 64 * 1024, 64 * 1024).await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_home_network_is_recognised() {
        let ip = |text: &str| text.parse::<IpAddr>().unwrap();
        assert!(same_home(ip("192.168.0.5"), None));
        assert!(same_home(ip("::ffff:192.168.0.5"), None));
        assert!(same_home(ip("2001:db8:1:2::5"), Some(ip("2001:db8:1:2::9"))));
        assert!(!same_home(ip("2001:db8:1:3::5"), Some(ip("2001:db8:1:2::9"))));
        assert!(!same_home(ip("2001:db8:1:2::5"), None));
        assert!(!same_home(ip("203.0.113.7"), Some(ip("192.168.0.6"))));
    }

    /// What is recorded today shouldn't become readable with a quantum computer one day.
    #[tokio::test]
    async fn keys_are_safe_from_quantum_computers() {
        let phone = || {
            Endpoint::builder(presets::N0)
                .alpns(vec![LINK.to_vec()])
                .bind()
        };
        let (one, other) = (phone().await.unwrap(), phone().await.unwrap());
        let address = other.addr();
        let answer = tokio::spawn(async move { other.accept().await.unwrap().await.unwrap() });
        let link = one.connect(address, LINK).await.unwrap();
        let theirs = answer.await.unwrap();
        for link in [link, theirs] {
            let greeting = link.handshake_data().unwrap();
            let greeting = greeting
                .downcast::<noq::crypto::rustls::HandshakeData>()
                .unwrap();
            let keys = format!("{:?}", greeting.negotiated_key_exchange_group.unwrap());
            assert_eq!(keys, "X25519MLKEM768");
        }
    }
}
