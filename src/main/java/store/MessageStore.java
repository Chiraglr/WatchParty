package store;

import model.PartyMessage;

import java.util.List;
import java.util.function.LongFunction;

/** Ordered chat/emoji per party. Production: Cassandra partitioned by party_id, clustered by a time-ordered id. */
public interface MessageStore {
    /**
     * Assigns the party's next sequence number and appends the message built for it, as one atomic step,
     * so messages become visible in sequence order with no gaps.
     */
    PartyMessage append(String partyId, LongFunction<PartyMessage> buildWithSeq);

    /** Retained messages with {@code seq > afterSeq}, oldest first. Empty for an unknown party. */
    List<PartyMessage> after(String partyId, long afterSeq);
}
