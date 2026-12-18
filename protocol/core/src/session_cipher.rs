//! Wire names for certificate-bound SPAKE2 pairing, session ciphers (ChaCha20-Poly1305 and
//! AEAD audio/microphone), and client-acknowledged long-term references (`0x0350`).
//!
//! Each capability is advertised in `/serverinfo` (and, where per-stream, in RTSP `DESCRIBE`)
//! and activated only when the client opts in via RTSP `ANNOUNCE`, `/launch`, or the HTTPS
//! `/access/v1/pake/*` routes. Stock Moonlight clients send none of these and stay byte-for-byte
//! on legacy pairing, AES-128-GCM video/control, AES-128-CBC audio/mic, and unflagged LTR frames.

/// Serverinfo element: the host supports certificate-bound SPAKE2 PIN pairing.
pub const PAKE_SERVERINFO_FIELD: &str = "PairingPakeVersion";
/// The version [`PAKE_SERVERINFO_FIELD`] carries.
pub const PAKE_SERVERINFO_VERSION: u8 = 1;
/// HTTPS stream-port route starting a SPAKE2 pairing exchange.
pub const PAKE_START_PATH: &str = "/access/v1/pake/start";
/// HTTPS stream-port route finishing a SPAKE2 pairing exchange.
pub const PAKE_FINISH_PATH: &str = "/access/v1/pake/finish";
/// Maximum wrong PIN confirmation attempts before the active PIN is voided.
pub const PAKE_MAX_ATTEMPTS: u32 = 5;

/// Serverinfo element: decimal bitmask of session cipher capabilities offered by the host.
pub const SERVERINFO_FIELD: &str = "SessionCiphers";
/// Bit 0: stock AES-128-GCM (always implied).
pub const MASK_AES_128_GCM: u8 = 1 << 0;
/// Bit 1: ChaCha20-Poly1305 for video and control (and AEAD audio/mic when combined with bit 2).
pub const MASK_CHACHA20_POLY1305: u8 = 1 << 1;
/// Bit 2: authenticated AEAD encryption for audio and microphone datagrams.
pub const MASK_AEAD_AUDIO_MIC: u8 = 1 << 2;
/// Every defined bit of [`SERVERINFO_FIELD`] and [`DESCRIBE_ATTRIBUTE`].
pub const MASK_ALL: u8 = MASK_AES_128_GCM | MASK_CHACHA20_POLY1305 | MASK_AEAD_AUDIO_MIC;

/// DESCRIBE attribute: decimal bitmask of cipher capabilities for this stream (`a=x-rl-cipher:<mask>`).
pub const DESCRIBE_ATTRIBUTE: &str = "x-rl-cipher";
/// ANNOUNCE attribute: single cipher bit picked by the client (`1` = AES-128-GCM, `2` = ChaCha20-Poly1305).
pub const CHOICE_ANNOUNCE_ATTRIBUTE: &str = "x-rl-cipher.choice";
/// ANNOUNCE attribute: `1` when the client opts into AEAD authentication for audio and microphone packets.
pub const AUDIO_AEAD_ANNOUNCE_ATTRIBUTE: &str = "x-rl-audio.aead";

/// Serverinfo element: the host honours `rlLtrAck=1` to mark LTR frames for `0x0350` acks.
pub const LTR_ACK_SERVERINFO_FIELD: &str = "LtrAckVersion";
/// The version [`LTR_ACK_SERVERINFO_FIELD`] carries.
pub const LTR_ACK_SERVERINFO_VERSION: u8 = 1;
/// Launch/resume query parameter opting into host LTR frame marking (`rlLtrAck=1`).
pub const LTR_ACK_LAUNCH_PARAMETER: &str = "rlLtrAck";

/// Whether `value` is a valid single-bit cipher choice (`0` = default AES-128-GCM, `1` = AES-128-GCM,
/// `2` = ChaCha20-Poly1305) allowed by `offered_mask`.
pub fn valid_cipher_choice(offered_mask: u8, choice: u8) -> bool {
    match choice {
        0 | MASK_AES_128_GCM => true,
        MASK_CHACHA20_POLY1305 => offered_mask & MASK_CHACHA20_POLY1305 != 0,
        _ => false,
    }
}

/// Whether a launch parameter value opts into acked LTR frame marking (`"1"`).
pub fn ltr_ack_requested(value: Option<&str>) -> bool {
    matches!(value.map(str::trim), Some("1"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cipher_choice_validation_gates_unoffered_bits() {
        assert!(valid_cipher_choice(0, 0));
        assert!(valid_cipher_choice(0, MASK_AES_128_GCM));
        assert!(!valid_cipher_choice(
            MASK_AES_128_GCM,
            MASK_CHACHA20_POLY1305
        ));
        assert!(valid_cipher_choice(
            MASK_AES_128_GCM | MASK_CHACHA20_POLY1305,
            MASK_CHACHA20_POLY1305
        ));
        assert!(!valid_cipher_choice(MASK_ALL, MASK_AEAD_AUDIO_MIC));
        assert!(!valid_cipher_choice(MASK_ALL, 3));
    }

    #[test]
    fn ltr_ack_opt_in_is_strict() {
        assert!(ltr_ack_requested(Some("1")));
        assert!(ltr_ack_requested(Some(" 1 ")));
        assert!(!ltr_ack_requested(Some("0")));
        assert!(!ltr_ack_requested(Some("true")));
        assert!(!ltr_ack_requested(None));
    }
}
