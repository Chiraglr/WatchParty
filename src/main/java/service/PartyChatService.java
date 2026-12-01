package service;

import model.PartyMessage;

import java.util.List;

/** Chat and emoji reactions, seen by everyone in the same order. */
public interface PartyChatService {
    /**
     * @throws exception.NotAParticipantException if the user has no device in the party
     * @throws exception.PartyEndedException if the party has ended
     */
    PartyMessage sendChat(String partyId, String userId, String text);

    /** Same rules as {@link #sendChat}. */
    PartyMessage sendEmoji(String partyId, String userId, String emoji);

    /**
     * Messages with {@code seq > afterSeq}, oldest first (pull model; production pushes over WebSocket).
     * Only the last {@code messageBufferSize} messages are retained. Readable after the party ends.
     */
    List<PartyMessage> messagesAfter(String partyId, long afterSeq);
}
