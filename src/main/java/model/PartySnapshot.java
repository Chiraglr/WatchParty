package model;

import java.util.List;
import java.util.Objects;

/**
 * Immutable unit of party state: the party plus its participants (in join order).
 * Stores replace a snapshot atomically, so readers never see a half-applied change.
 */
public record PartySnapshot(WatchParty party, List<Participant> participants) {
    public PartySnapshot {
        Objects.requireNonNull(party, "party");
        participants = List.copyOf(participants);
    }
}
