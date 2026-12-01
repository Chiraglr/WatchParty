package observability;

import java.util.concurrent.atomic.LongAdder;

/** {@link LongAdder} counters: cheap under contention because increments are striped across cells. */
public class InMemoryWatchPartyMetrics implements WatchPartyMetrics {
    private final LongAdder partiesCreated = new LongAdder();
    private final LongAdder joinsAccepted = new LongAdder();
    private final LongAdder joinsRejected = new LongAdder();
    private final LongAdder activeParticipants = new LongAdder();
    private final LongAdder heartbeats = new LongAdder();
    private final LongAdder driftCorrections = new LongAdder();
    private final LongAdder messagesSent = new LongAdder();

    @Override public void recordPartyCreated() { partiesCreated.increment(); }
    @Override public void recordJoinAccepted() { joinsAccepted.increment(); }
    @Override public void recordJoinRejected() { joinsRejected.increment(); }
    @Override public void recordParticipantAdded() { activeParticipants.increment(); }
    @Override public void recordParticipantRemoved() { activeParticipants.decrement(); }
    @Override public void recordHeartbeat() { heartbeats.increment(); }
    @Override public void recordDriftCorrection() { driftCorrections.increment(); }
    @Override public void recordMessageSent() { messagesSent.increment(); }

    public long partiesCreated() { return partiesCreated.sum(); }
    public long joinsAccepted() { return joinsAccepted.sum(); }
    public long joinsRejected() { return joinsRejected.sum(); }
    public long activeParticipants() { return activeParticipants.sum(); }
    public long heartbeats() { return heartbeats.sum(); }
    public long driftCorrections() { return driftCorrections.sum(); }
    public long messagesSent() { return messagesSent.sum(); }

    @Override
    public String toString() {
        return "partiesCreated=" + partiesCreated() + ", joinsAccepted=" + joinsAccepted()
                + ", joinsRejected=" + joinsRejected() + ", activeParticipants=" + activeParticipants()
                + ", heartbeats=" + heartbeats() + ", driftCorrections=" + driftCorrections()
                + ", messagesSent=" + messagesSent();
    }
}
