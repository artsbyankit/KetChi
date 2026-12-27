use std::sync::Arc;
use std::time::Duration;

use ketchi_relay::Plans;

#[tokio::main]
async fn main() -> std::io::Result<()> {
    let port = match std::env::var("PORT") {
        Ok(port) => port.parse().expect("PORT must be a port number"),
        Err(_) => 8787,
    };
    let listener = tokio::net::TcpListener::bind(("0.0.0.0", port)).await?;
    println!("Relay listening on port {port}");
    // Without a file, planned dates last until the relay restarts.
    let plans = match std::env::var_os("PLANS_FILE") {
        Some(file) => Plans::kept_in(file.into())?,
        None => Arc::default(),
    };
    let app = ketchi_relay::app(ketchi_core::POLL_HOLD, Duration::from_secs(6), plans);
    axum::serve(listener, app).await
}
