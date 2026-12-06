//! JNI bridge between Streamable's `RqbitNative` (Kotlin) and librqbit.
//!
//! Every call returns a JSON string: `{"ok":true,...}` or `{"ok":false,"error":"..."}`, so nothing
//! panics across the JNI boundary and the Kotlin side has one shape to read.

use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use anyhow::{anyhow, Context};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use librqbit::api::TorrentIdOrHash;
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, DhtSessionConfig, ListenerMode, ListenerOptions,
    Session, SessionOptions,
};
use serde_json::{json, Value};

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
static SESSION: Mutex<Option<Arc<Session>>> = Mutex::new(None);

fn runtime() -> &'static tokio::runtime::Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("sf-torrent")
            .enable_all()
            .build()
            .expect("tokio runtime")
    })
}

fn session() -> anyhow::Result<Arc<Session>> {
    SESSION
        .lock()
        .map_err(|_| anyhow!("session lock poisoned"))?
        .clone()
        .ok_or_else(|| anyhow!("engine not started"))
}

fn read(env: &mut JNIEnv, s: &JString) -> anyhow::Result<String> {
    Ok(env.get_string(s).context("bad string from Java")?.into())
}

/// Runs [f], turning errors and panics into `{"ok":false,"error":...}`.
fn answer(env: &mut JNIEnv, f: impl FnOnce(&mut JNIEnv) -> anyhow::Result<Value>) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| f(env)));
    let value = match result {
        Ok(Ok(mut v)) => {
            if let Some(o) = v.as_object_mut() {
                o.insert("ok".into(), Value::Bool(true));
            }
            v
        }
        Ok(Err(e)) => json!({ "ok": false, "error": format!("{e:#}") }),
        Err(_) => json!({ "ok": false, "error": "engine panicked" }),
    };
    env.new_string(value.to_string())
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Starts the session (once). [dir] is the default output folder; downloads pass their own.
#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_start(
    mut env: JNIEnv,
    _class: JClass,
    dir: JString,
) -> jstring {
    answer(&mut env, |env| {
        let dir = PathBuf::from(read(env, &dir)?);
        let mut guard = SESSION.lock().map_err(|_| anyhow!("session lock poisoned"))?;
        if guard.is_none() {
            std::fs::create_dir_all(&dir).ok();
            let opts = SessionOptions {
                // DHT on, without its state file (that would go to a desktop config folder).
                dht: Some(DhtSessionConfig { persistence: None, ..Default::default() }),
                // TCP and uTP: many peers only answer, or answer faster, over uTP.
                listen: Some(ListenerOptions {
                    mode: ListenerMode::TcpAndUtp,
                    enable_upnp_port_forwarding: false,
                    ..Default::default()
                }),
                // Persistence is ours (the download store).
                fastresume: false,
                persistence: None,
                peer_limit: Some(200),
                ..Default::default()
            };
            let s = runtime().block_on(Session::new_with_opts(dir, opts))?;
            *guard = Some(s);
        }
        Ok(json!({}))
    })
}

/// Fetches the torrent's metadata (magnet → peers/DHT), writes it to [meta_path] and lists the files.
#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_list(
    mut env: JNIEnv,
    _class: JClass,
    magnet: JString,
    meta_path: JString,
    timeout_s: jint,
) -> jstring {
    answer(&mut env, |env| {
        let magnet = read(env, &magnet)?;
        let meta_path = read(env, &meta_path)?;
        let s = session()?;
        let opts = AddTorrentOptions { list_only: true, ..Default::default() };
        let response = runtime().block_on(async {
            tokio::time::timeout(
                Duration::from_secs(timeout_s.max(5) as u64),
                s.add_torrent(AddTorrent::from_url(magnet), Some(opts)),
            )
            .await
        });
        let response = response.map_err(|_| anyhow!("no peers sent the torrent's file list"))??;
        let AddTorrentResponse::ListOnly(list) = response else {
            return Err(anyhow!("unexpected answer to a file-list request"));
        };
        std::fs::write(&meta_path, &list.torrent_bytes).context("saving the torrent file")?;
        let mut files = Vec::new();
        for f in list.info.iter_file_details() {
            let path = f.filename.iter_components().collect::<Vec<_>>().join("/");
            files.push(json!({ "path": path, "len": f.len }));
        }
        Ok(json!({ "files": files }))
    })
}

/// Starts downloading file [file_idx] of the torrent saved at [meta_path] into [out_dir].
/// Data already in [out_dir] is checked and kept, so this also resumes.
#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_add(
    mut env: JNIEnv,
    _class: JClass,
    meta_path: JString,
    out_dir: JString,
    file_idx: jint,
    trackers: JString,
) -> jstring {
    answer(&mut env, |env| {
        let meta_path = read(env, &meta_path)?;
        let out_dir = read(env, &out_dir)?;
        let trackers: Vec<String> = read(env, &trackers)?
            .lines()
            .map(str::trim)
            .filter(|t| !t.is_empty())
            .map(str::to_owned)
            .collect();
        let bytes = std::fs::read(&meta_path).context("reading the saved torrent file")?;
        let s = session()?;
        let opts = AddTorrentOptions {
            only_files: Some(vec![file_idx.max(0) as usize]),
            output_folder: Some(out_dir),
            overwrite: true,
            trackers: if trackers.is_empty() { None } else { Some(trackers) },
            ..Default::default()
        };
        let response = runtime().block_on(s.add_torrent(AddTorrent::from_bytes(bytes), Some(opts)))?;
        let id = match response {
            AddTorrentResponse::Added(id, _) | AddTorrentResponse::AlreadyManaged(id, _) => id,
            AddTorrentResponse::ListOnly(_) => return Err(anyhow!("torrent was only listed")),
        };
        Ok(json!({ "id": id }))
    })
}

/// librqbit's own statistics for torrent [id] (state, progress_bytes, total_bytes, finished, error, live).
#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_stats(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
) -> jstring {
    answer(&mut env, |_| {
        let s = session()?;
        let handle = s
            .get(TorrentIdOrHash::Id(id as usize))
            .ok_or_else(|| anyhow!("torrent {id} is not running"))?;
        let stats = serde_json::to_value(handle.stats())?;
        Ok(json!({ "stats": stats }))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_pause(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
) -> jstring {
    answer(&mut env, |_| {
        let s = session()?;
        if let Some(handle) = s.get(TorrentIdOrHash::Id(id as usize)) {
            runtime().block_on(s.pause(&handle))?;
        }
        Ok(json!({}))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_unpause(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
) -> jstring {
    answer(&mut env, |_| {
        let s = session()?;
        if let Some(handle) = s.get(TorrentIdOrHash::Id(id as usize)) {
            runtime().block_on(s.unpause(&handle))?;
        }
        Ok(json!({}))
    })
}

/// Stops torrent [id]; its files stay unless [delete_files].
#[no_mangle]
pub extern "system" fn Java_com_streamflixreborn_streamflix_downloads_torrent_RqbitNative_remove(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
    delete_files: jboolean,
) -> jstring {
    answer(&mut env, |_| {
        let s = session()?;
        if s.get(TorrentIdOrHash::Id(id as usize)).is_some() {
            runtime().block_on(s.delete(TorrentIdOrHash::Id(id as usize), delete_files != 0))?;
        }
        Ok(json!({}))
    })
}
