package exception;

public class NotHostException extends WatchPartyException {
    public NotHostException(String partyId, String userId) {
        super("User " + userId + " is not the host of party " + partyId);
    }
}
