package model;

import java.util.Objects;

/** Result of creating a party: the party and the invite link to share. */
public record CreatedParty(WatchParty party, String inviteLink) {
    public CreatedParty {
        Objects.requireNonNull(party, "party");
        Objects.requireNonNull(inviteLink, "inviteLink");
    }
}
