//! The page behind an invitation link. Its button opens KetChi with the party and this relay filled
//! in, so nobody has to type a code or an address.

use axum::extract::Path;
use axum::http::{HeaderMap, StatusCode};
use axum::response::Html;

use crate::{valid_code, Failure};

const PAGE: &str = include_str!("invite.html");

pub async fn page(Path(code): Path<String>, headers: HeaderMap) -> Result<Html<String>, Failure> {
    let header = |name| headers.get(name).and_then(|value| value.to_str().ok());
    let host = header("host").unwrap_or_default();
    let safe = |b: u8| b.is_ascii_alphanumeric() || b".-:".contains(&b);
    if !valid_code(&code) || host.is_empty() || !host.bytes().all(safe) {
        return Err((StatusCode::NOT_FOUND, "not found"));
    }
    // Relays on the internet sit behind something that adds https and says so.
    let scheme = match header("x-forwarded-proto") {
        Some("https") => "https",
        _ => "http",
    };
    let relay = format!("{scheme}://{host}")
        .replace(':', "%3A")
        .replace('/', "%2F");
    let link =
        format!("intent://join/{code}?relay={relay}#Intent;scheme=ketchi;package=app.ketchi;end");
    Ok(Html(PAGE.replace("{link}", &link)))
}
