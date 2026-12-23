//! A stand-in for one of the two devices, to try the other one alone:
//! `cargo run -p engine --features phone --example device -- phone <folder> [pairing link]` or `... -- laptop <folder> <relay>`.
//! It prints what happens and reads commands: `code`, `text hi`, `clip hi`, `file a.jpg|b.jpg`, `image a.png`, `cancel`, `force`, `list`, `bye`.

use engine::{Config, Event, Handle, Snapshot, proto::Info, proto::Role, start};
use std::io::BufRead;
use std::path::PathBuf;
use std::time::Duration;

fn main() {
    let args: Vec<_> = std::env::args().skip(1).collect();
    let (role, name) = if args[0] == "laptop" { (Role::Laptop, "Test laptop") } else { (Role::Phone, "Test phone") };
    let folder = PathBuf::from(&args[1]);
    let link = args.get(2).cloned().unwrap_or_default();
    let config = Config {
        role,
        me: Info { name: name.into(), os: "test".into(), app: "1".into(), ..Info::default() },
        hub: link.clone(),
        state_file: folder.join("state.json"),
        downloads: folder.join("downloads"),
        clips: folder.join("clips"),
        listen: std::env::var_os("NO_WIFI").is_none(),
        protect: |key| key.to_vec(),
        unprotect: |key| Some(key.to_vec()),
    };
    let device = start(config, |event| {
        if !matches!(event, Event::Changed) {
            println!("{event:?}");
        }
    });
    if role == Role::Phone && !link.is_empty() {
        device.scan(link);
    }
    let runtime = tokio::runtime::Builder::new_current_thread().enable_time().build().expect("a tokio runtime");
    for line in std::io::stdin().lock().lines().map_while(Result::ok) {
        match line.split_once(' ').unwrap_or((&line, "")) {
            ("code", _) => {
                device.show_code();
                println!("Code({})", runtime.block_on(until(&device, |s| s.code.is_some() && s.code_ready)).code.unwrap());
            }
            ("text", text) => device.text(text.into()),
            ("clip", text) => device.clip(text.into()),
            ("file", paths) => device.files(paths.split('|').map(PathBuf::from).collect()),
            ("image", path) => device.clip_image(path.into()),
            ("cancel", _) => runtime.block_on(device.snapshot()).unwrap().items.iter().for_each(|item| device.cancel(item.id)),
            ("force", _) => runtime.block_on(device.snapshot()).unwrap().items.iter().for_each(|item| device.force(item.id)),
            ("list", _) => println!("{:?}", runtime.block_on(device.snapshot()).unwrap()),
            ("bye", _) => device.unpair(),
            ("wait", seconds) => std::thread::sleep(Duration::from_secs_f32(seconds.parse().unwrap())),
            other => println!("? {other:?}"),
        }
    }
}

async fn until(device: &Handle, test: impl Fn(&Snapshot) -> bool) -> Snapshot {
    loop {
        let now = device.snapshot().await.expect("it is running");
        if test(&now) {
            return now;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}
