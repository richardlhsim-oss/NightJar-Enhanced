//! Session guest DTOs (implemented in `nightjar_policy::http`).

pub use nightjar_policy::http::{
    guest_ended, join_refused, GuestAction, GuestRequest, InviteCreate, InviteCreated,
    SessionGuest, SessionGuests, FEATURE_GUEST_INVITES, FEATURE_SESSION_GUESTS, GUESTS_POLL_MS,
    GUEST_CONTROLLER, GUEST_KEYBOARD_MOUSE, GUEST_PERMISSIONS, GUEST_VIEW, INVITED_JOINS_ONLY,
};
