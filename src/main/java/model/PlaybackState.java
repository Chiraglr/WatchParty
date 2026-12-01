package model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Anchor model of a party's playback. The server stores only this fact and computes the position on demand:
 * <pre>position(now) = PLAYING ? positionAtAnchorMs + (now - anchorTime) : positionAtAnchorMs</pre>
 * clamped to [0, durationMs]. Every real transition returns a new state with {@code version + 1}; a command that
 * is already satisfied (PLAY while playing, PAUSE while paused) returns {@code this} unchanged.
 */
public record PlaybackState(PlaybackStatus status, long positionAtAnchorMs, Instant anchorTime, long version,
                            long durationMs) {
    /** Duration for content with no end (live). */
    public static final long UNBOUNDED = Long.MAX_VALUE;

    public PlaybackState {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(anchorTime, "anchorTime");
        if (durationMs <= 0) throw new IllegalArgumentException("durationMs must be > 0");
        if (positionAtAnchorMs < 0 || positionAtAnchorMs > durationMs) {
            throw new IllegalArgumentException("positionAtAnchorMs out of range: " + positionAtAnchorMs);
        }
        if (version < 0) throw new IllegalArgumentException("version must be >= 0");
    }

    /** VOD starts paused at the beginning. */
    public static PlaybackState vodStart(long durationMs, Instant now) {
        return new PlaybackState(PlaybackStatus.PAUSED, 0, now, 0, durationMs);
    }

    /** Live is always playing, anchored at the stream start, so the position is the time since the stream started. */
    public static PlaybackState liveStart(Instant liveStartedAt) {
        return new PlaybackState(PlaybackStatus.PLAYING, 0, liveStartedAt, 0, UNBOUNDED);
    }

    public long positionAt(Instant now) {
        if (status == PlaybackStatus.PAUSED) {
            return positionAtAnchorMs;
        }
        long position = positionAtAnchorMs + Duration.between(anchorTime, now).toMillis();
        return Math.max(0, Math.min(position, durationMs));
    }

    public PlaybackState play(Instant now) {
        if (status == PlaybackStatus.PLAYING) {
            return this;
        }
        return new PlaybackState(PlaybackStatus.PLAYING, positionAt(now), now, version + 1, durationMs);
    }

    public PlaybackState pause(Instant now) {
        if (status == PlaybackStatus.PAUSED) {
            return this;
        }
        return new PlaybackState(PlaybackStatus.PAUSED, positionAt(now), now, version + 1, durationMs);
    }

    /** Jumps to {@code positionMs}, keeping the current play/pause status. */
    public PlaybackState seek(long positionMs, Instant now) {
        if (positionMs < 0 || positionMs > durationMs) {
            throw new IllegalArgumentException("Seek position out of range: " + positionMs);
        }
        return new PlaybackState(status, positionMs, now, version + 1, durationMs);
    }
}
