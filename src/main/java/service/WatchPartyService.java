package service;

import model.CreatedParty;
import model.JoinResult;
import model.Participant;
import model.WatchParty;

import java.util.List;

/** Party lifecycle and membership. */
public interface WatchPartyService {
    /** Creates a party for {@code contentId} with {@code userId} as host and returns it with its invite link. */
    CreatedParty create(String userId, String contentId);

    WatchParty get(String partyId);

    /**
     * Adds {@code userId} on {@code deviceId} to the party behind {@code inviteCode}. Re-joining from a device
     * already in the party is a no-op. The result carries the playback position the device should start at.
     *
     * @throws exception.PartyNotFoundException if the invite code is unknown
     * @throws exception.PartyEndedException if the party has ended
     * @throws exception.DeviceLimitExceededException if the user is already on the maximum number of devices
     */
    JoinResult join(String inviteCode, String userId, String deviceId);

    /**
     * Removes one device of a user. If that was the host's last device, host passes to the earliest-joined
     * remaining participant. If it was the last participant, the party ends.
     *
     * @throws exception.NotAParticipantException if that user/device is not in the party
     */
    WatchParty leave(String partyId, String userId, String deviceId);

    /** Participants in join order (one entry per device). */
    List<Participant> participants(String partyId);
}
