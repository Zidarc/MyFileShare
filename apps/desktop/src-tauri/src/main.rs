//! The laptop app: a small background program with a tray icon. Its window is a web page that only exists while it is open.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod clipboard;
mod system;

use clipboard::{Clipboard, Content, Copied, Signal, Wanted};
use engine::{Config, Event, Handle, Item, Snapshot, State as ItemState, proto::Info, proto::Role};
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};
use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::webview::PageLoadEvent;
use tauri::{AppHandle, DragDropEvent, Emitter, Manager, RunEvent, State, WebviewUrl, WebviewWindowBuilder, WindowEvent, generate_context, generate_handler};
use tauri_plugin_autostart::ManagerExt;
use uuid::Uuid;

const HUB: &str = "https://myfileshare.myfileshare-hub.workers.dev";
/// Passed when the computer starts us, so no window pops up.
const HIDDEN: &str = "--hidden";
/// `myfileshare --send file...`, used by "Send to" in the file manager.
pub const SEND: &str = "--send";

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
struct Settings {
    /// Put what is copied here on the phone.
    clipboard: bool,
    folder: Option<PathBuf>,
    /// Staying connected is the point of this program, so it starts with the computer unless told otherwise.
    autostart: bool,
}

impl Default for Settings {
    fn default() -> Settings {
        Settings { clipboard: true, folder: None, autostart: true }
    }
}

struct App {
    engine: Handle,
    clipboard: Clipboard,
    settings: Mutex<Settings>,
    wanted: Arc<Wanted>,
    share_item: CheckMenuItem<tauri::Wry>,
    autostart: AtomicBool,
    data: PathBuf,
    downloads: PathBuf,
}

impl App {
    fn folder(&self) -> PathBuf {
        self.settings.lock().unwrap().folder.clone().unwrap_or_else(|| self.downloads.clone())
    }

    fn change(&self, change: impl FnOnce(&mut Settings)) {
        let mut settings = self.settings.lock().unwrap();
        change(&mut settings);
        let saved = serde_json::to_vec_pretty(&*settings).map_err(Into::into).and_then(|json| engine::save(&self.data.join("settings.json"), &json));
        if let Err(error) = saved {
            log(&format!("could not save the settings: {error}"));
        }
    }

    fn set_clipboard(&self, on: bool) {
        self.change(|s| s.clipboard = on);
        self.wanted.share.store(on, Relaxed);
        let _ = self.share_item.set_checked(on);
    }

    /// Queues files for the phone. Gives back the names of folders, which can't be sent.
    fn send(&self, paths: Vec<PathBuf>) -> Vec<String> {
        let (folders, files): (Vec<_>, Vec<_>) = paths.into_iter().partition(|p| p.is_dir());
        if !files.is_empty() {
            self.engine.files(files);
        }
        folders.iter().map(|f| f.file_name().unwrap_or(f.as_os_str()).to_string_lossy().into_owned()).collect()
    }
}

static LOG: OnceLock<PathBuf> = OnceLock::new();

/// A short diary for when something doesn't work. Never contains what was sent.
pub fn log(line: &str) {
    let Some(path) = LOG.get() else { return };
    if fs::metadata(path).is_ok_and(|m| m.len() > 200_000) {
        let _ = fs::rename(path, path.with_extension("old.txt"));
    }
    let seconds = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs();
    if let Ok(mut file) = fs::OpenOptions::new().create(true).append(true).open(path) {
        let _ = writeln!(file, "{seconds} {line}");
    }
}

fn main() {
    system::introduce();
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, args, folder| launched(app, args, Path::new(&folder))))
        .plugin(tauri_plugin_autostart::Builder::new().args([HIDDEN]).build())
        .invoke_handler(generate_handler![
            view, send_text, pick_files, paste, cancel, retry, force, clear, copy, open_item, reveal, set_clipboard, set_autostart, pick_folder, unpair, quit
        ])
        .setup(|app| {
            start(app.handle())?;
            let folder = std::env::current_dir().unwrap_or_default();
            launched(app.handle(), std::env::args().collect(), &folder);
            Ok(())
        })
        .on_window_event(|window, event| {
            let app = window.state::<App>();
            match event {
                WindowEvent::Destroyed => app.engine.hide_code(),
                WindowEvent::DragDrop(DragDropEvent::Drop { paths, .. }) => {
                    let refused = app.send(paths.clone());
                    let _ = window.emit("refused", refused);
                }
                _ => {}
            }
        })
        .build(generate_context!())
        .expect("the app could not start")
        .run(|_, event| {
            // Closing the window doesn't end the program, only "Quit" does.
            if let RunEvent::ExitRequested { api, code: None, .. } = event {
                api.prevent_exit();
            }
        });
}

fn start(app: &AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    // MYFILESHARE_HOME and MYFILESHARE_HUB let tests run next to a real installation.
    let home = std::env::var_os("MYFILESHARE_HOME").map(PathBuf::from);
    let data = home.clone().map_or_else(|| app.path().app_local_data_dir(), Ok)?;
    let downloads = home.map_or_else(|| app.path().download_dir(), Ok)?.join("MyFileShare");
    let hub = std::env::var("MYFILESHARE_HUB").unwrap_or_else(|_| HUB.into());
    fs::create_dir_all(&data)?;
    let _ = LOG.set(data.join("log.txt"));
    log(&format!("started, version {}", env!("CARGO_PKG_VERSION")));
    clean(&data.join("pasted"));

    let saved = engine::read_saved(&data.join("settings.json")).ok();
    let settings: Settings = saved.and_then(|json| serde_json::from_slice(&json).ok()).unwrap_or_default();
    // The first run, or a newer version was installed: that removes the entry.
    if settings.autostart && !cfg!(debug_assertions) && !system::in_autostart(app)
        && let Err(error) = app.autolaunch().enable()
    {
        log(&format!("can't start with the computer: {error}"));
    }
    let wanted = Arc::new(Wanted { share: settings.clipboard.into(), ..Wanted::default() });

    static ENGINE: OnceLock<Handle> = OnceLock::new();
    let pasted = data.join("pasted");
    let clipboard = Clipboard::start(wanted.clone(), move |signal| {
        let Some(engine) = ENGINE.get() else { return };
        match signal {
            Signal::Woke => engine.nudge(),
            Signal::Copied(Copied::Text(text)) => engine.clip(text),
            Signal::Copied(Copied::Image(png)) => match keep(&pasted, "Copied image", &png) {
                Ok(file) => engine.clip_image(file),
                Err(error) => log(&format!("could not keep a copied image: {error}")),
            },
            Signal::Copied(Copied::Files(_)) => {} // too much to send by accident; "Send to" does that
        }
    });

    let config = Config {
        role: Role::Laptop,
        me: Info { name: computer_name(), os: std::env::consts::OS.into(), app: env!("CARGO_PKG_VERSION").into(), ..Info::default() },
        hub,
        state_file: data.join("state.json"),
        downloads: settings.folder.clone().unwrap_or_else(|| downloads.clone()),
        clips: data.join("pasted"),
        protect: system::protect,
        unprotect: system::unprotect,
    };
    let share_item = CheckMenuItem::with_id(app, "share", "Share what I copy", true, settings.clipboard, None::<&str>)?;
    tray(app, &share_item)?;
    let (window, clip, wants) = (app.clone(), clipboard.clone(), wanted.clone());
    let engine = engine::start(config, move |event| on_event(&window, &clip, &wants, event));
    let _ = ENGINE.set(engine.clone());
    let nudge = engine.clone();
    system::on_network_change(move || nudge.nudge());

    let autostart = AtomicBool::new(app.autolaunch().is_enabled().unwrap_or(false));
    app.manage(App { engine, clipboard, settings: Mutex::new(settings), wanted, share_item, autostart, data, downloads });
    Ok(())
}

fn computer_name() -> String {
    let name = std::env::var("COMPUTERNAME").or_else(|_| fs::read_to_string("/proc/sys/kernel/hostname")).unwrap_or_default();
    if name.trim().is_empty() { "Laptop".into() } else { name.trim().into() }
}

/// Saves a pasted image, because it only exists on the clipboard.
fn keep(folder: &Path, name: &str, png: &[u8]) -> std::io::Result<PathBuf> {
    fs::create_dir_all(folder)?;
    let seconds = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs();
    let path = engine::unique_path(folder, &format!("{name} {seconds}.png"));
    fs::write(&path, png)?;
    Ok(path)
}

/// Pasted images are only needed until they are sent. A week is plenty.
fn clean(folder: &Path) {
    let old = |file: &fs::DirEntry| file.metadata().and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().is_ok_and(|age| age.as_secs() > 7 * 24 * 3600));
    for file in fs::read_dir(folder).into_iter().flatten().flatten().filter(old) {
        let _ = fs::remove_file(file.path());
    }
}

// --- What the engine tells us ---

fn on_event(app: &AppHandle, clipboard: &Clipboard, wanted: &Wanted, event: Event) {
    match event {
        Event::Changed => {
            let _ = app.emit("changed", ());
        }
        Event::Status { phone, link } => {
            wanted.paired.store(phone.is_some(), Relaxed);
            wanted.images.store(link == "wifi", Relaxed);
            let status = match (phone, link) {
                (None, _) => "Not connected to a phone yet".into(),
                (Some(phone), "wifi") => format!("{phone}: connected over Wi-Fi"),
                (Some(phone), "internet") => format!("{phone}: connected over the internet"),
                (Some(phone), "away") => format!("{phone} is away"),
                (Some(_), _) => "No connection".into(),
            };
            if let Some(tray) = app.tray_by_id("tray") {
                let _ = tray.set_tooltip(Some(format!("MyFileShare\n{status}")));
            }
        }
        Event::Paired(phone) => {
            let app = app.clone();
            system::notify(format!("{phone} is connected"), "What you copy here can now be pasted there.".into(), move || open_window(&app));
        }
        Event::Unpaired => {
            if app.get_webview_window("main").is_some() {
                app.state::<App>().engine.show_code(); // it needs one now
            }
            let app = app.clone();
            system::notify("Your phone disconnected from this computer".into(), "Click to connect a phone again.".into(), move || open_window(&app));
        }
        Event::Clip(text) => clipboard.put(Content::Text(text)),
        Event::ClipImage(picture) => {
            clean(picture.parent().expect("it is in our folder"));
            clipboard.put(Content::Files(vec![picture]));
        }
        Event::Received(items) => received(clipboard, items),
        Event::Failed(item) => {
            let app = app.clone();
            let title = if item.sent { format!("{} was not sent", item.name) } else { format!("{} did not arrive", item.name) };
            system::notify(title, "Click to see why.".into(), move || open_window(&app));
        }
        Event::Log(line) => log(&line),
    }
}

/// Something the phone sent on purpose: ready to paste, and one click away.
fn received(clipboard: &Clipboard, items: Vec<Item>) {
    if let Some(text) = items[0].text.clone() {
        clipboard.put(Content::Text(text.clone()));
        let title = if system::is_link(&text) { "Link from your phone. Click to open it" } else { "Text from your phone. Press Ctrl+V to paste it" };
        let start: String = text.trim().chars().take(120).collect();
        return system::notify(title.into(), start, move || system::open_link(&text));
    }
    let paths: Vec<_> = items.iter().filter_map(|i| i.path.clone()).collect();
    let Some(first) = paths.first().cloned() else { return };
    let title = if let [one] = items.as_slice() { format!("{} from your phone", one.name) } else { format!("{} files from your phone", items.len()) };
    clipboard.put(Content::Files(paths));
    system::notify(title, "Press Ctrl+V to paste, or click to see it in its folder.".into(), move || system::reveal(&first));
}

// --- Tray and window ---

fn tray(app: &AppHandle, share: &CheckMenuItem<tauri::Wry>) -> tauri::Result<()> {
    let menu = Menu::with_items(
        app,
        &[
            &MenuItem::with_id(app, "open", "Open MyFileShare", true, None::<&str>)?,
            &MenuItem::with_id(app, "send", "Send files to phone...", true, None::<&str>)?,
            share,
            &PredefinedMenuItem::separator(app)?,
            &MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?,
        ],
    )?;
    TrayIconBuilder::with_id("tray")
        .icon(app.default_window_icon().expect("it is in tauri.conf.json").clone())
        .tooltip("MyFileShare")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id.as_ref() {
            "open" => open_window(app),
            "send" => {
                let app = app.clone();
                tauri::async_runtime::spawn(async move { choose_and_send(&app).await });
            }
            "share" => {
                let state = app.state::<App>();
                let on = !state.wanted.share.load(Relaxed);
                state.set_clipboard(on);
                let _ = app.emit("changed", ());
            }
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = event {
                open_window(tray.app_handle());
            }
        })
        .build(app)?;
    Ok(())
}

/// The first start, or another start while we already run: that one hands its arguments over to us and ends.
fn launched(app: &AppHandle, args: Vec<String>, folder: &Path) {
    match args.get(1).map(String::as_str) {
        Some(HIDDEN) => {}
        Some(SEND) => {
            let files = args[2..].iter().map(|f| folder.join(f)).collect();
            let app = app.clone();
            tauri::async_runtime::spawn(async move { send_from_outside(&app, files).await });
        }
        _ => open_window(app),
    }
}

async fn send_from_outside(app: &AppHandle, files: Vec<PathBuf>) {
    let state = app.state::<App>();
    let count = files.len();
    let refused = state.send(files);
    if state.engine.snapshot().await.is_some_and(|s| s.phone.is_none()) {
        return open_window(app); // it shows how to connect a phone, and then these are sent
    }
    let title = match count - refused.len() {
        0 => "Folders can't be sent".to_owned(),
        1 => "Sending a file to your phone".to_owned(),
        sent => format!("Sending {sent} files to your phone"),
    };
    let body = if refused.is_empty() { "Click to see how it is going." } else { "Zip a folder first, then send the zip file." };
    let app = app.clone();
    system::notify(title, body.into(), move || open_window(&app));
}

fn open_window(app: &AppHandle) {
    let app = app.clone();
    // On Windows, making a window from inside an event would wait for that same event to end, forever. So use another thread.
    std::thread::spawn(move || {
        let engine = &app.state::<App>().engine;
        engine.show_code(); // does nothing if a phone is connected
        engine.nudge(); // somebody looks, so what the window says must be true
        if let Some(window) = app.get_webview_window("main") {
            let _ = window.unminimize();
            let _ = window.set_focus();
            return;
        }
        let window = WebviewWindowBuilder::new(&app, "main", WebviewUrl::default())
            .title("MyFileShare")
            .inner_size(420.0, 660.0)
            .min_inner_size(360.0, 480.0)
            .visible(false) // until the page is there, so it doesn't flash white
            .on_page_load(|window, load| {
                if load.event() == PageLoadEvent::Finished {
                    let _ = window.show();
                    let _ = window.set_focus();
                }
            })
            .build();
        if let Err(error) = window {
            log(&format!("could not open the window: {error}"));
        }
    });
}

/// A file dialog that belongs to our window, if that is open.
fn dialog(app: &AppHandle) -> rfd::AsyncFileDialog {
    let dialog = rfd::AsyncFileDialog::new();
    app.get_webview_window("main").map_or(dialog.clone(), |window| dialog.set_parent(&window))
}

async fn choose_and_send(app: &AppHandle) -> Vec<String> {
    let files = dialog(app).set_title("Send to your phone").pick_files().await.unwrap_or_default();
    app.state::<App>().send(files.iter().map(|f| f.path().to_owned()).collect())
}

// --- What the window can ask for ---

type Answer<T = ()> = Result<T, String>;

#[derive(Serialize)]
struct View {
    #[serde(flatten)]
    snapshot: Snapshot,
    computer: String,
    clipboard: bool,
    autostart: bool,
    folder: PathBuf,
    version: &'static str,
}

#[tauri::command]
async fn view(app: State<'_, App>) -> Answer<View> {
    Ok(View {
        snapshot: app.engine.snapshot().await.ok_or("closing")?,
        computer: computer_name(),
        clipboard: app.wanted.share.load(Relaxed),
        autostart: app.autostart.load(Relaxed),
        folder: app.folder(),
        version: env!("CARGO_PKG_VERSION"),
    })
}

#[tauri::command]
fn send_text(app: State<App>, text: String) -> Answer {
    if !engine::proto::text_fits(&text) {
        return Err("That text is too long. Save it as a file and send the file.".into());
    }
    app.engine.text(text);
    Ok(())
}

#[tauri::command]
async fn pick_files(app: AppHandle) -> Vec<String> {
    choose_and_send(&app).await
}

/// Ctrl+V in the window. Files and images are sent right away; text goes into the box so it can still be changed.
#[tauri::command]
async fn paste(app: State<'_, App>) -> Answer<Option<String>> {
    match app.clipboard.read() {
        Some(Copied::Text(text)) => return Ok(Some(text)),
        Some(Copied::Files(paths)) => {
            if !app.send(paths).is_empty() {
                return Err("Folders can't be sent. Zip it first.".into());
            }
        }
        Some(Copied::Image(png)) => {
            let file = keep(&app.data.join("pasted"), "Pasted image", &png).map_err(|e| format!("Couldn't save the image: {e}"))?;
            app.send(vec![file]);
        }
        None => {}
    }
    Ok(None)
}

#[tauri::command]
fn cancel(app: State<App>, id: Uuid) {
    app.engine.cancel(id);
}

#[tauri::command]
fn retry(app: State<App>, id: Uuid) {
    app.engine.retry(id);
}

#[tauri::command]
fn force(app: State<App>, id: Uuid) {
    app.engine.force(id);
}

#[tauri::command]
fn clear(app: State<App>) {
    app.engine.clear();
}

/// The item, if it is still in the list and its file is still there.
async fn find(app: &App, id: Uuid) -> Answer<Item> {
    let item = app.engine.item(id).await.ok_or("This isn't in the list any more.")?;
    match &item.path {
        Some(path) if item.state == ItemState::Done && !path.exists() => Err("The file was moved or deleted.".into()),
        _ => Ok(item),
    }
}

#[tauri::command]
async fn copy(app: State<'_, App>, id: Uuid) -> Answer {
    let item = find(&app, id).await?;
    match (item.text, item.path) {
        (Some(text), _) => app.clipboard.put(Content::Text(text)),
        (None, Some(path)) => app.clipboard.put(Content::Files(vec![path])),
        _ => {}
    }
    Ok(())
}

#[tauri::command]
async fn open_item(app: State<'_, App>, id: Uuid) -> Answer {
    let item = find(&app, id).await?;
    match (item.text, item.path) {
        (Some(text), _) => system::open_link(&text),
        (None, Some(path)) => system::open_file(&path),
        _ => {}
    }
    Ok(())
}

#[tauri::command]
async fn reveal(app: State<'_, App>, id: Uuid) -> Answer {
    if let Some(path) = find(&app, id).await?.path {
        system::reveal(&path);
    }
    Ok(())
}

#[tauri::command]
fn set_clipboard(app: State<App>, on: bool) {
    app.set_clipboard(on);
}

#[tauri::command]
fn set_autostart(handle: AppHandle, app: State<App>, on: bool) -> Answer {
    let launcher = handle.autolaunch();
    if on { launcher.enable() } else { launcher.disable() }.map_err(|e| e.to_string())?;
    app.change(|s| s.autostart = on);
    app.autostart.store(on, Relaxed);
    Ok(())
}

#[tauri::command]
async fn pick_folder(handle: AppHandle, app: State<'_, App>) -> Answer {
    let dialog = dialog(&handle).set_title("Where should received files go?").set_directory(app.folder());
    if let Some(folder) = dialog.pick_folder().await {
        let folder = folder.path().to_owned();
        app.change(|s| s.folder = Some(folder.clone()));
        app.engine.downloads(folder);
    }
    Ok(())
}

#[tauri::command]
fn quit(app: AppHandle) {
    app.exit(0);
}

#[tauri::command]
fn unpair(app: State<App>) {
    app.engine.unpair();
    app.engine.show_code();
}
