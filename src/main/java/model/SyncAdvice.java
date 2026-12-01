package model;

import java.util.Objects;

/**
 * Server's answer to a heartbeat. {@code driftMs = reported - expected} (positive: device is ahead).
 * On {@link SyncAction#SEEK} the device should jump to {@code expectedPositionMs}.
 */
public record SyncAdvice(long expectedPositionMs, long driftMs, SyncAction action, long version) {
    public SyncAdvice {
        Objects.requireNonNull(action, "action");
    }
}
