package model;

import java.time.Instant;
import java.util.Objects;

public record WatchParty(String partyId, String inviteCode, String contentId, String hostUserId,
                         Instant createdAt, PartyStatus status) {
    public WatchParty {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(inviteCode, "inviteCode");
        Objects.requireNonNull(contentId, "contentId");
        Objects.requireNonNull(hostUserId, "hostUserId");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(status, "status");
    }

    public WatchParty withHost(String newHostUserId) {
        return new WatchParty(partyId, inviteCode, contentId, newHostUserId, createdAt, status);
    }

    public WatchParty withStatus(PartyStatus newStatus) {
        return new WatchParty(partyId, inviteCode, contentId, hostUserId, createdAt, newStatus);
    }
}
