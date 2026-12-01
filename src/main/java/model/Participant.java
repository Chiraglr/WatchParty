package model;

import java.time.Instant;
import java.util.Objects;

/** One device of one user in a party. */
public record Participant(String userId, String deviceId, Instant joinedAt) {
    public Participant {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(deviceId, "deviceId");
        Objects.requireNonNull(joinedAt, "joinedAt");
    }
}
