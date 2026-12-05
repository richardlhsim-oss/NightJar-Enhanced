//! Where the app is installed and where it keeps its data on the TV.

use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

/// The app's install folder (`appinfo.json` beside the binary).
pub fn app_dir() -> Option<PathBuf> {
    static DIR: OnceLock<Option<PathBuf>> = OnceLock::new();
    DIR.get_or_init(|| {
        std::env::current_exe()
            .ok()
            .and_then(|exe| exe.parent().map(Path::to_path_buf))
    })
    .clone()
}

fn try_writable(dir: &Path) -> Result<(), String> {
    fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    // The identity's private key lives here: only this app's user may read it.
    let _ = fs::set_permissions(dir, fs::Permissions::from_mode(0o700));
    let probe = dir.join(".write-test");
    fs::write(&probe, b"ok").map_err(|e| e.to_string())?;
    let _ = fs::remove_file(&probe);
    Ok(())
}

struct DataDir {
    path: PathBuf,
    /// The folders tried before it and why each was refused.
    refused: Vec<String>,
}

fn chosen() -> &'static DataDir {
    static DIR: OnceLock<DataDir> = OnceLock::new();
    DIR.get_or_init(|| {
        let mut candidates: Vec<PathBuf> = Vec::new();
        if let Some(dir) = std::env::var_os("NIGHTJAR_DATA_DIR") {
            candidates.push(PathBuf::from(dir));
        }
        // Developer Mode's own scratch space: writable, kept across restarts and reinstalls, and
        // reachable from webOS Dev Manager's file browser.
        candidates.push(PathBuf::from("/media/developer/temp/nightjar"));
        if let Some(home) = std::env::var_os("HOME") {
            candidates.push(PathBuf::from(home).join("conf"));
        }
        if let Some(app) = app_dir() {
            candidates.push(app.join("conf"));
        }
        candidates.push(std::env::temp_dir().join("nightjar"));
        let mut refused = Vec::new();
        for dir in candidates {
            match try_writable(&dir) {
                Ok(()) => return DataDir { path: dir, refused },
                Err(e) => refused.push(format!("{}: {e}", dir.display())),
            }
        }
        DataDir {
            path: PathBuf::from("/tmp/nightjar"),
            refused,
        }
    })
}

/// A folder that keeps the identity, the paired PCs, the settings and the log between launches:
/// the first of the candidates above that this app may write to.
pub fn data_dir() -> PathBuf {
    chosen().path.clone()
}

/// Whether the data folder outlives a restart of the TV.
pub fn data_dir_persistent() -> bool {
    let path = &chosen().path;
    !(path.starts_with("/tmp") || path.starts_with(std::env::temp_dir()))
}

/// The folders refused before the data folder, for the log.
pub fn data_dir_refused() -> &'static [String] {
    &chosen().refused
}
