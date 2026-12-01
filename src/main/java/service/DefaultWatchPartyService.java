package service;

import exception.ContentNotFoundException;
import exception.PartyNotFoundException;
import model.CreatedParty;
import model.PartySnapshot;
import model.PartyStatus;
import model.WatchParty;
import store.ContentCatalog;
import store.PartyStore;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class DefaultWatchPartyService implements WatchPartyService {
    private final ContentCatalog catalog;
    private final PartyStore partyStore;
    private final WatchPartyConfig config;
    private final Clock clock;

    public DefaultWatchPartyService(ContentCatalog catalog, PartyStore partyStore, WatchPartyConfig config, Clock clock) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.partyStore = Objects.requireNonNull(partyStore, "partyStore");
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public CreatedParty create(String userId, String contentId) {
        requireNonBlank(userId, "userId");
        requireNonBlank(contentId, "contentId");
        catalog.find(contentId).orElseThrow(() -> new ContentNotFoundException(contentId));

        String partyId = UUID.randomUUID().toString();
        WatchParty party;
        do {
            // Invite code is independent of the party id, so the shared link never exposes internal ids.
            party = new WatchParty(partyId, newInviteCode(), contentId, userId, clock.instant(), PartyStatus.ONGOING);
        } while (!partyStore.create(new PartySnapshot(party, List.of())));

        return new CreatedParty(party, config.linkBaseUrl() + "/join/" + party.inviteCode());
    }

    @Override
    public WatchParty get(String partyId) {
        requireNonBlank(partyId, "partyId");
        return partyStore.find(partyId)
                .map(PartySnapshot::party)
                .orElseThrow(() -> new PartyNotFoundException(partyId));
    }

    private static String newInviteCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static void requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
