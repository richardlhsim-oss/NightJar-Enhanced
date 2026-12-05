//! JNI entry points for Couch Party Audio (`0x554C`) control sends with 20 Hz slider coalescing.

use std::sync::{LazyLock, Mutex};
use std::time::Instant;

use jni::JNIEnv;
use jni::objects::JClass;
use jni::sys::{JNI_TRUE, jboolean, jint};

use nightjar_core::control::ClientMessage;
use nightjar_core::control::party_audio::{
    PartyAudioThrottle, guest_slot_command, host_output_command, own_mix_command,
};
use rubylight_protocol::party_audio::{
    DUCK_CLEAR_Q15, DUCK_OFF_Q15, DUCK_SUBTLE_Q15, PartyAudioCommand, pan_pct_to_q15,
    pct_to_gain_q15,
};

use crate::{engine, jbool};

static THROTTLE: LazyLock<Mutex<PartyAudioThrottle>> =
    LazyLock::new(|| Mutex::new(PartyAudioThrottle::default()));

fn ducking_from_code(code: i32) -> (bool, u16) {
    match code {
        1 => (true, DUCK_SUBTLE_Q15),
        2 => (true, DUCK_CLEAR_Q15),
        _ => (false, DUCK_OFF_Q15),
    }
}

pub(crate) fn build_own_mix(
    revision: i32,
    game_pct: i32,
    voice_pct: i32,
    ducking_code: i32,
    muted: bool,
) -> PartyAudioCommand {
    let (ducking_enabled, duck_depth_q15) = ducking_from_code(ducking_code);
    own_mix_command(
        revision.max(0) as u32,
        pct_to_gain_q15(game_pct.clamp(0, 100) as u16, 100),
        pct_to_gain_q15(voice_pct.clamp(0, 200) as u16, 200),
        duck_depth_q15,
        ducking_enabled,
        muted,
    )
}

pub(crate) fn build_guest_slot(
    revision: i32,
    slot_id: i32,
    muted_for_me: bool,
    volume_pct: i32,
    pan_pct: i32,
) -> Option<PartyAudioCommand> {
    let slot_id = u32::try_from(slot_id).ok().filter(|&id| id > 0)?;
    Some(guest_slot_command(
        revision.max(0) as u32,
        slot_id,
        muted_for_me,
        pct_to_gain_q15(volume_pct.clamp(0, 200) as u16, 200),
        pan_pct_to_q15(pan_pct.clamp(-100, 100) as i16),
    ))
}

fn send_throttled(cmd: PartyAudioCommand, continuous: bool) -> bool {
    let mut throttle = THROTTLE.lock().unwrap_or_else(|p| p.into_inner());
    let now = Instant::now();
    if continuous {
        match throttle.push_slider(now, cmd) {
            Some(ready) => engine::send(ClientMessage::PartyAudio(ready)),
            None => true,
        }
    } else {
        // Clear any stale queued drag on this channel only (preserving other channels' drags).
        throttle.record_discrete(now, &cmd);
        engine::send(ClientMessage::PartyAudio(cmd))
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_limelight_nvstream_jni_NightjarJni_sendPartyAudioOwnMix(
    _: JNIEnv,
    _: JClass,
    revision: jint,
    game_pct: jint,
    voice_pct: jint,
    ducking_code: jint,
    muted: jboolean,
    continuous: jboolean,
) -> jboolean {
    let cmd = build_own_mix(
        revision,
        game_pct,
        voice_pct,
        ducking_code,
        muted == JNI_TRUE,
    );
    jbool(send_throttled(cmd, continuous == JNI_TRUE))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_limelight_nvstream_jni_NightjarJni_sendPartyAudioGuestSlot(
    _: JNIEnv,
    _: JClass,
    revision: jint,
    slot_id: jint,
    muted_for_me: jboolean,
    volume_pct: jint,
    pan_pct: jint,
    continuous: jboolean,
) -> jboolean {
    let Some(cmd) = build_guest_slot(
        revision,
        slot_id,
        muted_for_me == JNI_TRUE,
        volume_pct,
        pan_pct,
    ) else {
        return jbool(false);
    };
    jbool(send_throttled(cmd, continuous == JNI_TRUE))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_limelight_nvstream_jni_NightjarJni_sendPartyAudioHostOutput(
    _: JNIEnv,
    _: JClass,
    revision: jint,
    couch_mirror: jboolean,
) -> jboolean {
    let cmd = host_output_command(revision.max(0) as u32, couch_mirror == JNI_TRUE);
    jbool(engine::send(ClientMessage::PartyAudio(cmd)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_limelight_nvstream_jni_NightjarJni_flushPartyAudioThrottle(
    _: JNIEnv,
    _: JClass,
) {
    let pending = {
        let mut throttle = THROTTLE.lock().unwrap_or_else(|p| p.into_inner());
        throttle.flush_all(Instant::now())
    };
    for cmd in pending {
        let _ = engine::send(ClientMessage::PartyAudio(cmd));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use rubylight_protocol::party_audio::{Opcode, flags};

    #[test]
    fn own_mix_clamps_ranges_and_maps_ducking_codes() {
        let off = build_own_mix(4, 150, 250, 0, false);
        assert_eq!(off.opcode, Opcode::SetOwnMix);
        assert_eq!(off.revision, 4);
        assert_eq!(off.game_gain_q15, 32_768);
        assert_eq!(off.voice_gain_q15, u16::MAX);
        assert_eq!(off.duck_depth_q15, DUCK_OFF_Q15);
        assert_eq!(off.flags & flags::DUCKING_ENABLED, 0);

        let subtle = build_own_mix(5, 80, 120, 1, true);
        assert_eq!(subtle.duck_depth_q15, DUCK_SUBTLE_Q15);
        assert_ne!(subtle.flags & flags::DUCKING_ENABLED, 0);
        assert_ne!(subtle.flags & flags::MUTED, 0);

        let clear = build_own_mix(6, 50, 100, 2, false);
        assert_eq!(clear.duck_depth_q15, DUCK_CLEAR_Q15);
        assert_ne!(clear.flags & flags::DUCKING_ENABLED, 0);
    }

    #[test]
    fn guest_slot_rejects_non_positive_slot_id_and_clamps_pan() {
        assert!(build_guest_slot(1, 0, false, 100, 0).is_none());
        assert!(build_guest_slot(1, -2, false, 100, 0).is_none());
        let cmd = build_guest_slot(2, 3, true, 150, -200).unwrap();
        assert_eq!(cmd.opcode, Opcode::SetGuestSlot);
        assert_eq!(cmd.target_slot_id, 3);
        assert_ne!(cmd.flags & flags::MUTED, 0);
        assert_eq!(cmd.target_pan_q15, -32_767);
    }
}
