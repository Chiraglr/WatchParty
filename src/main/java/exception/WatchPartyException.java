package exception;

/** Base type for business-rule failures in the watch party domain. */
public class WatchPartyException extends RuntimeException {
    public WatchPartyException(String message) {
        super(message);
    }
}
