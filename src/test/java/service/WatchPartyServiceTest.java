package service;

import exception.ContentNotFoundException;
import exception.DeviceLimitExceededException;
import exception.NotAParticipantException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import model.Content;
import model.CreatedParty;
import model.Participant;
import model.PartyStatus;
import model.WatchParty;
import observability.InMemoryWatchPartyMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import store.InMemoryContentCatalog;
import store.InMemoryPartyStore;
import store.InMemoryPlaybackStateStore;
import testutil.ConcurrencyTestUtil;
import testutil.MutableClock;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WatchPartyServiceTest {
    private static final String MOVIE = "movie-1";

    private MutableClock clock;
    private InMemoryWatchPartyMetrics metrics;
    private WatchPartyService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        metrics = new InMemoryWatchPartyMetrics();
        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod(MOVIE, "A Movie", 7_200_000));
        service = new DefaultWatchPartyService(catalog, new InMemoryPartyStore(), new InMemoryPlaybackStateStore(),
                WatchPartyConfig.defaults(), metrics, clock);
    }

    @Test
    void createMakesCreatorHostOfOngoingPartyWithInviteLink() {
        CreatedParty created = service.create("alice", MOVIE);

        WatchParty party = created.party();
        assertThat(party.hostUserId()).isEqualTo("alice");
        assertThat(party.contentId()).isEqualTo(MOVIE);
        assertThat(party.status()).isEqualTo(PartyStatus.ONGOING);
        assertThat(party.createdAt()).isEqualTo(clock.instant());
        assertThat(created.inviteLink())
                .isEqualTo(WatchPartyConfig.defaults().linkBaseUrl() + "/join/" + party.inviteCode());
    }

    @Test
    void inviteCodeDoesNotExposePartyId() {
        WatchParty party = service.create("alice", MOVIE).party();

        assertThat(party.inviteCode()).isNotBlank().isNotEqualTo(party.partyId());
        assertThat(party.partyId()).doesNotContain(party.inviteCode());
    }

    @Test
    void eachPartyGetsDistinctIdAndInviteCode() {
        WatchParty a = service.create("alice", MOVIE).party();
        WatchParty b = service.create("alice", MOVIE).party();

        assertThat(a.partyId()).isNotEqualTo(b.partyId());
        assertThat(a.inviteCode()).isNotEqualTo(b.inviteCode());
    }

    @Test
    void getReturnsCreatedParty() {
        WatchParty party = service.create("alice", MOVIE).party();

        assertThat(service.get(party.partyId())).isEqualTo(party);
    }

    @Test
    void createRejectsUnknownContent() {
        assertThatThrownBy(() -> service.create("alice", "no-such-content"))
                .isInstanceOf(ContentNotFoundException.class);
    }

    @Test
    void getRejectsUnknownParty() {
        assertThatThrownBy(() -> service.get("no-such-party"))
                .isInstanceOf(PartyNotFoundException.class);
    }

    @Test
    void createRejectsBlankArguments() {
        assertThatThrownBy(() -> service.create(null, MOVIE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(" ", MOVIE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create("alice", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.get(null)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- join / leave / multi-device ----

    @Test
    void joinAddsParticipantWithJoinTime() {
        WatchParty party = service.create("alice", MOVIE).party();
        clock.advance(Duration.ofMinutes(5));

        service.join(party.inviteCode(), "bob", "phone");

        assertThat(service.participants(party.partyId()))
                .containsExactly(new Participant("bob", "phone", clock.instant()));
    }

    @Test
    void rejoiningFromSameDeviceIsNoOp() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "bob", "phone");
        clock.advance(Duration.ofMinutes(1));

        service.join(party.inviteCode(), "bob", "phone");

        assertThat(service.participants(party.partyId())).hasSize(1);
        assertThat(service.participants(party.partyId()).get(0).joinedAt()).isEqualTo(clock.instant().minus(Duration.ofMinutes(1)));
    }

    @Test
    void rejectsJoinBeyondDeviceLimit() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "bob", "d1");
        service.join(party.inviteCode(), "bob", "d2");
        service.join(party.inviteCode(), "bob", "d3");

        assertThatThrownBy(() -> service.join(party.inviteCode(), "bob", "d4"))
                .isInstanceOf(DeviceLimitExceededException.class);
        // Limit is per user: another user can still join.
        service.join(party.inviteCode(), "carol", "d1");
        assertThat(service.participants(party.partyId())).hasSize(4);
    }

    @Test
    void joinRejectsUnknownInviteCode() {
        assertThatThrownBy(() -> service.join("bogus", "bob", "phone"))
                .isInstanceOf(PartyNotFoundException.class);
    }

    @Test
    void hostPassesToEarliestJoinedWhenHostsLastDeviceLeaves() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "alice", "tv");
        service.join(party.inviteCode(), "alice", "phone");
        service.join(party.inviteCode(), "bob", "phone");
        service.join(party.inviteCode(), "carol", "phone");

        assertThat(service.leave(party.partyId(), "alice", "tv").hostUserId()).isEqualTo("alice");
        assertThat(service.leave(party.partyId(), "alice", "phone").hostUserId()).isEqualTo("bob");
    }

    @Test
    void partyEndsWhenLastParticipantLeavesAndRejectsFurtherJoins() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "alice", "tv");
        service.join(party.inviteCode(), "bob", "phone");

        service.leave(party.partyId(), "alice", "tv");
        WatchParty ended = service.leave(party.partyId(), "bob", "phone");

        assertThat(ended.status()).isEqualTo(PartyStatus.ENDED);
        assertThat(service.get(party.partyId()).status()).isEqualTo(PartyStatus.ENDED);
        assertThat(service.participants(party.partyId())).isEmpty();
        assertThatThrownBy(() -> service.join(party.inviteCode(), "carol", "phone"))
                .isInstanceOf(PartyEndedException.class);
    }

    @Test
    void leaveRejectsUnknownDevice() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "alice", "tv");

        assertThatThrownBy(() -> service.leave(party.partyId(), "alice", "phone"))
                .isInstanceOf(NotAParticipantException.class);
        assertThatThrownBy(() -> service.leave("no-such-party", "alice", "tv"))
                .isInstanceOf(PartyNotFoundException.class);
    }

    @Test
    void joinAndLeaveRejectBlankArguments() {
        assertThatThrownBy(() -> service.join("code", "bob", " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.join(null, "bob", "d1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.leave("p", "", "d1")).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- concurrency ----

    @Test
    void concurrentJoinsFromOneUserNeverExceedDeviceLimit() throws Exception {
        WatchParty party = service.create("alice", MOVIE).party();
        int max = WatchPartyConfig.defaults().maxDevicesPerUser();

        List<Boolean> accepted = ConcurrencyTestUtil.runConcurrently(20, i -> {
            try {
                service.join(party.inviteCode(), "bob", "device-" + i);
                return true;
            } catch (DeviceLimitExceededException e) {
                return false;
            }
        });

        assertThat(accepted).filteredOn(ok -> ok).hasSize(max);
        assertThat(service.participants(party.partyId())).hasSize(max);
    }

    @Test
    void joinRacingLastLeaveNeverLeavesParticipantsInEndedParty() throws Exception {
        for (int round = 0; round < 50; round++) {
            WatchParty party = service.create("alice", MOVIE).party();
            service.join(party.inviteCode(), "alice", "tv");

            List<Boolean> joined = ConcurrencyTestUtil.runConcurrently(8, i -> {
                if (i == 0) {
                    service.leave(party.partyId(), "alice", "tv");
                    return false;
                }
                try {
                    service.join(party.inviteCode(), "user-" + i, "phone");
                    return true;
                } catch (PartyEndedException e) {
                    return false;
                }
            });

            WatchParty finalParty = service.get(party.partyId());
            List<Participant> participants = service.participants(party.partyId());
            long joins = joined.stream().filter(ok -> ok).count();
            assertThat(participants).hasSize((int) joins);
            if (finalParty.status() == PartyStatus.ENDED) {
                assertThat(participants).isEmpty();
            } else {
                assertThat(participants).isNotEmpty();
                assertThat(participants).extracting(Participant::userId).contains(finalParty.hostUserId());
            }
        }
    }

    // ---- metrics ----

    @Test
    void countsPartiesJoinsAndActiveParticipants() {
        WatchParty party = service.create("alice", MOVIE).party();
        service.join(party.inviteCode(), "alice", "tv");
        service.join(party.inviteCode(), "alice", "tv"); // re-join: accepted but not a new participant
        service.join(party.inviteCode(), "bob", "phone");
        assertThatThrownBy(() -> service.join("bogus", "bob", "phone")).isInstanceOf(PartyNotFoundException.class);
        service.leave(party.partyId(), "bob", "phone");

        assertThat(metrics.partiesCreated()).isEqualTo(1);
        assertThat(metrics.joinsAccepted()).isEqualTo(3);
        assertThat(metrics.joinsRejected()).isEqualTo(1);
        assertThat(metrics.activeParticipants()).isEqualTo(1);
    }

    @Test
    void joinMetricsMatchOutcomesUnderConcurrency() throws Exception {
        WatchParty party = service.create("alice", MOVIE).party();
        int attempts = 40; // 8 users x 5 devices each, limit 3 per user

        List<Boolean> accepted = ConcurrencyTestUtil.runConcurrently(attempts, i -> {
            try {
                service.join(party.inviteCode(), "user-" + (i % 8), "device-" + i);
                return true;
            } catch (DeviceLimitExceededException e) {
                return false;
            }
        });

        long ok = accepted.stream().filter(a -> a).count();
        assertThat(ok).isEqualTo(8 * 3);
        assertThat(metrics.joinsAccepted()).isEqualTo(ok);
        assertThat(metrics.joinsRejected()).isEqualTo(attempts - ok);
        assertThat(metrics.activeParticipants()).isEqualTo(service.participants(party.partyId()).size());
    }
}
