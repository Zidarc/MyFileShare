//! The direct connection on the same Wi-Fi. The phone listens and the laptop dials, because Windows blocks incoming connections.

use crate::link::{FromLink, Kind, Outgoing, Session};
use crate::proto::{self, Hello, MAX_FRAME, Role};
use std::{io, net::{Ipv4Addr, SocketAddr, SocketAddrV4}, time::Duration};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};
use tokio::{sync::mpsc::UnboundedSender, task::JoinSet, time::{Instant, timeout, timeout_at}};

/// Where the phone listens for "are you here?" and, if the port is free, for connections.
pub const PORT: u16 = 47530;
const MAX_HELLO: usize = 1024;

/// Looks for the phone: dials the addresses we know and asks the whole network. The first one that answers is used until it
/// closes.
pub async fn connect(key: String, known: Vec<SocketAddrV4>, to: UnboundedSender<FromLink>) {
    let mut tries = JoinSet::new();
    for address in known {
        tries.spawn(dial(address, key.clone(), to.clone()));
    }
    let (ask_key, ask_to) = (key.clone(), to.clone());
    tries.spawn(async move { dial(probe(&ask_key, broadcast_targets()).await?, ask_key, ask_to).await });
    while let Some(result) = tries.join_next().await {
        if let Ok(Some((stream, keys))) = result {
            tries.abort_all();
            return talk(stream, Session::open(Kind::Wifi, keys, &to)).await;
        }
    }
    let _ = to.send(FromLink::WifiNotFound);
}

type Keys = (proto::Sealer, proto::Opener);

async fn dial(address: SocketAddrV4, key: String, to: UnboundedSender<FromLink>) -> Option<(TcpStream, Keys)> {
    let mut stream = timeout(Duration::from_secs(4), TcpStream::connect(address)).await.ok()?.ok()?;
    stream.set_nodelay(true).ok()?;
    let nonce = proto::random();
    write_frame(&mut stream, &Hello::frame(&nonce, Some(proto::lan_id(&key)))).await.ok()?;
    let answer = timeout(Duration::from_secs(5), read_frame(&mut stream, MAX_HELLO)).await.ok()?.ok()?;
    let hello = Hello::parse(&answer)?;
    if hello.v != proto::VERSION {
        let _ = to.send(FromLink::Outdated);
        return None;
    }
    Some((stream, proto::session(&key, Role::Laptop, &nonce, &hello.nonce()?)))
}

/// Moves frames both ways until either side closes. Reading and writing run side by side: if both devices send a big file at
/// once and neither read, both would wait forever.
async fn talk(mut stream: TcpStream, (mut session, mut outgoing): (Session, Outgoing)) {
    let (mut from, mut into) = stream.split();
    let reading = async {
        while let Ok(frame) = read_frame(&mut from, MAX_FRAME).await {
            if !session.receive(frame) {
                break;
            }
        }
    };
    let writing = async {
        while let Some(frame) = outgoing.recv().await {
            if write_frame(&mut into, &frame).await.is_err() {
                break;
            }
        }
    };
    tokio::select! { _ = reading => {}, _ = writing => {} }
}

async fn write_frame(stream: &mut (impl AsyncWrite + Unpin), frame: &[u8]) -> io::Result<()> {
    stream.write_all(&[&(frame.len() as u32).to_be_bytes(), frame].concat()).await
}

async fn read_frame(stream: &mut (impl AsyncRead + Unpin), max: usize) -> io::Result<Vec<u8>> {
    let length = stream.read_u32().await? as usize;
    if length > max {
        return Err(io::Error::other("frame too long"));
    }
    let mut frame = vec![0; length];
    stream.read_exact(&mut frame).await?;
    Ok(frame)
}

/// Our addresses. The phone sends a packet there when it hears them: some phones and routers swallow broadcasts, and with them our
/// question which hardware address belongs to the phone's IP address. This way we learn it from the phone.
pub fn addresses() -> Vec<Ipv4Addr> {
    broadcast_targets().into_iter().map(|(local, _)| local).take(8).collect()
}

/// Our address on every network we are in, with that network's broadcast address.
fn broadcast_targets() -> Vec<(Ipv4Addr, SocketAddrV4)> {
    let interfaces = if_addrs::get_if_addrs().unwrap_or_default();
    interfaces
        .into_iter()
        .filter_map(|interface| match interface.addr {
            if_addrs::IfAddr::V4(v4) if !v4.ip.is_loopback() && !v4.ip.is_link_local() => {
                let everyone = Ipv4Addr::from_bits(v4.ip.to_bits() | !v4.netmask.to_bits());
                Some((v4.ip, SocketAddrV4::new(everyone, PORT)))
            }
            _ => None,
        })
        .collect()
}

/// Asks "is the phone with this pairing here?" and gives back where to dial.
async fn probe(key: &str, targets: Vec<(Ipv4Addr, SocketAddrV4)>) -> Option<SocketAddrV4> {
    let nonce = proto::random();
    let ask = proto::probe_ask(key, &nonce);
    let mut asking = JoinSet::new();
    for (local, target) in targets {
        let (ask, key) = (ask.clone(), key.to_owned());
        asking.spawn(async move {
            let socket = UdpSocket::bind((local, 0)).await.ok()?;
            socket.set_broadcast(true).ok()?;
            let mut packet = [0; 64];
            for wait in [300, 600, 1500] {
                // Wi-Fi loses broadcasts easily, so ask three times
                socket.send_to(&ask, target).await.ok()?;
                let until = Instant::now() + Duration::from_millis(wait);
                while let Ok(Ok((length, from))) = timeout_at(until, socket.recv_from(&mut packet)).await {
                    if let (Some(port), SocketAddr::V4(from)) = (proto::check_probe_answer(&key, &nonce, &packet[..length]), from) {
                        return Some(SocketAddrV4::new(*from.ip(), port));
                    }
                }
            }
            None
        });
    }
    while let Some(answer) = asking.join_next().await {
        if let Ok(Some(address)) = answer {
            return Some(address);
        }
    }
    None
}

/// The phone's side, so tests can run the whole protocol on one computer.
#[cfg(feature = "phone")]
pub async fn listen(key: String, tcp: tokio::net::TcpListener, udp: UdpSocket, to: UnboundedSender<FromLink>) {
    let port = tcp.local_addr().expect("bound").port();
    let mut packet = [0; 64];
    loop {
        tokio::select! {
            Ok((stream, _)) = tcp.accept() => {
                tokio::spawn(accept(stream, key.clone(), to.clone()));
            }
            Ok((length, from)) = udp.recv_from(&mut packet) => {
                if let Some(nonce) = proto::check_probe_ask(&key, &packet[..length]) {
                    let _ = udp.send_to(&proto::probe_answer(&key, &nonce, port), from).await;
                }
            }
        }
    }
}

#[cfg(feature = "phone")]
async fn accept(mut stream: TcpStream, key: String, to: UnboundedSender<FromLink>) -> Option<()> {
    stream.set_nodelay(true).ok()?;
    let frame = timeout(Duration::from_secs(5), read_frame(&mut stream, MAX_HELLO)).await.ok()?.ok()?;
    let hello = Hello::parse(&frame).filter(|h| h.v == proto::VERSION && h.id == Some(proto::lan_id(&key)))?;
    let nonce = proto::random();
    write_frame(&mut stream, &Hello::frame(&nonce, None)).await.ok()?;
    let keys = proto::session(&key, Role::Phone, &nonce, &hello.nonce()?);
    talk(stream, Session::open(Kind::Wifi, keys, &to)).await;
    Some(())
}

#[cfg(all(test, feature = "phone"))]
mod tests {
    use super::*;

    #[tokio::test]
    async fn the_phone_answers_only_its_own_laptop() {
        let tcp = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let udp = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let (port, SocketAddr::V4(at)) = (tcp.local_addr().unwrap().port(), udp.local_addr().unwrap()) else { panic!() };
        let (to, _from) = tokio::sync::mpsc::unbounded_channel();
        tokio::spawn(listen("our key".into(), tcp, udp, to));
        let here = |key| probe(key, vec![(Ipv4Addr::LOCALHOST, at)]);
        assert_eq!(here("our key").await, Some(SocketAddrV4::new(Ipv4Addr::LOCALHOST, port)));
        assert_eq!(here("another key").await, None);
    }
}
