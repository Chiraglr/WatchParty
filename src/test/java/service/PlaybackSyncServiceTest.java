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
import java.util.List;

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
    void versionIncreasesByOnePerSuccessfulCommandUnderContention() throws Exception {
        WatchParty party = vodParty();
        int threads = 8;
        int attemptsPerThread = 200;

        List<Integer> successes = ConcurrencyTestUtil.runConcurrently(threads, i -> {
            int ok = 0;
            for (int a = 0; a < attemptsPerThread; a++) {
                long seen = playback.current(party.partyId()).version();
                try {
                    playback.control(party.partyId(), "host", a % 2 == 0 ? PLAY : PAUSE, null, seen);
                    ok++;
                } catch (StalePlaybackVersionException e) {
                    // lost the race for this version; retry with a fresh read
                }
            }
            return ok;
        });

        long total = successes.stream().mapToLong(Integer::longValue).sum();
        assertThat(total).isPositive();
        assertThat(playback.current(party.partyId()).version()).isEqualTo(total);
    }
}
