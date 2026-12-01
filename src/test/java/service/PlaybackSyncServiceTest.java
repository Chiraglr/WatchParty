package service;

import exception.NotHostException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import exception.StalePlaybackVersionException;
import exception.UnsupportedPlaybackCommandException;
import model.Content;
import model.JoinResult;
import model.PlaybackState;
import model.PlaybackStatus;
import model.WatchParty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import store.InMemoryContentCatalog;
import store.InMemoryPartyStore;
import store.InMemoryPlaybackStateStore;
import testutil.ConcurrencyTestUtil;
import testutil.MutableClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static model.PlaybackCommand.PAUSE;
import static model.PlaybackCommand.PLAY;
import static model.PlaybackCommand.SEEK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlaybackSyncServiceTest {
    private static final String MOVIE = "movie-1";
    private static final String MATCH = "match-1";
    private static final long MOVIE_MS = Duration.ofHours(2).toMillis();

    private MutableClock clock;
    private WatchPartyService parties;
    private PlaybackSyncService playback;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod(MOVIE, "A Movie", MOVIE_MS));
        catalog.add(Content.live(MATCH, "Final", clock.instant().minus(Duration.ofMinutes(30))));
        InMemoryPartyStore partyStore = new InMemoryPartyStore();
        InMemoryPlaybackStateStore playbackStore = new InMemoryPlaybackStateStore();
        parties = new DefaultWatchPartyService(catalog, partyStore, playbackStore, WatchPartyConfig.defaults(), clock);
        playback = new DefaultPlaybackSyncService(partyStore, playbackStore, catalog, clock);
    }

    private WatchParty vodParty() {
        WatchParty party = parties.create("host", MOVIE).party();
        parties.join(party.inviteCode(), "host", "tv");
        return party;
    }

    @Test
    void newVodPartyStartsPausedAtZero() {
        WatchParty party = vodParty();

        PlaybackState state = playback.current(party.partyId());
        assertThat(state.status()).isEqualTo(PlaybackStatus.PAUSED);
        assertThat(state.positionAt(clock.instant())).isZero();
    }

    @Test
    void hostPlayPauseSeekMovesPositionAndBumpsVersion() {
        WatchParty party = vodParty();
        String id = party.partyId();

        PlaybackState s = playback.control(id, "host", PLAY, null, 0);
        clock.advance(Duration.ofSeconds(10));
        s = playback.control(id, "host", PAUSE, null, s.version());
        assertThat(s.positionAt(clock.instant())).isEqualTo(10_000);

        s = playback.control(id, "host", SEEK, 60_000L, s.version());
        clock.advance(Duration.ofSeconds(5));

        assertThat(s.version()).isEqualTo(3);
        assertThat(playback.current(id)).isEqualTo(s);
        assertThat(s.positionAt(clock.instant())).isEqualTo(60_000);
    }

    @Test
    void lateJoinerStartsAtCurrentPosition() {
        WatchParty party = vodParty();
        playback.control(party.partyId(), "host", PLAY, null, 0);
        clock.advance(Duration.ofMinutes(12));

        JoinResult joined = parties.join(party.inviteCode(), "late", "phone");

        assertThat(joined.positionMs()).isEqualTo(Duration.ofMinutes(12).toMillis());
        assertThat(joined.playback().status()).isEqualTo(PlaybackStatus.PLAYING);
    }

    @Test
    void liveFollowsStreamAndRejectsPauseAndSeek() {
        WatchParty party = parties.create("host", MATCH).party();

        JoinResult joined = parties.join(party.inviteCode(), "fan", "phone");

        assertThat(joined.positionMs()).isEqualTo(Duration.ofMinutes(30).toMillis());
        assertThatThrownBy(() -> playback.control(party.partyId(), "host", PAUSE, null, 0))
                .isInstanceOf(UnsupportedPlaybackCommandException.class);
        assertThatThrownBy(() -> playback.control(party.partyId(), "host", SEEK, 0L, 0))
                .isInstanceOf(UnsupportedPlaybackCommandException.class);
        assertThat(playback.current(party.partyId()).version()).isZero();
    }

    @Test
    void rejectsCommandFromNonHost() {
        WatchParty party = vodParty();
        parties.join(party.inviteCode(), "guest", "phone");

        assertThatThrownBy(() -> playback.control(party.partyId(), "guest", PLAY, null, 0))
                .isInstanceOf(NotHostException.class);
    }

    @Test
    void newHostCanControlAfterHandoff() {
        WatchParty party = vodParty();
        parties.join(party.inviteCode(), "guest", "phone");
        parties.leave(party.partyId(), "host", "tv");

        assertThat(playback.control(party.partyId(), "guest", PLAY, null, 0).status())
                .isEqualTo(PlaybackStatus.PLAYING);
    }

    @Test
    void repeatedPlayOrPauseIsNoOpAndKeepsVersion() {
        WatchParty party = vodParty();
        String id = party.partyId();

        assertThat(playback.control(id, "host", PAUSE, null, 0).version()).isZero();
        PlaybackState playing = playback.control(id, "host", PLAY, null, 0);
        clock.advance(Duration.ofSeconds(3));

        assertThat(playback.control(id, "host", PLAY, null, playing.version())).isEqualTo(playing);
        assertThat(playback.current(id).version()).isEqualTo(1);
    }

    @Test
    void retriedCommandWithStaleVersionSucceedsWhenAlreadySatisfied() {
        WatchParty party = vodParty();
        playback.control(party.partyId(), "host", PLAY, null, 0);

        // Client retries PLAY with the version it originally saw: already playing, so it is an idempotent no-op.
        PlaybackState retried = playback.control(party.partyId(), "host", PLAY, null, 0);

        assertThat(retried.status()).isEqualTo(PlaybackStatus.PLAYING);
        assertThat(retried.version()).isEqualTo(1);
    }

    @Test
    void rejectsCommandBasedOnStaleVersion() {
        WatchParty party = vodParty();
        playback.control(party.partyId(), "host", PLAY, null, 0);

        assertThatThrownBy(() -> playback.control(party.partyId(), "host", PAUSE, null, 0))
                .isInstanceOf(StalePlaybackVersionException.class);
        assertThat(playback.current(party.partyId()).status()).isEqualTo(PlaybackStatus.PLAYING);
    }

    @Test
    void rejectsCommandOnEndedParty() {
        WatchParty party = vodParty();
        parties.leave(party.partyId(), "host", "tv");

        assertThatThrownBy(() -> playback.control(party.partyId(), "host", PLAY, null, 0))
                .isInstanceOf(PartyEndedException.class);
    }

    @Test
    void rejectsInvalidArguments() {
        WatchParty party = vodParty();

        assertThatThrownBy(() -> playback.control(party.partyId(), "host", SEEK, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> playback.control(party.partyId(), "host", SEEK, MOVIE_MS + 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> playback.control(party.partyId(), " ", PLAY, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> playback.current("no-such-party"))
                .isInstanceOf(PartyNotFoundException.class);
        assertThat(playback.current(party.partyId()).version()).isZero();
    }

    @Test
    void concurrentCommandsOnSameVersionHaveExactlyOneWinner() throws Exception {
        WatchParty party = vodParty();

        List<Boolean> won = ConcurrencyTestUtil.runConcurrently(16, i -> {
            try {
                playback.control(party.partyId(), "host", SEEK, i * 1_000L, 0);
                return true;
            } catch (StalePlaybackVersionException e) {
                return false;
            }
        });

        assertThat(won).filteredOn(w -> w).hasSize(1);
        int winner = won.indexOf(true);
        PlaybackState state = playback.current(party.partyId());
        assertThat(state.version()).isEqualTo(1);
        assertThat(state.positionAtAnchorMs()).isEqualTo(winner * 1_000L);
    }

    @Test
    void togglingUnderContentionYieldsOneStatePerVersionWithNoGaps() throws Exception {
        WatchParty party = vodParty();
        int threads = 8;
        int attemptsPerThread = 200;

        // Each thread behaves like a host client: read the state, toggle it, send the version it read.
        List<List<PlaybackState>> results = ConcurrencyTestUtil.runConcurrently(threads, i -> {
            List<PlaybackState> returned = new ArrayList<>();
            for (int a = 0; a < attemptsPerThread; a++) {
                PlaybackState seen = playback.current(party.partyId());
                var command = seen.status() == PlaybackStatus.PLAYING ? PAUSE : PLAY;
                try {
                    returned.add(playback.control(party.partyId(), "host", command, null, seen.version()));
                } catch (StalePlaybackVersionException e) {
                    // lost the race for this version; retry with a fresh read
                }
            }
            return returned;
        });

        // A no-op returns an existing state, so the same version may be returned more than once, but a version
        // must never map to two different states (that would be two winners), and versions must be gapless.
        Map<Long, Set<PlaybackState>> byVersion = results.stream().flatMap(List::stream)
                .collect(Collectors.groupingBy(PlaybackState::version, Collectors.toSet()));
        long finalVersion = playback.current(party.partyId()).version();
        assertThat(finalVersion).isPositive();
        assertThat(byVersion.values()).allSatisfy(states -> assertThat(states).hasSize(1));
        assertThat(byVersion.keySet())
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, finalVersion).boxed().toList());
    }
}
