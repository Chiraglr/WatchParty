package model;

import java.time.Instant;
import java.util.Objects;

/**
 * A watchable title. VOD has a duration; LIVE has the instant the stream started.
 * Use {@link #vod} / {@link #live} to build a valid instance.
 */
public record Content(String contentId, String title, ContentType type, long durationMs, Instant liveStartedAt) {
    public Content {
        Objects.requireNonNull(contentId, "contentId");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(type, "type");
        if (type == ContentType.VOD && durationMs <= 0) {
            throw new IllegalArgumentException("VOD content needs a positive duration");
        }
        if (type == ContentType.LIVE && liveStartedAt == null) {
            throw new IllegalArgumentException("LIVE content needs liveStartedAt");
        }
    }

    public static Content vod(String contentId, String title, long durationMs) {
        return new Content(contentId, title, ContentType.VOD, durationMs, null);
    }

    public static Content live(String contentId, String title, Instant liveStartedAt) {
        return new Content(contentId, title, ContentType.LIVE, 0, liveStartedAt);
    }
}
