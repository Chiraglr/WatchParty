package service;

import exception.DeviceLimitExceededException;
import exception.PartyEndedException;
import exception.StalePlaybackVersionException;
import exception.WatchPartyException;
import model.Content;
import model.Participant;
import model.PartyMessage;
import model.PartyStatus;
import model.PlaybackCommand;
import model.PlaybackState;
import model.PlaybackStatus;
import model.SyncAction;
import model.SyncAdvice;
import model.WatchParty;
import observability.InMemoryWatchPartyMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import store.InMemoryContentCatalog;
import store.InMemoryMessageStore;
import store.InMemoryPartyStore;
import store.InMemoryPlaybackStateStore;
import testutil.ConcurrencyTestUtil;
import testutil.MutableClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * High-contention tests: every service and API hammered by 50 threads, asserting invariants afterwards
 * (no lost updates, limits never exceeded, gapless sequences, metrics matching observed outcomes).
 */
class HighConcurrencyTest {
    private static final int THREADS = 50;
    private static final String MOVIE = "movie-1";
    private static final long MOVIE_MS = Duration.ofHours(2).toMillis();

    private MutableClock clock;
    private InMemoryWatchPartyMetrics metrics;
    private WatchPartyConfig config;
    private WatchPartyService parties;
    private PlaybackSyncService playback;
    private PartyChatService chat;

    @BeforeEach
    void setUp() {
        wire(WatchPartyConfig.defaults().messageBufferSize());
    }

    private void wire(int messageBufferSize) {
        WatchPartyConfig d = WatchPartyConfig.defaults();
        config = new WatchPartyConfig(d.maxDevicesPerUser(), d.driftThresholdMs(), messageBufferSize, d.linkBaseUrl());
        clock = new MutableClock();
        metrics = new InMemoryWatchPartyMetrics();
        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod(MOVIE, "A Movie", MOVIE_MS));
        InMemoryPartyStore partyStore = new InMemoryPartyStore();
        InMemoryPlaybackStateStore playbackStore = new InMemoryPlaybackStateStore();
        parties = new DefaultWatchPartyService(catalog, partyStore, playbackStore, config, metrics, clock);
        playback = new DefaultPlaybackSyncService(partyStore, playbackStore, catalog, config, metrics, clock);
        chat = new DefaultPartyChatService(partyStore, new InMemoryMessageStore(messageBufferSize), metrics, clock);
    }

    /** Party created by "host", who joined from "tv". */
    private WatchParty hostedParty() {
        WatchParty party = parties.create("host", MOVIE).party();
        parties.join(party.inviteCode(), "host", "tv");
        return party;
    }

    private static <T> long count(List<T> list, Function<T, Boolean> predicate) {
        return list.stream().filter(predicate::apply).count();
    }

    // ---------------------------------------------------------------- create / get

    @Test
    void parallelCreatesProduceDistinctRetrievableParties() throws Exception {
        List<WatchParty> created = ConcurrencyTestUtil.runConcurrently(THREADS,
                i -> parties.create("user-" + i, MOVIE).party());

        assertThat(created).extracting(WatchParty::partyId).doesNotHaveDuplicates();
        assertThat(created).extracting(WatchParty::inviteCode).doesNotHaveDuplicates();
        assertThat(created).allSatisfy(p -> assertThat(parties.get(p.partyId())).isEqualTo(p));
        assertThat(metrics.partiesCreated()).isEqualTo(THREADS);
    }

    // ---------------------------------------------------------------- join

    @Test
    void manyUsersJoiningOnePartyAreAllAdded() throws Exception {
        WatchParty party = parties.create("host", MOVIE).party();

        ConcurrencyTestUtil.runConcurrently(THREADS, i -> parties.join(party.inviteCode(), "user-" + i, "phone"));

        List<Participant> participants = parties.participants(party.partyId());
        assertThat(participants).hasSize(THREADS);
        assertThat(participants).extracting(Participant::userId).doesNotHaveDuplicates();
        assertThat(metrics.joinsAccepted()).isEqualTo(THREADS);
        assertThat(metrics.activeParticipants()).isEqualTo(THREADS);
    }

    @Test
    void oneUserJoiningFromManyDevicesNeverExceedsLimit() throws Exception {
        WatchParty party = parties.create("host", MOVIE).party();

        List<Boolean> accepted = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            try {
                parties.join(party.inviteCode(), "bob", "device-" + i);
                return true;
            } catch (DeviceLimitExceededException e) {
                return false;
            }
        });

        assertThat(count(accepted, a -> a)).isEqualTo(config.maxDevicesPerUser());
        assertThat(parties.participants(party.partyId())).hasSize(config.maxDevicesPerUser());
        assertThat(metrics.joinsRejected()).isEqualTo(THREADS - config.maxDevicesPerUser());
    }

    @Test
    void manyRejoinsFromSameDeviceLeaveExactlyOneParticipant() throws Exception {
        WatchParty party = parties.create("host", MOVIE).party();

        ConcurrencyTestUtil.runConcurrently(THREADS, i -> parties.join(party.inviteCode(), "bob", "phone"));

        assertThat(parties.participants(party.partyId())).hasSize(1);
        assertThat(metrics.joinsAccepted()).isEqualTo(THREADS);
        assertThat(metrics.activeParticipants()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- leave

    @Test
    void everyoneLeavingAtOnceEndsThePartyCleanly() throws Exception {
        WatchParty party = parties.create("host", MOVIE).party();
        for (int i = 0; i < THREADS; i++) {
            parties.join(party.inviteCode(), "user-" + i, "phone");
        }

        ConcurrencyTestUtil.runConcurrently(THREADS, i -> parties.leave(party.partyId(), "user-" + i, "phone"));

        assertThat(parties.get(party.partyId()).status()).isEqualTo(PartyStatus.ENDED);
        assertThat(parties.participants(party.partyId())).isEmpty();
        assertThat(metrics.activeParticipants()).isZero();
    }

    @Test
    void joinLeaveChurnLeavesOnlyTheStayingParticipant() throws Exception {
        WatchParty party = hostedParty();
        int rounds = 20;

        ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            for (int r = 0; r < rounds; r++) {
                parties.join(party.inviteCode(), "user-" + i, "phone");
                parties.leave(party.partyId(), "user-" + i, "phone");
            }
            return null;
        });

        WatchParty after = parties.get(party.partyId());
        assertThat(after.status()).isEqualTo(PartyStatus.ONGOING);
        assertThat(after.hostUserId()).isEqualTo("host");
        assertThat(parties.participants(party.partyId())).extracting(Participant::userId).containsExactly("host");
        assertThat(metrics.joinsAccepted()).isEqualTo(1 + (long) THREADS * rounds);
        assertThat(metrics.activeParticipants()).isEqualTo(1);
    }

    @Test
    void joinsRacingLastLeaveNeverLeaveParticipantsInEndedParty() throws Exception {
        for (int round = 0; round < 100; round++) {
            WatchParty party = hostedParty();

            List<Boolean> joined = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
                if (i == 0) {
                    parties.leave(party.partyId(), "host", "tv");
                    return false;
                }
                try {
                    parties.join(party.inviteCode(), "user-" + i, "phone");
                    return true;
                } catch (PartyEndedException e) {
                    return false;
                }
            });

            WatchParty after = parties.get(party.partyId());
            List<Participant> participants = parties.participants(party.partyId());
            assertThat(participants).hasSize((int) count(joined, j -> j));
            assertThat(after.status() == PartyStatus.ENDED).isEqualTo(participants.isEmpty());
            if (!participants.isEmpty()) {
                assertThat(participants).extracting(Participant::userId).contains(after.hostUserId());
            }
        }
    }

    // ---------------------------------------------------------------- playback control

    @Test
    void commandsOnSameVersionHaveExactlyOneWinner() throws Exception {
        WatchParty party = hostedParty();

        List<Boolean> won = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            try {
                playback.control(party.partyId(), "host", PlaybackCommand.SEEK, i * 1_000L, 0);
                return true;
            } catch (StalePlaybackVersionException e) {
                return false;
            }
        });

        assertThat(count(won, w -> w)).isEqualTo(1);
        PlaybackState state = playback.current(party.partyId());
        assertThat(state.version()).isEqualTo(1);
        assertThat(state.positionAtAnchorMs()).isEqualTo(won.indexOf(true) * 1_000L);
    }

    @Test
    void togglingWithRetriesYieldsOneStatePerVersionWithNoGaps() throws Exception {
        WatchParty party = hostedParty();

        List<List<PlaybackState>> results = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            List<PlaybackState> returned = new ArrayList<>();
            for (int a = 0; a < 100; a++) {
                PlaybackState seen = playback.current(party.partyId());
                PlaybackCommand toggle = seen.status() == PlaybackStatus.PLAYING
                        ? PlaybackCommand.PAUSE : PlaybackCommand.PLAY;
                try {
                    returned.add(playback.control(party.partyId(), "host", toggle, null, seen.version()));
                } catch (StalePlaybackVersionException e) {
                    // lost the race; retry with a fresh read
                }
            }
            return returned;
        });

        Map<Long, Set<PlaybackState>> byVersion = groupByVersion(results);
        long finalVersion = playback.current(party.partyId()).version();
        assertThat(byVersion.values()).allSatisfy(states -> assertThat(states).hasSize(1));
        assertThat(byVersion.keySet()).isEqualTo(versions(1, finalVersion));
    }

    /**
     * 50 host clients send random PLAY/PAUSE/SEEK based on what they read, while another thread keeps moving the
     * clock. Every state must be a valid transition from the state one version before it, proving each command
     * was applied to the true latest state (never a stale or torn one).
     */
    @Test
    void mixedCommandsWithMovingClockFormAValidChainOfTransitions() throws Exception {
        WatchParty party = hostedParty();
        PlaybackState initial = playback.current(party.partyId());
        AtomicInteger hostsDone = new AtomicInteger();

        List<List<PlaybackState>> results = ConcurrencyTestUtil.runConcurrently(THREADS + 1, i -> {
            List<PlaybackState> returned = new ArrayList<>();
            if (i == THREADS) { // clock ticker
                while (hostsDone.get() < THREADS) {
                    clock.advance(Duration.ofMillis(7));
                    Thread.yield();
                }
                return returned;
            }
            ThreadLocalRandom random = ThreadLocalRandom.current();
            try {
                for (int a = 0; a < 100; a++) {
                    PlaybackState seen = playback.current(party.partyId());
                    PlaybackCommand command = PlaybackCommand.values()[random.nextInt(3)];
                    Long position = command == PlaybackCommand.SEEK ? random.nextLong(MOVIE_MS + 1) : null;
                    try {
                        returned.add(playback.control(party.partyId(), "host", command, position, seen.version()));
                    } catch (StalePlaybackVersionException e) {
                        // lost the race; retry with a fresh read
                    }
                }
            } finally {
                hostsDone.incrementAndGet();
            }
            return returned;
        });

        Map<Long, Set<PlaybackState>> byVersion = groupByVersion(results);
        // A PAUSE that lands before the first real transition is a no-op on the initial (PAUSED, v0) state.
        Set<PlaybackState> noOpsOnInitial = byVersion.remove(0L);
        if (noOpsOnInitial != null) {
            assertThat(noOpsOnInitial).containsExactly(initial);
        }
        long finalVersion = playback.current(party.partyId()).version();
        assertThat(finalVersion).isGreaterThan(THREADS); // plenty of real transitions happened
        assertThat(byVersion.values()).allSatisfy(states -> assertThat(states).hasSize(1));
        assertThat(byVersion.keySet()).isEqualTo(versions(1, finalVersion));

        PlaybackState prev = initial;
        for (long v = 1; v <= finalVersion; v++) {
            PlaybackState next = byVersion.get(v).iterator().next();
            assertValidTransition(prev, next);
            prev = next;
        }
        assertThat(playback.current(party.partyId())).isEqualTo(prev);
    }

    private static void assertValidTransition(PlaybackState prev, PlaybackState next) {
        assertThat(next.version()).isEqualTo(prev.version() + 1);
        assertThat(next.anchorTime()).isAfterOrEqualTo(prev.anchorTime());
        assertThat(next.positionAtAnchorMs()).isBetween(0L, MOVIE_MS);
        if (next.status() != prev.status()) {
            // PLAY or PAUSE: position carried over from the previous state at the new anchor time.
            assertThat(next.positionAtAnchorMs()).isEqualTo(prev.positionAt(next.anchorTime()));
        }
        // Same status means SEEK (repeated PLAY/PAUSE are no-ops and never create a version): any in-range position.
    }

    private static Map<Long, Set<PlaybackState>> groupByVersion(List<List<PlaybackState>> results) {
        return results.stream().flatMap(List::stream)
                .collect(Collectors.groupingBy(PlaybackState::version, Collectors.toSet()));
    }

    private static Set<Long> versions(long from, long to) {
        return LongStream.rangeClosed(from, to).boxed().collect(Collectors.toSet());
    }

    // ---------------------------------------------------------------- heartbeat

    /**
     * 1 host thread keeps sending mixed commands while 49 devices heartbeat (clock frozen). Every advice must come
     * from one real state: its version and expected position belong to the same state, never a mix of two.
     */
    @Test
    void heartbeatsDuringChangingCommandsAlwaysReflectOneRealState() throws Exception {
        WatchParty party = hostedParty();
        int devices = THREADS - 1;
        for (int i = 0; i < devices; i++) {
            parties.join(party.inviteCode(), "user-" + i, "phone");
        }
        Map<Long, PlaybackState> produced = new ConcurrentHashMap<>();
        PlaybackState initial = playback.current(party.partyId());
        produced.put(initial.version(), initial);
        AtomicInteger heartbeatsSent = new AtomicInteger();

        List<List<long[]>> results = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            List<long[]> observed = new ArrayList<>(); // {reported, version, expected, drift, action}
            ThreadLocalRandom random = ThreadLocalRandom.current();
            if (i == 0) { // host
                PlaybackState state = initial;
                for (int a = 0; a < 500; a++) {
                    PlaybackCommand command = PlaybackCommand.values()[random.nextInt(3)];
                    Long position = command == PlaybackCommand.SEEK ? random.nextLong(MOVIE_MS + 1) : null;
                    state = playback.control(party.partyId(), "host", command, position, state.version());
                    produced.put(state.version(), state);
                }
                return observed;
            }
            for (int h = 0; h < 200; h++) {
                long reported = random.nextLong(MOVIE_MS + 1);
                SyncAdvice advice = playback.heartbeat(party.partyId(), "user-" + (i - 1), "phone", reported);
                heartbeatsSent.incrementAndGet();
                observed.add(new long[]{reported, advice.version(), advice.expectedPositionMs(), advice.driftMs(),
                        advice.action().ordinal()});
            }
            return observed;
        });

        List<long[]> all = results.stream().flatMap(List::stream).toList();
        assertThat(all).hasSize(devices * 200);
        long seeks = 0;
        for (long[] o : all) {
            PlaybackState state = produced.get(o[1]);
            assertThat(state).as("advice version %d was produced by a command", o[1]).isNotNull();
            assertThat(o[2]).isEqualTo(state.positionAt(clock.instant()));
            assertThat(o[3]).isEqualTo(o[0] - o[2]);
            SyncAction expectedAction = Math.abs(o[3]) > config.driftThresholdMs() ? SyncAction.SEEK : SyncAction.IN_SYNC;
            assertThat(o[4]).isEqualTo(expectedAction.ordinal());
            if (expectedAction == SyncAction.SEEK) seeks++;
        }
        assertThat(metrics.heartbeats()).isEqualTo(heartbeatsSent.get());
        assertThat(metrics.driftCorrections()).isEqualTo(seeks);
    }

    // ---------------------------------------------------------------- chat

    @Test
    void parallelSendersGetGaplessSequencesAndBufferKeepsNewest() throws Exception {
        WatchParty party = hostedParty();
        int perThread = 100;
        long total = (long) THREADS * perThread;

        List<List<Long>> seqs = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            List<Long> mine = new ArrayList<>();
            for (int m = 0; m < perThread; m++) {
                mine.add(i % 2 == 0
                        ? chat.sendChat(party.partyId(), "host", "t" + i + "-" + m).seq()
                        : chat.sendEmoji(party.partyId(), "host", "🎉").seq());
            }
            return mine;
        });

        assertThat(seqs.stream().flatMap(List::stream).collect(Collectors.toSet())).isEqualTo(versions(1, total));
        int buffer = config.messageBufferSize();
        assertThat(chat.messagesAfter(party.partyId(), 0)).extracting(PartyMessage::seq)
                .containsExactlyElementsOf(LongStream.rangeClosed(total - buffer + 1, total).boxed().toList());
        assertThat(metrics.messagesSent()).isEqualTo(total);
    }

    @Test
    void pollingReadersNeverSeeGapsWhileSendersWrite() throws Exception {
        int writers = 40;
        int readers = THREADS - writers;
        int perWriter = 100;
        long total = (long) writers * perWriter;
        wire((int) total); // big enough that nothing is evicted mid-test
        WatchParty party = hostedParty();

        List<Boolean> ok = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            if (i < writers) {
                for (int m = 0; m < perWriter; m++) {
                    chat.sendChat(party.partyId(), "host", "w" + i + "-" + m);
                }
                return true;
            }
            long last = 0;
            while (last < total) {
                for (PartyMessage m : chat.messagesAfter(party.partyId(), last)) {
                    if (m.seq() != last + 1) return false;
                    last = m.seq();
                }
            }
            return true;
        });

        assertThat(ok).hasSize(writers + readers).containsOnly(true);
    }

    // ---------------------------------------------------------------- mixed workload, all APIs

    /**
     * 50 threads fire random calls at every API across 5 parties. Only business exceptions are allowed; afterwards
     * every party must satisfy all invariants.
     */
    @Test
    void randomMixedWorkloadAcrossAllApisPreservesInvariants() throws Exception {
        int partyCount = 5;
        List<WatchParty> partyList = new ArrayList<>();
        Map<String, AtomicLong> sentPerParty = new ConcurrentHashMap<>();
        for (int p = 0; p < partyCount; p++) {
            WatchParty party = hostedParty();
            partyList.add(party);
            sentPerParty.put(party.partyId(), new AtomicLong());
        }

        ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            for (int op = 0; op < 300; op++) {
                WatchParty party = partyList.get(random.nextInt(partyCount));
                String id = party.partyId();
                String user = "user-" + random.nextInt(10);
                String device = "d" + random.nextInt(5);
                try {
                    switch (random.nextInt(9)) {
                        case 0, 1 -> parties.join(party.inviteCode(), user, device);
                        case 2 -> parties.leave(id, user, device);
                        case 3 -> playback.heartbeat(id, user, device, random.nextLong(MOVIE_MS + 1));
                        case 4 -> {
                            chat.sendChat(id, user, "hi");
                            sentPerParty.get(id).incrementAndGet();
                        }
                        case 5 -> {
                            String host = parties.get(id).hostUserId();
                            PlaybackState seen = playback.current(id);
                            PlaybackCommand command = PlaybackCommand.values()[random.nextInt(3)];
                            Long position = command == PlaybackCommand.SEEK ? random.nextLong(MOVIE_MS + 1) : null;
                            playback.control(id, host, command, position, seen.version());
                        }
                        case 6 -> parties.participants(id);
                        case 7 -> chat.messagesAfter(id, random.nextLong(50));
                        default -> parties.get(id);
                    }
                } catch (WatchPartyException expected) {
                    // device limit, not a participant, ended party, stale version, not host: all legitimate
                }
            }
            return null;
        });

        long totalParticipants = 0;
        for (WatchParty party : partyList) {
            WatchParty after = parties.get(party.partyId());
            List<Participant> participants = parties.participants(party.partyId());
            totalParticipants += participants.size();

            assertThat(after.status() == PartyStatus.ENDED).isEqualTo(participants.isEmpty());
            if (!participants.isEmpty()) {
                assertThat(participants).extracting(Participant::userId).contains(after.hostUserId());
            }
            assertThat(participants.stream().collect(Collectors.groupingBy(Participant::userId, Collectors.counting())))
                    .allSatisfy((u, devices) -> assertThat(devices).isLessThanOrEqualTo(config.maxDevicesPerUser()));
            assertThat(new HashSet<>(participants)).hasSameSizeAs(participants);

            List<PartyMessage> messages = chat.messagesAfter(party.partyId(), 0);
            long sent = sentPerParty.get(party.partyId()).get();
            if (sent > 0) {
                assertThat(messages.get(messages.size() - 1).seq()).isEqualTo(sent);
                for (int m = 1; m < messages.size(); m++) {
                    assertThat(messages.get(m).seq()).isEqualTo(messages.get(m - 1).seq() + 1);
                }
            } else {
                assertThat(messages).isEmpty();
            }
        }
        assertThat(metrics.activeParticipants()).isEqualTo(totalParticipants);
    }

    // ---------------------------------------------------------------- isolation between parties

    @Test
    void partiesDrivenInParallelDoNotAffectEachOther() throws Exception {
        List<String> failures = ConcurrencyTestUtil.runConcurrently(THREADS, i -> {
            String host = "host-" + i;
            WatchParty party = parties.create(host, MOVIE).party();
            parties.join(party.inviteCode(), host, "tv");
            parties.join(party.inviteCode(), "guest-" + i, "phone");
            PlaybackState state = playback.control(party.partyId(), host, PlaybackCommand.SEEK, i * 1_000L, 0);
            for (int m = 0; m < 20; m++) {
                chat.sendChat(party.partyId(), host, i + ":" + m);
            }
            playback.heartbeat(party.partyId(), "guest-" + i, "phone", i * 1_000L);

            List<String> problems = new ArrayList<>();
            if (parties.participants(party.partyId()).size() != 2) problems.add("participants");
            if (!playback.current(party.partyId()).equals(state)) problems.add("playback");
            List<PartyMessage> messages = chat.messagesAfter(party.partyId(), 0);
            if (messages.size() != 20 || messages.stream().anyMatch(msg -> !msg.body().startsWith(i + ":"))) {
                problems.add("messages");
            }
            return problems.isEmpty() ? null : "party " + i + ": " + problems;
        });

        assertThat(failures).containsOnlyNulls();
        assertThat(metrics.partiesCreated()).isEqualTo(THREADS);
        assertThat(metrics.activeParticipants()).isEqualTo(2L * THREADS);
        assertThat(metrics.messagesSent()).isEqualTo(20L * THREADS);
    }
}
