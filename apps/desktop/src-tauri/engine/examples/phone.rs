//! A stand-in for the phone, to try the laptop app without one:
//! `cargo run -p engine --features phone --example phone -- <pairing link> <folder>`, then type `text hi`, `clip hi`, `file path`, `list` or `bye`.

use engine::{Config, Event, proto::Info, proto::Role, start};
use std::io::BufRead;
use std::path::PathBuf;

fn main() {
    let mut args = std::env::args().skip(1);
    let (link, folder) = (args.next().expect("a pairing link"), PathBuf::from(args.next().expect("a folder")));
    let config = Config {
        role: Role::Phone,
        me: Info { name: "Test phone".into(), os: "test".into(), app: "1".into(), ..Info::default() },
        hub: String::new(),
        state_file: folder.join("state.json"),
        downloads: folder.join("downloads"),
        listen: std::env::var_os("NO_WIFI").is_none(),
        protect: |key| key.to_vec(),
        unprotect: |key| Some(key.to_vec()),
    };
    let phone = start(config, |event| {
        if !matches!(event, Event::Changed) {
            println!("{event:?}");
        }
    });
    if link != "-" {
        phone.scan(link);
    }
    for line in std::io::stdin().lock().lines().map_while(Result::ok) {
        match line.split_once(' ').unwrap_or((&line, "")) {
            ("text", text) => phone.text(text.into()),
            ("clip", text) => phone.clip(text.into()),
            ("file", paths) => phone.files(paths.split('|').map(PathBuf::from).collect()),
            ("bye", _) => phone.unpair(),
            ("wait", seconds) => std::thread::sleep(std::time::Duration::from_secs_f32(seconds.parse().unwrap())),
            other => println!("? {other:?}"),
        }
    }
}
