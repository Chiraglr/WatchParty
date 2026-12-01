package exception;

public class DeviceLimitExceededException extends WatchPartyException {
    public DeviceLimitExceededException(String userId, int maxDevices) {
        super("User " + userId + " already joined from the maximum of " + maxDevices + " devices");
    }
}
