/**
 * Pairing states shared across host polling, UI flows, and tests.
 */
package com.limelight.nvstream.http;

public final class PairingManager {
    private PairingManager() {
    }

    public enum PairState {
        NOT_PAIRED,
        PAIRED,
        PIN_WRONG,
        FAILED,
        ALREADY_IN_PROGRESS,
        CERT_MISMATCH,
        SERVER_UNVERIFIED
    }
}
