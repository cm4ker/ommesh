//! Saving exported files (chat history, radio copies, keys, surveys, port logs)
//! straight into the user's Downloads folder. Triggering a `blob:` `<a download>`
//! inside an embedded webview (`WKWebView`, `WebKitGTK`, `WebView2`) can silently
//! fail or leave a 0-byte file under custom origins like `tauri://localhost`, and
//! gives the client no confirmation that bytes actually reached disk. Writing
//! here works identically across Windows, macOS and Linux, avoids clobbering
//! existing files, and removes any partial file on error.

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use tauri::Manager;

const FALLBACK_NAME: &str = "ommesh-export.json";
const MAX_DUPLICATES: u32 = 10_000;

/// Reduces an untrusted filename to a single safe path component with no
/// directory separators, traversal segments, control bytes or Windows-illegal
/// characters.
pub(crate) fn sanitize_file_name(raw: &str) -> String {
    let base = raw.rsplit(['/', '\\']).next().unwrap_or("");
    let cleaned: String = base
        .chars()
        .map(|ch| {
            if ch.is_control() || matches!(ch, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') {
                '-'
            } else {
                ch
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        FALLBACK_NAME.to_string()
    } else {
        trimmed.to_string()
    }
}

fn split_stem_ext(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(idx) if idx > 0 && idx + 1 < name.len() => (&name[..idx], &name[idx..]),
        _ => (name, ""),
    }
}

/// Writes `text` as UTF-8 into a brand-new file inside `dir`, appending ` (1)`,
/// ` (2)`, ... if a file with the requested name already exists. Removes the
/// target file if writing or flushing fails so no 0-byte stub is ever left.
pub(crate) fn save_text_to_dir(dir: &Path, name: &str, text: &str) -> Result<PathBuf, String> {
    if text.is_empty() {
        return Err("nothing to write".to_string());
    }
    fs::create_dir_all(dir).map_err(|e| format!("could not prepare Downloads folder: {e}"))?;
    let safe = sanitize_file_name(name);
    let (stem, ext) = split_stem_ext(&safe);

    for attempt in 0..MAX_DUPLICATES {
        let candidate_name = if attempt == 0 {
            safe.clone()
        } else {
            format!("{stem} ({attempt}){ext}")
        };
        let path = dir.join(&candidate_name);
        match OpenOptions::new().write(true).create_new(true).open(&path) {
            Ok(mut file) => {
                if let Err(err) = file.write_all(text.as_bytes()).and_then(|()| file.flush()) {
                    drop(file);
                    let _ = fs::remove_file(&path);
                    return Err(format!("could not write {candidate_name}: {err}"));
                }
                return Ok(path);
            }
            Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(err) => return Err(format!("could not create {candidate_name}: {err}")),
        }
    }
    Err(format!("too many existing copies of {safe}"))
}

#[tauri::command]
pub async fn desktop_save_file(app: tauri::AppHandle, name: String, text: String) -> Result<String, String> {
    let dir = app
        .path()
        .download_dir()
        .map_err(|e| format!("Downloads folder unavailable: {e}"))?;
    let saved = tauri::async_runtime::spawn_blocking(move || save_text_to_dir(&dir, &name, &text))
        .await
        .map_err(|e| format!("save task failed: {e}"))??;
    Ok(saved
        .file_name()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_else(|| FALLBACK_NAME.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn scratch_dir(label: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("ommesh-files-test-{label}-{nanos}"));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn writes_utf8_and_deduplicates_existing_names() {
        let dir = scratch_dir("dedup");
        let payload = "{\n  \"format\": \"ommesh-history\",\n  \"name\": \"Дача\"\n}\n";
        let first = save_text_to_dir(&dir, "ommesh-Дача-2026-12-29.json", payload).unwrap();
        assert_eq!(first.file_name().unwrap(), "ommesh-Дача-2026-12-29.json");
        assert_eq!(fs::read_to_string(&first).unwrap(), payload);

        let second = save_text_to_dir(&dir, "ommesh-Дача-2026-12-29.json", payload).unwrap();
        assert_eq!(second.file_name().unwrap(), "ommesh-Дача-2026-12-29 (1).json");
        assert_eq!(fs::read_to_string(&second).unwrap(), payload);

        let third = save_text_to_dir(&dir, "ommesh-Дача-2026-12-29.json", payload).unwrap();
        assert_eq!(third.file_name().unwrap(), "ommesh-Дача-2026-12-29 (2).json");
        assert_eq!(fs::read_to_string(&third).unwrap(), payload);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn rejects_empty_payload_without_creating_file() {
        let dir = scratch_dir("empty");
        let err = save_text_to_dir(&dir, "ommesh-empty.json", "").unwrap_err();
        assert!(err.contains("nothing to write"));
        assert!(!dir.join("ommesh-empty.json").exists());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn sanitizes_path_traversal_and_illegal_chars() {
        assert_eq!(sanitize_file_name("../../etc/passwd"), "passwd");
        assert_eq!(sanitize_file_name("foo\\bar:baz*?.json"), "bar-baz--.json");
        assert_eq!(sanitize_file_name("..."), FALLBACK_NAME);
        assert_eq!(sanitize_file_name(""), FALLBACK_NAME);
    }
}
