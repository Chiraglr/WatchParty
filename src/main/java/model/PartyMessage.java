package model;

import java.time.Instant;
import java.util.Objects;

/** A chat message or emoji reaction. {@code seq} is gapless per party and defines the order everyone sees. */
public record PartyMessage(long seq, String partyId, String userId, MessageType type, String body, Instant sentAt) {
    public PartyMessage {
        if (seq < 1) throw new IllegalArgumentException("seq must be >= 1");
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(sentAt, "sentAt");
    }
}
