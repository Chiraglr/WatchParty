import exception.DeviceLimitExceededException;
import exception.PartyEndedException;
import model.Content;
import model.CreatedParty;
import model.JoinResult;
import model.PlaybackCommand;
import model.PlaybackState;
import model.SyncAdvice;
import model.WatchParty;
import observability.InMemoryWatchPartyMetrics;
import service.DefaultPartyChatService;
import service.DefaultPlaybackSyncService;
import service.DefaultWatchPartyService;
import service.PartyChatService;
import service.PlaybackSyncService;
import service.WatchPartyConfig;
import service.WatchPartyService;
import store.InMemoryContentCatalog;
import store.InMemoryMessageStore;
import store.InMemoryPartyStore;
import store.InMemoryPlaybackStateStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Demo driver: wires the services and walks through one watch party end to end. */
public class Main {
    public static void main(String[] args) {
        DemoClock clock = new DemoClock(Instant.now());
        WatchPartyConfig config = WatchPartyConfig.defaults();
        InMemoryWatchPartyMetrics metrics = new InMemoryWatchPartyMetrics();

        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod("movie-1", "The Movie", Duration.ofHours(2).toMillis()));
        InMemoryPartyStore partyStore = new InMemoryPartyStore();
        InMemoryPlaybackStateStore playbackStore = new InMemoryPlaybackStateStore();

        WatchPartyService parties =
                new DefaultWatchPartyService(catalog, partyStore, playbackStore, config, metrics, clock);
        PlaybackSyncService playback =
                new DefaultPlaybackSyncService(partyStore, playbackStore, catalog, config, metrics, clock);
        PartyChatService chat = new DefaultPartyChatService(partyStore,
                new InMemoryMessageStore(config.messageBufferSize()), metrics, clock);

        // 1. Alice creates a party and joins from her TV, then starts playback.
        CreatedParty created = parties.create("alice", "movie-1");
        WatchParty party = created.party();
        String id = party.partyId();
        System.out.println("Created party, invite link: " + created.inviteLink());
        parties.join(party.inviteCode(), "alice", "tv");
        PlaybackState state = playback.control(id, "alice", PlaybackCommand.PLAY, null, 0);
        System.out.println("Alice pressed play (version " + state.version() + ")");

        // 2. Ten minutes later Bob joins late and starts at the current position.
        clock.advance(Duration.ofMinutes(10));
        JoinResult bob = parties.join(party.inviteCode(), "bob", "phone");
        System.out.println("Bob joined late at " + seconds(bob.positionMs()));

        // 3. Alice pauses, then seeks to 30 minutes.
        state = playback.control(id, "alice", PlaybackCommand.PAUSE, null, state.version());
        state = playback.control(id, "alice", PlaybackCommand.SEEK, Duration.ofMinutes(30).toMillis(), state.version());
        System.out.println("Alice paused and seeked to " + seconds(state.positionAt(clock.instant()))
                + " (version " + state.version() + ")");
        state = playback.control(id, "alice", PlaybackCommand.PLAY, null, state.version());

        // 4. Heartbeats: Alice is in sync, Bob's phone has drifted 5s behind.
        clock.advance(Duration.ofSeconds(20));
        long expected = state.positionAt(clock.instant());
        SyncAdvice aliceAdvice = playback.heartbeat(id, "alice", "tv", expected + 500);
        SyncAdvice bobAdvice = playback.heartbeat(id, "bob", "phone", expected - 5_000);
        System.out.println("Heartbeat alice: " + aliceAdvice.action() + " (drift " + aliceAdvice.driftMs() + "ms)");
        System.out.println("Heartbeat bob:   " + bobAdvice.action() + " to " + seconds(bobAdvice.expectedPositionMs())
                + " (drift " + bobAdvice.driftMs() + "ms)");

        // 5. Chat and emoji, seen by everyone in the same order.
        chat.sendChat(id, "bob", "this scene!");
        chat.sendEmoji(id, "alice", "🔥");
        chat.messagesAfter(id, 0).forEach(m ->
                System.out.println("  #" + m.seq() + " " + m.userId() + " [" + m.type() + "] " + m.body()));

        // 6. Device limit: Bob joins from 2 more devices; a 4th is rejected.
        parties.join(party.inviteCode(), "bob", "laptop");
        parties.join(party.inviteCode(), "bob", "tablet");
        try {
            parties.join(party.inviteCode(), "bob", "tv");
        } catch (DeviceLimitExceededException e) {
            System.out.println("Rejected: " + e.getMessage());
        }

        // 7. Alice leaves: host passes to Bob. When everyone leaves, the party ends.
        WatchParty afterAlice = parties.leave(id, "alice", "tv");
        System.out.println("Alice left, new host: " + afterAlice.hostUserId());
        for (String device : new String[]{"phone", "laptop", "tablet"}) {
            afterAlice = parties.leave(id, "bob", device);
        }
        System.out.println("Everyone left, party status: " + afterAlice.status());
        try {
            parties.join(party.inviteCode(), "carol", "phone");
        } catch (PartyEndedException e) {
            System.out.println("Rejected: " + e.getMessage());
        }

        System.out.println("Metrics: " + metrics);
    }

    private static String seconds(long ms) {
        return Duration.ofMillis(ms).toSeconds() + "s";
    }

    /** Clock the demo can move forward, so the scenario runs instantly instead of sleeping. */
    private static final class DemoClock extends Clock {
        private Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
