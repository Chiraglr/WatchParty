package exception;

public class ContentNotFoundException extends WatchPartyException {
    public ContentNotFoundException(String contentId) {
        super("Content not found: " + contentId);
    }
}
