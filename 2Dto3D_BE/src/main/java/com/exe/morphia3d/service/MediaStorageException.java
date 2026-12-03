package com.exe.morphia3d.service;

public class MediaStorageException extends RuntimeException {

    public enum Reason {
        PROVIDER_UNAVAILABLE,
        INVALID_PROVIDER_RESPONSE,
        IDENTITY_MISMATCH,
        UNSUPPORTED_IDENTITY,
        INPUT_TOO_LARGE,
        INPUT_STREAM_FAILURE
    }

    private final Reason reason;

    public MediaStorageException(Reason reason) {
        super(safeMessage(reason));
        this.reason = reason;
    }

    public MediaStorageException(Reason reason, Throwable cause) {
        super(safeMessage(reason), cause);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }

    private static String safeMessage(Reason reason) {
        if (reason == Reason.PROVIDER_UNAVAILABLE) {
            return "Media provider is temporarily unavailable";
        }
        if (reason == Reason.INVALID_PROVIDER_RESPONSE) {
            return "Media provider returned an invalid response";
        }
        if (reason == Reason.IDENTITY_MISMATCH) {
            return "Media provider response did not match the requested asset identity";
        }
        if (reason == Reason.UNSUPPORTED_IDENTITY) {
            return "Stored media identity is not valid for this provider operation";
        }
        if (reason == Reason.INPUT_TOO_LARGE) {
            return "Media input exceeds the configured upload size limit";
        }
        return "Media input could not be read";
    }
}
