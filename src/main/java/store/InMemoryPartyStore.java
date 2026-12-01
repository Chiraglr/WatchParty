package store;

import exception.PartyNotFoundException;
import model.PartySnapshot;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * One immutable {@link PartySnapshot} per party, replaced atomically. All writes to a party go through
 * {@code compute} on its entry, which acts as a per-party lock (no global lock). Reads are lock-free.
 */
public class InMemoryPartyStore implements PartyStore {
    private final ConcurrentHashMap<String, PartySnapshot> parties = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> partyIdByInviteCode = new ConcurrentHashMap<>();

    @Override
    public boolean create(PartySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String partyId = snapshot.party().partyId();
        if (parties.putIfAbsent(partyId, snapshot) != null) {
            throw new IllegalStateException("Duplicate party id: " + partyId);
        }
        // Publish the invite code only after the party exists, so a lookup by code never finds a missing party.
        if (partyIdByInviteCode.putIfAbsent(snapshot.party().inviteCode(), partyId) != null) {
            parties.remove(partyId);
            return false;
        }
        return true;
    }

    @Override
    public Optional<PartySnapshot> find(String partyId) {
        return Optional.ofNullable(parties.get(partyId));
    }

    @Override
    public Optional<String> partyIdForInviteCode(String inviteCode) {
        return Optional.ofNullable(partyIdByInviteCode.get(inviteCode));
    }

    @Override
    public PartySnapshot update(String partyId, UnaryOperator<PartySnapshot> change) {
        Objects.requireNonNull(change, "change");
        PartySnapshot updated = parties.computeIfPresent(partyId, (id, current) ->
                Objects.requireNonNull(change.apply(current), "change returned null"));
        if (updated == null) {
            throw new PartyNotFoundException(partyId);
        }
        return updated;
    }
}
