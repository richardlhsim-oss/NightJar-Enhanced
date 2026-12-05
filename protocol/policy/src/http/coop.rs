//! Nucleus Co-op sessions (native `GET /coop` and `POST /coop/join`), offered while the host
//! lists the `coop` feature: [`Feature::Coop`](super::Feature::Coop).
//!
//! Joining seats the device and holds its slot for two minutes; the stream itself is the normal
//! launch of the session's `app_id`, whose refusals (Nucleus Co-op missing, no handler, busy)
//! come back from the launch as they do for any app.

use super::Error;
pub use super::native_api::coop::{
    Coop, End as CoopEnd, EndReason as CoopEndReason, Game as CoopGame, JoinRequest,
    Joined as CoopJoined, Phase as CoopPhase, Player as CoopPlayer, Session as CoopSession,
};
use super::native_api::error::ErrorCode;

/// Why a co-op call failed, for the words the UI shows. Each keeps the host's message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CoopProblem {
    /// 403 `permission_required`: Join co-op is off for this device on the host.
    Permission(String),
    /// 409 `coop_refused`: full, ended, private, or this device was removed.
    Refused(String),
    /// 409 `no_session`: the session is gone.
    Gone(String),
    /// 503: the host cannot run co-op now (Nucleus Co-op missing, not the service, mode).
    Unavailable(String),
    /// 409 `session_busy`: another session holds Nucleus Co-op.
    Busy(String),
    /// Anything else, as the error reads.
    Other(String),
}

impl CoopProblem {
    pub fn of(error: &Error) -> Self {
        let message = error.to_string();
        let code = error.api_error().map(|api| api.code);
        match (error.http_status(), code) {
            (_, Some(ErrorCode::PermissionRequired)) | (Some(403), _) => Self::Permission(message),
            (_, Some(ErrorCode::NoSession)) => Self::Gone(message),
            (_, Some(ErrorCode::SessionBusy)) => Self::Busy(message),
            (_, Some(ErrorCode::TemporarilyUnavailable)) | (Some(503), _) => {
                Self::Unavailable(message)
            }
            (_, Some(ErrorCode::CoopRefused)) | (Some(409), _) => Self::Refused(message),
            _ => Self::Other(message),
        }
    }

    pub fn message(&self) -> &str {
        match self {
            Self::Permission(m)
            | Self::Refused(m)
            | Self::Gone(m)
            | Self::Unavailable(m)
            | Self::Busy(m)
            | Self::Other(m) => m,
        }
    }

    pub fn kind(&self) -> &'static str {
        match self {
            Self::Permission(_) => "permission",
            Self::Refused(_) => "refused",
            Self::Gone(_) => "gone",
            Self::Unavailable(_) => "unavailable",
            Self::Busy(_) => "busy",
            Self::Other(_) => "other",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::http::native_api::error::ApiError;

    const LISTING: &str = r#"{"available":true,"reason":null,
        "games":[{"app_id":7,"title":"Portal 2 (Co-op)","game":"g","max_players":2}],
        "sessions":[{"id":3,"app_id":7,"title":"Portal 2","game":"g","phase":"paused",
          "end":{"reason":"melted","detail":null},
          "players":[{"slot":0,"name":"Fold7","you":true,"away":false,"extra":1},
                     {"slot":1,"name":null,"you":false,"away":false}],
          "free_slots":1,"joinable":true,"refusal":null,"newer":true}]}"#;

    #[test]
    fn a_listing_reads_back_and_tolerates_newer_values() {
        let coop: Coop = serde_json::from_str(LISTING).unwrap();
        assert_eq!(coop.games[0].app_id, 7);
        let session = &coop.sessions[0];
        assert_eq!(session.phase, CoopPhase::Unknown);
        assert_eq!(session.end.as_ref().unwrap().reason, CoopEndReason::Unknown);
        assert!(session.seated() && session.joinable);
        assert_eq!(session.players[1].name, None);
        // An unavailable host may leave the lists out.
        let off: Coop = serde_json::from_str(
            r#"{"available":false,"reason":"The co-op helper is not set up"}"#,
        )
        .unwrap();
        assert!(off.sessions.is_empty() && off.games.is_empty());
        assert_eq!(
            off.reason.as_deref(),
            Some("The co-op helper is not set up")
        );
    }

    #[test]
    fn the_join_body_is_the_session_alone() {
        assert_eq!(
            serde_json::to_string(&JoinRequest { session: 3 }).unwrap(),
            r#"{"session":3}"#
        );
        let joined: CoopJoined =
            serde_json::from_str(r#"{"session":3,"slot":1,"app_id":7}"#).unwrap();
        assert_eq!((joined.slot, joined.app_id), (1, 7));
    }

    fn api(status: u16, code: ErrorCode, message: &str) -> Error {
        Error::Api {
            status,
            error: Box::new(ApiError::new(code, message)),
        }
    }

    #[test]
    fn every_refusal_keeps_the_hosts_words() {
        let permission = "Turn on “Can join co-op games” for this device in the Rubylight console.";
        assert_eq!(
            CoopProblem::of(&api(403, ErrorCode::PermissionRequired, permission)),
            CoopProblem::Permission(permission.into())
        );
        assert_eq!(
            CoopProblem::of(&api(409, ErrorCode::NoSession, "No such session")),
            CoopProblem::Gone("No such session".into())
        );
        assert_eq!(
            CoopProblem::of(&api(409, ErrorCode::Unknown, "The session is full")),
            CoopProblem::Refused("The session is full".into())
        );
        assert_eq!(
            CoopProblem::of(&api(
                409,
                ErrorCode::SessionBusy,
                "The co-op helper runs another game"
            )),
            CoopProblem::Busy("The co-op helper runs another game".into())
        );
        let missing = "The co-op helper could not be set up: the download has another SHA-256";
        assert_eq!(
            CoopProblem::of(&api(503, ErrorCode::TemporarilyUnavailable, missing)).message(),
            missing
        );
        assert!(matches!(
            CoopProblem::of(&Error::Status {
                code: 503,
                message: "Service Unavailable".into()
            }),
            CoopProblem::Unavailable(_)
        ));
        assert!(matches!(
            CoopProblem::of(&Error::Cancelled),
            CoopProblem::Other(_)
        ));
    }
}
