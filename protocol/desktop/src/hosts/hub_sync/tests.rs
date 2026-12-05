//! Unit tests for Desktop Host Hub Sync worker state, outbox error handling, and epoch safety.

use super::*;
use nightjar_core::http::native_api::error::ApiError;
use nightjar_core::http::native_api::hub::ProfileScope;

#[test]
fn offline_outbox_survives_before_sync() {
    let mut engine = SyncEngine::from_cached(None, Vec::new());
    let write = ProfileWrite {
        scope: ProfileScope::Device,
        name: "Travel 720p".into(),
        ..Default::default()
    };
    engine.queue_put("travel-720".into(), write, 100);
    let view = hub_view_from_engine(&engine);
    assert_eq!(view.pending_outbox_count, 1);
    assert_eq!(view.profiles.len(), 1);
    assert_eq!(view.profiles[0].name, "Travel 720p");
}

#[test]
fn hosts_queue_hub_put_and_delete_persist_outbox_to_store() {
    let dir = std::env::temp_dir().join(format!("nightjar-hosts-hub-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let store = Store::at(dir.clone()).unwrap();
    let mut record = crate::config::HostRecord {
        unique_id: "host-hub-test".into(),
        name: "PC".into(),
        address: "127.0.0.1".into(),
        ..Default::default()
    };
    record.server_certificate =
        Some("-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n".into());
    let mut hosts = Hosts::without_discovery(vec![record], std::sync::Arc::new(|| {}));
    hosts.load_cached_hubs(&store);
    let host_id = hosts.list[0].id;

    let write = ProfileWrite {
        scope: ProfileScope::Device,
        name: "Couch 4K".into(),
        ..Default::default()
    };
    hosts.queue_hub_put(host_id, "couch-4k".into(), write);
    assert_eq!(hosts.list[0].native.hub.pending_outbox_count, 1);
    assert_eq!(hosts.list[0].native.hub.status, SyncStatus::OfflineDegraded);

    let cached = hub_cache::load_host_cache(store.dir(), "host-hub-test");
    assert_eq!(cached.outbox.len(), 1);

    hosts.queue_hub_delete(host_id, "couch-4k");
    assert_eq!(hosts.list[0].native.hub.pending_outbox_count, 0);
    assert_eq!(hosts.list[0].native.hub.status, SyncStatus::OfflineDegraded);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn save_as_copy_caps_name_at_120_chars() {
    let long = "x".repeat(120);
    let copy = capped_copy_name(&long);
    assert_eq!(copy.chars().count(), 120);
    assert!(copy.ends_with(" (copy)"));
}

#[test]
fn forget_pairing_and_remove_clear_hub_state_and_cache() {
    let dir = std::env::temp_dir().join(format!("nightjar-hosts-unpair-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let store = Store::at(dir.clone()).unwrap();
    let mut record = crate::config::HostRecord {
        unique_id: "host-unpair-hub".into(),
        name: "PC".into(),
        address: "127.0.0.1".into(),
        ..Default::default()
    };
    record.server_certificate =
        Some("-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n".into());
    let mut hosts = Hosts::without_discovery(vec![record], std::sync::Arc::new(|| {}));
    hosts.load_cached_hubs(&store);
    let host_id = hosts.list[0].id;
    hosts.queue_hub_put(
        host_id,
        "couch-4k".into(),
        ProfileWrite {
            scope: ProfileScope::Device,
            name: "Couch".into(),
            ..Default::default()
        },
    );
    hosts.list[0].hub_cover_etags.insert(1, "sha256:abc".into());
    assert!(
        !hub_cache::load_host_cache(store.dir(), "host-unpair-hub")
            .outbox
            .is_empty()
    );

    hosts.forget_pairing(host_id);
    assert_eq!(hosts.list[0].native.hub.pending_outbox_count, 0);
    assert!(hosts.list[0].hub_cover_etags.is_empty());
    assert!(
        hub_cache::load_host_cache(store.dir(), "host-unpair-hub")
            .outbox
            .is_empty()
    );

    hosts.queue_hub_put(
        host_id,
        "couch-2".into(),
        ProfileWrite {
            scope: ProfileScope::Device,
            name: "Couch 2".into(),
            ..Default::default()
        },
    );
    hosts.remove(host_id);
    assert!(
        hub_cache::load_host_cache(store.dir(), "host-unpair-hub")
            .outbox
            .is_empty()
    );
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn persist_epoch_and_seq_guard_against_stale_inflight_writes() {
    let dir = std::env::temp_dir().join(format!("nightjar-hosts-epoch-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let store = Store::at(dir.clone()).unwrap();
    let mut record = crate::config::HostRecord {
        unique_id: "host-epoch-hub".into(),
        name: "PC".into(),
        address: "127.0.0.1".into(),
        ..Default::default()
    };
    record.server_certificate =
        Some("-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n".into());
    let mut hosts = Hosts::without_discovery(vec![record], std::sync::Arc::new(|| {}));
    hosts.load_cached_hubs(&store);
    let host_id = hosts.list[0].id;
    let stale_seq = hosts.list[0].hub_seq;
    let persist_epoch = Arc::clone(&hosts.list[0].hub_persist_epoch);
    let expected = persist_epoch.load(Ordering::Acquire);

    // Concurrent unpair bumps hub_persist_epoch and clears cache: stale persist must be a no-op.
    hosts.forget_pairing(host_id);
    let mut stale_engine = SyncEngine::from_cached(None, Vec::new());
    stale_engine.queue_put(
        "stale".into(),
        ProfileWrite {
            scope: ProfileScope::Device,
            name: "Stale".into(),
            ..Default::default()
        },
        1,
    );
    persist_engine(
        Some(store.dir()),
        "host-epoch-hub",
        &stale_engine,
        &BTreeMap::new(),
        &persist_epoch,
        expected,
    );
    assert!(
        hub_cache::load_host_cache(store.dir(), "host-epoch-hub")
            .outbox
            .is_empty()
    );
    assert_ne!(stale_seq, hosts.list[0].hub_seq);

    assert!(is_not_found_error(&HttpError::Api {
        status: 404,
        error: Box::new(ApiError::new(ErrorCode::NotFound, "Missing")),
    }));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn permanent_4xx_drops_poisoned_op_safely_and_stale_epoch_event_preserves_inflight() {
    // Permanent 422 drops outbox[0], returns true so remaining ops flush, and never panics when empty.
    let mut engine = SyncEngine::from_cached(None, Vec::new());
    engine.queue_put(
        "bad".into(),
        ProfileWrite {
            scope: ProfileScope::Device,
            name: "Bad".into(),
            ..Default::default()
        },
        1,
    );
    engine.queue_put(
        "good".into(),
        ProfileWrite {
            scope: ProfileScope::Device,
            name: "Good".into(),
            ..Default::default()
        },
        2,
    );
    let err = HttpError::Api {
        status: 422,
        error: Box::new(ApiError::new(ErrorCode::InvalidValue, "Invalid")),
    };
    assert!(classify_replay_error(&mut engine, &err));
    assert_eq!(engine.outbox.len(), 1);
    assert_eq!(engine.outbox[0].id(), "good");
    assert!(classify_replay_error(&mut engine, &err));
    assert!(engine.outbox.is_empty());
    assert_eq!(engine.status, SyncStatus::Synced);
    // Calling again on an empty outbox must not panic.
    assert!(classify_replay_error(&mut engine, &err));

    // Stale-epoch HubSync event arriving after unpair + immediate re-pair must not clear new inflight state.
    let mut record = crate::config::HostRecord {
        unique_id: "host-re-pair".into(),
        name: "PC".into(),
        address: "127.0.0.1".into(),
        ..Default::default()
    };
    record.server_certificate =
        Some("-----BEGIN CERTIFICATE-----\nAA==\n-----END CERTIFICATE-----\n".into());
    let mut hosts = Hosts::without_discovery(vec![record], std::sync::Arc::new(|| {}));
    let host_id = hosts.list[0].id;
    let old_epoch = hosts.list[0].native_epoch;
    hosts.forget_pairing(host_id);
    hosts.list[0].record.server_certificate =
        Some("-----BEGIN CERTIFICATE-----\nBB==\n-----END CERTIFICATE-----\n".into());
    hosts.list[0].hub_inflight = true;
    hosts.list[0].hub_resync_pending = true;
    let _ = hosts.sender.send(Event::HubSync {
        id: host_id,
        epoch: old_epoch,
        seq: 0,
        engine: Box::new(SyncEngine::default()),
        cover_etags: BTreeMap::new(),
        updated_covers: Vec::new(),
    });
    let _ = hosts.drain(&egui::Context::default());
    assert!(hosts.list[0].hub_inflight);
    assert!(hosts.list[0].hub_resync_pending);
}
