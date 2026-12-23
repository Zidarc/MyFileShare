//! What the connection tasks and the engine tell each other.

use crate::proto::{Opener, Plain, Sealer};
use std::sync::atomic::{AtomicU64, Ordering};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};

/// One session with the other device. A connection that starts over gets a new number.
pub type LinkId = u64;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    /// Straight to the other device over the same network.
    Wifi,
    /// Through the relay on the internet.
    Relay,
    /// Through the relay with the key from the QR code, only while pairing.
    Code,
}

pub enum FromLink {
    /// Connected to the relay or not. Says nothing about the other device.
    Relay { kind: Kind, online: bool },
    /// Both sides said hello. Frames put into `out` are sent in order; dropping it closes the link.
    Open { link: LinkId, kind: Kind, sealer: Sealer, out: UnboundedSender<Vec<u8>> },
    Got { link: LinkId, plain: Plain },
    Closed { link: LinkId },
    WifiNotFound,
    /// The other app speaks another version of the protocol.
    Outdated,
}

/// The connection task's half of an open link: opens what arrives and passes it to the engine.
pub struct Session {
    link: LinkId,
    opener: Opener,
    to: UnboundedSender<FromLink>,
}

/// Sealed frames the engine wants to send. Ends when the engine gives up on the link.
pub type Outgoing = UnboundedReceiver<Vec<u8>>;

impl Session {
    pub fn open(kind: Kind, (sealer, opener): (Sealer, Opener), to: &UnboundedSender<FromLink>) -> (Session, Outgoing) {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        let link = NEXT.fetch_add(1, Ordering::Relaxed);
        let (out, outgoing) = unbounded_channel();
        let _ = to.send(FromLink::Open { link, kind, sealer, out });
        (Session { link, opener, to: to.clone() }, outgoing)
    }

    /// False when the link can't be trusted any more and must be closed.
    pub fn receive(&mut self, frame: Vec<u8>) -> bool {
        match self.opener.open(frame) {
            Ok(Some(bytes)) => {
                if let Some(plain) = Plain::read(bytes) {
                    let _ = self.to.send(FromLink::Got { link: self.link, plain });
                }
                true
            }
            Ok(None) => true,
            Err(_) => false,
        }
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        let _ = self.to.send(FromLink::Closed { link: self.link });
    }
}
