//! The brain: decides what goes over which link and remembers every item until the other side has it.

use crate::files::{self, reserve, safe_name, unique_path};
use crate::link::{FromLink, Kind, LinkId};
use crate::proto::{self, Exchange, Info, MAX_CHUNK, Msg, Offer, Plain, Role, Sealer, Why, text_fits};
use crate::{hub, lan};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Seek, SeekFrom, Write};
use std::net::SocketAddrV4;
use std::path::{Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::sync::{mpsc, oneshot, watch};
use tokio::time::{Instant, sleep_until};
use uuid::Uuid;

/// Files offered ahead of the one that is moving, so a batch of small ones doesn't wait for a round trip each.
const OFFERS: usize = 4;
/// On mobile data, bigger files wait for Wi-Fi unless the user says otherwise.
const METERED_LIMIT: u64 = 25_000_000;
const HISTORY: usize = 100;
/// An automatic copy that couldn't be delivered for this long is old news.
const CLIP_LIFE: Duration = Duration::from_secs(10 * 60);
/// Progress is shown at most this often.
const SHOW_EVERY: Duration = Duration::from_millis(150);
const WIFI_TRIES: u32 = 4;
/// A code nobody scanned is replaced after this long, so a photo of the screen doesn't stay useful.
const CODE_LIFE: Duration = Duration::from_secs(10 * 60);

impl Kind {
    fn chunk(self) -> usize {
        if self == Kind::Wifi { MAX_CHUNK } else { 64 * 1024 }
    }
    /// Bytes on the way at once. Smaller on the relay, so a clipboard copy doesn't queue behind a big file.
    fn window(self) -> u64 {
        if self == Kind::Wifi { 4 << 20 } else { 1 << 20 }
    }
    /// How long an answer may take before the link counts as dead.
    fn patience(self) -> Duration {
        let hurry = if cfg!(feature = "phone") { 5 } else { 1 }; // tests shouldn't take that long
        Duration::from_secs(if self == Kind::Wifi { 10 } else { 20 }) / hurry
    }
}

pub struct Config {
    pub role: Role,
    pub me: Info,
    pub hub: String,
    pub state_file: PathBuf,
    pub downloads: PathBuf,
    /// Pictures that are only meant for the clipboard. Whoever owns the folder cleans it up.
    pub clips: PathBuf,
    /// Accept direct connections (they are always tried when dialling).
    #[cfg(feature = "phone")]
    pub listen: bool,
    /// Encrypts the pairing key for the disk, if the system can.
    pub protect: fn(&[u8]) -> Vec<u8>,
    pub unprotect: fn(&[u8]) -> Option<Vec<u8>>,
}

#[derive(Debug)]
pub enum Event {
    /// Something in the snapshot is different.
    Changed,
    /// Who is paired and how they are connected, see `Snapshot`.
    Status { phone: Option<String>, link: &'static str },
    Paired(String),
    Unpaired,
    /// An automatic clipboard copy from the other device.
    Clip(String),
    /// The same for a picture.
    ClipImage(PathBuf),
    /// Finished: one text, one file, or all files of a batch.
    Received(Vec<Item>),
    Failed(Item),
    Log(String),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum State {
    Waiting,
    Moving,
    Done,
    Stopped,
    Failed,
}

/// A text or a file on its way, or one that was. The same list is the outbox, the inbox and the history.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Item {
    pub id: Uuid,
    /// True if this device sent it.
    pub sent: bool,
    pub text: Option<String>,
    pub name: String,
    pub size: u64,
    pub path: Option<PathBuf>,
    pub batch: Option<Uuid>,
    pub count: Option<usize>,
    pub state: State,
    pub why: Option<Why>,
    /// Bytes the receiver has.
    pub moved: u64,
    /// Milliseconds since 1970.
    pub time: u64,
    /// The other side may already have a part of it.
    #[serde(default)]
    offered: bool,
    /// When the file was last changed. If that is different later, the parts wouldn't fit together.
    #[serde(default)]
    modified: Option<u64>,
    /// Send it over mobile data even though it is big.
    #[serde(default)]
    pub force: bool,
    /// An automatic copy of an image: never shown, never saved.
    #[serde(skip)]
    clip: bool,
    /// Taken off the list. We only remember it until they know that it is over.
    #[serde(default)]
    gone: bool,
}

impl Item {
    fn new(sent: bool, name: String, size: u64) -> Item {
        Item {
            id: Uuid::new_v4(), sent, text: None, name, size, path: None, batch: None, count: None, state: State::Waiting, why: None,
            moved: 0, time: millis(SystemTime::now()), offered: false, modified: None, force: false, clip: false, gone: false,
        }
    }

    fn preview(&self) -> Item {
        Item { text: self.text.as_ref().map(|t| t.chars().take(300).collect()), ..self.clone() }
    }

    /// We gave up on it but they may not know yet. Keep it until we could tell them. If they are the ones sending, that is when they
    /// offer it again: telling them earlier could cross with that offer, and it would look like a new file.
    fn untold(&self) -> bool {
        self.offered && matches!(self.state, State::Stopped | State::Failed)
    }

    fn unfinished(&self) -> bool {
        matches!(self.state, State::Waiting | State::Moving)
    }
}

fn millis(time: SystemTime) -> u64 {
    time.duration_since(UNIX_EPOCH).unwrap_or_default().as_millis() as u64
}

/// An item with what only matters while it is moving.
struct Slot {
    item: Item,
    link: Option<LinkId>,
    file: Option<File>,
    /// Sending: the other side said where to start.
    ready: bool,
    /// Sending: the next byte to send.
    next: u64,
    /// We said that it is over, and then sent this ping.
    told: Option<(LinkId, u32)>,
}

impl From<Item> for Slot {
    fn from(item: Item) -> Slot {
        Slot { item, link: None, file: None, ready: false, next: 0, told: None }
    }
}

#[derive(Clone, Serialize, Deserialize)]
struct Pairing {
    #[serde(skip)]
    key: String,
    hub: String,
    name: String,
    addresses: Vec<SocketAddrV4>,
}

#[derive(Serialize, Deserialize)]
struct Saved {
    pairing: Option<(Vec<u8>, Pairing)>,
    items: Vec<Item>,
}

/// What a window shows.
#[derive(Clone, Debug, Serialize)]
pub struct Snapshot {
    pub phone: Option<String>,
    /// How the phone is connected right now: "wifi", "internet", "away" (it isn't) or "offline" (we aren't).
    pub link: &'static str,
    /// The address to show as a QR code, while pairing.
    pub code: Option<String>,
    /// Whether that code can work right now: pairing needs the internet once.
    pub code_ready: bool,
    /// The phone that scanned the code and is waiting for its user to confirm.
    pub joining: Option<String>,
    pub metered: bool,
    pub outdated: bool,
    pub items: Vec<Item>,
}

enum Cmd {
    Text(String),
    Files(Vec<PathBuf>),
    Clip(String),
    ClipImage(PathBuf),
    Cancel(Uuid),
    Retry(Uuid),
    Force(Uuid),
    Clear,
    ShowCode,
    HideCode,
    Unpair,
    Nudge,
    Downloads(PathBuf),
    Snapshot(oneshot::Sender<Snapshot>),
    Item(Uuid, oneshot::Sender<Option<Item>>),
    #[cfg(feature = "phone")]
    Scan(String),
}

/// Talks to a running engine. Cheap to copy; the engine stops when the last one is dropped.
#[derive(Clone)]
pub struct Handle(mpsc::UnboundedSender<Cmd>);

impl Handle {
    fn send(&self, cmd: Cmd) {
        let _ = self.0.send(cmd); // only fails while the program is closing
    }
    pub fn text(&self, text: String) {
        self.send(Cmd::Text(text));
    }
    pub fn files(&self, paths: Vec<PathBuf>) {
        self.send(Cmd::Files(paths));
    }
    /// The user copied something: put it on the other device's clipboard.
    pub fn clip(&self, text: String) {
        self.send(Cmd::Clip(text));
    }
    /// The same for an image, which only goes over Wi-Fi. The file is deleted afterwards.
    pub fn clip_image(&self, file: PathBuf) {
        self.send(Cmd::ClipImage(file));
    }
    pub fn cancel(&self, id: Uuid) {
        self.send(Cmd::Cancel(id));
    }
    pub fn retry(&self, id: Uuid) {
        self.send(Cmd::Retry(id));
    }
    /// Don't wait for Wi-Fi.
    pub fn force(&self, id: Uuid) {
        self.send(Cmd::Force(id));
    }
    /// Takes everything that is finished off the list. The files stay.
    pub fn clear(&self) {
        self.send(Cmd::Clear);
    }
    pub fn show_code(&self) {
        self.send(Cmd::ShowCode);
    }
    pub fn hide_code(&self) {
        self.send(Cmd::HideCode);
    }
    pub fn unpair(&self) {
        self.send(Cmd::Unpair);
    }
    /// The network changed or the computer woke up: check the connections now.
    pub fn nudge(&self) {
        self.send(Cmd::Nudge);
    }
    pub fn downloads(&self, folder: PathBuf) {
        self.send(Cmd::Downloads(folder));
    }
    pub async fn snapshot(&self) -> Option<Snapshot> {
        let (tx, rx) = oneshot::channel();
        self.send(Cmd::Snapshot(tx));
        rx.await.ok()
    }
    /// The whole item: the snapshot shortens long texts.
    pub async fn item(&self, id: Uuid) -> Option<Item> {
        let (tx, rx) = oneshot::channel();
        self.send(Cmd::Item(id, tx));
        rx.await.ok().flatten()
    }
    #[cfg(feature = "phone")]
    pub fn scan(&self, url: String) {
        self.send(Cmd::Scan(url));
    }
}

/// Runs the engine on its own thread. `on_event` is called there too, so it must be quick.
pub fn start(config: Config, on_event: impl FnMut(Event) + Send + 'static) -> Handle {
    let (tx, commands) = mpsc::unbounded_channel();
    std::thread::Builder::new()
        .name("engine".into())
        .spawn(move || {
            let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("a tokio runtime");
            runtime.block_on(async move {
                let (to_me, from_links) = mpsc::unbounded_channel();
                Engine::new(config, Box::new(on_event), to_me).run(commands, from_links).await;
            });
        })
        .expect("a thread");
    Handle(tx)
}

struct Link {
    id: LinkId,
    kind: Kind,
    sealer: Sealer,
    out: mpsc::UnboundedSender<Vec<u8>>,
    /// They proved they have the key: something they sealed opened.
    up: bool,
    peer: Info,
    /// Pings sent, and how many of them were answered.
    pings: u32,
    pongs: u32,
    /// If nothing at all arrives until then, the link counts as dead.
    due: Option<Instant>,
}

impl Link {
    fn send(&mut self, plain: &Plain) {
        let _ = self.out.send(self.sealer.seal(plain)); // if the link is gone, its Closed is already on the way
    }
    fn say(&mut self, msg: Msg) {
        self.send(&Plain::Msg(msg));
    }
    fn ping(&mut self) {
        self.pings += 1;
        self.say(Msg::Ping);
    }
}

/// A background task that ends when this is dropped.
struct Task(tokio::task::JoinHandle<()>);
impl Drop for Task {
    fn drop(&mut self) {
        self.0.abort();
    }
}
fn task(future: impl Future<Output = ()> + Send + 'static) -> Task {
    Task(tokio::spawn(future))
}

struct Code {
    key: String,
    hub: String,
    joining: Option<String>,
    #[cfg_attr(not(feature = "phone"), allow(dead_code))]
    exchange: Option<Exchange>,
    /// It paired a phone. It only stays so the answer still gets out, and pairs nobody else.
    used: bool,
    online: bool,
    until: Instant,
    _relay: Task,
}

struct Clip {
    id: Uuid,
    text: String,
    since: SystemTime, // it gets older while the computer sleeps, too
    link: Option<LinkId>,
}

struct Engine {
    config: Config,
    emit: Box<dyn FnMut(Event) + Send>,
    to_me: mpsc::UnboundedSender<FromLink>,
    pairing: Option<Pairing>,
    slots: Vec<Slot>,
    links: Vec<Link>,
    relay: Option<Task>,
    online: bool,
    nudge: watch::Sender<()>,
    code: Option<Code>,
    wifi: Option<Task>,
    wifi_at: Option<Instant>,
    wifi_tries: u32,
    clip: Option<Clip>,
    last_clip: Option<Uuid>,
    /// Batches that are arriving, and when to stop waiting for the rest.
    batches: HashMap<Uuid, Instant>,
    outdated: bool,
    dirty: bool,
    changed: bool,
    shown: Instant,
    /// The last status we told.
    status: Option<(Option<String>, &'static str)>,
}

impl Engine {
    fn new(config: Config, emit: Box<dyn FnMut(Event) + Send>, to_me: mpsc::UnboundedSender<FromLink>) -> Engine {
        let mut engine = Engine {
            config, emit, to_me, pairing: None, slots: vec![], links: vec![], relay: None, online: false, nudge: watch::Sender::new(()), code: None,
            wifi: None, wifi_at: None, wifi_tries: 0, clip: None, last_clip: None, batches: HashMap::new(), outdated: false, dirty: false,
            changed: true, shown: Instant::now(), status: None,
        };
        engine.load();
        engine
    }

    async fn run(mut self, mut commands: mpsc::UnboundedReceiver<Cmd>, mut from_links: mpsc::UnboundedReceiver<FromLink>) {
        self.connect();
        loop {
            let wake = self.next_wake();
            let mut heard = None;
            tokio::select! {
                Some(event) = from_links.recv() => heard = self.on_link(event),
                command = commands.recv() => match command {
                    Some(command) => self.on_command(command),
                    None => break,
                },
                _ = sleep_until(wake.unwrap_or_else(Instant::now)), if wake.is_some() => {}
            }
            self.on_time();
            self.pump();
            self.settle(heard);
        }
    }

    // --- Disk ---

    fn load(&mut self) {
        let saved = match files::read_saved(&self.config.state_file) {
            Ok(bytes) => serde_json::from_slice::<Saved>(&bytes).map_err(io::Error::from),
            Err(error) if error.kind() == io::ErrorKind::NotFound => return,
            Err(error) => Err(error),
        };
        match saved {
            Ok(saved) => {
                self.pairing = saved.pairing.and_then(|(key, pairing)| {
                    let key = String::from_utf8((self.config.unprotect)(&key)?).ok()?;
                    Some(Pairing { key, ..pairing })
                });
                self.slots = saved.items.into_iter().map(Slot::from).collect();
                for slot in self.slots.iter_mut().filter(|s| s.item.state == State::Moving) {
                    slot.item.state = State::Waiting;
                }
            }
            Err(error) => {
                // Keep the unreadable file for a look, and start fresh instead of not starting at all.
                self.log(format!("could not read {}: {error}", self.config.state_file.display()));
                let _ = fs::rename(&self.config.state_file, self.config.state_file.with_extension("broken"));
            }
        }
    }

    fn save(&mut self) {
        self.dirty = false;
        let saved = Saved {
            pairing: self.pairing.clone().map(|p| ((self.config.protect)(p.key.as_bytes()), p)),
            items: self.slots.iter().filter(|s| !s.item.clip).map(|s| s.item.clone()).collect(),
        };
        let file = &self.config.state_file;
        if let Err(error) = serde_json::to_vec(&saved).map_err(io::Error::from).and_then(|json| files::save(file, &json)) {
            self.log(format!("could not save {}: {error}", file.display()));
        }
    }

    fn log(&mut self, line: String) {
        (self.emit)(Event::Log(line));
    }

    // --- Links ---

    fn relay_task(&self, hub: &str, key: &str, kind: Kind) -> Task {
        let relay = hub::Relay {
            hub: hub.into(), key: key.into(), role: self.config.role, kind, to: self.to_me.clone(), nudge: self.nudge.subscribe(),
        };
        task(relay.run())
    }

    /// Starts everything that keeps us connected to the paired device.
    fn connect(&mut self) {
        let Some(pairing) = self.pairing.clone() else { return };
        self.online = false;
        self.outdated = false;
        self.relay = Some(self.relay_task(&pairing.hub, &pairing.key, Kind::Relay));
        match self.config.role {
            Role::Laptop => self.look_on_wifi(),
            #[cfg(feature = "phone")]
            Role::Phone if self.config.listen => self.listen(pairing.key),
            #[cfg(feature = "phone")]
            Role::Phone => {}
            #[cfg(not(feature = "phone"))]
            Role::Phone => unreachable!("this build only plays the laptop"),
        }
    }

    fn disconnect(&mut self) {
        self.relay = None;
        self.wifi = None;
        self.wifi_at = None;
        self.online = false;
        for id in self.links.iter().filter(|l| l.kind != Kind::Code).map(|l| l.id).collect::<Vec<_>>() {
            self.close(id);
        }
    }

    fn link(&mut self, id: LinkId) -> Option<&mut Link> {
        self.links.iter_mut().find(|l| l.id == id)
    }

    fn say(&mut self, id: LinkId, msg: Msg) {
        if let Some(link) = self.link(id) {
            link.say(msg);
        }
    }

    fn best(&self) -> Option<&Link> {
        let up = |kind| self.links.iter().find(move |l| l.kind == kind && l.up);
        up(Kind::Wifi).or_else(|| up(Kind::Relay))
    }

    /// Forgets a link, which closes its connection. Whatever was on it waits for the next one.
    fn close(&mut self, id: LinkId) {
        let Some(at) = self.links.iter().position(|l| l.id == id) else { return };
        let link = self.links.remove(at);
        for slot in self.slots.iter_mut().filter(|s| s.link == Some(id)) {
            slot.link = None;
            slot.file = None;
            if slot.item.state == State::Moving {
                slot.item.state = State::Waiting;
            }
        }
        for slot in &mut self.slots {
            slot.told.take_if(|(on, _)| *on == id); // who knows whether they heard it
        }
        if let Some(clip) = &mut self.clip {
            clip.link = clip.link.filter(|l| *l != id);
        }
        match link.kind {
            Kind::Wifi if self.config.role == Role::Laptop => {
                self.wifi = None;
                self.look_on_wifi();
            }
            Kind::Code => {
                if let Some(code) = &mut self.code {
                    code.joining = None;
                }
            }
            _ => {}
        }
        self.log(format!("{:?} link closed", link.kind));
        self.changed = true;
    }

    fn info(&self) -> Info {
        let mut me = self.config.me.clone();
        if self.config.role == Role::Laptop {
            me.ips = lan::addresses(); // so the phone can knock
        }
        me
    }

    /// Something suggests the phone may be on our network: look now, then a few more times.
    fn look_on_wifi(&mut self) {
        if self.config.role == Role::Laptop && self.pairing.is_some() && !self.links.iter().any(|l| l.kind == Kind::Wifi) {
            self.wifi = None; // a search that is still running doesn't know what we know now
            self.wifi_tries = 0;
            self.wifi_at = Some(Instant::now());
        }
    }

    /// Returns the link that something was heard on.
    fn on_link(&mut self, event: FromLink) -> Option<LinkId> {
        match event {
            FromLink::Relay { kind: Kind::Relay, online } if self.relay.is_some() => {
                if self.online != online {
                    self.online = online;
                    self.changed = true;
                    self.log(format!("relay {}", if online { "connected" } else { "lost" }));
                    if !online {
                        self.look_on_wifi();
                    }
                }
            }
            FromLink::Relay { kind, online } => {
                if let Some(code) = self.code.as_mut().filter(|_| kind == Kind::Code) {
                    code.online = online;
                    self.changed = true;
                }
            }
            FromLink::Open { link, kind, sealer, out } => {
                let wanted = if kind == Kind::Code { self.code.is_some() } else { self.pairing.is_some() };
                if !wanted {
                    return None; // dropping `out` closes it
                }
                let mut open = Link { id: link, kind, sealer, out, up: false, peer: Info::default(), pings: 0, pongs: 0, due: None };
                open.say(Msg::Info(self.info()));
                self.links.push(open);
            }
            FromLink::Got { link, plain } => {
                let open = self.link(link)?;
                if !open.up {
                    open.up = true;
                    let kind = open.kind;
                    // Only now does it replace an older one: the laptop may dial two of our addresses and drop the slower one.
                    for old in self.links.iter().filter(|l| l.kind == kind && l.id != link).map(|l| l.id).collect::<Vec<_>>() {
                        self.close(old);
                    }
                    self.changed = true;
                    self.log(format!("{kind:?} link up"));
                }
                self.on_plain(link, plain);
                return Some(link);
            }
            FromLink::Closed { link } => self.close(link),
            FromLink::WifiNotFound => {
                self.wifi = None;
                self.wifi_tries += 1;
                // With the relay working and nothing found, the phone is simply on another network. It says so when that changes.
                let relay_up = self.links.iter().any(|l| l.kind == Kind::Relay && l.up);
                let wait = Duration::from_secs(5 << self.wifi_tries.min(2)); // 10 s, then every 20 s
                self.wifi_at = (!relay_up || self.wifi_tries < WIFI_TRIES).then(|| Instant::now() + wait);
            }
            FromLink::Outdated => {
                self.outdated = true;
                self.changed = true;
            }
        }
        None
    }

    fn on_plain(&mut self, link: LinkId, plain: Plain) {
        let Some(open) = self.link(link) else { return };
        let kind = open.kind;
        let msg = match plain {
            Plain::Chunk { id, offset, data } => return self.on_chunk(link, id, offset, &data),
            Plain::Msg(msg) => msg,
        };
        match msg {
            Msg::Info(info) => {
                open.peer = info.clone();
                self.on_info(kind, info);
            }
            Msg::Pair { r#pub } if kind == Kind::Code => self.on_pair(link, &r#pub),
            Msg::Paired { r#pub } if kind == Kind::Code => self.on_paired(&r#pub),
            _ if kind == Kind::Code => {} // the code is only good for pairing
            Msg::Clip { id, text } => {
                open.say(Msg::Done { id });
                if self.last_clip.replace(id) != Some(id) {
                    (self.emit)(Event::Clip(text));
                }
            }
            Msg::Text { id, text } => {
                open.say(Msg::Done { id });
                if !self.slots.iter().any(|s| s.item.id == id) {
                    let item = Item { id, text: Some(text), state: State::Done, ..Item::new(false, String::new(), 0) };
                    self.slots.push(item.clone().into());
                    self.finished();
                    (self.emit)(Event::Received(vec![item]));
                }
            }
            Msg::File(offer) => self.on_offer(link, offer),
            Msg::Go { id, at } => {
                if let Some(slot) = self.sending(link, id) {
                    slot.ready = at <= slot.item.size && slot.file.as_mut().is_some_and(|f| f.seek(SeekFrom::Start(at)).is_ok());
                    (slot.next, slot.item.moved) = (at, at);
                    if !slot.ready {
                        self.fail(id, Why::Failed);
                    }
                }
            }
            Msg::Ack { id, at } => {
                if let Some(slot) = self.sending(link, id) {
                    slot.item.moved = slot.item.moved.max(at.min(slot.next));
                    self.changed = true;
                }
            }
            Msg::Done { id } => self.on_done(id),
            Msg::Stop { id, why } => self.on_stop(id, why),
            Msg::Want { id } => {
                if self.slots.iter().any(|s| s.item.id == id && s.item.sent) {
                    self.force(id);
                }
            }
            Msg::Bye => {
                self.forget();
                (self.emit)(Event::Unpaired);
            }
            Msg::Ping => open.say(Msg::Pong),
            Msg::Pong => {
                open.pongs = open.pings.min(open.pongs + 1);
                let pongs = open.pongs;
                for slot in self.slots.iter_mut().filter(|s| s.told.is_some_and(|(on, ping)| on == link && ping <= pongs)) {
                    slot.told = None;
                    slot.item.offered = false; // they answer in order, so now they know
                    self.dirty = true;
                }
            }
            Msg::Pair { .. } | Msg::Paired { .. } => {}
        }
    }

    fn on_info(&mut self, kind: Kind, info: Info) {
        self.changed = true;
        if kind == Kind::Code {
            let Some(code) = &mut self.code else { return };
            code.joining = Some(info.name);
            #[cfg(feature = "phone")]
            if self.config.role == Role::Phone {
                // The real phone asks its user here.
                let public = code.exchange.insert(Exchange::new()).public.clone();
                let link = self.links.iter_mut().find(|l| l.kind == Kind::Code).expect("it just spoke");
                link.say(Msg::Pair { r#pub: public });
            }
            return;
        }
        // The new key works, so the code has done its job.
        self.drop_code();
        self.outdated = false;
        let Some(pairing) = &mut self.pairing else { return };
        let addresses: Vec<_> = info.port.map(|port| info.ips.iter().take(8).map(|ip| SocketAddrV4::new(*ip, port)).collect()).unwrap_or_default();
        if pairing.name != info.name || (!addresses.is_empty() && pairing.addresses != addresses) {
            pairing.name = info.name;
            if !addresses.is_empty() {
                pairing.addresses = addresses;
            }
            self.dirty = true;
        }
        if kind == Kind::Relay && self.config.role == Role::Laptop {
            // They just (re)connected, maybe from another network. Is the direct link still good, or possible now?
            match self.links.iter_mut().find(|l| l.kind == Kind::Wifi && l.up) {
                Some(wifi) => wifi.ping(),
                None => self.look_on_wifi(),
            }
        }
    }

    // --- Pairing ---

    fn show_code(&mut self) {
        // While a phone is paired there is no code: what waits for that phone must never end up on another one.
        if self.pairing.is_none() && self.code.is_none() {
            self.new_code(self.config.hub.clone(), proto::new_qr_key());
        }
    }

    fn new_code(&mut self, hub: String, key: String) {
        self.drop_code();
        let relay = self.relay_task(&hub, &key, Kind::Code);
        self.code = Some(Code { key, hub, joining: None, exchange: None, used: false, online: false, until: Instant::now() + CODE_LIFE, _relay: relay });
        self.changed = true;
    }

    fn drop_code(&mut self) {
        self.code = None;
        self.links.retain(|l| l.kind != Kind::Code);
        self.changed = true;
    }

    /// The phone's user confirmed. Work out the permanent key, store it, then answer.
    fn on_pair(&mut self, link: LinkId, theirs: &str) {
        let Some(code) = self.code.as_mut().filter(|code| !code.used) else { return };
        let exchange = Exchange::new();
        let public = exchange.public.clone();
        let Some(key) = exchange.finish(&code.key, theirs) else { return };
        code.used = true;
        code.until = Instant::now() + Duration::from_secs(30);
        let (hub, name) = (code.hub.clone(), code.joining.clone().unwrap_or_default());
        self.adopt(Pairing { key, hub, name, addresses: vec![] });
        self.say(link, Msg::Paired { r#pub: public });
    }

    fn on_paired(&mut self, theirs: &str) {
        let Some(code) = &mut self.code else { return };
        let Some(key) = code.exchange.take().and_then(|exchange| exchange.finish(&code.key, theirs)) else { return };
        let (hub, name) = (code.hub.clone(), code.joining.clone().unwrap_or_default());
        self.adopt(Pairing { key, hub, name, addresses: vec![] });
    }

    fn adopt(&mut self, pairing: Pairing) {
        self.disconnect();
        let name = pairing.name.clone();
        self.pairing = Some(pairing);
        self.save();
        self.connect();
        self.changed = true;
        (self.emit)(Event::Paired(name));
    }

    fn unpair(&mut self) {
        for link in self.links.iter_mut().filter(|l| l.kind != Kind::Code) {
            link.say(Msg::Bye);
        }
        // Closing a link sends what is queued first, but only if its task still runs. Give the relay task a moment.
        if let Some(relay) = self.relay.take() {
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_secs(1)).await;
                drop(relay);
            });
        }
        if let Some(wifi) = self.wifi.take() {
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_secs(1)).await;
                drop(wifi);
            });
        }
        self.forget();
    }

    fn forget(&mut self) {
        self.pairing = None;
        self.drop_code();
        self.clip = None;
        self.disconnect();
        for id in self.slots.iter().filter(|s| s.item.unfinished()).map(|s| s.item.id).collect::<Vec<_>>() {
            self.drop_item(id, State::Stopped, None);
        }
        self.slots.iter_mut().for_each(|s| s.item.offered = false); // nobody is left to tell
        self.dirty = true;
        self.changed = true;
    }

    #[cfg(feature = "phone")]
    fn scan(&mut self, url: &str) {
        let (hub, key) = proto::parse_pair_url(url).expect("a pairing link");
        self.new_code(hub, key);
    }

    #[cfg(feature = "phone")]
    fn listen(&mut self, key: String) {
        let bind = || {
            let tcp = std::net::TcpListener::bind("127.0.0.1:0")?;
            let udp = std::net::UdpSocket::bind("127.0.0.1:0")?;
            tcp.set_nonblocking(true)?;
            udp.set_nonblocking(true)?;
            io::Result::Ok((tokio::net::TcpListener::from_std(tcp)?, tokio::net::UdpSocket::from_std(udp)?))
        };
        let (tcp, udp) = bind().expect("a free port on this computer");
        self.config.me.port = Some(tcp.local_addr().expect("bound").port());
        self.config.me.ips = vec![std::net::Ipv4Addr::LOCALHOST];
        self.wifi = Some(task(lan::listen(key, tcp, udp, self.to_me.clone())));
    }

    // --- Sending ---

    fn sending(&mut self, link: LinkId, id: Uuid) -> Option<&mut Slot> {
        self.slots.iter_mut().find(|s| s.item.id == id && s.item.sent && s.link == Some(link))
    }

    fn add_files(&mut self, paths: Vec<PathBuf>) {
        let batch = (paths.len() > 1).then(|| (Uuid::new_v4(), paths.len()));
        for path in paths {
            let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            let mut item = Item { batch: batch.map(|b| b.0), count: batch.map(|b| b.1), ..Item::new(true, name, 0) };
            match stat(&path) {
                Ok((size, modified)) => (item.size, item.modified) = (size, Some(modified)),
                Err(_) => (item.state, item.why) = (State::Failed, Some(Why::Gone)),
            }
            item.path = Some(path);
            self.slots.push(item.into());
        }
        self.dirty = true;
        self.changed = true;
        self.hurry();
    }

    /// There is something to send: don't wait for the next planned attempt to connect.
    fn hurry(&mut self) {
        if self.pairing.is_some() && self.best().is_none() {
            self.nudge.send_replace(());
            self.look_on_wifi();
        }
    }

    /// Over mobile data too. If they are the ones sending, ask them.
    fn force(&mut self, id: Uuid) {
        let link = self.best().map(|l| l.id);
        let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id && s.item.unfinished()) else { return };
        if slot.item.sent {
            slot.item.force = true;
            self.dirty = true;
            self.changed = true;
        } else if let Some(link) = link {
            self.say(link, Msg::Want { id });
        }
    }

    /// Hands as much to the best link as it can take. Called after everything that happens.
    fn pump(&mut self) {
        let Some(best) = self.best() else { return };
        let (link, kind) = (best.id, best.kind);
        let metered = kind == Kind::Relay && (best.peer.metered || self.config.me.metered);

        if let Some(clip) = &mut self.clip && clip.link != Some(link) {
            clip.link = Some(link);
            let msg = Msg::Clip { id: clip.id, text: clip.text.clone() };
            self.say(link, msg);
        }

        // Tell them about files we stopped while there was no link.
        for i in 0..self.slots.len() {
            let slot = &self.slots[i];
            if slot.item.sent && slot.item.untold() && slot.told.is_none() {
                self.tell(link, slot.item.id, slot.item.why.unwrap_or(Why::Cancelled));
            }
        }

        let mut offered = self.slots.iter().filter(|s| s.item.sent && s.item.text.is_none() && s.link == Some(link)).count();
        for i in 0..self.slots.len() {
            let slot = &mut self.slots[i];
            if !slot.item.sent || !slot.item.unfinished() || slot.link == Some(link) {
                continue;
            }
            if slot.item.clip && kind != Kind::Wifi {
                continue;
            }
            let id = slot.item.id;
            if let Some(text) = slot.item.text.clone() {
                slot.link = Some(link);
                self.say(link, Msg::Text { id, text });
                continue;
            }
            if offered >= OFFERS || (metered && slot.item.size > METERED_LIMIT && !slot.item.force) {
                continue;
            }
            let path = slot.item.path.clone().unwrap_or_default();
            let file = match stat(&path) {
                Ok(now) if Some(now.1) == slot.item.modified && now.0 == slot.item.size => File::open(&path).map_err(|_| Why::Gone),
                Ok(_) => Err(Why::Changed),
                Err(_) => Err(Why::Gone),
            };
            let slot = &mut self.slots[i];
            match file {
                Err(why) => self.fail(id, why),
                Ok(file) => {
                    let resume = slot.item.offered;
                    slot.link = Some(link);
                    slot.file = Some(file);
                    slot.ready = !resume;
                    slot.next = if resume { slot.item.moved } else { 0 };
                    slot.item.moved = slot.next;
                    slot.item.offered = true;
                    slot.item.state = State::Moving;
                    let item = &slot.item;
                    let offer = Offer { id, name: item.name.clone(), size: item.size, resume, clip: item.clip, batch: item.batch, count: item.count };
                    self.say(link, Msg::File(offer));
                    offered += 1;
                    self.dirty = true;
                    self.changed = true;
                }
            }
        }

        let on_the_way = |slots: &[Slot]| slots.iter().filter(|s| s.item.sent && s.link == Some(link)).map(|s| s.next - s.item.moved).sum::<u64>();
        while on_the_way(&self.slots) < kind.window() {
            let Some(slot) = self.slots.iter_mut().find(|s| s.item.sent && s.link == Some(link) && s.ready && s.next < s.item.size) else { break };
            let (id, offset) = (slot.item.id, slot.next);
            let mut data = vec![0; (slot.item.size - offset).min(kind.chunk() as u64) as usize];
            match slot.file.as_mut().expect("open while it is on a link").read_exact(&mut data) {
                Ok(()) => {
                    slot.next += data.len() as u64;
                    if let Some(open) = self.link(link) {
                        open.send(&Plain::Chunk { id, offset, data });
                    }
                }
                Err(_) => self.fail(id, Why::Changed), // shorter than it was, or the drive is gone
            }
        }
    }

    fn on_done(&mut self, id: Uuid) {
        self.clip.take_if(|clip| clip.id == id);
        if let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id && s.item.sent && s.item.unfinished()) {
            slot.item.moved = slot.item.size;
            self.drop_item(id, State::Done, None);
            self.finished();
        }
    }

    fn on_stop(&mut self, id: Uuid, why: Why) {
        let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id) else { return };
        slot.item.offered = false; // they know
        self.dirty = true;
        if !slot.item.unfinished() {
            return;
        }
        if why == Why::Cancelled {
            self.drop_item(id, State::Stopped, None);
        } else {
            self.fail(id, why);
        }
    }

    fn fail(&mut self, id: Uuid, why: Why) {
        self.drop_item(id, State::Failed, Some(why));
        if let Some(slot) = self.slots.iter().find(|s| s.item.id == id) {
            let item = slot.item.clone();
            self.log(format!("{} failed: {why:?}", if item.sent { "sending" } else { "receiving" }));
            if !item.clip {
                (self.emit)(Event::Failed(item)); // nobody asked for an automatic copy, so don't bother them
            }
        }
    }

    /// Ends an item's life on the links and on the disk.
    fn drop_item(&mut self, id: Uuid, state: State, why: Option<Why>) {
        let Some(at) = self.slots.iter().position(|s| s.item.id == id) else { return };
        let slot = &mut self.slots[at];
        (slot.link, slot.file) = (None, None);
        (slot.item.state, slot.item.why) = (state, why);
        self.dirty = true;
        self.changed = true;
        slot.item.gone |= slot.item.clip;
        let ours = if slot.item.sent { slot.item.clip } else { state != State::Done };
        if ours && let Some(file) = slot.item.path.take() {
            let _ = fs::remove_file(file); // our own temporary copy, or half a file, which is no use to anyone
        }
    }

    /// Keeps the list short: the newest `HISTORY` items plus everything unfinished.
    fn finished(&mut self) {
        self.dirty = true;
        self.changed = true;
        if self.batches.is_empty() {
            let mut extra = self.slots.len().saturating_sub(HISTORY);
            self.slots.retain(|s| {
                let drop = extra > 0 && !s.item.unfinished() && !s.item.untold();
                extra -= drop as usize;
                !drop
            });
        }
    }

    // --- Receiving ---

    fn on_offer(&mut self, link: LinkId, offer: Offer) {
        let id = offer.id;
        if offer.clip && self.last_clip == Some(id) {
            return self.say(link, Msg::Done { id }); // they didn't hear the first one
        }
        let at = match self.slots.iter().position(|s| s.item.id == id) {
            Some(at) => at,
            None => {
                let new = Item::new(false, safe_name(&offer.name), offer.size);
                self.slots.push(Item { id, batch: offer.batch, count: offer.count, clip: offer.clip, offered: !offer.clip, ..new }.into());
                self.slots.len() - 1
            }
        };
        let slot = &mut self.slots[at];
        match slot.item.state {
            _ if slot.item.sent || slot.item.size != offer.size => return self.say(link, Msg::Stop { id, why: Why::Failed }),
            State::Done => return self.say(link, Msg::Done { id }),
            State::Stopped | State::Failed => {
                let why = slot.item.why.unwrap_or(Why::Cancelled);
                return self.tell(link, id, why);
            }
            State::Waiting | State::Moving => {}
        }
        slot.file = None;
        let folder = if slot.item.clip { &self.config.clips } else { &self.config.downloads };
        let opened = open_part(folder, &mut slot.item, offer.resume);
        self.dirty = true;
        self.changed = true;
        match opened {
            Err(error) => self.give_up(link, id, &error),
            Ok(file) => {
                (slot.link, slot.file) = (Some(link), Some(file));
                slot.item.state = State::Moving;
                let at = slot.item.moved;
                if at == slot.item.size {
                    self.complete(link, id);
                } else if offer.resume {
                    self.say(link, Msg::Go { id, at });
                }
            }
        }
    }

    fn on_chunk(&mut self, link: LinkId, id: Uuid, offset: u64, data: &[u8]) {
        let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id && !s.item.sent && s.link == Some(link)) else { return };
        let end = offset.saturating_add(data.len() as u64);
        if offset != slot.item.moved || end > slot.item.size {
            return;
        }
        let Some(file) = &mut slot.file else { return };
        if let Err(error) = file.write_all(data) {
            return self.give_up(link, id, &error);
        }
        slot.item.moved = end;
        self.changed = true;
        if end == slot.item.size {
            self.complete(link, id);
        } else {
            self.say(link, Msg::Ack { id, at: end });
        }
    }

    fn give_up(&mut self, link: LinkId, id: Uuid, error: &io::Error) {
        self.log(format!("could not write: {error}"));
        let why = if error.kind() == io::ErrorKind::StorageFull { Why::NoSpace } else { Why::Failed };
        self.fail(id, why);
        self.tell(link, id, why);
    }

    /// Tells them that it is over. The link may already be dead, so only their answer to the ping proves that they heard it.
    fn tell(&mut self, link: LinkId, id: Uuid, why: Why) {
        let Some(open) = self.link(link) else { return };
        open.say(Msg::Stop { id, why });
        open.ping();
        let told = Some((link, open.pings));
        self.slots.iter_mut().filter(|s| s.item.id == id).for_each(|s| s.told = told);
    }

    /// Every byte is here: give the file its real name.
    fn complete(&mut self, link: LinkId, id: Uuid) {
        let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id) else { return };
        slot.file = None; // Windows can't rename an open file
        slot.link = None;
        let part = slot.item.path.clone().unwrap_or_default();
        // Where it started, even if the user chose another folder since: that may be on another drive.
        let path = unique_path(part.parent().unwrap_or(&self.config.downloads), &slot.item.name);
        if let Err(error) = fs::rename(&part, &path) {
            return self.give_up(link, id, &error);
        }
        slot.item.path = Some(path.clone());
        slot.item.state = State::Done;
        slot.item.gone = slot.item.clip;
        let item = slot.item.clone();
        self.say(link, Msg::Done { id });
        self.finished();
        self.save(); // before anything else can go wrong: they delete their copy when they hear "done"
        match item.batch {
            _ if item.clip => {
                self.last_clip = Some(id);
                (self.emit)(Event::ClipImage(path));
            }
            Some(batch) if item.count.unwrap_or(1) > 1 => {
                let finished = self.slots.iter().filter(|s| s.item.batch == Some(batch) && !s.item.unfinished()).count();
                if finished >= item.count.unwrap_or(1) {
                    self.batch_received(batch);
                } else {
                    self.batches.insert(batch, Instant::now() + Duration::from_secs(5));
                }
            }
            _ => (self.emit)(Event::Received(vec![item])),
        }
    }

    fn batch_received(&mut self, batch: Uuid) {
        self.batches.remove(&batch);
        let items = self.slots.iter().filter(|s| s.item.batch == Some(batch) && s.item.state == State::Done);
        let items: Vec<_> = items.map(|s| s.item.clone()).collect();
        if !items.is_empty() {
            (self.emit)(Event::Received(items));
        }
        self.finished();
    }

    // --- Commands ---

    fn on_command(&mut self, command: Cmd) {
        match command {
            Cmd::Text(text) if text_fits(&text) => {
                self.slots.push(Item { text: Some(text), ..Item::new(true, String::new(), 0) }.into());
                self.dirty = true;
                self.changed = true;
                self.hurry();
            }
            Cmd::Text(_) => self.log("text too long".into()), // the window checks this first
            Cmd::Files(paths) => self.add_files(paths),
            Cmd::Clip(text) => {
                self.forget_copy();
                if self.pairing.is_some() && text_fits(&text) {
                    self.clip = Some(Clip { id: Uuid::new_v4(), text, since: SystemTime::now(), link: None });
                    self.hurry();
                }
            }
            Cmd::ClipImage(path) => {
                self.forget_copy();
                let on_wifi = self.best().is_some_and(|l| l.kind == Kind::Wifi);
                match stat(&path) {
                    Ok((size, modified)) if on_wifi => {
                        let name = path.file_name().unwrap_or_default().to_string_lossy().into_owned();
                        let item = Item { path: Some(path), modified: Some(modified), clip: true, ..Item::new(true, name, size) };
                        self.slots.push(item.into());
                    }
                    _ => { let _ = fs::remove_file(path); }
                }
            }
            Cmd::Cancel(id) => {
                let Some(slot) = self.slots.iter().find(|s| s.item.id == id && s.item.unfinished()) else { return };
                if let (false, Some(link)) = (slot.item.sent, slot.link) {
                    self.tell(link, id, Why::Cancelled);
                }
                self.drop_item(id, State::Stopped, None); // the pump tells them if we were sending
            }
            Cmd::Retry(id) => {
                if let Some(slot) = self.slots.iter_mut().find(|s| s.item.id == id && s.item.sent && !s.item.unfinished() && !s.item.gone) {
                    slot.item.gone = true;
                    match (slot.item.text.clone(), slot.item.path.clone()) {
                        (Some(text), _) => self.on_command(Cmd::Text(text)),
                        (None, Some(path)) => self.add_files(vec![path]),
                        _ => {}
                    }
                }
            }
            Cmd::Force(id) => self.force(id),
            Cmd::Clear => {
                self.slots.iter_mut().filter(|s| !s.item.unfinished()).for_each(|s| s.item.gone = true);
                self.dirty = true;
                self.changed = true;
            }
            Cmd::ShowCode => self.show_code(),
            Cmd::HideCode => {
                if !self.code.as_ref().is_some_and(|code| code.used) {
                    self.drop_code();
                } // else our answer may still be on its way, and it goes away by itself
            }
            Cmd::Unpair => self.unpair(),
            Cmd::Nudge => {
                self.nudge.send_replace(());
                // Ask the phone itself, on every link: the relay may not know yet that it is gone.
                self.links.iter_mut().filter(|l| l.up && l.kind != Kind::Code).for_each(Link::ping);
                self.look_on_wifi();
            }
            Cmd::Downloads(folder) => self.config.downloads = folder,
            Cmd::Snapshot(answer) => {
                let _ = answer.send(self.snapshot());
            }
            Cmd::Item(id, answer) => {
                let _ = answer.send(self.slots.iter().find(|s| s.item.id == id).map(|s| s.item.clone()));
            }
            #[cfg(feature = "phone")]
            Cmd::Scan(url) => self.scan(&url),
        }
    }

    /// The user copied something else, so a copy that is still on its way is old news.
    fn forget_copy(&mut self) {
        self.clip = None;
        self.drop_copies(|item| item.sent);
    }

    fn drop_copies(&mut self, which: impl Fn(&Item) -> bool) {
        for id in self.slots.iter().filter(|s| s.item.clip && s.item.unfinished() && which(&s.item)).map(|s| s.item.id).collect::<Vec<_>>() {
            self.drop_item(id, State::Stopped, None);
        }
    }

    fn status(&self) -> (Option<String>, &'static str) {
        let link = match self.best().map(|l| l.kind) {
            Some(Kind::Wifi) => "wifi",
            Some(_) => "internet",
            None if self.online => "away",
            None => "offline",
        };
        (self.pairing.as_ref().map(|p| p.name.clone()), link)
    }

    fn snapshot(&self) -> Snapshot {
        let best = self.best();
        let (phone, link) = self.status();
        Snapshot {
            phone,
            link,
            code: self.code.as_ref().filter(|c| !c.used).map(|c| format!("{}/pair#k={}", c.hub, c.key)),
            code_ready: self.code.as_ref().is_some_and(|c| c.online),
            joining: self.code.as_ref().and_then(|c| c.joining.clone()),
            metered: best.is_some_and(|l| l.kind == Kind::Relay && l.peer.metered),
            outdated: self.outdated,
            items: self.slots.iter().rev().filter(|s| !s.item.clip && !s.item.gone).map(|s| s.item.preview()).collect(),
        }
    }

    // --- Time ---

    fn next_wake(&self) -> Option<Instant> {
        let links = self.links.iter().filter_map(|l| l.due);
        let shown = self.changed.then_some(self.shown + SHOW_EVERY);
        let wifi = self.wifi_at.filter(|_| self.wifi.is_none());
        links.chain(shown).chain(wifi).chain(self.code.as_ref().map(|c| c.until)).chain(self.batches.values().copied()).min()
    }

    fn on_time(&mut self) {
        let now = Instant::now();
        for at in (0..self.links.len()).rev() {
            if self.links[at].due.is_none_or(|due| due > now) {
                continue;
            }
            if self.owes_us(&self.links[at]) {
                self.log("no answer, giving up on this link".into());
                self.close(self.links[at].id);
            } else {
                // They were sending us something and went quiet. That may be fine, so ask.
                let link = &mut self.links[at];
                link.due = None;
                link.ping();
            }
        }
        if self.wifi.is_none() && self.wifi_at.is_some_and(|at| at <= now) {
            self.wifi_at = None;
            if let Some(pairing) = self.pairing.clone() {
                self.wifi = Some(task(lan::connect(pairing.key, pairing.addresses, self.to_me.clone())));
            }
        }
        for batch in self.batches.iter().filter(|(_, at)| **at <= now).map(|(batch, _)| *batch).collect::<Vec<_>>() {
            if self.slots.iter().any(|s| s.item.batch == Some(batch) && s.item.state == State::Moving) {
                self.batches.insert(batch, now + Duration::from_secs(5));
            } else {
                self.batch_received(batch);
            }
        }
        self.clip.take_if(|clip| clip.since.elapsed().unwrap_or_default() > CLIP_LIFE);
        let too_old = millis(SystemTime::now()).saturating_sub(CLIP_LIFE.as_millis() as u64);
        self.drop_copies(|item| item.time < too_old);
        if let Some(code) = self.code.as_mut().filter(|code| code.until <= now) {
            if code.joining.is_some() && !code.used {
                code.until = now + Duration::from_secs(60); // its user is being asked right now
            } else if self.pairing.is_some() {
                self.drop_code();
            } else {
                self.new_code(self.config.hub.clone(), proto::new_qr_key());
            }
        }
    }

    /// Whether an answer from them is due on this link.
    fn owes_us(&self, link: &Link) -> bool {
        !link.up
            || link.pings > link.pongs
            || self.clip.as_ref().is_some_and(|c| c.link == Some(link.id))
            || self.slots.iter().any(|s| s.item.sent && s.link == Some(link.id))
    }

    /// After every step: note how long to wait for a sign of life, save, and tell the window.
    fn settle(&mut self, heard: Option<LinkId>) {
        let now = Instant::now();
        for at in 0..self.links.len() {
            let link = &self.links[at];
            let waiting = self.owes_us(link) || self.slots.iter().any(|s| s.link == Some(link.id));
            let due = if heard == Some(link.id) { None } else { link.due };
            self.links[at].due = waiting.then(|| due.unwrap_or(now + link.kind.patience()));
        }
        // Only here, so that nothing disappears from under a loop over the list.
        self.slots.retain(|s| !s.item.gone || s.item.untold());
        if self.dirty {
            self.save();
        }
        let status = self.status();
        if self.status.as_ref() != Some(&status) {
            let (phone, link) = status.clone();
            self.status = Some(status);
            (self.emit)(Event::Status { phone, link });
        }
        if self.changed && now >= self.shown + SHOW_EVERY {
            self.changed = false;
            self.shown = now;
            (self.emit)(Event::Changed);
        }
    }
}

fn stat(path: &Path) -> io::Result<(u64, u64)> {
    let meta = fs::metadata(path)?;
    if !meta.is_file() {
        return Err(io::Error::other("not a file"));
    }
    Ok((meta.len(), meta.modified().map(millis).unwrap_or(0)))
}

/// Opens the unfinished file at the point where it stopped, or starts it. Sets `path` and `moved`.
fn open_part(folder: &Path, item: &mut Item, resume: bool) -> io::Result<File> {
    if resume
        && let Some(part) = &item.path
        && let Ok(meta) = fs::metadata(part)
        && meta.len() <= item.size
    {
        item.moved = meta.len();
        return OpenOptions::new().append(true).open(part);
    }
    fs::create_dir_all(folder)?;
    let part = item.path.get_or_insert_with(|| unique_path(folder, &format!("{}.part", item.name))).clone();
    item.moved = 0;
    let file = File::create(part)?;
    reserve(&file, item.size)?;
    Ok(file)
}
