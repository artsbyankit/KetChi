//! Carries the messages that set up a video call.

use std::time::Duration;

use ketchi_core::{IceServer, Signal};
use tokio::sync::mpsc;

use crate::{lock, Connection, Party, ACTION_TIMEOUT, POLL_TIMEOUT, RETRY_AFTER};

/// A message this old is about a call nobody is waiting for any more.
const GIVE_UP_AFTER: Duration = Duration::from_secs(20);

impl Party {
    /// Sends a message to the partner's phone. What it says is up to the app.
    pub fn send_signal(&self, text: String) {
        lock(&self.shared).signals_unsent += 1;
        let _ = self.signals.send(text);
    }

    /// Everything the partner's phone has sent since the last time, in order.
    pub fn take_signals(&self) -> Vec<String> {
        std::mem::take(&mut lock(&self.shared).signals)
    }

    /// Servers that help the two phones find each other. Empty until the relay has told us.
    pub fn ice_servers(&self) -> Vec<IceServer> {
        lock(&self.shared).ice_servers.clone()
    }
}

impl Connection {
    pub(crate) async fn send_signals(&self, mut queue: mpsc::UnboundedReceiver<String>) {
        let url = format!("{}/signals", self.room_url);
        while let Some(text) = queue.recv().await {
            let send = async {
                loop {
                    let request = self.http.post(&url).timeout(ACTION_TIMEOUT);
                    match request.body(text.clone()).send().await {
                        // The relay said no, for example because the partner has left.
                        Ok(_) => return,
                        Err(_) => tokio::time::sleep(RETRY_AFTER).await,
                    }
                }
            };
            let _ = tokio::time::timeout(GIVE_UP_AFTER, send).await;
            lock(&self.shared).signals_unsent -= 1;
        }
        std::future::pending().await // leaving ends everything else first
    }

    pub(crate) async fn receive_signals(&self) {
        let mut after = 0;
        loop {
            if lock(&self.shared).ice_servers.is_empty() {
                if let Ok(servers) = self.get(&self.ice_url).await {
                    lock(&self.shared).ice_servers = servers;
                }
            }
            let url = format!("{}/signals/{after}", self.room_url);
            match self.get::<Vec<Signal>>(&url).await {
                Ok(signals) => {
                    let mut shared = lock(&self.shared);
                    for signal in signals {
                        after = after.max(signal.id);
                        shared.signals.push(signal.text);
                    }
                }
                // Offline, or not in the room yet.
                Err(_) => tokio::time::sleep(RETRY_AFTER).await,
            }
        }
    }

    async fn get<T: serde::de::DeserializeOwned>(&self, url: &str) -> reqwest::Result<T> {
        let request = self.http.get(url).timeout(POLL_TIMEOUT);
        request.send().await?.error_for_status()?.json().await
    }
}
