//! Certificate-fingerprint-bound SPAKE2 PIN exchange and TLS-exporter key derivation.
//!
//! Adapted from Punktfunk (`crates/core/punktfunk-core/src/quic/pake.rs`,
//! `crates/core/punktfunk-core/src/quic/pairing.rs`, and
//! `crates/core/punktfunk-core/src/crypto.rs`, Copyright (c) 2026 unom - Enrico Bühler,
//! MIT License).
//!
//! Both client and host SHA-256 certificate fingerprints are bound as the SPAKE2
//! identities (`idA` = client, `idB` = host) and included in the confirmation MAC
//! transcript. An active MITM with a split certificate derives a different shared key
//! even with the right PIN, and learns at most one online guess with zero offline
//! dictionary search.

use anyhow::{Result, bail};
use hmac::{Hmac, Mac};
use sha2::{Digest, Sha256};
use spake2::{Ed25519Group, Identity, Password, Spake2};
use subtle::ConstantTimeEq;
use zeroize::{Zeroize, Zeroizing};

pub const FINGERPRINT_LEN: usize = 32;
pub const CONFIRM_LEN: usize = 32;
pub const EXPORTER_SECRET_LEN: usize = 32;

/// TLS exporter label for Rubylight directional media secrets (context: session binding).
pub const MEDIA_EXPORTER_LABEL: &[u8] = b"EXPORTER-rubylight/2 media";

/// Domain separation labels for SPAKE2 key-confirmation MACs.
pub const PAIR_CONFIRM_HOST_LABEL: &[u8] = b"rubylight-pair-host-v1";
pub const PAIR_CONFIRM_CLIENT_LABEL: &[u8] = b"rubylight-pair-client-v1";
pub const PAIR_SESSION_SECRET_LABEL: &[u8] = b"rubylight-pair-session-v1";

/// Domain separation for channel-bound device-key authentication signatures.
pub const AUTH_SIG_CONTEXT: &[u8] = b"rubylight-device-auth-v1:";

/// SHA-256 fingerprint of a DER-encoded X.509 certificate or SPKI public key.
pub fn cert_fingerprint_der(der: &[u8]) -> [u8; FINGERPRINT_LEN] {
    Sha256::digest(der).into()
}

/// Exact bytes signed by a certificate-less device key to bind authentication to the
/// agreed TLS channel (`binding`) and a fresh host `nonce`.
pub fn auth_signed_message(binding: &[u8; 32], nonce: &[u8; 32]) -> Vec<u8> {
    let mut msg = Vec::with_capacity(AUTH_SIG_CONTEXT.len() + 64);
    msg.extend_from_slice(AUTH_SIG_CONTEXT);
    msg.extend_from_slice(binding);
    msg.extend_from_slice(nonce);
    msg
}

/// RFC 5869 HKDF-Extract over HMAC-SHA256.
pub fn hkdf_extract_sha256(salt: &[u8], ikm: &[u8]) -> [u8; 32] {
    let salt = if salt.is_empty() {
        &[0u8; 32][..]
    } else {
        salt
    };
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(salt).expect("HMAC takes any key length");
    mac.update(ikm);
    mac.finalize().into_bytes().into()
}

/// RFC 5869 HKDF-Expand over HMAC-SHA256 from a 32-byte uniform PRK (such as a TLS exporter
/// secret or SPAKE2 key). Supports outputs up to `255 * 32` bytes.
pub fn hkdf_expand_sha256(prk: &[u8; 32], info: &[&[u8]], out: &mut [u8]) {
    assert!(
        out.len() <= 255 * 32,
        "HKDF-SHA256 output exceeds RFC 5869 255-block limit"
    );
    if out.is_empty() {
        return;
    }
    let mut prev = [0u8; 32];
    let mut offset = 0usize;
    let mut counter = 1u8;
    while offset < out.len() {
        let mut mac =
            <Hmac<Sha256> as Mac>::new_from_slice(prk).expect("HMAC takes any key length");
        if counter > 1 {
            mac.update(&prev);
        }
        for part in info {
            mac.update(part);
        }
        mac.update(&[counter]);
        let block: [u8; 32] = mac.finalize().into_bytes().into();
        let take = (out.len() - offset).min(32);
        out[offset..offset + take].copy_from_slice(&block[..take]);
        prev = block;
        offset += take;
        counter = counter.wrapping_add(1);
    }
    prev.zeroize();
}

/// Builds a canonical TLS exporter context binding `session_id`, `client_fp`, and `host_fp`.
pub fn exporter_context(
    session_id: &[u8],
    client_fp: &[u8; FINGERPRINT_LEN],
    host_fp: &[u8; FINGERPRINT_LEN],
) -> Vec<u8> {
    let mut ctx = Vec::with_capacity(2 + session_id.len() + 64);
    let len = u16::try_from(session_id.len()).unwrap_or(u16::MAX);
    ctx.extend_from_slice(&len.to_le_bytes());
    ctx.extend_from_slice(&session_id[..usize::from(len)]);
    ctx.extend_from_slice(client_fp);
    ctx.extend_from_slice(host_fp);
    ctx
}

/// Derives an arbitrary-length subkey from a 32-byte TLS exporter secret, `label`, and `context`.
pub fn derive_exporter_subkey(
    exporter_secret: &[u8; EXPORTER_SECRET_LEN],
    label: &[u8],
    context: &[u8],
    out: &mut [u8],
) {
    hkdf_expand_sha256(exporter_secret, &[label, context], out);
}

/// In-progress SPAKE2 state together with the ordered fingerprint transcript (`client_fp || host_fp`).
pub struct PairingPake {
    state: Spake2<Ed25519Group>,
    transcript: [u8; 64],
}

/// Mutual key-confirmation MACs produced by [`PairingPake::finish`].
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Confirmations {
    /// MAC sent by the host and verified by the client before trusting the host cert.
    pub host: [u8; CONFIRM_LEN],
    /// MAC sent by the client and verified by the host before persisting the client cert.
    pub client: [u8; CONFIRM_LEN],
}

/// Starts a certificate-fingerprint-bound SPAKE2 exchange.
///
/// `is_client = true` runs SPAKE2 role A; `false` runs role B. Both sides must supply the same
/// ordered `(client_fp, host_fp)` pair for their confirmation MACs to agree.
pub fn start(
    is_client: bool,
    pin: &str,
    client_fp: &[u8; FINGERPRINT_LEN],
    host_fp: &[u8; FINGERPRINT_LEN],
) -> (PairingPake, Vec<u8>) {
    let pw = Password::new(pin.as_bytes());
    let id_client = Identity::new(client_fp);
    let id_host = Identity::new(host_fp);
    let (state, msg) = if is_client {
        Spake2::<Ed25519Group>::start_a(&pw, &id_client, &id_host)
    } else {
        Spake2::<Ed25519Group>::start_b(&pw, &id_client, &id_host)
    };
    let mut transcript = [0u8; 64];
    transcript[..32].copy_from_slice(client_fp);
    transcript[32..].copy_from_slice(host_fp);
    (PairingPake { state, transcript }, msg)
}

/// Starts a SPAKE2 exchange after validating that `pin` is non-empty.
pub fn start_checked(
    is_client: bool,
    pin: &str,
    client_fp: &[u8; FINGERPRINT_LEN],
    host_fp: &[u8; FINGERPRINT_LEN],
) -> Result<(PairingPake, Vec<u8>)> {
    if pin.is_empty() {
        bail!("SPAKE2 PIN must not be empty");
    }
    Ok(start(is_client, pin, client_fp, host_fp))
}

fn confirm_mac(key: &[u8], label: &[u8], transcript: &[u8; 64]) -> [u8; CONFIRM_LEN] {
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(key).expect("HMAC takes any key length");
    mac.update(label);
    mac.update(transcript);
    mac.finalize().into_bytes().into()
}

impl PairingPake {
    /// Finishes SPAKE2 with the peer's ephemeral message and computes both confirmation tags.
    ///
    /// Returns `Err` only if `peer_msg` is malformed. A wrong PIN or mismatched certificate
    /// fingerprint yields a different shared key, causing [`verify_confirmation`] to fail
    /// without leaking an offline verification oracle.
    pub fn finish(self, peer_msg: &[u8]) -> Result<Confirmations> {
        let (confirms, _secret) = self.finish_with_session_secret(peer_msg)?;
        Ok(confirms)
    }

    /// Finishes SPAKE2, returning both confirmation tags and a 32-byte domain-separated
    /// pairing session secret derived from the SPAKE2 shared key and fingerprint transcript.
    pub fn finish_with_session_secret(
        self,
        peer_msg: &[u8],
    ) -> Result<(Confirmations, Zeroizing<[u8; 32]>)> {
        let mut key = Zeroizing::new(
            self.state
                .finish(peer_msg)
                .map_err(|_| anyhow::anyhow!("malformed SPAKE2 peer message"))?,
        );
        let confirms = Confirmations {
            host: confirm_mac(&key, PAIR_CONFIRM_HOST_LABEL, &self.transcript),
            client: confirm_mac(&key, PAIR_CONFIRM_CLIENT_LABEL, &self.transcript),
        };
        let session_secret = Zeroizing::new(confirm_mac(
            &key,
            PAIR_SESSION_SECRET_LABEL,
            &self.transcript,
        ));
        key.zeroize();
        Ok((confirms, session_secret))
    }
}

/// Constant-time comparison for 32-byte SPAKE2 confirmation MACs.
pub fn verify_confirmation(expected: &[u8; CONFIRM_LEN], got: &[u8; CONFIRM_LEN]) -> bool {
    bool::from(expected.ct_eq(got))
}

/// Client-side SPAKE2 pairing state machine enforcing host-first confirmation before emitting
/// the client's proof.
pub struct ClientPairing {
    pake: PairingPake,
}

impl ClientPairing {
    /// Begins SPAKE2 pairing as client (role A) bound to `client_fp` and observed `host_fp`.
    pub fn begin(
        pin: &str,
        client_fp: &[u8; FINGERPRINT_LEN],
        host_fp: &[u8; FINGERPRINT_LEN],
    ) -> Result<(Self, Vec<u8>)> {
        let (pake, msg_a) = start_checked(true, pin, client_fp, host_fp)?;
        Ok((Self { pake }, msg_a))
    }

    /// Processes the host's SPAKE2 message and confirmation tag, returning the client's
    /// confirmation MAC only if the host's tag verified.
    pub fn finish(
        self,
        host_spake_b: &[u8],
        host_confirm: &[u8; CONFIRM_LEN],
    ) -> Result<[u8; CONFIRM_LEN]> {
        let (confirms, _) = self.finish_with_session_secret(host_spake_b, host_confirm)?;
        Ok(confirms)
    }

    /// Like [`Self::finish`], also returning the derived pairing session secret.
    pub fn finish_with_session_secret(
        self,
        host_spake_b: &[u8],
        host_confirm: &[u8; CONFIRM_LEN],
    ) -> Result<([u8; CONFIRM_LEN], Zeroizing<[u8; 32]>)> {
        let (confirms, secret) = self.pake.finish_with_session_secret(host_spake_b)?;
        if !verify_confirmation(&confirms.host, host_confirm) {
            bail!("host SPAKE2 confirmation failed (wrong PIN or certificate mismatch)");
        }
        Ok((confirms.client, secret))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn spake2_agrees_only_on_matching_pin_and_both_certificates() {
        let cfp = cert_fingerprint_der(b"client-cert-der");
        let hfp = cert_fingerprint_der(b"host-cert-der");

        let (client, ma) = ClientPairing::begin("4321", &cfp, &hfp).unwrap();
        let (host_pake, mb) = start_checked(false, "4321", &cfp, &hfp).unwrap();
        let host_confirms = host_pake.finish(&ma).unwrap();
        let client_proof = client.finish(&mb, &host_confirms.host).unwrap();
        assert!(verify_confirmation(&host_confirms.client, &client_proof));

        // Wrong PIN fails host confirmation on client before client ever reveals proof.
        let (client, ma) = ClientPairing::begin("0000", &cfp, &hfp).unwrap();
        let (host_pake, mb) = start_checked(false, "4321", &cfp, &hfp).unwrap();
        let host_confirms = host_pake.finish(&ma).unwrap();
        assert!(client.finish(&mb, &host_confirms.host).is_err());

        // MITM substituting host cert fails even with the right PIN.
        let mitm_hfp = cert_fingerprint_der(b"attacker-host-cert-der");
        let (client, ma) = ClientPairing::begin("4321", &cfp, &mitm_hfp).unwrap();
        let (host_pake, mb) = start_checked(false, "4321", &cfp, &hfp).unwrap();
        let host_confirms = host_pake.finish(&ma).unwrap();
        assert!(client.finish(&mb, &host_confirms.host).is_err());

        // MITM substituting client cert fails even with the right PIN.
        let mitm_cfp = cert_fingerprint_der(b"attacker-client-cert-der");
        let (client, ma) = ClientPairing::begin("4321", &cfp, &hfp).unwrap();
        let (host_pake, mb) = start_checked(false, "4321", &mitm_cfp, &hfp).unwrap();
        let host_confirms = host_pake.finish(&ma).unwrap();
        assert!(client.finish(&mb, &host_confirms.host).is_err());
    }

    #[test]
    fn malformed_spake2_messages_fail_cleanly_without_panic() {
        let cfp = [0x11u8; 32];
        let hfp = [0x22u8; 32];
        assert!(ClientPairing::begin("", &cfp, &hfp).is_err());

        for bad in [&[][..], &[0u8; 1], &[0xffu8; 33], &[0u8; 64]] {
            let (client, _) = ClientPairing::begin("1234", &cfp, &hfp).unwrap();
            assert!(client.finish(bad, &[0u8; 32]).is_err());
            let (host, _) = start(false, "1234", &cfp, &hfp);
            assert!(host.finish(bad).is_err());
        }
    }

    #[test]
    fn rfc5869_hkdf_expand_matches_ring_and_rfc_vector() {
        // RFC 5869 Test Case 1 Extract + Expand -> OKM (42 bytes).
        let ikm = [0x0bu8; 22];
        let salt = [
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c,
        ];
        let prk: [u8; 32] = [
            0x07, 0x77, 0x09, 0x36, 0x2c, 0x2e, 0x32, 0xdf, 0x0d, 0xdc, 0x3f, 0x0d, 0xc4, 0x7b,
            0xba, 0x63, 0x90, 0xb6, 0xc7, 0x3b, 0xb5, 0x0f, 0x9c, 0x31, 0x22, 0xec, 0x84, 0x4a,
            0xd7, 0xc2, 0xb3, 0xe5,
        ];
        assert_eq!(hkdf_extract_sha256(&salt, &ikm), prk);
        let info = [0xf0, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9];
        let expected_okm: [u8; 42] = [
            0x3c, 0xb2, 0x5f, 0x25, 0xfa, 0xac, 0xd5, 0x7a, 0x90, 0x43, 0x4f, 0x64, 0xd0, 0x36,
            0x2f, 0x2a, 0x2d, 0x2d, 0x0a, 0x90, 0xcf, 0x1a, 0x5a, 0x4c, 0x5d, 0xb0, 0x2d, 0x56,
            0xec, 0xc4, 0xc5, 0xbf, 0x34, 0x00, 0x72, 0x08, 0xd5, 0xb8, 0x87, 0x18, 0x58, 0x65,
        ];
        let mut out = [0u8; 42];
        hkdf_expand_sha256(&prk, &[&info], &mut out);
        assert_eq!(out, expected_okm);

        // Cross-check exporter subkey against ring::hkdf::Prk.
        let ctx = exporter_context(b"session-123", &[0xaa; 32], &[0xbb; 32]);
        let mut ours = [0u8; 32];
        derive_exporter_subkey(&prk, MEDIA_EXPORTER_LABEL, &ctx, &mut ours);

        struct Len32;
        impl ring::hkdf::KeyType for Len32 {
            fn len(&self) -> usize {
                32
            }
        }
        let ring_prk = ring::hkdf::Prk::new_less_safe(ring::hkdf::HKDF_SHA256, &prk);
        let mut theirs = [0u8; 32];
        ring_prk
            .expand(&[MEDIA_EXPORTER_LABEL, &ctx], Len32)
            .unwrap()
            .fill(&mut theirs)
            .unwrap();
        assert_eq!(ours, theirs);
    }

    #[test]
    fn auth_signed_message_binds_channel_and_nonce() {
        let m = auth_signed_message(&[1u8; 32], &[2u8; 32]);
        assert!(m.starts_with(AUTH_SIG_CONTEXT));
        assert_eq!(m.len(), AUTH_SIG_CONTEXT.len() + 64);
        assert_ne!(m, auth_signed_message(&[9u8; 32], &[2u8; 32]));
        assert_ne!(m, auth_signed_message(&[1u8; 32], &[9u8; 32]));
    }

    proptest! {
        #[test]
        fn spake2_session_secrets_match_for_equal_inputs_and_differ_on_mismatch(
            pin_a in "[0-9]{4,8}",
            pin_b in "[0-9]{4,8}",
            cfp_a in any::<[u8; 32]>(),
            hfp_a in any::<[u8; 32]>(),
            hfp_b in any::<[u8; 32]>(),
        ) {
            let (client, ma) = ClientPairing::begin(&pin_a, &cfp_a, &hfp_a).unwrap();
            let (host_ok, mb_ok) = start(false, &pin_a, &cfp_a, &hfp_a);
            let (hc_ok, hs_ok) = host_ok.finish_with_session_secret(&ma).unwrap();
            let (proof, cs_ok) = client.finish_with_session_secret(&mb_ok, &hc_ok.host).unwrap();
            prop_assert!(verify_confirmation(&hc_ok.client, &proof));
            prop_assert_eq!(*hs_ok, *cs_ok);

            if pin_a != pin_b {
                let (client_bad, ma_bad) = ClientPairing::begin(&pin_b, &cfp_a, &hfp_a).unwrap();
                let (host_good, mb_good) = start(false, &pin_a, &cfp_a, &hfp_a);
                let hc = host_good.finish(&ma_bad).unwrap();
                prop_assert!(client_bad.finish(&mb_good, &hc.host).is_err());
            }
            if hfp_a != hfp_b {
                let (client_mitm, ma_mitm) = ClientPairing::begin(&pin_a, &cfp_a, &hfp_b).unwrap();
                let (host_good, mb_good) = start(false, &pin_a, &cfp_a, &hfp_a);
                let hc = host_good.finish(&ma_mitm).unwrap();
                prop_assert!(client_mitm.finish(&mb_good, &hc.host).is_err());
            }
        }
    }
}
