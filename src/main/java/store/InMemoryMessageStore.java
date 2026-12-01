package store;

import model.PartyMessage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongFunction;

/**
 * One bounded log per party, guarded by its own {@link ReentrantReadWriteLock}. Independent of the party and
 * playback stores, so chat never waits behind membership or playback updates.
 * <p>
 * Why a lock rather than just an AtomicLong sequence: seq assignment and append must be one step. Otherwise seq 5
 * could become visible before seq 4, and a client polling "after 5" would miss 4 forever.
 * Why read/write: many clients poll, few send, so polls run in parallel; both critical sections are short.
 */
public class InMemoryMessageStore implements MessageStore {
    private final int capacity;
    private final ConcurrentHashMap<String, PartyLog> logs = new ConcurrentHashMap<>();

    public InMemoryMessageStore(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be >= 1");
        this.capacity = capacity;
    }

    @Override
    public PartyMessage append(String partyId, LongFunction<PartyMessage> buildWithSeq) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(buildWithSeq, "buildWithSeq");
        return logs.computeIfAbsent(partyId, id -> new PartyLog()).append(buildWithSeq);
    }

    @Override
    public List<PartyMessage> after(String partyId, long afterSeq) {
        PartyLog log = logs.get(partyId);
        return log == null ? List.of() : log.after(afterSeq);
    }

    private final class PartyLog {
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        private final ArrayDeque<PartyMessage> messages = new ArrayDeque<>();
        private long lastSeq; // guarded by lock

        PartyMessage append(LongFunction<PartyMessage> buildWithSeq) {
            lock.writeLock().lock();
            try {
                PartyMessage message = buildWithSeq.apply(lastSeq + 1);
                if (message.seq() != lastSeq + 1) {
                    throw new IllegalStateException("Message must use the assigned seq " + (lastSeq + 1));
                }
                lastSeq = message.seq();
                messages.addLast(message);
                if (messages.size() > capacity) {
                    messages.removeFirst();
                }
                return message;
            } finally {
                lock.writeLock().unlock();
            }
        }

        List<PartyMessage> after(long afterSeq) {
            lock.readLock().lock();
            try {
                // Walk back from the newest: O(k) for a client that is k messages behind.
                List<PartyMessage> newer = new ArrayList<>();
                for (Iterator<PartyMessage> it = messages.descendingIterator(); it.hasNext(); ) {
                    PartyMessage m = it.next();
                    if (m.seq() <= afterSeq) break;
                    newer.add(m);
                }
                Collections.reverse(newer);
                return List.copyOf(newer);
            } finally {
                lock.readLock().unlock();
            }
        }
    }
}
