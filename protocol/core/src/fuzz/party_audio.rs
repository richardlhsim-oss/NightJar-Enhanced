//! Proptest round-trip and no-panic fuzzing for `party_audio` (`0x554C`).

use super::*;
use crate::party_audio::{
    DUCK_OFF_Q15, MAX_GAME_GAIN_Q15, MAX_PAN_Q15, MAX_SLOTS, MIN_DUCK_Q15, MIN_PAN_Q15, Opcode,
    PartyAudioCommand, PartyAudioMessage, PartyAudioState, SlotSummary, flags, slot_flags,
};

fn slot_summary() -> impl Strategy<Value = SlotSummary> {
    (
        any::<u32>(),
        any::<u16>().prop_map(|f| f & slot_flags::KNOWN),
        any::<u16>(),
        MIN_PAN_Q15..=MAX_PAN_Q15,
    )
        .prop_map(|(slot_id, flags, gain_q15, pan_q15)| SlotSummary {
            slot_id,
            flags,
            gain_q15,
            pan_q15,
        })
}

fn party_audio_seed() -> impl Strategy<Value = Vec<u8>> {
    let command = (
        select(vec![
            Opcode::SetOwnMix,
            Opcode::SetGuestSlot,
            Opcode::SetHostOutput,
        ]),
        any::<u16>().prop_map(|f| f & flags::KNOWN),
        any::<u32>(),
        0u16..=MAX_GAME_GAIN_Q15,
        any::<u16>(),
        MIN_DUCK_Q15..=DUCK_OFF_Q15,
        MIN_PAN_Q15..=MAX_PAN_Q15,
        any::<u32>(),
    )
        .prop_map(
            |(
                opcode,
                flags,
                revision,
                game_gain_q15,
                voice_gain_q15,
                duck_depth_q15,
                target_pan_q15,
                target_slot_id,
            )| {
                PartyAudioCommand {
                    opcode,
                    flags,
                    revision,
                    game_gain_q15,
                    voice_gain_q15,
                    duck_depth_q15,
                    target_pan_q15,
                    target_slot_id,
                }
                .encode()
                .unwrap()
                .to_vec()
            },
        );
    let state = (
        any::<u16>().prop_map(|f| f & flags::KNOWN),
        any::<u32>(),
        0u16..=MAX_GAME_GAIN_Q15,
        any::<u16>(),
        MIN_DUCK_Q15..=DUCK_OFF_Q15,
        MIN_PAN_Q15..=MAX_PAN_Q15,
        any::<u32>(),
        vec(slot_summary(), 0..=MAX_SLOTS),
    )
        .prop_map(
            |(
                flags,
                revision,
                game_gain_q15,
                voice_gain_q15,
                duck_depth_q15,
                target_pan_q15,
                target_slot_id,
                slots,
            )| {
                PartyAudioState {
                    flags,
                    revision,
                    game_gain_q15,
                    voice_gain_q15,
                    duck_depth_q15,
                    target_pan_q15,
                    target_slot_id,
                    slots,
                }
                .encode()
                .unwrap()
            },
        );
    prop_oneof![command, state]
}

round_trip!(
    party_audio_message,
    party_audio_seed(),
    |b| PartyAudioMessage::decode(b),
    |v| v.encode()
);
