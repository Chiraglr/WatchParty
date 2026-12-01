package store;

import model.PartySnapshot;

import java.util.Optional;
import java.util.function.UnaryOperator;

/** Parties and their participants. Production: Postgres. */
public interface PartyStore {
    /**
     * Inserts a new party. Returns false (and stores nothing) if its invite code is already taken,
     * so the caller can retry with a fresh code.
     */
    boolean create(PartySnapshot snapshot);

    Optional<PartySnapshot> find(String partyId);

    Optional<String> partyIdForInviteCode(String inviteCode);

    /**
     * Atomically replaces the party's snapshot with {@code change.apply(current)} and returns the new snapshot.
     * Updates to the same party are serialised; other parties are unaffected. If {@code change} throws,
     * nothing is changed and the exception propagates.
     *
     * @throws exception.PartyNotFoundException if the party does not exist
     */
    PartySnapshot update(String partyId, UnaryOperator<PartySnapshot> change);
}
