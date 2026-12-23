package dev.romulus_lanceues.ai;

import java.util.Objects;

public final class ChatServiceException extends RuntimeException {
    public enum Kind {
        RATE_LIMITED, TIMEOUT, PROVIDER_FAILURE
    }

    private final Kind kind;

    public ChatServiceException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = Objects.requireNonNull(kind, "kind must not be null");
    }

    public Kind getKind() {
        return kind;
    }
}
