//! Host Hub Sync worker driver (`Lane::Asked`), outbox reconciliation, conflict auto-merge
//! and manual resolution, and SHA-256 ETag cover download handoff to `hosts/covers.rs`.

use std::collections::{BTreeMap, HashMap};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use nightjar_core::http::native_api::error::ErrorCode;
use nightjar_core::http::native_api::hub::ProfileWrite;
use nightjar_core::http::{
    Error as HttpError, Feature, HostClient, HubCoverResult, HubDeleteResult, HubPutResult,
    HubSnapshotResult,
};
use nightjar_desktop_ui::hosts_model::HubStateView;
use nightjar_desktop_ui::ui::HubConflictChoice;
use nightjar_policy::hub_sync::{
    ConflictChoice, OutboxOp, SyncEngine, SyncStatus, covers_to_fetch, stale_local_cover_ids,
};

use super::hub_cache;
use super::{Event, Host, Hosts, Lane, client_for};
use crate::config::Store;

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as u64)
}

pub(super) fn hub_view_from_engine(engine: &SyncEngine) -> HubStateView {
    HubStateView {
        status: engine.status,
        snapshot_revision: engine.snapshot.as_ref().map_or(0, |s| s.snapshot_revision),
        profiles: engine.effective_profiles(),
        input_decks: engine.input_decks().to_vec(),
        host_overrides: engine.host_overrides().to_vec(),
        pending_outbox_count: engine.outbox.len(),
        conflict: engine.conflict.clone().map(Box::new),
        error: engine.last_error.clone(),
    }
}

impl Host {
    pub(super) fn refresh_native_hub_view(&mut self) {
        self.native.hub = hub_view_from_engine(&self.hub_engine);
    }

    pub(super) fn app_cover_versions(&self) -> HashMap<u32, String> {
        let mut out = HashMap::new();
        if let Some(lib) = &self.native.library {
            for game in &lib.games {
                out.insert(game.app_id, game.artwork.version.clone());
            }
        }
        out
    }
}

/// Builds a host-valid copy profile ID (`^[a-z0-9][a-z0-9_-]{0,62}$`) from `base_id` and `now_ms`
/// without slicing mid-codepoint on non-ASCII inputs.
pub(crate) fn copy_profile_id(base_id: &str, now_ms: u64) -> String {
    let suffix = (now_ms % 100_000).to_string();
    let max_prefix = 63usize.saturating_sub(suffix.len() + 1);
    let sanitized: String = base_id
        .chars()
        .filter_map(|c| {
            let lower = c.to_ascii_lowercase();
            (lower.is_ascii_lowercase() || lower.is_ascii_digit() || matches!(lower, '_' | '-'))
                .then_some(lower)
        })
        .skip_while(|c| matches!(c, '_' | '-'))
        .take(max_prefix)
        .collect();
    let prefix = if sanitized.is_empty() {
        "profile"
    } else {
        sanitized.as_str()
    };
    format!("{prefix}-{suffix}")
}

fn status_after_local_mutation(host: &Host) -> SyncStatus {
    if host.hub_engine.outbox.is_empty() {
        if host.hub_engine.conflict.is_some() {
            SyncStatus::ConflictPending
        } else if host.reach == super::Reach::Online && host.hub_engine.snapshot.is_some() {
            SyncStatus::Synced
        } else {
            SyncStatus::OfflineDegraded
        }
    } else if host.reach == super::Reach::Online {
        SyncStatus::ReconcilingOutbox
    } else {
        SyncStatus::OfflineDegraded
    }
}

impl Hosts {
    /// Loads cached `hub/<unique_id>/{snapshot,outbox,cover_etags}.json` for offline startup.
    pub fn load_cached_hubs(&mut self, store: &Store) {
        self.store_dir = Some(store.dir().to_path_buf());
        for host in &mut self.list {
            if host.record.server_certificate.is_some() && !host.record.unique_id.is_empty() {
                let cached = hub_cache::load_host_cache(store.dir(), &host.record.unique_id);
                let mut engine = SyncEngine::from_cached(cached.snapshot, cached.outbox);
                if engine.snapshot.is_none() && engine.outbox.is_empty() {
                    engine.status = SyncStatus::Unsupported;
                }
                host.hub_engine = engine;
                host.hub_cover_etags = cached.cover_etags;
                host.refresh_native_hub_view();
            }
        }
    }

    /// Starts one Hub Sync cycle on `Lane::Asked` if the PC offers `Feature::HubSync`.
    pub fn sync_hub(&mut self, id: u64) {
        let Some(identity) = self.identity.clone() else {
            return;
        };
        let store_dir = self.store_dir.clone();
        let Some(host) = self.get_mut(id) else {
            return;
        };
        let supported = host
            .info
            .as_ref()
            .is_some_and(|info| info.capabilities.has(Feature::HubSync));
        if !supported || host.record.server_certificate.is_none() {
            return;
        }
        if host.hub_inflight {
            host.hub_resync_pending = true;
            return;
        }
        host.hub_inflight = true;
        host.hub_resync_pending = false;
        let epoch = host.native_epoch;
        let seq = host.hub_seq;
        let persist_epoch = Arc::clone(&host.hub_persist_epoch);
        let expected_epoch = persist_epoch.load(Ordering::Acquire);
        let record = host.connect_record();
        let addr = host.connect_address().to_owned();
        let unique_id = host.record.unique_id.clone();
        let mut engine = host.hub_engine.clone();
        let mut etags = host.hub_cover_etags.clone();
        let cover_versions = host.app_cover_versions();

        if !self.run_on(id, Lane::Asked, move || {
            let Ok(client) = client_for(&identity, &record, &addr) else {
                engine.on_offline(Some("PC client connection unavailable.".into()));
                return Some(Event::HubSync {
                    id,
                    epoch,
                    seq,
                    engine: Box::new(engine),
                    cover_etags: etags,
                    updated_covers: Vec::new(),
                });
            };
            let updated_covers = sync_hub_cycle(
                &client,
                &mut engine,
                &mut etags,
                store_dir.as_deref(),
                &unique_id,
                &cover_versions,
                now_unix_ms(),
                &persist_epoch,
                expected_epoch,
            );
            Some(Event::HubSync {
                id,
                epoch,
                seq,
                engine: Box::new(engine),
                cover_etags: etags,
                updated_covers,
            })
        }) && let Some(host) = self.get_mut(id)
        {
            host.hub_inflight = false;
        }
    }

    /// Queues a local profile write (`PUT`) to disk immediately and syncs if online.
    #[cfg_attr(not(test), allow(dead_code))]
    pub fn queue_hub_put(&mut self, id: u64, profile_id: String, write: ProfileWrite) {
        let store_dir = self.store_dir.clone();
        let now = now_unix_ms();
        let Some(host) = self.get_mut(id) else {
            return;
        };
        host.hub_seq = host.hub_seq.wrapping_add(1);
        host.hub_persist_epoch.fetch_add(1, Ordering::AcqRel);
        host.hub_engine.queue_put(profile_id, write, now);
        host.hub_engine.status = status_after_local_mutation(host);
        if let Some(ref dir) = store_dir
            && !host.record.unique_id.is_empty()
        {
            let _ = hub_cache::save_outbox(dir, &host.record.unique_id, &host.hub_engine.outbox);
        }
        host.refresh_native_hub_view();
        self.sync_hub(id);
    }

    /// Queues a local profile delete (`DELETE`) to disk immediately and syncs if online.
    #[cfg_attr(not(test), allow(dead_code))]
    pub fn queue_hub_delete(&mut self, id: u64, profile_id: &str) {
        let store_dir = self.store_dir.clone();
        let now = now_unix_ms();
        let Some(host) = self.get_mut(id) else {
            return;
        };
        host.hub_seq = host.hub_seq.wrapping_add(1);
        host.hub_persist_epoch.fetch_add(1, Ordering::AcqRel);
        host.hub_engine.queue_delete(profile_id, now);
        host.hub_engine.status = status_after_local_mutation(host);
        if let Some(ref dir) = store_dir
            && !host.record.unique_id.is_empty()
        {
            let _ = hub_cache::save_outbox(dir, &host.record.unique_id, &host.hub_engine.outbox);
        }
        host.refresh_native_hub_view();
        self.sync_hub(id);
    }

    /// Applies the user's conflict choice (`KeepMine` / `UseHost` / `SaveAsCopy`) and resumes sync.
    pub fn resolve_hub_conflict(&mut self, id: u64, choice: HubConflictChoice) {
        let store_dir = self.store_dir.clone();
        let now = now_unix_ms();
        let Some(host) = self.get_mut(id) else {
            return;
        };
        host.hub_seq = host.hub_seq.wrapping_add(1);
        host.hub_persist_epoch.fetch_add(1, Ordering::AcqRel);
        let policy_choice = match choice {
            HubConflictChoice::KeepMine => ConflictChoice::KeepMine,
            HubConflictChoice::UseHost => ConflictChoice::UseHost,
            HubConflictChoice::SaveAsCopy => {
                let conflict = host.hub_engine.conflict.as_ref();
                let base_id = conflict.map_or("profile", |c| c.id.as_str());
                let new_id = copy_profile_id(base_id, now);
                let base_name = conflict.map_or("Profile", |c| c.local.name.as_str());
                let new_name = capped_copy_name(base_name);
                ConflictChoice::SaveAsCopy { new_id, new_name }
            }
        };
        host.hub_engine.resolve_conflict(policy_choice, now);
        if let Some(ref dir) = store_dir
            && !host.record.unique_id.is_empty()
        {
            let _ = hub_cache::save_snapshot(
                dir,
                &host.record.unique_id,
                host.hub_engine.snapshot.as_ref(),
            );
            let _ = hub_cache::save_outbox(dir, &host.record.unique_id, &host.hub_engine.outbox);
        }
        host.refresh_native_hub_view();
        if !host.hub_engine.outbox.is_empty() {
            self.sync_hub(id);
        }
    }
}

/// Runs one blocking Hub Sync pass: conditional snapshot, outbox replay + 3-way merge, ETag covers.
#[allow(clippy::too_many_arguments)]
pub(crate) fn sync_hub_cycle(
    client: &HostClient,
    engine: &mut SyncEngine,
    cover_etags: &mut BTreeMap<u32, String>,
    store_dir: Option<&Path>,
    unique_id: &str,
    cover_versions: &HashMap<u32, String>,
    _now_ms: u64,
    persist_epoch: &AtomicU64,
    expected_epoch: u64,
) -> Vec<u32> {
    let mut updated_covers = Vec::new();
    match client.hub_snapshot(engine.snapshot_etag.as_deref(), false) {
        Ok(HubSnapshotResult::Modified { snapshot, etag }) => {
            engine.apply_snapshot_200(snapshot, etag);
        }
        Ok(HubSnapshotResult::NotModified) => {
            engine.apply_snapshot_304();
        }
        Err(err) if is_permission_error(&err) => {
            engine.on_forbidden(err.to_string());
            persist_engine(
                store_dir,
                unique_id,
                engine,
                cover_etags,
                persist_epoch,
                expected_epoch,
            );
            return updated_covers;
        }
        Err(err) => {
            engine.on_offline(Some(err.to_string()));
            persist_engine(
                store_dir,
                unique_id,
                engine,
                cover_etags,
                persist_epoch,
                expected_epoch,
            );
            return updated_covers;
        }
    }

    // Reconcile pending outbox mutations in order while no user conflict decision is pending.
    while engine.conflict.is_none()
        && let Some(op) = engine.outbox.first().cloned()
    {
        match op {
            OutboxOp::Put {
                id,
                base_revision,
                write,
                ..
            } => {
                if !replay_put(client, engine, &id, base_revision, &write) {
                    break;
                }
            }
            OutboxOp::Delete {
                id, base_revision, ..
            } => {
                if !replay_delete(client, engine, &id, base_revision) {
                    break;
                }
            }
        }
    }

    // Sync any changed covers when connected and permitted.
    if !matches!(
        engine.status,
        SyncStatus::OfflineDegraded | SyncStatus::PermissionDenied
    ) && let Some(snap) = engine.snapshot.clone()
    {
        for stale in stale_local_cover_ids(&snap.covers, cover_etags) {
            cover_etags.remove(&stale);
        }
        let missing: Vec<(u32, String)> = covers_to_fetch(&snap.covers, cover_etags)
            .into_iter()
            .map(|c| (c.app_id, c.etag.clone()))
            .collect();
        for (app_id, _expected_etag) in missing {
            if persist_epoch.load(Ordering::Acquire) != expected_epoch {
                return updated_covers;
            }
            let local_etag = cover_etags.get(&app_id).map(String::as_str);
            match client.hub_cover(app_id, local_etag) {
                Ok(HubCoverResult::Image { etag, bytes, .. }) => {
                    let version = cover_versions
                        .get(&app_id)
                        .map(String::as_str)
                        .unwrap_or("");
                    let written = if let Some(dir) = store_dir.filter(|_| {
                        !unique_id.is_empty()
                            && persist_epoch.load(Ordering::Acquire) == expected_epoch
                    }) {
                        hub_cache::save_cover_to_art(dir, unique_id, app_id, version, &bytes)
                            .unwrap_or(false)
                    } else {
                        true
                    };
                    if written {
                        if let Some(new_etag) = etag {
                            let clean = nightjar_policy::hub_sync::normalize_etag(&new_etag);
                            if !clean.is_empty() {
                                cover_etags.insert(app_id, clean.to_owned());
                            }
                        }
                        updated_covers.push(app_id);
                    }
                }
                Ok(HubCoverResult::NotModified) => {}
                Err(_) => break,
            }
        }
    }

    persist_engine(
        store_dir,
        unique_id,
        engine,
        cover_etags,
        persist_epoch,
        expected_epoch,
    );
    updated_covers
}

fn refresh_snapshot_for_conflict(client: &HostClient, engine: &mut SyncEngine) -> bool {
    match client.hub_snapshot(None, false) {
        Ok(HubSnapshotResult::Modified { snapshot, etag }) => {
            engine.apply_snapshot_200(snapshot, etag);
            true
        }
        Ok(HubSnapshotResult::NotModified) => true,
        Err(err) => {
            if is_permission_error(&err) {
                engine.on_forbidden(err.to_string());
            } else {
                engine.on_offline(Some(err.to_string()));
            }
            false
        }
    }
}

fn replay_put(
    client: &HostClient,
    engine: &mut SyncEngine,
    id: &str,
    base_revision: u64,
    write: &ProfileWrite,
) -> bool {
    match client.put_hub_profile(id, &base_revision.to_string(), write) {
        Ok(HubPutResult::Saved { profile, .. }) => {
            engine.on_put_succeeded(profile);
            true
        }
        Ok(HubPutResult::Conflict { .. }) => {
            if !refresh_snapshot_for_conflict(client, engine) {
                return false;
            }
            let remote = engine
                .snapshot
                .as_ref()
                .and_then(|s| s.profiles.iter().find(|p| p.id == id))
                .cloned();
            if let Some(OutboxOp::Put {
                base_revision: new_rev,
                write: merged,
                ..
            }) = engine.reconcile_conflict(id, remote.as_ref())
            {
                match client.put_hub_profile(id, &new_rev.to_string(), &merged) {
                    Ok(HubPutResult::Saved { profile, .. }) => {
                        engine.on_put_succeeded(profile);
                        return true;
                    }
                    Ok(HubPutResult::Conflict { .. }) => {
                        if !refresh_snapshot_for_conflict(client, engine) {
                            return false;
                        }
                        let fresh_remote = engine
                            .snapshot
                            .as_ref()
                            .and_then(|s| s.profiles.iter().find(|p| p.id == id))
                            .cloned();
                        if engine
                            .reconcile_conflict(id, fresh_remote.as_ref())
                            .is_some()
                        {
                            engine.on_offline(Some("Profile changed again during sync.".into()));
                        }
                        return false;
                    }
                    Err(err) => {
                        return classify_replay_error(engine, &err);
                    }
                }
            }
            false
        }
        Err(err) => classify_replay_error(engine, &err),
    }
}

fn replay_delete(
    client: &HostClient,
    engine: &mut SyncEngine,
    id: &str,
    base_revision: u64,
) -> bool {
    match client.delete_hub_profile(id, &base_revision.to_string()) {
        Ok(HubDeleteResult::Deleted(res)) => {
            engine.on_delete_succeeded(id, res.snapshot_revision);
            true
        }
        Err(ref err) if is_not_found_error(err) => {
            let rev = engine.snapshot.as_ref().map_or(0, |s| s.snapshot_revision);
            engine.on_delete_succeeded(id, rev);
            true
        }
        Ok(HubDeleteResult::Conflict { .. }) => {
            if !refresh_snapshot_for_conflict(client, engine) {
                return false;
            }
            let remote = engine
                .snapshot
                .as_ref()
                .and_then(|s| s.profiles.iter().find(|p| p.id == id))
                .cloned();
            if let Some(OutboxOp::Delete {
                base_revision: new_rev,
                ..
            }) = engine.reconcile_conflict(id, remote.as_ref())
            {
                match client.delete_hub_profile(id, &new_rev.to_string()) {
                    Ok(HubDeleteResult::Deleted(res)) => {
                        engine.on_delete_succeeded(id, res.snapshot_revision);
                        return true;
                    }
                    Err(ref err) if is_not_found_error(err) => {
                        let rev = engine.snapshot.as_ref().map_or(0, |s| s.snapshot_revision);
                        engine.on_delete_succeeded(id, rev);
                        return true;
                    }
                    Ok(HubDeleteResult::Conflict { .. }) => {
                        engine.on_offline(Some("Profile changed again during delete.".into()));
                        return false;
                    }
                    Err(err) => {
                        return classify_replay_error(engine, &err);
                    }
                }
            }
            engine.conflict.is_none()
        }
        Err(err) => classify_replay_error(engine, &err),
    }
}

fn is_not_found_error(err: &HttpError) -> bool {
    match err {
        HttpError::Api { status: 404, .. } => true,
        HttpError::Api { error, .. } => error.code == ErrorCode::NotFound,
        _ => false,
    }
}

fn capped_copy_name(base_name: &str) -> String {
    const SUFFIX: &str = " (copy)";
    let max_base = 120 - SUFFIX.chars().count();
    let prefix: String = base_name.chars().take(max_base).collect();
    format!("{prefix}{SUFFIX}")
}

fn is_permission_error(err: &HttpError) -> bool {
    match err {
        HttpError::Api { status: 403, .. } => true,
        HttpError::Api { error: e, .. } => matches!(
            e.code,
            ErrorCode::NotPaired | ErrorCode::PermissionRequired | ErrorCode::HostControlRequired
        ),
        _ => false,
    }
}

/// Handles a replay HTTP error; returns `true` when a permanent 4xx op was dropped so remaining ops proceed.
fn classify_replay_error(engine: &mut SyncEngine, err: &HttpError) -> bool {
    if is_permission_error(err) {
        engine.on_forbidden(err.to_string());
        false
    } else if !matches!(
        err,
        HttpError::Api {
            status: 400 | 413 | 422,
            ..
        }
    ) {
        engine.on_offline(Some(err.to_string()));
        false
    } else {
        engine.last_error = Some(err.to_string());
        if !engine.outbox.is_empty() {
            engine.outbox.remove(0);
        }
        if engine.outbox.is_empty() {
            engine.status = SyncStatus::Synced;
        }
        true
    }
}

fn persist_engine(
    store_dir: Option<&Path>,
    unique_id: &str,
    engine: &SyncEngine,
    cover_etags: &BTreeMap<u32, String>,
    persist_epoch: &AtomicU64,
    expected_epoch: u64,
) {
    if persist_epoch.load(Ordering::Acquire) != expected_epoch {
        return;
    }
    if let Some(dir) = store_dir.filter(|_| !unique_id.is_empty()) {
        let _ = hub_cache::save_snapshot(dir, unique_id, engine.snapshot.as_ref());
        let _ = hub_cache::save_outbox(dir, unique_id, &engine.outbox);
        let _ = hub_cache::save_cover_etags(dir, unique_id, cover_etags);
    }
}

#[cfg(test)]
#[path = "hub_sync/tests.rs"]
mod tests;

#[cfg(test)]
mod copy_id_tests {
    use super::copy_profile_id;

    fn valid_profile_id(id: &str) -> bool {
        let bytes = id.as_bytes();
        !bytes.is_empty()
            && bytes.len() <= 63
            && (bytes[0].is_ascii_lowercase() || bytes[0].is_ascii_digit())
            && bytes
                .iter()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'_' | b'-'))
    }

    #[test]
    fn copy_profile_id_sanitizes_unicode_symbols_and_length() {
        for base in [
            "Wohnzimmer-PC_Übergröße_日本語_テスト_非常に長いプロファイル名_1234567890",
            "---___!!!",
            "",
            "UPPER_Case-123",
            &"a".repeat(80),
        ] {
            let id = copy_profile_id(base, 123_456);
            assert!(valid_profile_id(&id), "invalid id {id:?} for base {base:?}");
        }
        assert_eq!(copy_profile_id("---!!!", 42), "profile-42");
        assert_eq!(copy_profile_id("My_Profile", 42), "my_profile-42");
    }
}
