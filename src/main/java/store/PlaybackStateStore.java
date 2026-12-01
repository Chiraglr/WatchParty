package store;

import model.PlaybackState;

import java.util.Optional;
import java.util.function.UnaryOperator;

/** Playback anchor + version per party. Production: Redis (compare-and-set via Lua/WATCH). */
public interface PlaybackStateStore {
    void create(String partyId, PlaybackState initial);

    Optional<PlaybackState> find(String partyId);

    /**
     * Compare-and-set: applies {@code change} only if the current version equals {@code expectedVersion}.
     * If {@code change} returns the current state itself, the command is already satisfied: it succeeds as a
     * no-op regardless of version, so retries and double-taps are idempotent.
     * Atomic per party; if {@code change} throws, nothing is changed.
     *
     * @throws exception.PartyNotFoundException if the party has no playback state
     * @throws exception.StalePlaybackVersionException if the version does not match
     */
    PlaybackState update(String partyId, long expectedVersion, UnaryOperator<PlaybackState> change);
}
