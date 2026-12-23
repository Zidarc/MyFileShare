//! A small X11 client for the clipboard. On X11 the clipboard is a conversation: the program that copied answers whoever wants
//! to paste, for as long as it runs. So this both asks others and answers for what we put there.

use super::QUIET;
use super::linux::Offer;
use std::cell::RefCell;
use std::collections::VecDeque;
use std::error::Error;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use x11rb::connection::Connection;
use x11rb::protocol::Event;
use x11rb::protocol::xfixes::{ConnectionExt as _, SelectionEventMask};
use x11rb::protocol::xproto::*;
use x11rb::rust_connection::RustConnection;
use x11rb::wrapper::ConnectionExt as _;
use x11rb::{COPY_DEPTH_FROM_PARENT, COPY_FROM_PARENT, CURRENT_TIME, NONE};

x11rb::atom_manager! {
    Atoms: AtomsCookie { CLIPBOARD, TARGETS, INCR, MYFILESHARE, }
}

/// Bigger answers are sent in pieces, as X11 asks for.
const PIECE: usize = 256 * 1024;
const TOO_BIG: usize = 100_000_000;

type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;

pub struct Board {
    connection: RustConnection,
    window: Window,
    root: Window,
    atoms: Atoms,
    /// Events that arrived while we waited for a particular one.
    later: Mutex<VecDeque<Event>>,
}

/// An answer that is still being sent in pieces.
struct Sending {
    window: Window,
    property: Atom,
    format: Atom,
    bytes: Vec<u8>,
    at: usize,
}

impl Board {
    pub fn connect() -> Result<Board> {
        let (connection, screen) = x11rb::connect(None)?;
        let root = connection.setup().roots[screen].root;
        let atoms = Atoms::new(&connection)?.reply()?;
        let window = connection.generate_id()?;
        let events = CreateWindowAux::new().event_mask(EventMask::PROPERTY_CHANGE);
        connection.create_window(COPY_DEPTH_FROM_PARENT, window, root, 0, 0, 1, 1, 0, WindowClass::INPUT_OUTPUT, COPY_FROM_PARENT, &events)?.check()?;
        Ok(Board { connection, window, root, atoms, later: Mutex::default() })
    }

    /// Makes the thread in `run` take the next content.
    pub fn wake(&self) {
        let event = ClientMessageEvent::new(8, self.window, self.atoms.MYFILESHARE, [0u8; 20]);
        let _ = self.connection.send_event(false, self.window, EventMask::NO_EVENT, event);
        let _ = self.connection.flush();
    }

    /// Tells about every change and answers everyone who pastes, until the desktop goes away.
    pub fn run(&self, on_change: impl Fn(&Board), next: impl Fn() -> Vec<Offer>) -> Result<()> {
        self.connection.xfixes_query_version(5, 0)?.reply()?;
        self.connection.xfixes_select_selection_input(self.root, self.atoms.CLIPBOARD, SelectionEventMask::SET_SELECTION_OWNER)?.check()?;
        let offers = RefCell::new(Vec::<(Atom, Offer)>::new());
        let mut sending = Vec::<Sending>::new();
        loop {
            let waiting = self.later.lock().unwrap().pop_front();
            let event = waiting.map_or_else(|| self.connection.wait_for_event(), Ok)?;
            match event {
                Event::XfixesSelectionNotify(e) if e.owner != self.window && e.owner != NONE => {
                    std::thread::sleep(QUIET);
                    let mut later = self.later.lock().unwrap();
                    while let Some(event) = self.connection.poll_for_event()? {
                        later.push_back(event);
                    }
                    let again = later.iter().any(|e| matches!(e, Event::XfixesSelectionNotify(_)));
                    drop(later);
                    if !again {
                        on_change(self);
                    }
                }
                Event::ClientMessage(_) => {
                    let new = next().into_iter().filter_map(|offer| Some((self.atom(offer.format)?, offer)));
                    offers.replace(new.collect());
                    self.connection.set_selection_owner(self.window, self.atoms.CLIPBOARD, CURRENT_TIME)?;
                }
                Event::SelectionClear(_) => offers.borrow_mut().clear(),
                Event::SelectionRequest(request) => self.answer(&request, &offers.borrow(), &mut sending)?,
                Event::PropertyNotify(e) if e.state == Property::DELETE => {
                    if let Some(at) = sending.iter().position(|s| (s.window, s.property) == (e.window, e.atom)) {
                        let s = &mut sending[at];
                        let end = (s.at + PIECE).min(s.bytes.len());
                        self.connection.change_property8(PropMode::REPLACE, s.window, s.property, s.format, &s.bytes[s.at..end])?;
                        if s.at == end {
                            sending.remove(at); // an empty piece was the end sign
                        } else {
                            s.at = end;
                        }
                    }
                }
                Event::Error(error) => crate::log(&format!("X11: {error:?}")), // a program closed while pasting, for example
                _ => {}
            }
            self.connection.flush()?;
        }
    }

    fn answer(&self, request: &SelectionRequestEvent, offers: &[(Atom, Offer)], sending: &mut Vec<Sending>) -> Result<()> {
        let property = if request.property == NONE { request.target } else { request.property };
        let mut done = true;
        if request.target == self.atoms.TARGETS {
            let formats: Vec<Atom> = offers.iter().map(|o| o.0).chain([self.atoms.TARGETS]).collect();
            self.connection.change_property32(PropMode::REPLACE, request.requestor, property, AtomEnum::ATOM, &formats)?;
        } else if let Some(bytes) = offers.iter().find(|o| o.0 == request.target).and_then(|o| o.1.what.bytes()) {
            if bytes.len() <= PIECE {
                self.connection.change_property8(PropMode::REPLACE, request.requestor, property, request.target, &bytes)?;
            } else {
                let events = ChangeWindowAttributesAux::new().event_mask(EventMask::PROPERTY_CHANGE);
                self.connection.change_window_attributes(request.requestor, &events)?;
                self.connection.change_property32(PropMode::REPLACE, request.requestor, property, self.atoms.INCR, &[bytes.len() as u32])?;
                sending.push(Sending { window: request.requestor, property, format: request.target, bytes, at: 0 });
            }
        } else {
            done = false;
        }
        let property = if done { property } else { NONE };
        let notice = SelectionNotifyEvent { response_type: SELECTION_NOTIFY_EVENT, sequence: 0, time: request.time, requestor: request.requestor, selection: request.selection, target: request.target, property };
        self.connection.send_event(false, request.requestor, EventMask::NO_EVENT, notice)?;
        Ok(())
    }

    /// The names of all formats the clipboard has now.
    pub fn formats(&self) -> Vec<String> {
        let list = self.ask(self.atoms.TARGETS).unwrap_or_default();
        let atoms = list.chunks_exact(4).map(|b| u32::from_ne_bytes([b[0], b[1], b[2], b[3]]));
        let name = |atom| Some(String::from_utf8_lossy(&self.connection.get_atom_name(atom).ok()?.reply().ok()?.name).into_owned());
        atoms.filter_map(name).collect()
    }

    pub fn fetch(&self, format: &str) -> Option<Vec<u8>> {
        self.ask(self.atom(format)?)
    }

    fn atom(&self, name: &str) -> Option<Atom> {
        Some(self.connection.intern_atom(false, name.as_bytes()).ok()?.reply().ok()?.atom)
    }

    fn ask(&self, format: Atom) -> Option<Vec<u8>> {
        let inbox = self.atoms.MYFILESHARE;
        self.connection.delete_property(self.window, inbox).ok()?;
        self.connection.convert_selection(self.window, self.atoms.CLIPBOARD, format, inbox, CURRENT_TIME).ok()?;
        let answered = self.wait(|e| if let Event::SelectionNotify(e) = e { Some(e.property) } else { None })?;
        if answered == NONE {
            return None;
        }
        let first = self.take(inbox)?;
        if first.type_ != self.atoms.INCR {
            return Some(first.value);
        }
        let mut all = Vec::new();
        while all.len() < TOO_BIG {
            self.wait(|e| matches!(e, Event::PropertyNotify(e) if e.window == self.window && e.atom == inbox && e.state == Property::NEW_VALUE).then_some(()))?;
            let piece = self.take(inbox)?.value;
            if piece.is_empty() {
                return Some(all);
            }
            all.extend(piece);
        }
        None
    }

    /// Reads and deletes, which also tells the other side to send the next piece.
    fn take(&self, property: Atom) -> Option<GetPropertyReply> {
        self.connection.get_property(true, self.window, property, AtomEnum::ANY, 0, u32::MAX / 4).ok()?.reply().ok()
    }

    /// Waits for the other program's answer, but not forever: it may hang or be gone.
    fn wait<T>(&self, pick: impl Fn(&Event) -> Option<T>) -> Option<T> {
        self.connection.flush().ok()?;
        let until = Instant::now() + Duration::from_secs(2);
        while Instant::now() < until {
            match self.connection.poll_for_event().ok()? {
                Some(event) => match pick(&event) {
                    Some(found) => return Some(found),
                    None => self.later.lock().unwrap().push_back(event),
                },
                None => std::thread::sleep(Duration::from_millis(3)),
            }
        }
        None
    }
}
