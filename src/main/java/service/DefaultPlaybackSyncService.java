package service;

import exception.ContentNotFoundException;
import exception.NotAParticipantException;
import exception.NotHostException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import exception.UnsupportedPlaybackCommandException;
import model.ContentType;
import model.PartyStatus;
import model.PartySnapshot;
import model.PlaybackCommand;
import model.PlaybackState;
import model.SyncAction;
import model.SyncAdvice;
import model.WatchParty;
import observability.WatchPartyMetrics;
import store.ContentCatalog;
import store.PartyStore;
import store.PlaybackStateStore;

import java.time.Clock;
import java.util.Objects;

public class DefaultPlaybackSyncService implements PlaybackSyncService {
    private final PartyStore partyStore;
    private final PlaybackStateStore playbackStore;
    private final ContentCatalog catalog;
    private final WatchPartyConfig config;
    private final WatchPartyMetrics metrics;
    private final Clock clock;

    public DefaultPlaybackSyncService(PartyStore partyStore, PlaybackStateStore playbackStore,
                                      ContentCatalog catalog, WatchPartyConfig config, WatchPartyMetrics metrics,
                                      Clock clock) {
        this.partyStore = Objects.requireNonNull(partyStore, "partyStore");
        this.playbackStore = Objects.requireNonNull(playbackStore, "playbackStore");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.config = Objects.requireNonNull(config, "config");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public PlaybackState current(String partyId) {
        Validation.requireNonBlank(partyId, "partyId");
        return playbackStore.find(partyId).orElseThrow(() -> new PartyNotFoundException(partyId));
    }

    @Override
    public PlaybackState control(String partyId, String userId, PlaybackCommand command, Long positionMs,
                                 long expectedVersion) {
        Validation.requireNonBlank(partyId, "partyId");
        Validation.requireNonBlank(userId, "userId");
        Objects.requireNonNull(command, "command");
        if (command == PlaybackCommand.SEEK && positionMs == null) {
            throw new IllegalArgumentException("SEEK requires positionMs");
        }

        // Lock-free read of the party. A host handoff racing this check may let the old host issue one more
        // command; accepted per "availability over consistency" (see README limitations).
        WatchParty party = partyStore.find(partyId).map(PartySnapshot::party)
                .orElseThrow(() -> new PartyNotFoundException(partyId));
        if (party.status() == PartyStatus.ENDED) {
            throw new PartyEndedException(partyId);
        }
        if (!party.hostUserId().equals(userId)) {
            throw new NotHostException(partyId, userId);
        }
        ContentType type = catalog.find(party.contentId())
                .orElseThrow(() -> new ContentNotFoundException(party.contentId())).type();
        if (type == ContentType.LIVE && command != PlaybackCommand.PLAY) {
            throw new UnsupportedPlaybackCommandException(command, "live content follows the live stream");
        }

        return playbackStore.update(partyId, expectedVersion, current -> switch (command) {
            case PLAY -> current.play(clock.instant());
            case PAUSE -> current.pause(clock.instant());
            case SEEK -> current.seek(positionMs, clock.instant());
        });
    }

    @Override
    public SyncAdvice heartbeat(String partyId, String userId, String deviceId, long positionMs) {
        Validation.requireNonBlank(partyId, "partyId");
        Validation.requireNonBlank(userId, "userId");
        Validation.requireNonBlank(deviceId, "deviceId");
        if (positionMs < 0) {
            throw new IllegalArgumentException("positionMs must be >= 0");
        }

        // Read-only and lock-free: heartbeats are the hottest path and never contend with joins or commands.
        PartySnapshot snapshot = partyStore.find(partyId).orElseThrow(() -> new PartyNotFoundException(partyId));
        if (snapshot.party().status() == PartyStatus.ENDED) {
            throw new PartyEndedException(partyId);
        }
        boolean member = snapshot.participants().stream()
                .anyMatch(p -> p.userId().equals(userId) && p.deviceId().equals(deviceId));
        if (!member) {
            throw new NotAParticipantException(partyId, userId, deviceId);
        }

        PlaybackState state = current(partyId);
        long expected = state.positionAt(clock.instant());
        long drift = positionMs - expected;
        SyncAction action = Math.abs(drift) > config.driftThresholdMs() ? SyncAction.SEEK : SyncAction.IN_SYNC;

        metrics.recordHeartbeat();
        if (action == SyncAction.SEEK) {
            metrics.recordDriftCorrection();
        }
        return new SyncAdvice(expected, drift, action, state.version());
    }
}
