package exception;

import model.PlaybackCommand;

public class UnsupportedPlaybackCommandException extends WatchPartyException {
    public UnsupportedPlaybackCommandException(PlaybackCommand command, String reason) {
        super(command + " not supported: " + reason);
    }
}
