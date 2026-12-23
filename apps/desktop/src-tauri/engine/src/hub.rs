//! The connection to the relay: always on, reconnects by itself, costs one tiny keepalive a minute.

use crate::link::{FromLink, Kind, Outgoing, Session};
use crate::proto::{self, Hello, MAX_FRAME, Role};
use futures_util::{SinkExt, StreamExt};
use std::{future::pending, sync::Arc, time::Duration};
use tokio::net::{TcpStream, lookup_host};
use tokio::sync::{mpsc::UnboundedSender, watch};
use tokio::time::{Instant, sleep, sleep_until, timeout};
use tokio_tungstenite::tungstenite::{Message, client::IntoClientRequest, protocol::WebSocketConfig};
use tokio_tungstenite::{Connector, MaybeTlsStream, WebSocketStream, client_async_tls_with_config};

const FIRST_WAIT: Duration = Duration::from_secs(1);
const MAX_WAIT: Duration = Duration::from_secs(30);
/// Another device uses our pairing (a copied disk, for example). Without a pause the two would kick each other out forever.
const REPLACED_WAIT: Duration = Duration::from_secs(60);
const REPLACED: u16 = 4000;
const PING_EVERY: Duration = Duration::from_secs(60);
const PONG_WITHIN: Duration = Duration::from_secs(if cfg!(feature = "phone") { 2 } else { 10 }); // tests shouldn't take that long

pub struct Relay {
    pub hub: String,
    pub key: String,
    pub role: Role,
    pub kind: Kind,
    pub to: UnboundedSender<FromLink>,
    /// Something changed (network, wake-up, the user did something): check the connection now.
    pub nudge: watch::Receiver<()>,
}

type Socket = WebSocketStream<MaybeTlsStream<TcpStream>>;
type Error = Box<dyn std::error::Error + Send + Sync>;

impl Relay {
    pub async fn run(mut self) {
        let connector = connector();
        let mut wait = FIRST_WAIT;
        loop {
            let since = Instant::now();
            let replaced = match timeout(Duration::from_secs(15), self.connect(connector.clone())).await {
                Ok(Ok(socket)) => {
                    let _ = self.to.send(FromLink::Relay { kind: self.kind, online: true });
                    self.talk(socket).await
                }
                _ => false,
            };
            let _ = self.to.send(FromLink::Relay { kind: self.kind, online: false });
            if since.elapsed() > MAX_WAIT {
                wait = FIRST_WAIT; // it worked for a while, so this is a new problem
            }
            tokio::select! {
                _ = sleep(if replaced { REPLACED_WAIT } else { wait }) => {}
                _ = self.nudge.changed() => {}
            }
            wait = (wait * 2).min(MAX_WAIT);
        }
    }

    async fn connect(&self, connector: Connector) -> Result<Socket, Error> {
        let url = format!("{}/ws?room={}&role={}", self.hub.replacen("http", "ws", 1), proto::room(&self.key), self.role.name());
        let request = url.into_client_request()?;
        let host = request.uri().host().ok_or("no host")?;
        let port = request.uri().port_u16().unwrap_or(if self.hub.starts_with("https") { 443 } else { 80 });
        let mut addresses: Vec<_> = lookup_host((host, port)).await?.collect();
        addresses.sort_by_key(|a| a.is_ipv6()); // a half-broken IPv6 network must not hold us up
        for address in addresses {
            if let Ok(Ok(stream)) = timeout(Duration::from_secs(4), TcpStream::connect(address)).await {
                stream.set_nodelay(true)?;
                let config = WebSocketConfig::default().max_message_size(Some(MAX_FRAME)).max_frame_size(Some(MAX_FRAME)).read_buffer_size(32 * 1024);
                return Ok(client_async_tls_with_config(request, stream, Some(config), Some(connector)).await?.0);
            }
        }
        Err("can't reach the relay".into())
    }

    /// Runs until the connection is over. True if another device took our place.
    async fn talk(&mut self, mut socket: Socket) -> bool {
        let mut session: Option<(Session, Outgoing)> = None;
        let mut nonce = proto::random();
        // Their nonces we already combined with ours. The same two again would give the same keys again, and AES-GCM is broken
        // the moment a key and a counter repeat. A relay that turned bad could try that by replaying an old hello.
        let mut met: Vec<[u8; 16]> = vec![];
        let mut ping_at = Instant::now() + PING_EVERY;
        let mut pong_by: Option<Instant> = None;
        loop {
            let sent = tokio::select! {
                message = socket.next() => match message {
                    Some(Ok(Message::Text(text))) => {
                        pong_by = None;
                        let news: serde_json::Value = serde_json::from_str(&text).unwrap_or_default();
                        match (news["type"].as_str(), news["online"].as_bool()) {
                            (Some("peer"), Some(true)) => {
                                session = None;
                                nonce = proto::random();
                                met.clear();
                                socket.send(Message::Binary(Hello::frame(&nonce, None).into())).await
                            }
                            (Some("peer"), _) => { session = None; Ok(()) }
                            _ => Ok(()), // pong
                        }
                    }
                    Some(Ok(Message::Binary(frame))) => {
                        pong_by = pong_by.map(|_| Instant::now() + PONG_WITHIN); // it works, but the answer waits behind what is moving
                        if let Some(hello) = Hello::parse(&frame) {
                            match hello.nonce() {
                                Some(theirs) if met.contains(&theirs) => {}
                                Some(theirs) if hello.v == proto::VERSION => {
                                    if met.len() == 16 {
                                        return false; // nobody restarts that often without a new "peer online"
                                    }
                                    met.push(theirs);
                                    // Close the old session before the new one opens, so the engine hears it in that order.
                                    drop(session.take());
                                    session = Some(Session::open(self.kind, proto::session(&self.key, self.role, &nonce, &theirs), &self.to));
                                }
                                _ => { let _ = self.to.send(FromLink::Outdated); }
                            }
                        } else if let Some((open, _)) = &mut session && !open.receive(frame.into()) {
                            return false;
                        }
                        Ok(())
                    }
                    Some(Ok(Message::Close(frame))) => return frame.is_some_and(|f| u16::from(f.code) == REPLACED),
                    Some(Ok(_)) => Ok(()),
                    Some(Err(_)) | None => return false,
                },
                frame = next_frame(&mut session) => match frame {
                    Some(frame) => socket.send(Message::Binary(frame.into())).await,
                    None => return false, // the engine gave up on this link
                },
                _ = sleep_until(pong_by.unwrap_or(ping_at)) => {
                    if pong_by.is_some() {
                        return false; // the connection died without telling us
                    }
                    pong_by = Some(Instant::now() + PONG_WITHIN);
                    ping_at = Instant::now() + PING_EVERY;
                    socket.send(Message::text("ping")).await
                }
                _ = self.nudge.changed() => {
                    pong_by.get_or_insert(Instant::now() + PONG_WITHIN / 2);
                    socket.send(Message::text("ping")).await
                }
            };
            if sent.is_err() {
                return false;
            }
        }
    }
}

async fn next_frame(session: &mut Option<(Session, Outgoing)>) -> Option<Vec<u8>> {
    match session {
        Some((_, outgoing)) => outgoing.recv().await,
        None => pending().await,
    }
}

/// Trusts the certificates that ship with the app and those of the system, so the app keeps working for years without updates
/// and also behind networks that add their own.
// shortcut: no post-quantum key exchange in this TLS library; it only wraps frames that are already sealed with AES-256.
#[allow(deprecated)]
fn connector() -> Connector {
    let mut roots = rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    roots.add_parsable_certificates(rustls_native_certs::load_native_certs().certs);
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = rustls::ClientConfig::builder_with_provider(provider).with_safe_default_protocol_versions().expect("ring supports them");
    Connector::Rustls(Arc::new(config.with_root_certificates(roots).with_no_client_auth()))
}
