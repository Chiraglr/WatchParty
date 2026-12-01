package exception;

public class NotAParticipantException extends WatchPartyException {
    public NotAParticipantException(String partyId, String userId, String deviceId) {
        super("User " + userId + " on device " + deviceId + " is not in party " + partyId);
    }
}
