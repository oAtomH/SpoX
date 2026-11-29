//! Fonts besides the skin's pixel font (font.png):
//! - **Monocraft** (Minecraft-style, built in, SIL Open Font License) as a whole-app font, and as
//!   the fallback for letters the pixel font doesn't have (Greek, Cyrillic, Vietnamese...).
//! - **Your own font**: any .ttf / .otf / .ttc dropped into `%APPDATA%\SpoX\fonts`.
//! - Japanese / Chinese / Korean / Thai / Arabic / Hebrew titles: Windows' own fonts, loaded only
//!   the first time such a title shows up (they're big, so they're not loaded otherwise).
//!
//! Text is always placed like the pixel font: (x, y) is the top of the capital letters, sizes are
//! in skin pixels, and the capitals are 7 skin pixels tall (Monocraft lines up pixel for pixel).

use eframe::egui::{self, FontData, FontDefinitions, FontFamily, FontId};
use std::collections::BTreeSet;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

pub static MONOCRAFT: &[u8] = include_bytes!("../fonts/Monocraft.ttf");

/// Family with everything SpoX can draw letters with (Monocraft first).
pub const FALLBACK: &str = "spox_fb";
/// Family for "Monocraft" / "your font" as the main font.
pub const MAIN: &str = "spox_main";

/// Capital-letter height of the pixel font, in skin pixels.
pub const CAP: f32 = 7.0;

pub fn fonts_dir() -> PathBuf {
    crate::config::config_dir().join("fonts")
}

/// The first font file in the fonts folder: (file name, bytes).
pub fn user_font() -> Option<(String, Vec<u8>)> {
    let mut files: Vec<PathBuf> = std::fs::read_dir(fonts_dir())
        .ok()?
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            let e = p.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase();
            e == "ttf" || e == "otf" || e == "ttc"
        })
        .collect();
    files.sort();
    let p = files.into_iter().next()?;
    let bytes = std::fs::read(&p).ok()?;
    // a quick sanity check so a broken file can't take the app down
    if bytes.len() < 1024 || bytes.len() > 40 << 20 {
        return None;
    }
    Some((p.file_stem()?.to_string_lossy().to_string(), bytes))
}

/// Opens the fonts folder in Explorer (made if missing).
pub fn open_fonts_dir() {
    let d = fonts_dir();
    let _ = std::fs::create_dir_all(&d);
    #[cfg(windows)]
    {
        let _ = std::process::Command::new("explorer").arg(&d).spawn();
    }
}

struct Setup {
    /// "pixel", "monocraft" or "custom"
    mode: String,
    /// extra Windows fonts loaded for other writing systems (keys of [SCRIPTS])
    extra: BTreeSet<&'static str>,
    /// scripts asked for but not found on this PC (never asked again)
    missing: BTreeSet<&'static str>,
    user_name: Option<String>,
}

static SETUP: Mutex<Option<Setup>> = Mutex::new(None);

/// What the main font really is after [install] ("pixel", "monocraft" or "custom").
pub fn mode() -> String {
    SETUP.lock().unwrap().as_ref().map(|s| s.mode.clone()).unwrap_or_else(|| "pixel".into())
}

/// Name of the font file in use for "your font".
pub fn user_name() -> Option<String> {
    SETUP.lock().unwrap().as_ref().and_then(|s| s.user_name.clone())
}

/// Windows fonts for other writing systems: key, files to try (first that exists wins), face index.
const SCRIPTS: [(&str, &[&str]); 4] = [
    ("cjk", &["YuGothM.ttc", "msgothic.ttc", "msyh.ttc", "simsun.ttc", "NotoSansCJK-Regular.ttc"]),
    ("hangul", &["malgun.ttf", "gulim.ttc"]),
    ("rtl_thai", &["tahoma.ttf", "arial.ttf"]),
    ("other", &["seguisym.ttf", "segoeui.ttf"]),
];

/// Where the system's fonts are (SPOX_FONT_DIR overrides it, for testing on other systems).
fn system_fonts() -> PathBuf {
    if let Ok(d) = std::env::var("SPOX_FONT_DIR") {
        return PathBuf::from(d);
    }
    std::env::var("WINDIR").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from(r"C:\Windows")).join("Fonts")
}

fn script_of(c: char) -> Option<&'static str> {
    let u = c as u32;
    Some(match u {
        0x3040..=0x30FF | 0x3400..=0x4DBF | 0x4E00..=0x9FFF | 0xF900..=0xFAFF | 0xFF00..=0xFFEF | 0x3000..=0x303F | 0x31F0..=0x31FF => "cjk",
        0x1100..=0x11FF | 0x3130..=0x318F | 0xAC00..=0xD7AF => "hangul",
        0x0590..=0x06FF | 0x0750..=0x077F | 0x0E00..=0x0E7F | 0xFB1D..=0xFDFF | 0xFE70..=0xFEFF => "rtl_thai",
        0x0900..=0x0DFF | 0x2190..=0x2BFF => "other",
        _ => return None,
    })
}

/// Sets up egui's fonts for the chosen mode. Cheap to call again (only when something changed).
pub fn install(ctx: &egui::Context, mode: &str) {
    let mut g = SETUP.lock().unwrap();
    let extra = g.as_ref().map(|s| s.extra.clone()).unwrap_or_default();
    let missing = g.as_ref().map(|s| s.missing.clone()).unwrap_or_default();
    let (defs, real_mode, user_name) = build(mode, &extra);
    ctx.set_fonts(defs);
    *g = Some(Setup { mode: real_mode, extra, missing, user_name });
}

fn build(mode: &str, extra: &BTreeSet<&'static str>) -> (FontDefinitions, String, Option<String>) {
    let mut defs = FontDefinitions::default();
    let defaults: Vec<String> = defs.families.get(&FontFamily::Proportional).cloned().unwrap_or_default();
    defs.font_data.insert("monocraft".into(), Arc::new(FontData::from_static(MONOCRAFT)));
    let mut fb = vec!["monocraft".to_string()];
    fb.extend(defaults.iter().cloned());
    for key in extra {
        if let Some((_, files)) = SCRIPTS.iter().find(|(k, _)| k == key) {
            if let Some(bytes) = files.iter().find_map(|f| std::fs::read(system_fonts().join(f)).ok()) {
                let name = format!("sys_{}", key);
                defs.font_data.insert(name.clone(), Arc::new(FontData::from_owned(bytes)));
                fb.push(name);
            }
        }
    }
    let mut main = fb.clone();
    let mut real = if mode == "monocraft" { "monocraft" } else { "pixel" }.to_string();
    let mut user_name = None;
    if mode == "custom" {
        if let Some((name, bytes)) = user_font() {
            defs.font_data.insert("user".into(), Arc::new(FontData::from_owned(bytes)));
            main.insert(0, "user".into());
            real = "custom".into();
            user_name = Some(name);
        }
    }
    defs.families.insert(FontFamily::Name(FALLBACK.into()), fb);
    defs.families.insert(FontFamily::Name(MAIN.into()), main);
    (defs, real, user_name)
}

/// A title needs letters from another writing system: load a Windows font for it (once).
/// Returns true when fonts were reloaded (they show from the next frame).
pub fn need(ctx: &egui::Context, c: char) -> bool {
    let Some(key) = script_of(c) else { return false };
    let mode = {
        let mut g = SETUP.lock().unwrap();
        let Some(s) = g.as_mut() else { return false };
        if s.extra.contains(key) || s.missing.contains(key) {
            return false;
        }
        let found = SCRIPTS.iter().find(|(k, _)| *k == key).map(|(_, files)| files.iter().any(|f| system_fonts().join(f).exists())).unwrap_or(false);
        if !found {
            s.missing.insert(key);
            return false;
        }
        s.extra.insert(key);
        s.mode.clone()
    };
    install(ctx, &mode);
    METRICS.lock().unwrap().clear();
    ctx.request_repaint();
    true
}

/// Size and placement of a TTF family so its capitals match the pixel font: (font size per skin
/// pixel, distance from the top of the text box to the top of the capitals per skin pixel).
static METRICS: Mutex<Vec<(String, f32, f32)>> = Mutex::new(Vec::new());

pub fn metrics(ctx: &egui::Context, family: &str) -> (f32, f32) {
    if let Some(m) = METRICS.lock().unwrap().iter().find(|m| m.0 == family) {
        return (m.1, m.2);
    }
    let size = 100.0;
    let galley = ctx.fonts(|f| f.layout_no_wrap("H".into(), FontId::new(size, FontFamily::Name(family.into())), egui::Color32::WHITE));
    let (mut k, mut top) = (9.0, 3.0); // Monocraft's own numbers
    if let Some(gl) = galley.rows.first().and_then(|r| r.glyphs.first()) {
        let cap = gl.uv_rect.size.y;
        if cap > 10.0 {
            k = CAP * size / cap;
            // a pixel font (Monocraft) keeps whole sizes so its pixels stay square and sharp
            if family == FALLBACK || (mode() == "monocraft" && family == MAIN) {
                k = k.round();
            }
            top = (gl.pos.y + gl.uv_rect.offset.y) / size * k;
        }
    }
    METRICS.lock().unwrap().push((family.to_string(), k, top));
    (k, top)
}

/// Clears the cached metrics (after the fonts changed).
pub fn reset_metrics() {
    METRICS.lock().unwrap().clear();
}

#[cfg(test)]
mod tests {
    #[test]
    fn scripts() {
        assert_eq!(super::script_of('日'), Some("cjk"));
        assert_eq!(super::script_of('한'), Some("hangul"));
        assert_eq!(super::script_of('a'), None);
        assert_eq!(super::script_of('Ж'), None);
    }
}
