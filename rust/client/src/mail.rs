//! Letters to and from the partner. Everything here waits for the network, so don't call it from
//! the main thread.

use std::future::Future;
use std::time::Duration;

use ketchi_core::Signal;
use reqwest::{Client, RequestBuilder, Response, StatusCode};

#[derive(Debug, PartialEq)]
pub enum MailError {
    Offline,
    /// The phone that connects the two has a KetChi from before 0.1.5.
    Unknown,
}

/// Sends the request, and reads the answer with `read`.
fn ask<T, F: Future<Output = reqwest::Result<T>>>(
    request: RequestBuilder,
    read: impl FnOnce(Response) -> F,
) -> Result<T, MailError> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .expect("could not start the network")
        .block_on(async {
            let answer = request.send().await.map_err(|_| MailError::Offline)?;
            match answer.status() {
                StatusCode::NOT_FOUND => Err(MailError::Unknown),
                status if status.is_success() => read(answer).await.map_err(|_| MailError::Offline),
                _ => Err(MailError::Offline),
            }
        })
}

pub fn send_mail(relay_url: &str, code: &str, id: &str, text: &str) -> Result<(), MailError> {
    let request = Client::new()
        .post(format!("{relay_url}/mail/{code}/{id}"))
        .body(text.to_owned())
        .timeout(Duration::from_secs(30));
    ask(request, |_| async { Ok(()) })
}

/// Waits up to the relay's polling time for letters newer than `after`.
pub fn receive_mail(
    relay_url: &str,
    code: &str,
    id: &str,
    after: i64,
) -> Result<Vec<Signal>, MailError> {
    let request = Client::new()
        .get(format!("{relay_url}/mail/{code}/{id}/{after}"))
        .timeout(Duration::from_secs(40));
    ask(request, Response::json)
}
