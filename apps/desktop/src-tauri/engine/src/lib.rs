//! MyFileShare's protocol engine for the laptop. It knows nothing about windows, trays or clipboards.

mod engine;
mod files;
mod hub;
mod lan;
mod link;
pub mod proto;

pub use engine::{Config, Event, Handle, Item, Snapshot, State, start};
pub use files::{read_saved, save, unique_path};
