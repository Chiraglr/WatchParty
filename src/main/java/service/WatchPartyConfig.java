package service;

import java.util.Objects;

/** Tunables for the watch party services. */
public record WatchPartyConfig(int maxDevicesPerUser, long driftThresholdMs, int messageBufferSize, String linkBaseUrl) {
    public WatchPartyConfig {
        if (maxDevicesPerUser < 1) throw new IllegalArgumentException("maxDevicesPerUser must be >= 1");
        if (driftThresholdMs < 0) throw new IllegalArgumentException("driftThresholdMs must be >= 0");
        if (messageBufferSize < 1) throw new IllegalArgumentException("messageBufferSize must be >= 1");
        Objects.requireNonNull(linkBaseUrl, "linkBaseUrl");
    }

    public static WatchPartyConfig defaults() {
        return new WatchPartyConfig(3, 2_000, 500, "https://watchparty.example.com/watch_party");
    }
}
