package service;

import model.PlaybackCommand;
import model.PlaybackState;

/** Host-controlled, synchronized playback for a party. */
public interface PlaybackSyncService {
    /** The party's playback anchor; callers compute the position with {@link PlaybackState#positionAt}. */
    PlaybackState current(String partyId);

    /**
     * Applies a host command based on {@code expectedVersion}.
     *
     * @param positionMs required for SEEK, ignored otherwise
     * @throws exception.NotHostException if {@code userId} is not the host
     * @throws exception.PartyEndedException if the party has ended
     * @throws exception.StalePlaybackVersionException if another command already moved past {@code expectedVersion}
     * @throws exception.UnsupportedPlaybackCommandException for pause/seek on live content
     */
    PlaybackState control(String partyId, String userId, PlaybackCommand command, Long positionMs, long expectedVersion);
}
