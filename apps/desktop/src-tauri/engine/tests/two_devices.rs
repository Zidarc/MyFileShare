//! A phone and a laptop, both played by this engine, talking through a small copy of the relay on this computer.

use engine::{Config, Event, Handle, Item, Snapshot, State, proto::{Info, Role}, start};
use futures_util::{SinkExt, StreamExt};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, atomic::{AtomicBool, AtomicU64, Ordering::Relaxed}};
use std::time::Duration;
use tokio::sync::{broadcast, mpsc};
use tokio::time::{sleep, timeout};
use tokio_tungstenite::tungstenite::{Message, handshake::server::{Request, Response}};
use uuid::Uuid;

const PATIENCE: Duration = Duration::from_secs(20);

/// Behaves like apps/hub: one socket per role, tells both when the other is there, forwards the rest.
#[derive(Clone)]
struct Relay {
    url: String,
    cut: broadcast::Sender<()>,
    bytes: Arc<AtomicU64>,
    /// Pretend the internet is gone.
    down: Arc<AtomicBool>,
    /// Repeat a hello once the session it started is in use, like a relay that turned bad.
    replay: Arc<AtomicBool>,
    /// Every sealed frame it passed on.
    seen: Arc<Mutex<Vec<Vec<u8>>>>,
    /// Pretend it still works but swallow everything, like a dead connection nobody has noticed.
    frozen: Arc<AtomicBool>,
    /// Milliseconds that every message to a device takes, like on slow internet.
    delay: Arc<AtomicU64>,
}

type Sockets = Arc<Mutex<HashMap<(String, &'static str), (u64, mpsc::UnboundedSender<Message>)>>>;

impl Relay {
    async fn new() -> Relay {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let relay = Relay {
            url: format!("http://{}", listener.local_addr().unwrap()),
            cut: broadcast::channel(8).0,
            bytes: Arc::default(),
            down: Arc::default(),
            frozen: Arc::default(),
            replay: Arc::default(),
            seen: Arc::default(),
            delay: Arc::default(),
        };
        let (me, sockets) = (relay.clone(), Sockets::default());
        tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                if !me.down.load(Relaxed) {
                    tokio::spawn(me.clone().serve(stream, sockets.clone()));
                }
            }
        });
        relay
    }

    async fn serve(self, stream: tokio::net::TcpStream, sockets: Sockets) {
        let mut query = String::new();
        #[allow(clippy::result_large_err)]
        let read_query = |request: &Request, response: Response| {
            query = request.uri().query().unwrap_or("").to_owned();
            Ok(response)
        };
        let Ok(mut ws) = tokio_tungstenite::accept_hdr_async(stream, read_query).await else { return };
        let room = query.split('&').find_map(|p| p.strip_prefix("room=")).unwrap().to_owned();
        let (role, other) = if query.contains("role=phone") { ("phone", "laptop") } else { ("laptop", "phone") };
        let peer = |online: bool| Message::text(format!("{{\"type\":\"peer\",\"online\":{online}}}"));
        let (tx, mut rx) = mpsc::unbounded_channel();
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let me = NEXT.fetch_add(1, Relaxed);
        let mut cut = self.cut.subscribe();
        let mut hello = None;
        {
            let mut all = sockets.lock().unwrap();
            all.insert((room.clone(), role), (me, tx.clone()));
            let there = all.get(&(room.clone(), other));
            let _ = tx.send(peer(there.is_some()));
            if let Some((_, there)) = there {
                let _ = there.send(peer(true));
            }
        }
        drop(tx);
        loop {
            tokio::select! {
                _ = cut.recv() => break,
                out = rx.recv() => match out {
                    Some(message) => {
                        sleep(Duration::from_millis(self.delay.load(Relaxed))).await;
                        if ws.send(message).await.is_err() { break }
                    }
                    None => break, // replaced
                },
                message = ws.next() => match message {
                    Some(Ok(Message::Text(text))) if text.as_str() == "ping" => {
                        // Behind everything that is still on its way to them, like in a real connection.
                        if let Some((_, mine)) = sockets.lock().unwrap().get(&(room.clone(), role)) { let _ = mine.send(Message::text("pong")); }
                    }
                    Some(Ok(Message::Binary(_))) if self.frozen.load(Relaxed) => {}
                    Some(Ok(Message::Binary(frame))) => {
                        self.bytes.fetch_add(frame.len() as u64, Relaxed);
                        let sealed = frame[0] == 1;
                        if sealed && frame.len() < 1000 { self.seen.lock().unwrap().push(frame.to_vec()); }
                        if let Some((_, there)) = sockets.lock().unwrap().get(&(room.clone(), other)) {
                            let _ = there.send(Message::Binary(frame.clone()));
                            if let Some(old) = hello.take_if(|_| sealed && self.replay.load(Relaxed)) { let _ = there.send(Message::Binary(old)); }
                        }
                        if !sealed { hello = Some(frame); }
                    }
                    Some(Ok(_)) => {}
                    _ => break,
                },
            }
        }
        let mut all = sockets.lock().unwrap();
        if all.get(&(room.clone(), role)).is_some_and(|s| s.0 == me) {
            all.remove(&(room.clone(), role));
            if let Some((_, there)) = all.get(&(room, other)).filter(|_| !self.frozen.load(Relaxed)) {
                let _ = there.send(peer(false));
            }
        }
    }

    fn break_connections(&self) {
        let _ = self.cut.send(());
    }
}

/// What stays when a device is switched off: who it is and what is on its disk.
struct Disk {
    role: Role,
    hub: String,
    listen: bool,
    dir: PathBuf,
}

impl Drop for Disk {
    fn drop(&mut self) {
        if !std::thread::panicking() {
            let _ = std::fs::remove_dir_all(&self.dir);
        }
    }
}

struct Device {
    engine: Handle,
    events: mpsc::UnboundedReceiver<Event>,
    disk: Disk,
}

impl Disk {
    fn switch_on(self) -> Device {
        let (tx, events) = mpsc::unbounded_channel();
        let config = Config {
            role: self.role,
            me: Info { name: format!("my {}", self.role.name()), os: "test".into(), app: "1".into(), ..Info::default() },
            hub: self.hub.clone(),
            state_file: self.dir.join("state.json"),
            downloads: self.dir.join("downloads"),
            clips: self.dir.join("clips"),
            listen: self.listen,
            protect: |key| key.iter().map(|b| b ^ 1).collect(),
            unprotect: |key| Some(key.iter().map(|b| b ^ 1).collect()),
        };
        let engine = start(config, move |event| {
            let _ = tx.send(event);
        });
        Device { engine, events, disk: self }
    }
}

impl Device {
    fn new(role: Role, relay: &Relay, listen: bool) -> Device {
        let dir = std::env::temp_dir().join(format!("mfs-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        Disk { role, hub: relay.url.clone(), listen, dir }.switch_on()
    }

    async fn switch_off(self) -> Disk {
        let Device { engine, mut events, disk } = self;
        drop(engine);
        while events.recv().await.is_some() {} // until it has really stopped
        disk
    }

    async fn until(&self, what: &str, test: impl Fn(&Snapshot) -> bool) -> Snapshot {
        let polling = async {
            loop {
                let now = self.engine.snapshot().await.unwrap();
                if test(&now) {
                    return now;
                }
                sleep(Duration::from_millis(20)).await;
            }
        };
        match timeout(PATIENCE, polling).await {
            Ok(snapshot) => snapshot,
            Err(_) => panic!("{}: never saw {what}. Now: {:#?}", self.disk.role.name(), self.engine.snapshot().await),
        }
    }

    async fn event<T>(&mut self, what: &str, pick: impl Fn(Event) -> Option<T>) -> T {
        let waiting = async {
            loop {
                if let Some(found) = pick(self.events.recv().await.expect("the engine stopped")) {
                    return found;
                }
            }
        };
        timeout(PATIENCE, waiting).await.unwrap_or_else(|_| panic!("{}: no {what}", self.disk.role.name()))
    }

    /// Until a copied picture is on its way to this device, but not all of it.
    async fn half_a_picture(&self) {
        let started = async { while !std::fs::read_dir(self.disk.dir.join("clips")).is_ok_and(|mut d| d.next().is_some()) { sleep(Duration::from_millis(2)).await } };
        timeout(PATIENCE, started).await.expect("a picture");
    }

    /// Until nothing on its disk names this file any more.
    async fn forgot(&self, name: &str) {
        let saved = || std::fs::read_to_string(self.disk.dir.join("state.json")).unwrap_or_default();
        let gone = async { while saved().contains(name) { sleep(Duration::from_millis(20)).await } };
        timeout(PATIENCE, gone).await.unwrap_or_else(|_| panic!("{} still remembers {name}", self.disk.role.name()));
    }

    async fn received(&mut self) -> Vec<Item> {
        self.event("item", |e| if let Event::Received(items) = e { Some(items) } else { None }).await
    }

    fn file(&self, name: &str, content: &[u8]) -> PathBuf {
        let path = self.disk.dir.join(name);
        std::fs::write(&path, content).unwrap();
        path
    }

    fn downloads(&self) -> Vec<String> {
        let mut names: Vec<_> =
            std::fs::read_dir(self.disk.dir.join("downloads")).map(|d| d.map(|f| f.unwrap().file_name().into_string().unwrap()).collect()).unwrap_or_default();
        names.sort();
        names
    }
}

/// Two devices that are paired the way a user does it: the laptop shows a code, the phone scans it.
async fn paired(relay: &Relay, wifi: bool) -> (Device, Device) {
    let laptop = Device::new(Role::Laptop, relay, false);
    let phone = Device::new(Role::Phone, relay, wifi);
    laptop.engine.show_code();
    let code = laptop.until("a code", |s| s.code.is_some()).await.code.unwrap();
    phone.engine.scan(code);
    let link = if wifi { "wifi" } else { "internet" };
    laptop.until("the phone", |s| s.phone.as_deref() == Some("my phone") && s.link == link && s.code.is_none()).await;
    phone.until("the laptop", |s| s.phone.as_deref() == Some("my laptop") && s.link == link).await;
    (laptop, phone)
}

fn noise(size: usize) -> Vec<u8> {
    let mut x = 0x2545_f491_u32;
    (0..size).map(|_| { x ^= x << 13; x ^= x >> 17; x ^= x << 5; x as u8 }).collect()
}

fn same(path: &Path, content: &[u8]) {
    assert!(std::fs::read(path).unwrap() == content, "{} arrived damaged", path.display());
}

#[tokio::test]
async fn text_clipboard_and_files_both_ways_over_wifi() {
    let relay = Relay::new().await;
    let (mut laptop, mut phone) = paired(&relay, true).await;

    laptop.engine.clip("copied on the laptop".into());
    assert_eq!(phone.event("clip", |e| if let Event::Clip(t) = e { Some(t) } else { None }).await, "copied on the laptop");
    phone.engine.text("سلام from the phone".into());
    assert_eq!(laptop.received().await[0].text.as_deref(), Some("سلام from the phone"));

    let photo = noise(3_000_000);
    phone.engine.files(vec![phone.file("photo.jpg", &photo)]);
    let got = laptop.received().await.remove(0);
    same(got.path.as_deref().unwrap(), &photo);

    let before = relay.bytes.load(Relaxed);
    let files: Vec<_> = (0..12).map(|i| laptop.file(&format!("{i}.bin"), &noise(i * 50_000))).collect(); // the first is empty
    laptop.engine.files(files);
    let batch = phone.received().await;
    assert_eq!(batch.len(), 12, "a batch arrives as one");
    for item in &batch {
        let i: usize = item.name.trim_end_matches(".bin").parse().unwrap();
        same(item.path.as_deref().unwrap(), &noise(i * 50_000));
    }
    assert_eq!(relay.bytes.load(Relaxed), before, "nothing goes through the internet when Wi-Fi works");
    laptop.until("everything sent", |s| s.items.iter().all(|i| i.state == State::Done)).await;

    // A second file with the same name must not replace the first.
    phone.engine.files(vec![phone.file("photo.jpg", b"another one")]);
    laptop.received().await;
    assert_eq!(laptop.downloads(), ["photo (2).jpg", "photo.jpg"]);
}

#[tokio::test]
async fn an_interrupted_file_carries_on_where_it_stopped() {
    let relay = Relay::new().await;
    let (laptop, mut phone) = paired(&relay, false).await;
    let video = noise(12_000_000);
    let before = relay.bytes.load(Relaxed);
    laptop.engine.files(vec![laptop.file("video.mp4", &video)]);
    for part in [2_000_000, 7_000_000] {
        phone.until("some progress", |s| s.items.first().is_some_and(|i| i.moved > part)).await;
        relay.break_connections();
    }
    let got = phone.received().await.remove(0);
    same(got.path.as_deref().unwrap(), &video);
    let used = relay.bytes.load(Relaxed) - before;
    assert!(used < 16_000_000, "sent {used} bytes for a 12 MB file, so it started over");
    assert_eq!(phone.downloads(), ["video.mp4"]);
}

#[tokio::test]
async fn a_sender_that_vanishes_is_noticed_too() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, false).await;
    phone.engine.files(vec![phone.file("video.mp4", &noise(12_000_000))]);
    laptop.until("some progress", |s| s.items.first().is_some_and(|i| i.moved > 1_000_000)).await;
    relay.frozen.store(true, Relaxed); // from now on nobody tells the laptop anything
    relay.down.store(true, Relaxed);
    let _phone = phone.switch_off().await;
    laptop.until("the file waiting", |s| s.items[0].state == State::Waiting && s.link != "internet").await;
}

#[tokio::test]
async fn things_wait_for_a_device_that_is_off_even_across_restarts() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, true).await;
    let phone = phone.switch_off().await;
    laptop.until("phone away", |s| s.link == "away").await;

    laptop.engine.text("read this later".into());
    laptop.engine.files(vec![laptop.file("report.pdf", b"%PDF")]);
    laptop.until("both waiting", |s| s.items.len() == 2).await;
    let laptop = laptop.switch_off().await.switch_on();
    laptop.until("still waiting", |s| s.items.len() == 2 && s.items.iter().all(|i| i.state == State::Waiting)).await;

    let mut phone = phone.switch_on();
    let mut got = vec![phone.received().await.remove(0), phone.received().await.remove(0)];
    got.sort_by_key(|i| i.text.is_none());
    assert_eq!(got[0].text.as_deref(), Some("read this later"));
    same(got[1].path.as_deref().unwrap(), b"%PDF");
    laptop.until("all sent", |s| s.items.iter().all(|i| i.state == State::Done)).await;
}

#[tokio::test]
async fn works_without_internet_and_moves_to_the_internet_when_wifi_goes() {
    let relay = Relay::new().await;
    let (mut laptop, phone) = paired(&relay, true).await;
    relay.down.store(true, Relaxed);
    relay.break_connections();
    phone.engine.text("no internet, no problem".into());
    assert_eq!(laptop.received().await[0].text.as_deref(), Some("no internet, no problem"));

    // The laptop restarts without internet and still finds the phone where it was.
    let mut laptop = laptop.switch_off().await.switch_on();
    laptop.until("wifi", |s| s.link == "wifi").await;
    phone.engine.text("again".into());
    assert_eq!(laptop.received().await[0].text.as_deref(), Some("again"));

    // Internet is back, and the phone's new life has no direct connection: a file in the middle of moving changes links.
    relay.down.store(false, Relaxed);
    let big = noise(40_000_000);
    laptop.engine.nudge();
    laptop.engine.files(vec![laptop.file("big.iso", &big)]);
    phone.until("some of it", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    let mut phone = phone.switch_off().await;
    phone.listen = false;
    let mut phone = phone.switch_on();
    let got = phone.received().await.remove(0);
    same(got.path.as_deref().unwrap(), &big);
}

#[tokio::test]
async fn a_connection_that_dies_silently_is_noticed_and_replaced() {
    let relay = Relay::new().await;
    let (laptop, mut phone) = paired(&relay, false).await;
    relay.frozen.store(true, Relaxed);
    laptop.engine.text("hello?".into());
    laptop.until("it gave up on the link", |s| s.link != "internet").await;
    relay.frozen.store(false, Relaxed);
    assert_eq!(phone.received().await[0].text.as_deref(), Some("hello?"));
    laptop.until("sent", |s| s.items[0].state == State::Done).await;
}

#[tokio::test]
async fn either_side_can_cancel_and_nothing_is_left_behind() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, false).await;
    for sender_cancels in [true, false] {
        laptop.engine.files(vec![laptop.file("huge.bin", &noise(30_000_000))]);
        let item = phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0 && i.state == State::Moving)).await.items.remove(0);
        assert_eq!(phone.downloads(), ["huge.bin.part"]);
        if sender_cancels { laptop.engine.cancel(item.id) } else { phone.engine.cancel(item.id) }
        phone.until("stopped", |s| s.items[0].state == State::Stopped).await;
        laptop.until("stopped", |s| s.items[0].state == State::Stopped).await;
        assert!(phone.downloads().is_empty());
        laptop.engine.clear();
        phone.engine.clear();
    }

    // Cancelled while the phone is off: it hears about it later and cleans up.
    laptop.engine.files(vec![laptop.file("huge.bin", &noise(30_000_000))]);
    phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    relay.down.store(true, Relaxed);
    relay.break_connections();
    let id = laptop.until("offline", |s| s.link == "offline").await.items[0].id;
    laptop.engine.cancel(id);
    laptop.engine.clear();
    relay.down.store(false, Relaxed);
    phone.until("stopped", |s| s.items[0].state == State::Stopped).await;
    assert!(phone.downloads().is_empty());
}

#[tokio::test]
async fn a_file_the_receiver_cancelled_while_apart_does_not_come_back() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, false).await;
    laptop.engine.files(vec![laptop.file("huge.bin", &noise(30_000_000))]);
    phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    relay.down.store(true, Relaxed);
    relay.break_connections();
    let id = phone.until("offline", |s| s.link == "offline").await.items[0].id;
    phone.engine.cancel(id);
    phone.engine.clear();
    relay.down.store(false, Relaxed);
    laptop.until("stopped", |s| s.items[0].state == State::Stopped).await;
    assert!(phone.downloads().is_empty());
}

#[tokio::test]
async fn cancelling_on_a_connection_that_is_already_dead_counts_too() {
    for sender_cancels in [true, false] {
        let relay = Relay::new().await;
        let (laptop, phone) = paired(&relay, false).await;
        laptop.engine.files(vec![laptop.file("film.mp4", &noise(30_000_000))]);
        let id = phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await.items[0].id;
        relay.frozen.store(true, Relaxed); // nobody has noticed yet
        let (who, other) = if sender_cancels { (&laptop, &phone) } else { (&phone, &laptop) };
        who.engine.cancel(id);
        who.engine.clear();
        who.until("an empty list", |s| s.items.is_empty()).await;
        sleep(Duration::from_millis(200)).await; // what it said is lost
        relay.frozen.store(false, Relaxed);
        relay.break_connections();
        other.until("stopped", |s| s.items[0].state == State::Stopped).await;
        assert!(phone.downloads().is_empty());
        who.forgot("film.mp4").await;
    }
}

#[tokio::test]
async fn what_both_sides_gave_up_on_is_not_remembered_forever() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, false).await;
    laptop.engine.files(vec![laptop.file("film.mp4", &noise(30_000_000))]);
    let id = phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await.items[0].id;
    relay.down.store(true, Relaxed);
    relay.break_connections();
    for device in [&laptop, &phone] {
        device.until("offline", |s| s.link == "offline").await;
        device.engine.cancel(id);
        device.engine.clear();
    }
    relay.down.store(false, Relaxed);
    laptop.forgot("film.mp4").await;
    phone.forgot("film.mp4").await;

    // Nobody is left to tell.
    laptop.engine.files(vec![laptop.file("other.mp4", &noise(30_000_000))]);
    phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    phone.engine.unpair();
    phone.engine.clear();
    phone.forgot("other.mp4").await;
}

#[tokio::test]
async fn cancelled_and_sent_again_while_the_phone_is_away_arrives_once() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, false).await;
    laptop.engine.files(vec![laptop.file("huge.bin", &noise(30_000_000))]);
    phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    relay.down.store(true, Relaxed);
    relay.break_connections();
    let id = laptop.until("offline", |s| s.link == "offline").await.items[0].id;
    laptop.engine.cancel(id);
    laptop.engine.retry(id);
    laptop.engine.retry(id); // a double click
    relay.down.store(false, Relaxed);
    phone.until("the new one here and the old one gone", |s| s.items.iter().map(|i| i.state).eq([State::Done, State::Stopped])).await;
    assert_eq!(phone.downloads(), ["huge.bin"]);
}

#[tokio::test]
async fn a_file_that_is_arriving_survives_a_change_of_the_folder() {
    let relay = Relay::new().await;
    let (laptop, mut phone) = paired(&relay, false).await;
    laptop.engine.files(vec![laptop.file("film.mp4", &noise(12_000_000))]);
    phone.until("progress", |s| s.items.first().is_some_and(|i| i.moved > 0)).await;
    phone.engine.downloads(phone.disk.dir.join("elsewhere")); // maybe on another drive, where it can't simply be moved to
    phone.received().await;
    assert_eq!(phone.downloads(), ["film.mp4"]);
}

#[tokio::test]
async fn a_copied_picture_uses_no_mobile_data_and_never_replaces_a_newer_copy() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, true).await;
    laptop.engine.clip_image(laptop.file("copied.png", &noise(40_000_000)));
    phone.half_a_picture().await;
    let mut phone = phone.switch_off().await;
    let before = relay.bytes.load(Relaxed);
    phone.listen = false; // it left the Wi-Fi
    let mut phone = phone.switch_on();
    laptop.until("internet", |s| s.link == "internet").await;
    laptop.engine.clip("newer".into());
    assert_eq!(phone.event("clip", |e| if let Event::Clip(t) = e { Some(t) } else { None }).await, "newer");
    assert!(relay.bytes.load(Relaxed) - before < 100_000, "the picture went over the internet");

    let mut phone = phone.switch_off().await;
    phone.listen = true;
    let mut phone = phone.switch_on();
    laptop.until("wifi", |s| s.link == "wifi").await;
    laptop.engine.files(vec![laptop.file("later.bin", b"x")]);
    let old = |e| match e { Event::ClipImage(_) => Some(true), Event::Received(_) => Some(false), _ => None };
    assert!(!phone.event("file", old).await, "the old picture replaced the newer text");
}

#[tokio::test]
async fn a_copied_picture_that_is_gone_stops_nothing_else() {
    let relay = Relay::new().await;
    let (laptop, phone) = paired(&relay, true).await;
    let picture = laptop.file("copied.png", &noise(40_000_000));
    laptop.engine.clip_image(picture.clone());
    phone.half_a_picture().await;
    let phone = phone.switch_off().await;
    laptop.until("phone away", |s| s.link == "away").await;
    std::fs::remove_file(picture).unwrap();
    laptop.engine.text("still here".into());
    assert_eq!(phone.switch_on().received().await[0].text.as_deref(), Some("still here"));
}

#[tokio::test]
async fn copied_pictures_push_nothing_out_of_the_list() {
    let relay = Relay::new().await;
    let (laptop, mut phone) = paired(&relay, true).await;
    laptop.engine.text("keep me".into());
    phone.received().await;
    for i in 0..101 {
        laptop.engine.clip_image(laptop.file(&format!("{i}.png"), b"a picture"));
        phone.event("picture", |e| matches!(e, Event::ClipImage(_)).then_some(())).await;
    }
    laptop.engine.text("and me".into());
    phone.received().await;
    for device in [laptop, phone] {
        device.until("both texts", |s| s.items.len() == 2 && s.items.iter().all(|i| i.state == State::Done)).await;
    }
}

#[tokio::test]
async fn slow_internet_is_not_mistaken_for_none() {
    let relay = Relay::new().await;
    let (mut laptop, phone) = paired(&relay, false).await;
    relay.delay.store(100, Relaxed);
    phone.engine.files(vec![phone.file("photo.jpg", &noise(3_000_000))]);
    laptop.until("some progress", |s| s.items.first().is_some_and(|i| i.moved > 500_000)).await;
    laptop.engine.nudge(); // its answer has to wait behind the pieces that are on their way
    let whole = |e| match e {
        Event::Log(line) if line == "relay lost" => panic!("gave up on a connection that works"),
        Event::Received(items) => Some(items),
        _ => None,
    };
    laptop.event("photo", whole).await;
}

#[tokio::test]
async fn whoever_looks_finds_out_that_the_phone_is_gone() {
    let relay = Relay::new().await;
    let (laptop, _phone) = paired(&relay, false).await;
    relay.frozen.store(true, Relaxed); // the phone's battery died, and nobody told the relay
    laptop.engine.nudge(); // somebody opens the window
    laptop.until("the truth", |s| s.link != "internet").await;
}

#[cfg(windows)]
#[tokio::test]
async fn another_program_that_reads_our_file_does_not_cost_the_pairing() {
    use std::os::windows::fs::OpenOptionsExt;
    let relay = Relay::new().await;
    let (laptop, _phone) = paired(&relay, false).await;
    let laptop = laptop.switch_off().await;
    let scanner = std::fs::OpenOptions::new().read(true).share_mode(0).open(laptop.dir.join("state.json")).unwrap();
    std::thread::spawn(move || {
        std::thread::sleep(Duration::from_millis(700));
        drop(scanner);
    });
    laptop.switch_on().until("still paired", |s| s.phone.is_some()).await;
}

#[tokio::test]
async fn a_code_works_once_and_unpairing_reaches_the_other_side() {
    let relay = Relay::new().await;
    let laptop = Device::new(Role::Laptop, &relay, false);
    let mut phone = Device::new(Role::Phone, &relay, true);
    laptop.engine.show_code();
    let code = laptop.until("a code", |s| s.code.is_some()).await.code.unwrap();
    phone.engine.scan(code.clone());
    laptop.until("paired", |s| s.link == "wifi" && s.code.is_none()).await;

    let thief = Device::new(Role::Phone, &relay, true);
    thief.engine.scan(code);
    sleep(Duration::from_millis(500)).await;
    assert_eq!(thief.engine.snapshot().await.unwrap().phone, None);
    let saved = std::fs::read_to_string(laptop.disk.dir.join("state.json")).unwrap();
    assert!(saved.contains("my phone"), "the pairing is on the disk");

    laptop.engine.unpair();
    phone.event("unpaired", |e| matches!(e, Event::Unpaired).then_some(())).await;
    assert_eq!(phone.engine.snapshot().await.unwrap().phone, None);
    assert_eq!(laptop.engine.snapshot().await.unwrap().phone, None);
}

#[tokio::test]
async fn a_replayed_hello_does_not_make_the_same_keys_again() {
    let relay = Relay::new().await;
    relay.replay.store(true, Relaxed);
    let (laptop, mut phone) = paired(&relay, false).await;
    laptop.engine.text("still works".into());
    assert_eq!(phone.received().await[0].text.as_deref(), Some("still works"));
    // With the same key and counter, the same first message would become the same bytes again.
    let mut frames = relay.seen.lock().unwrap().clone();
    let all = frames.len();
    frames.sort();
    frames.dedup();
    assert_eq!(frames.len(), all, "a sealed frame was sent twice");
}

#[tokio::test]
async fn files_that_disappear_or_change_fail_with_a_reason() {
    let relay = Relay::new().await;
    let laptop = Device::new(Role::Laptop, &relay, false);
    let gone = laptop.file("gone.txt", b"x");
    let changed = laptop.file("changed.txt", b"x");
    laptop.engine.files(vec![gone.clone(), changed.clone(), laptop.disk.dir.clone()]);
    laptop.until("queued", |s| s.items.len() == 3).await;
    std::fs::remove_file(gone).unwrap();
    std::fs::write(changed, b"xy").unwrap();
    let phone = Device::new(Role::Phone, &relay, true);
    laptop.engine.show_code();
    phone.engine.scan(laptop.until("a code", |s| s.code.is_some()).await.code.unwrap());
    let items = laptop.until("failures", |s| s.items.iter().all(|i| i.state == State::Failed)).await.items;
    let reasons: Vec<_> = items.iter().map(|i| format!("{:?}", i.why.unwrap())).collect();
    assert_eq!(reasons, ["Gone", "Changed", "Gone"]);
}
