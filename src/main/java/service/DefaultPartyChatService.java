package service;

import exception.NotAParticipantException;
import exception.PartyEndedException;
import exception.PartyNotFoundException;
import model.MessageType;
import model.PartyMessage;
import model.PartySnapshot;
import model.PartyStatus;
import observability.WatchPartyMetrics;
import store.MessageStore;
import store.PartyStore;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

public class DefaultPartyChatService implements PartyChatService {
    private final PartyStore partyStore;
    private final MessageStore messageStore;
    private final WatchPartyMetrics metrics;
    private final Clock clock;

    public DefaultPartyChatService(PartyStore partyStore, MessageStore messageStore, WatchPartyMetrics metrics,
                                   Clock clock) {
        this.partyStore = Objects.requireNonNull(partyStore, "partyStore");
        this.messageStore = Objects.requireNonNull(messageStore, "messageStore");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public PartyMessage sendChat(String partyId, String userId, String text) {
        return send(partyId, userId, MessageType.CHAT, text, "text");
    }

    @Override
    public PartyMessage sendEmoji(String partyId, String userId, String emoji) {
        return send(partyId, userId, MessageType.EMOJI, emoji, "emoji");
    }

    @Override
    public List<PartyMessage> messagesAfter(String partyId, long afterSeq) {
        Validation.requireNonBlank(partyId, "partyId");
        if (afterSeq < 0) throw new IllegalArgumentException("afterSeq must be >= 0");
        partyStore.find(partyId).orElseThrow(() -> new PartyNotFoundException(partyId));
        return messageStore.after(partyId, afterSeq);
    }

    private PartyMessage send(String partyId, String userId, MessageType type, String body, String bodyName) {
        Validation.requireNonBlank(partyId, "partyId");
        Validation.requireNonBlank(userId, "userId");
        Validation.requireNonBlank(body, bodyName);

        // Lock-free membership read: chat never waits behind membership updates (a few ms stale is acceptable).
        PartySnapshot snapshot = partyStore.find(partyId).orElseThrow(() -> new PartyNotFoundException(partyId));
        if (snapshot.party().status() == PartyStatus.ENDED) {
            throw new PartyEndedException(partyId);
        }
        if (snapshot.participants().stream().noneMatch(p -> p.userId().equals(userId))) {
            throw new NotAParticipantException(partyId, userId);
        }

        // sentAt is taken under the log's lock, so it is monotonic in seq order.
        PartyMessage message = messageStore.append(partyId,
                seq -> new PartyMessage(seq, partyId, userId, type, body, clock.instant()));
        metrics.recordMessageSent();
        return message;
    }
}
