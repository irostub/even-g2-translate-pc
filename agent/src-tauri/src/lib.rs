//! G2 번역 PC 트레이 앱. 로그에는 길이와 상태만 남기고 원문·번역문·토큰은 남기지 않는다.

mod system;

use g2t_core::api::{preview, truncate_text, Client, PairResponse};
use g2t_core::clipboard::{capture_selection, CaptureConfig};
use g2t_core::settings::Settings;
use serde::Serialize;
use std::path::PathBuf;
use std::str::FromStr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Duration;
use tauri::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, WindowEvent};
use tauri_plugin_autostart::{MacosLauncher, ManagerExt as AutostartExt};
use tauri_plugin_global_shortcut::{GlobalShortcutExt, Shortcut, ShortcutState};
use tauri_plugin_notification::NotificationExt;

const KEYRING_SERVICE: &str = "g2-translate-agent";
const KEYRING_USER: &str = "pc-token";
const TITLE: &str = "G2 번역";

struct AppState {
    settings: Mutex<Settings>,
    settings_path: PathBuf,
    busy: AtomicBool,
    status_item: MenuItem<tauri::Wry>,
    autostart_item: CheckMenuItem<tauri::Wry>,
}

// ---------- 토큰 (OS 자격 증명 저장소) ----------

fn load_token() -> Option<String> {
    let entry = keyring::Entry::new(KEYRING_SERVICE, KEYRING_USER).ok()?;
    entry.get_password().ok().filter(|t| !t.trim().is_empty())
}

fn save_token(token: &str) -> Result<(), String> {
    let entry = keyring::Entry::new(KEYRING_SERVICE, KEYRING_USER)
        .map_err(|_| "자격 증명 저장소를 열지 못했습니다".to_string())?;
    entry
        .set_password(token.trim())
        .map_err(|_| "토큰을 저장하지 못했습니다".to_string())
}

fn delete_token() {
    if let Ok(entry) = keyring::Entry::new(KEYRING_SERVICE, KEYRING_USER) {
        let _ = entry.delete_credential();
    }
}

// ---------- 공용 도우미 ----------

fn notify(app: &AppHandle, title: &str, body: &str) {
    let _ = app.notification().builder().title(title).body(body).show();
}

fn show_settings(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn current_settings(app: &AppHandle) -> Settings {
    app.state::<AppState>().settings.lock().unwrap().clone()
}

fn register_hotkey(app: &AppHandle, hotkey: &str) -> Result<(), String> {
    let shortcut = Shortcut::from_str(hotkey.trim())
        .map_err(|_| "단축키 형식이 올바르지 않습니다 (예: Ctrl+Shift+Space)".to_string())?;
    let gs = app.global_shortcut();
    let _ = gs.unregister_all();
    gs.register(shortcut)
        .map_err(|_| "단축키를 등록하지 못했습니다. 다른 프로그램이 쓰는 조합일 수 있습니다".to_string())
}

// ---------- 번역 흐름 ----------

fn on_hotkey(app: &AppHandle) {
    let already = app.state::<AppState>().busy.swap(true, Ordering::SeqCst);
    if already {
        return;
    }
    let app = app.clone();
    std::thread::spawn(move || {
        run_translate(&app);
        app.state::<AppState>().busy.store(false, Ordering::SeqCst);
    });
}

fn run_translate(app: &AppHandle) {
    let settings = current_settings(app);
    let token = match load_token() {
        Some(t) => t,
        None => {
            notify(app, TITLE, "PC 토큰이 없습니다. 설정에서 입력하세요");
            show_settings(app);
            return;
        }
    };

    // 단축키를 누른 직후 잠깐 기다려 키 상태가 안정되게 한다.
    std::thread::sleep(Duration::from_millis(120));

    let mut clipboard = system::SystemClipboard;
    let mut keys = system::SystemKeys;
    let captured = capture_selection(
        &mut clipboard,
        &mut keys,
        &mut |d| std::thread::sleep(d),
        &CaptureConfig::default(),
    );
    let text = match captured {
        Err(e) => {
            notify(app, TITLE, &e);
            return;
        }
        Ok(None) => {
            notify(app, TITLE, "선택한 글자가 없습니다");
            return;
        }
        Ok(Some(t)) => truncate_text(&t),
    };

    let client = match Client::new(&settings.server_url, &token) {
        Ok(c) => c,
        Err(e) => {
            notify(app, TITLE, &e.user_message());
            return;
        }
    };
    eprintln!("translate request len={}", text.chars().count());
    match tauri::async_runtime::block_on(client.translate(&text)) {
        Ok(res) => {
            eprintln!("translate ok ms={}", res.ms);
            if settings.notify_success {
                notify(app, TITLE, &preview(&res.translated, 120));
            }
        }
        Err(e) => {
            eprintln!("translate failed: {:?}", std::mem::discriminant(&e));
            notify(app, TITLE, &e.user_message());
        }
    }
}

// ---------- 상태 줄, 안경 연결 코드 ----------

fn refresh_status(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let settings = current_settings(&app);
        let text = match load_token() {
            None => "번역 서버: PC 토큰 필요".to_string(),
            Some(token) => match Client::new(&settings.server_url, &token) {
                Err(e) => format!("번역 서버: {}", e.user_message()),
                Ok(client) => match client.status().await {
                    Ok(s) => s.summary(),
                    Err(e) => format!("번역 서버: 확인 실패 ({})", e.user_message()),
                },
            },
        };
        let _ = app.state::<AppState>().status_item.set_text(text);
    });
}

fn start_pairing_from_tray(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        let settings = current_settings(&app);
        let token = match load_token() {
            Some(t) => t,
            None => {
                notify(&app, TITLE, "PC 토큰이 없습니다. 설정에서 입력하세요");
                show_settings(&app);
                return;
            }
        };
        let result = match Client::new(&settings.server_url, &token) {
            Ok(c) => c.pair_start().await,
            Err(e) => Err(e),
        };
        match result {
            Ok(pair) => {
                show_settings(&app);
                let _ = app.emit("pair-code", pair);
            }
            Err(e) => notify(&app, TITLE, &e.user_message()),
        }
    });
}

// ---------- 설정 창 명령 ----------

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SettingsView {
    settings: Settings,
    has_token: bool,
}

#[tauri::command]
fn get_settings(app: AppHandle) -> SettingsView {
    SettingsView { settings: current_settings(&app), has_token: load_token().is_some() }
}

#[tauri::command]
fn save_settings(app: AppHandle, settings: Settings, token: Option<String>) -> Result<(), String> {
    settings.validate()?;
    let old = current_settings(&app);

    if settings.hotkey.trim() != old.hotkey.trim() {
        if let Err(e) = register_hotkey(&app, &settings.hotkey) {
            let _ = register_hotkey(&app, &old.hotkey);
            return Err(e);
        }
    }
    if let Some(t) = token {
        if !t.trim().is_empty() {
            save_token(&t)?;
        }
    }

    let state = app.state::<AppState>();
    settings.save(&state.settings_path)?;
    *state.settings.lock().unwrap() = settings;
    drop(state);
    refresh_status(&app);
    Ok(())
}

#[tauri::command]
fn clear_token(app: AppHandle) {
    delete_token();
    refresh_status(&app);
}

#[tauri::command]
async fn check_connection(
    app: AppHandle,
    server_url: String,
    token: Option<String>,
) -> Result<String, String> {
    let token = match token.filter(|t| !t.trim().is_empty()).or_else(load_token) {
        Some(t) => t,
        None => return Err("PC 토큰을 입력하세요".to_string()),
    };
    let client = Client::new(&server_url, &token).map_err(|e| e.user_message())?;
    let _ = &app;
    let status = client.status().await.map_err(|e| e.user_message())?;
    Ok(status.summary())
}

#[tauri::command]
async fn pair_start(app: AppHandle) -> Result<PairResponse, String> {
    let settings = current_settings(&app);
    let token = load_token().ok_or_else(|| "PC 토큰을 먼저 저장하세요".to_string())?;
    let client = Client::new(&settings.server_url, &token).map_err(|e| e.user_message())?;
    client.pair_start().await.map_err(|e| e.user_message())
}

// ---------- 앱 시작 ----------

pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_settings(app);
        }))
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_autostart::init(MacosLauncher::LaunchAgent, None))
        .plugin(
            tauri_plugin_global_shortcut::Builder::new()
                .with_handler(|app, _shortcut, event| {
                    if event.state() == ShortcutState::Pressed {
                        on_hotkey(app);
                    }
                })
                .build(),
        )
        .invoke_handler(tauri::generate_handler![
            get_settings,
            save_settings,
            clear_token,
            check_connection,
            pair_start
        ])
        .on_window_event(|window, event| {
            // 설정 창을 닫아도 앱은 트레이에 남긴다.
            if let WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let _ = window.hide();
            }
        })
        .setup(|app| {
            let handle = app.handle().clone();

            let config_dir = app.path().app_config_dir()?;
            let settings_path = config_dir.join("settings.json");
            let settings = Settings::load(&settings_path);

            let status_item =
                MenuItem::with_id(app, "status", "번역 서버: 확인 중…", false, None::<&str>)?;
            let pair_item =
                MenuItem::with_id(app, "pair", "안경 연결 코드 만들기", true, None::<&str>)?;
            let settings_item = MenuItem::with_id(app, "settings", "설정…", true, None::<&str>)?;
            let autostart_enabled = handle.autolaunch().is_enabled().unwrap_or(false);
            let autostart_item = CheckMenuItem::with_id(
                app,
                "autostart",
                "시작 시 자동 실행",
                true,
                autostart_enabled,
                None::<&str>,
            )?;
            let quit_item = MenuItem::with_id(app, "quit", "종료", true, None::<&str>)?;
            let sep1 = PredefinedMenuItem::separator(app)?;
            let sep2 = PredefinedMenuItem::separator(app)?;
            let menu = Menu::with_items(
                app,
                &[
                    &status_item,
                    &sep1,
                    &pair_item,
                    &settings_item,
                    &autostart_item,
                    &sep2,
                    &quit_item,
                ],
            )?;

            let hotkey = settings.hotkey.clone();
            app.manage(AppState {
                settings: Mutex::new(settings),
                settings_path,
                busy: AtomicBool::new(false),
                status_item,
                autostart_item,
            });

            let icon = app.default_window_icon().cloned().ok_or("앱 아이콘이 없습니다")?;
            TrayIconBuilder::with_id("g2t-tray")
                .icon(icon)
                .tooltip(TITLE)
                .menu(&menu)
                .on_menu_event(|app, event| {
                    let id: &str = event.id().as_ref();
                    match id {
                        "pair" => start_pairing_from_tray(app),
                        "settings" => show_settings(app),
                        "autostart" => {
                            let al = app.autolaunch();
                            let enabled = al.is_enabled().unwrap_or(false);
                            let _ = if enabled { al.disable() } else { al.enable() };
                            let now = al.is_enabled().unwrap_or(false);
                            let _ = app.state::<AppState>().autostart_item.set_checked(now);
                        }
                        "quit" => app.exit(0),
                        _ => {}
                    }
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click { button_state: MouseButtonState::Down, .. } = event {
                        refresh_status(tray.app_handle());
                    }
                })
                .build(app)?;

            if let Err(e) = register_hotkey(&handle, &hotkey) {
                notify(&handle, TITLE, &e);
                show_settings(&handle);
            } else if load_token().is_none() {
                // 처음 실행: 토큰을 입력하도록 설정 창을 보여 준다.
                show_settings(&handle);
            }

            refresh_status(&handle);
            let poll_handle = handle.clone();
            std::thread::spawn(move || loop {
                std::thread::sleep(Duration::from_secs(30));
                refresh_status(&poll_handle);
            });
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("G2 번역 앱을 시작하지 못했습니다");
}
