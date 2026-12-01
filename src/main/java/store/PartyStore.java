package store;

import model.PartySnapshot;

import java.util.Optional;

/** Parties and their participants. Production: Postgres. */
public interface PartyStore {
    /**
     * Inserts a new party. Returns false (and stores nothing) if its invite code is already taken,
     * so the caller can retry with a fresh code.
     */
    boolean create(PartySnapshot snapshot);

    Optional<PartySnapshot> find(String partyId);

    Optional<String> partyIdForInviteCode(String inviteCode);
}
