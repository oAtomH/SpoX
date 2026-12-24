use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

/// Folder next to SpoX.exe.
pub fn exe_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|p| p.to_path_buf()))
        .unwrap_or_else(|| PathBuf::from("."))
}

/// Portable mode: a file called `portable.txt` next to the exe keeps everything in `./data`.
pub fn portable() -> bool {
    exe_dir().join("portable.txt").exists()
}

fn base(kind: fn() -> Option<PathBuf>) -> PathBuf {
    if portable() {
        return exe_dir().join("data");
    }
    kind().unwrap_or_else(|| exe_dir().join("data")).join("SpoX")
}

pub fn config_dir() -> PathBuf {
    base(dirs::config_dir)
}
pub fn cache_dir() -> PathBuf {
    let p = base(dirs::cache_dir);
    if portable() { p.join("cache") } else { p }
}
pub fn soloist_dir() -> PathBuf {
    base(dirs::data_local_dir).join("soloist")
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Config {
    pub soloist_key: String,
    pub client_id: String,
    pub device_name: String,
    pub access_token: String,
    pub refresh_token: String,
    pub token_expires: i64,
    pub user_id: String,
    pub scale: u32,
    pub always_on_top: bool,
    pub panel_open: bool,
    pub tab: String,
    pub art_mode: String,
    pub vis_on: bool,
    pub show_remaining: bool,
    pub last_playlist: String,
    pub window_pos: Option<[f32; 2]>,
    pub soloist_downloaded: i64,
    /// you said yes to SpoX downloading Spotify Soloist (and renewing it)
    pub soloist_ok: bool,
    pub tray: bool,
    pub pinned: [bool; 3],
    pub scopes: String,
    pub last_add_playlist: String,
    pub on_close: String,
    pub tb_on: bool,
    pub tb_text_w: u32,
    pub tb_idle: String,
    pub tb_pos: String,
    pub tb_offset: i32,
    pub tb_hide_fullscreen: bool,
    pub tb_click_art: String,
    pub tb_click_text: String,
    pub tb_dbl_text: String,
    pub tb_middle: String,
    pub tb_right: String,
    pub tb_wheel: String,
    pub start_with_windows: bool,
    pub start_in_tray: bool,
    pub tooltips: bool,
    pub uppercase: bool,
    pub show_profile: bool,
    pub art_colors: u32,
    pub smart_ratio: u32,
    /// the shuffle button, a setting that sticks: "off", "shuffle" (fair, your list only) or "spox" (with new songs)
    pub shuffle_mode: String,
    pub smart_avoid_artist: bool,
    pub lastfm_key: String,
    /// Last.fm: shared secret, session key and user name (scrobbling)
    pub lastfm_secret: String,
    pub lastfm_sk: String,
    pub lastfm_user: String,
    pub pinned_history: bool,
    pub tb_paused_dim: bool,
    pub tb_monitor: String,
    pub tb_fullscreen: String,
    pub tb_volume_bar: bool,
    pub tb_show_when: String,
    pub tb_left_offset: i32,
    pub collapse_anim: String,
    pub color_pack: String,
    pub discord: bool,
    pub tb_lines: String,
    pub tb_shuffle_btn: bool,
    pub tb_like_btn: bool,
    /// NEW next to songs SpoX shuffle mixed in (Up next)
    pub show_new: bool,
    pub tb_prev_btn: bool,
    pub tb_next_btn: bool,
    pub tb_add_btn: bool,
    pub vis_style: String,
    pub dev_mode: bool,
    pub discord_join: bool,
    /// what Discord's member list shows after "Listening to": "spox", "song" or "artist"
    pub discord_show: String,
    /// "pixel" (the skin's font.png), "monocraft" or "custom" (a font in %APPDATA%\SpoX\fonts)
    pub font: String,
    /// taskbar player: "float" (an always-on-top window over the taskbar) or "inside" (part of
    /// the taskbar itself). "inside" is only in config.json: Windows 11 draws its taskbar over
    /// windows put inside it, so the player stayed invisible there (tested on 0.15.1)
    pub tb_dock: String,
    /// line along the bottom of the taskbar player: "progress", "volume" or "off"
    pub tb_bar: String,
    /// Ctrl+Alt hotkeys that work from any app
    pub hotkeys: bool,
    /// taskbar player's second line: "artist" or "lyrics" (the line being sung)
    pub tb_line2: String,
    /// take the song off Discord after this many minutes paused (0 = never)
    pub discord_paused_min: u32,
    pub auto_update: bool,
    pub hide_tray_with_player: bool,
    pub profile_name: String,
    pub color_sat: i32,
    pub grey_tint: String,
    pub grey_light: i32,
    pub bevel: String,
    pub text_shadow: bool,
    pub text_style: String,
    pub color_over: std::collections::BTreeMap<String, String>,
    #[serde(default = "zero")]
    pub cfg_version: u32,
    pub color_hue: i32,
    pub installed_asked: bool,
    /// how each playlist is sorted (playlist uri -> added / title / artist / album / length / custom)
    pub sorts: std::collections::BTreeMap<String, String>,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            soloist_key: String::new(),
            client_id: String::new(),
            device_name: "SpoX".into(),
            access_token: String::new(),
            refresh_token: String::new(),
            token_expires: 0,
            user_id: String::new(),
            scale: 2,
            always_on_top: false,
            panel_open: true,
            tab: "playlist".into(),
            art_mode: "pixel".into(),
            vis_on: true,
            show_remaining: false,
            last_playlist: String::new(),
            window_pos: None,
            soloist_downloaded: 0,
            soloist_ok: false,
            tray: true,
            pinned: [false; 3],
            scopes: String::new(),
            last_add_playlist: String::new(),
            on_close: "quit".into(),
            tb_on: true,
            tb_text_w: 96,
            tb_idle: "dim".into(),
            tb_pos: "left".into(),
            tb_offset: 300,
            tb_hide_fullscreen: true,
            tb_click_art: "toggle_main".into(),
            tb_click_text: "toggle_main".into(),
            tb_dbl_text: "play_pause".into(),
            tb_middle: "copy_link".into(),
            tb_right: "like".into(),
            tb_wheel: "volume".into(),
            start_with_windows: false,
            start_in_tray: false,
            tooltips: true,
            uppercase: false,
            show_profile: true,
            art_colors: 10,
            smart_ratio: 50,
            shuffle_mode: "off".into(),
            smart_avoid_artist: true,
            lastfm_key: String::new(),
            lastfm_secret: String::new(),
            lastfm_sk: String::new(),
            lastfm_user: String::new(),
            pinned_history: false,
            tb_paused_dim: true,
            tb_monitor: "main".into(),
            tb_fullscreen: "other".into(),
            tb_volume_bar: false,
            tb_show_when: "always".into(),
            tb_left_offset: 8,
            collapse_anim: "tv".into(),
            color_pack: "Default".into(),
            discord: false,
            tb_lines: "auto".into(),
            tb_shuffle_btn: true,
            tb_like_btn: true,
            show_new: true,
            tb_prev_btn: true,
            tb_next_btn: true,
            tb_add_btn: true,
            vis_style: "bars".into(),
            dev_mode: false,
            discord_join: false,
            discord_show: "spox".into(),
            font: "pixel".into(),
            tb_dock: "float".into(),
            tb_bar: "progress".into(),
            hotkeys: true,
            tb_line2: "artist".into(),
            discord_paused_min: 5,
            auto_update: true,
            hide_tray_with_player: true,
            profile_name: String::new(),
            color_sat: 100,
            grey_tint: "none".into(),
            grey_light: 100,
            bevel: "normal".into(),
            text_shadow: false,
            text_style: "normal".into(),
            color_over: Default::default(),
            sorts: Default::default(),
            cfg_version: 8,
            color_hue: 0,
            installed_asked: false,
        }
    }
}

pub type Shared = Arc<Mutex<Config>>;

impl Config {
    fn path() -> PathBuf {
        config_dir().join("config.json")
    }
    pub fn load() -> Self {
        std::fs::read(Self::path())
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .map(|mut c: Config| {
                // v0.5 migration: player moves to the left side, fullscreen shows info only
                if c.cfg_version < 5 {
                    c.cfg_version = 5;
                    if c.tb_pos == "auto" {
                        c.tb_pos = "left".into();
                    }
                    c.tb_fullscreen = if c.tb_hide_fullscreen { "info".into() } else { "normal".into() };
                }
                // v0.5.7: fullscreen app = hop to the other monitor (falls back to info with one monitor)
                if c.cfg_version < 6 {
                    c.cfg_version = 6;
                    if c.tb_fullscreen == "info" {
                        c.tb_fullscreen = "other".into();
                    }
                }
                // v0.15: Join and the buttons can't be shown together (Discord refused every Join),
                // so Join is opt-in now and the "Listen on Spotify" / "Get SpoX" buttons show
                if c.cfg_version < 7 {
                    c.cfg_version = 7;
                    c.discord_join = false;
                    // the old volume bar setting becomes the new bottom line setting
                    c.tb_bar = if c.tb_volume_bar { "volume".into() } else { "progress".into() };
                }
                // 0.15.1: "inside the taskbar" is a test option for now (on some PCs the player
                // stayed invisible there): back to floating
                if c.cfg_version < 8 {
                    c.cfg_version = 8;
                    c.tb_dock = "float".into();
                }
                if c.collapse_anim == "fly" {
                    c.collapse_anim = "tv".into();
                }
                c
            })
            .unwrap_or_default()
    }
    pub fn save(&self) {
        let p = Self::path();
        if let Some(d) = p.parent() {
            let _ = std::fs::create_dir_all(d);
        }
        if let Ok(s) = serde_json::to_vec_pretty(self) {
            let tmp = p.with_extension("json.tmp");
            if std::fs::write(&tmp, s).is_ok() {
                let _ = std::fs::rename(&tmp, &p);
            }
        }
    }
}

pub fn now_secs() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}
pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn zero() -> u32 {
    0
}
