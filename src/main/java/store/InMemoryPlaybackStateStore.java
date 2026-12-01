package store;

import exception.PartyNotFoundException;
import exception.StalePlaybackVersionException;
import model.PlaybackState;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * No-op check, version check and write all happen inside one {@code computeIfPresent}, so two commands on one
 * version never both win. {@code change} must be a pure function: it runs before the version check.
 */
public class InMemoryPlaybackStateStore implements PlaybackStateStore {
    private final ConcurrentHashMap<String, PlaybackState> states = new ConcurrentHashMap<>();

    @Override
    public void create(String partyId, PlaybackState initial) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(initial, "initial");
        if (states.putIfAbsent(partyId, initial) != null) {
            throw new IllegalStateException("Playback already exists for party " + partyId);
        }
    }

    @Override
    public Optional<PlaybackState> find(String partyId) {
        return Optional.ofNullable(states.get(partyId));
    }

    @Override
    public PlaybackState update(String partyId, long expectedVersion, UnaryOperator<PlaybackState> change) {
        Objects.requireNonNull(change, "change");
        PlaybackState updated = states.computeIfPresent(partyId, (id, current) -> {
            PlaybackState next = Objects.requireNonNull(change.apply(current), "change returned null");
            if (next == current) {
                return current; // already satisfied: idempotent no-op, no version bump
            }
            if (current.version() != expectedVersion) {
                throw new StalePlaybackVersionException(partyId, expectedVersion, current.version());
            }
            return next;
        });
        if (updated == null) {
            throw new PartyNotFoundException(partyId);
        }
        return updated;
    }
}
