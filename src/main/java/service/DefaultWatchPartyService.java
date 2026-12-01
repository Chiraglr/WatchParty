package service;

import exception.ContentNotFoundException;
import exception.DeviceLimitExceededException;
import exception.NotAParticipantException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import model.CreatedParty;
import model.Participant;
import model.PartySnapshot;
import model.PartyStatus;
import model.WatchParty;
import store.ContentCatalog;
import store.PartyStore;

import java.time.Clock;
import java.util.ArrayList;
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

    @Override
    public WatchParty join(String inviteCode, String userId, String deviceId) {
        requireNonBlank(inviteCode, "inviteCode");
        requireNonBlank(userId, "userId");
        requireNonBlank(deviceId, "deviceId");
        String partyId = partyStore.partyIdForInviteCode(inviteCode)
                .orElseThrow(() -> new PartyNotFoundException(inviteCode));

        // All checks and the write happen inside one atomic per-party update: no check-then-act race.
        return partyStore.update(partyId, current -> {
            if (current.party().status() == PartyStatus.ENDED) {
                throw new PartyEndedException(partyId);
            }
            List<Participant> participants = current.participants();
            if (indexOf(participants, userId, deviceId) >= 0) {
                return current;
            }
            long userDevices = participants.stream().filter(p -> p.userId().equals(userId)).count();
            if (userDevices >= config.maxDevicesPerUser()) {
                throw new DeviceLimitExceededException(userId, config.maxDevicesPerUser());
            }
            List<Participant> updated = new ArrayList<>(participants);
            updated.add(new Participant(userId, deviceId, clock.instant()));
            return new PartySnapshot(current.party(), updated);
        }).party();
    }

    @Override
    public WatchParty leave(String partyId, String userId, String deviceId) {
        requireNonBlank(partyId, "partyId");
        requireNonBlank(userId, "userId");
        requireNonBlank(deviceId, "deviceId");

        return partyStore.update(partyId, current -> {
            int index = indexOf(current.participants(), userId, deviceId);
            if (index < 0) {
                throw new NotAParticipantException(partyId, userId, deviceId);
            }
            List<Participant> remaining = new ArrayList<>(current.participants());
            remaining.remove(index);

            WatchParty party = current.party();
            if (remaining.isEmpty()) {
                party = party.withStatus(PartyStatus.ENDED);
            } else if (party.hostUserId().equals(userId)
                    && remaining.stream().noneMatch(p -> p.userId().equals(userId))) {
                // List is in join order, so the first entry is the earliest-joined remaining participant.
                party = party.withHost(remaining.get(0).userId());
            }
            return new PartySnapshot(party, remaining);
        }).party();
    }

    @Override
    public List<Participant> participants(String partyId) {
        requireNonBlank(partyId, "partyId");
        return partyStore.find(partyId)
                .map(PartySnapshot::participants)
                .orElseThrow(() -> new PartyNotFoundException(partyId));
    }

    private static int indexOf(List<Participant> participants, String userId, String deviceId) {
        for (int i = 0; i < participants.size(); i++) {
            Participant p = participants.get(i);
            if (p.userId().equals(userId) && p.deviceId().equals(deviceId)) {
                return i;
            }
        }
        return -1;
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
