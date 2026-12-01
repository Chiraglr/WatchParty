package exception;

public class StalePlaybackVersionException extends WatchPartyException {
    public StalePlaybackVersionException(String partyId, long expectedVersion, long actualVersion) {
        super("Stale playback version for party " + partyId + ": expected " + expectedVersion
                + " but current is " + actualVersion);
    }
}
