package store;

import exception.PartyNotFoundException;
import exception.StalePlaybackVersionException;
import model.PlaybackState;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/** Version check and write happen inside one {@code computeIfPresent}, so two commands on one version never both win. */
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
            if (current.version() != expectedVersion) {
                throw new StalePlaybackVersionException(partyId, expectedVersion, current.version());
            }
            return Objects.requireNonNull(change.apply(current), "change returned null");
        });
        if (updated == null) {
            throw new PartyNotFoundException(partyId);
        }
        return updated;
    }
}
