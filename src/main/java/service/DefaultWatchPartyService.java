package service;

import exception.ContentNotFoundException;
import exception.DeviceLimitExceededException;
import exception.NotAParticipantException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import exception.WatchPartyException;
import model.Content;
import model.ContentType;
import model.CreatedParty;
import model.JoinResult;
import model.Participant;
import model.PartySnapshot;
import model.PartyStatus;
import model.PlaybackState;
import model.WatchParty;
import observability.WatchPartyMetrics;
import store.ContentCatalog;
import store.PartyStore;
import store.PlaybackStateStore;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class DefaultWatchPartyService implements WatchPartyService {
    private final ContentCatalog catalog;
    private final PartyStore partyStore;
    private final PlaybackStateStore playbackStore;
    private final WatchPartyConfig config;
    private final WatchPartyMetrics metrics;
    private final Clock clock;

    public DefaultWatchPartyService(ContentCatalog catalog, PartyStore partyStore, PlaybackStateStore playbackStore,
                                    WatchPartyConfig config, WatchPartyMetrics metrics, Clock clock) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.partyStore = Objects.requireNonNull(partyStore, "partyStore");
        this.playbackStore = Objects.requireNonNull(playbackStore, "playbackStore");
        this.config = Objects.requireNonNull(config, "config");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public CreatedParty create(String userId, String contentId) {
        Validation.requireNonBlank(userId, "userId");
        Validation.requireNonBlank(contentId, "contentId");
        Content content = catalog.find(contentId).orElseThrow(() -> new ContentNotFoundException(contentId));

        String partyId = UUID.randomUUID().toString();
        // Playback first, so anyone who can see the party can also read its playback.
        playbackStore.create(partyId, content.type() == ContentType.LIVE
                ? PlaybackState.liveStart(content.liveStartedAt())
                : PlaybackState.vodStart(content.durationMs(), clock.instant()));
        WatchParty party;
        do {
            // Invite code is independent of the party id, so the shared link never exposes internal ids.
            party = new WatchParty(partyId, newInviteCode(), contentId, userId, clock.instant(), PartyStatus.ONGOING);
        } while (!partyStore.create(new PartySnapshot(party, List.of())));
        metrics.recordPartyCreated();

        return new CreatedParty(party, config.linkBaseUrl() + "/join/" + party.inviteCode());
    }

    @Override
    public WatchParty get(String partyId) {
        Validation.requireNonBlank(partyId, "partyId");
        return partyStore.find(partyId)
                .map(PartySnapshot::party)
                .orElseThrow(() -> new PartyNotFoundException(partyId));
    }

    @Override
    public JoinResult join(String inviteCode, String userId, String deviceId) {
        Validation.requireNonBlank(inviteCode, "inviteCode");
        Validation.requireNonBlank(userId, "userId");
        Validation.requireNonBlank(deviceId, "deviceId");
        try {
            JoinResult result = doJoin(inviteCode, userId, deviceId);
            metrics.recordJoinAccepted();
            return result;
        } catch (WatchPartyException e) {
            metrics.recordJoinRejected();
            throw e;
        }
    }

    private JoinResult doJoin(String inviteCode, String userId, String deviceId) {
        String partyId = partyStore.partyIdForInviteCode(inviteCode)
                .orElseThrow(() -> new PartyNotFoundException(inviteCode));

        // All checks and the write happen inside one atomic per-party update: no check-then-act race.
        // computeIfPresent runs the function exactly once, so the flag tells us whether a device was added;
        // metrics are recorded after the update, outside the per-party lock.
        boolean[] added = {false};
        WatchParty party = partyStore.update(partyId, current -> {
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
            added[0] = true;
            return new PartySnapshot(current.party(), updated);
        }).party();
        if (added[0]) {
            metrics.recordParticipantAdded();
        }

        // Late joiners start at the party's current position.
        PlaybackState playback = playbackStore.find(partyId).orElseThrow(() -> new PartyNotFoundException(partyId));
        return new JoinResult(party, playback, playback.positionAt(clock.instant()));
    }

    @Override
    public WatchParty leave(String partyId, String userId, String deviceId) {
        Validation.requireNonBlank(partyId, "partyId");
        Validation.requireNonBlank(userId, "userId");
        Validation.requireNonBlank(deviceId, "deviceId");

        WatchParty left = partyStore.update(partyId, current -> {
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
        metrics.recordParticipantRemoved();
        return left;
    }

    @Override
    public List<Participant> participants(String partyId) {
        Validation.requireNonBlank(partyId, "partyId");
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

}
