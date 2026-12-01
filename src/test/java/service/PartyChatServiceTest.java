package service;

import exception.NotAParticipantException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import model.Content;
import model.MessageType;
import model.PartyMessage;
import model.WatchParty;
import observability.InMemoryWatchPartyMetrics;
import org.junit.jupiter.api.Test;
import store.InMemoryContentCatalog;
import store.InMemoryMessageStore;
import store.InMemoryPartyStore;
import store.InMemoryPlaybackStateStore;
import testutil.ConcurrencyTestUtil;
import testutil.MutableClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PartyChatServiceTest {
    private static final String MOVIE = "movie-1";

    private final MutableClock clock = new MutableClock();
    private final InMemoryWatchPartyMetrics metrics = new InMemoryWatchPartyMetrics();
    private WatchPartyService parties;
    private PartyChatService chat;

    /** Wires the services with the given message buffer size and returns a party that "alice" and "bob" joined. */
    private WatchParty partyWithBuffer(int bufferSize) {
        WatchPartyConfig defaults = WatchPartyConfig.defaults();
        WatchPartyConfig config = new WatchPartyConfig(defaults.maxDevicesPerUser(), defaults.driftThresholdMs(),
                bufferSize, defaults.linkBaseUrl());
        InMemoryContentCatalog catalog = new InMemoryContentCatalog();
        catalog.add(Content.vod(MOVIE, "A Movie", 7_200_000));
        InMemoryPartyStore partyStore = new InMemoryPartyStore();
        parties = new DefaultWatchPartyService(catalog, partyStore, new InMemoryPlaybackStateStore(), config, metrics,
                clock);
        chat = new DefaultPartyChatService(partyStore, new InMemoryMessageStore(config.messageBufferSize()), metrics,
                clock);

        WatchParty party = parties.create("alice", MOVIE).party();
        parties.join(party.inviteCode(), "alice", "tv");
        parties.join(party.inviteCode(), "bob", "phone");
        return party;
    }

    private WatchParty party() {
        return partyWithBuffer(WatchPartyConfig.defaults().messageBufferSize());
    }

    @Test
    void chatAndEmojiShareOneOrderedSequence() {
        WatchParty party = party();
        String id = party.partyId();

        chat.sendChat(id, "alice", "hello");
        clock.advance(Duration.ofSeconds(1));
        chat.sendEmoji(id, "bob", "🔥");
        chat.sendChat(id, "bob", "hi!");

        List<PartyMessage> all = chat.messagesAfter(id, 0);
        assertThat(all).extracting(PartyMessage::seq).containsExactly(1L, 2L, 3L);
        assertThat(all).extracting(PartyMessage::type)
                .containsExactly(MessageType.CHAT, MessageType.EMOJI, MessageType.CHAT);
        assertThat(all).extracting(PartyMessage::body).containsExactly("hello", "🔥", "hi!");
        assertThat(all.get(1).sentAt()).isEqualTo(clock.instant());
        assertThat(metrics.messagesSent()).isEqualTo(3);
    }

    @Test
    void messagesAfterReturnsOnlyNewerMessages() {
        WatchParty party = party();
        for (int i = 1; i <= 5; i++) {
            chat.sendChat(party.partyId(), "alice", "m" + i);
        }

        assertThat(chat.messagesAfter(party.partyId(), 3)).extracting(PartyMessage::body).containsExactly("m4", "m5");
        assertThat(chat.messagesAfter(party.partyId(), 5)).isEmpty();
    }

    @Test
    void bufferKeepsOnlyNewestMessages() {
        WatchParty party = partyWithBuffer(3);
        for (int i = 1; i <= 5; i++) {
            chat.sendChat(party.partyId(), "alice", "m" + i);
        }

        assertThat(chat.messagesAfter(party.partyId(), 0)).extracting(PartyMessage::seq).containsExactly(3L, 4L, 5L);
    }

    @Test
    void rejectsSenderWhoIsNotInTheParty() {
        WatchParty party = party();

        assertThatThrownBy(() -> chat.sendChat(party.partyId(), "mallory", "hi"))
                .isInstanceOf(NotAParticipantException.class);
        assertThat(chat.messagesAfter(party.partyId(), 0)).isEmpty();
        assertThat(metrics.messagesSent()).isZero();
    }

    @Test
    void endedPartyRejectsNewMessagesButKeepsHistoryReadable() {
        WatchParty party = party();
        chat.sendChat(party.partyId(), "alice", "bye");
        parties.leave(party.partyId(), "alice", "tv");
        parties.leave(party.partyId(), "bob", "phone");

        assertThatThrownBy(() -> chat.sendEmoji(party.partyId(), "bob", "👋"))
                .isInstanceOf(PartyEndedException.class);
        assertThat(chat.messagesAfter(party.partyId(), 0)).extracting(PartyMessage::body).containsExactly("bye");
    }

    @Test
    void rejectsInvalidArguments() {
        WatchParty party = party();

        assertThatThrownBy(() -> chat.sendChat(party.partyId(), "alice", " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chat.sendEmoji(party.partyId(), "alice", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chat.messagesAfter(party.partyId(), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chat.sendChat("no-such-party", "alice", "hi"))
                .isInstanceOf(PartyNotFoundException.class);
        assertThatThrownBy(() -> chat.messagesAfter("no-such-party", 0))
                .isInstanceOf(PartyNotFoundException.class);
    }

    // ---- concurrency ----

    @Test
    void concurrentSendersGetUniqueGaplessSequencesAndBufferKeepsNewestInOrder() throws Exception {
        int buffer = WatchPartyConfig.defaults().messageBufferSize();
        WatchParty party = partyWithBuffer(buffer);
        int threads = 16;
        int perThread = 100;
        int total = threads * perThread;

        List<List<Long>> seqs = ConcurrencyTestUtil.runConcurrently(threads, i -> {
            List<Long> mine = new ArrayList<>();
            for (int m = 0; m < perThread; m++) {
                String sender = i % 2 == 0 ? "alice" : "bob";
                mine.add(i % 3 == 0
                        ? chat.sendEmoji(party.partyId(), sender, "🎉").seq()
                        : chat.sendChat(party.partyId(), sender, "t" + i + "-" + m).seq());
            }
            return mine;
        });

        assertThat(seqs.stream().flatMap(List::stream).toList())
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, total).boxed().toList());
        assertThat(chat.messagesAfter(party.partyId(), 0)).extracting(PartyMessage::seq)
                .containsExactlyElementsOf(LongStream.rangeClosed(total - buffer + 1, total).boxed().toList());
        assertThat(metrics.messagesSent()).isEqualTo(total);
    }

    @Test
    void pollingReaderNeverSeesGapsOrReorderingWhileSendersWrite() throws Exception {
        int writers = 12;
        int perWriter = 100;
        int total = writers * perWriter;
        WatchParty party = partyWithBuffer(total); // large enough that nothing is evicted during the test
        int readers = 4;

        List<Boolean> ok = ConcurrencyTestUtil.runConcurrently(writers + readers, i -> {
            if (i < writers) {
                for (int m = 0; m < perWriter; m++) {
                    chat.sendChat(party.partyId(), "alice", "w" + i + "-" + m);
                }
                return true;
            }
            // Reader: poll "after last seen" until everything arrived; every batch must continue exactly where
            // the previous one ended.
            long last = 0;
            while (last < total) {
                for (PartyMessage m : chat.messagesAfter(party.partyId(), last)) {
                    if (m.seq() != last + 1) {
                        return false;
                    }
                    last = m.seq();
                }
            }
            return true;
        });

        assertThat(ok).containsOnly(true);
    }
}
