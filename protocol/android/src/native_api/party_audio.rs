//! Couch Party Audio native API operations for Java (`NativeApiClient.partyAudio` and
//! `writePartyAudio`): `audio.party` reads the live party mix snapshot (`GET /audio/party`) and
//! `audio.party.write` writes own-mix, per-guest slot, or owner-only host speaker output changes
//! (`POST /audio/party`). [`super::request`] tries these before [`super::execute`].

use super::{argument_error, ok};
use nightjar_core::http::native_api::party_audio::{PartyAudioState, PartyAudioWrite};
use nightjar_core::http::{Error, HostClient};

/// The calls of `HostClient` Party Audio makes, so dispatch is testable without a host.
pub trait PartyAudioHost {
    fn party_audio(&self) -> Result<PartyAudioState, Error>;
    fn write_party_audio(&self, write: &PartyAudioWrite) -> Result<PartyAudioState, Error>;
}

impl PartyAudioHost for HostClient {
    fn party_audio(&self) -> Result<PartyAudioState, Error> {
        HostClient::party_audio(self)
    }

    fn write_party_audio(&self, write: &PartyAudioWrite) -> Result<PartyAudioState, Error> {
        HostClient::write_party_audio(self, write)
    }
}

/// The envelope for a Party Audio operation, or `None` for any other.
pub fn execute(host: &dyn PartyAudioHost, op: &str, argument: &str) -> Option<String> {
    Some(match op {
        "audio.party" => ok(host.party_audio()),
        "audio.party.write" => match serde_json::from_str::<PartyAudioWrite>(argument) {
            Ok(write)
                if write.own_mix.is_none()
                    && write.slot_updates.is_empty()
                    && write.host_output_mode.is_none() =>
            {
                argument_error("party audio write: include at least one field".to_owned())
            }
            Ok(write) => ok(host.write_party_audio(&write)),
            Err(e) => argument_error(format!("party audio write: {e}")),
        },
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use nightjar_core::http::native_api::error::{ApiError, ErrorCode};
    use std::sync::Mutex;

    const SNAPSHOT: &str = include_str!("../../../native-api/tests/fixtures/party_audio.json");

    #[derive(Default)]
    struct Fake {
        calls: Mutex<Vec<String>>,
        refuse: bool,
    }

    impl PartyAudioHost for Fake {
        fn party_audio(&self) -> Result<PartyAudioState, Error> {
            self.calls.lock().unwrap().push("read".into());
            Ok(serde_json::from_str(SNAPSHOT).unwrap())
        }

        fn write_party_audio(&self, write: &PartyAudioWrite) -> Result<PartyAudioState, Error> {
            self.calls
                .lock()
                .unwrap()
                .push(serde_json::to_string(write).unwrap());
            if self.refuse {
                return Err(Error::Api {
                    status: ErrorCode::NotSessionOwner.status(),
                    error: Box::new(ApiError::new(
                        ErrorCode::NotSessionOwner,
                        "Only the host device can switch PC speaker output.",
                    )),
                });
            }
            Ok(serde_json::from_str(SNAPSHOT).unwrap())
        }
    }

    fn parse(envelope: Option<String>) -> serde_json::Value {
        serde_json::from_str(&envelope.expect("a Party Audio operation")).unwrap()
    }

    #[test]
    fn reads_and_writes_party_audio_and_rejects_bad_payloads() {
        let fake = Fake::default();
        let read = parse(execute(&fake, "audio.party", ""));
        assert_eq!(read["ok"]["active"], true);
        assert_eq!(read["ok"]["caller_is_owner"], true);
        assert_eq!(read["ok"]["slots"].as_array().unwrap().len(), 2);

        let write = r#"{"own_mix":{"game_volume_pct":85,"ducking":"subtle"}}"#;
        let written = parse(execute(&fake, "audio.party.write", write));
        assert_eq!(written["ok"]["revision"], 12);

        for bad in ["", "{}", r#"{"unknown":true}"#] {
            let reply = parse(execute(&fake, "audio.party.write", bad));
            assert_eq!(reply["error"]["kind"], "invalid_argument", "{bad}");
        }
        assert_eq!(fake.calls.lock().unwrap().len(), 2);

        let refused = Fake {
            refuse: true,
            ..Fake::default()
        };
        let reply = parse(execute(
            &refused,
            "audio.party.write",
            r#"{"host_output_mode":"couch_mirror"}"#,
        ));
        assert_eq!(reply["error"]["code"], "not_session_owner");
        assert_eq!(reply["error"]["http_status"], 409);
        assert!(execute(&fake, "audio", "").is_none());
    }
}
