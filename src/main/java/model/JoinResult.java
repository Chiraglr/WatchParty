package model;

import java.util.Objects;

/** Result of joining: the party, its playback anchor, and the position the new device should start at. */
public record JoinResult(WatchParty party, PlaybackState playback, long positionMs) {
    public JoinResult {
        Objects.requireNonNull(party, "party");
        Objects.requireNonNull(playback, "playback");
    }
}
