package model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlaybackStateTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final long DURATION = 60_000;

    @Test
    void vodStartsPausedAtZero() {
        PlaybackState s = PlaybackState.vodStart(DURATION, T0);

        assertThat(s.status()).isEqualTo(PlaybackStatus.PAUSED);
        assertThat(s.version()).isZero();
        assertThat(s.positionAt(T0.plusSeconds(30))).isZero();
    }

    @Test
    void playingPositionAdvancesWithTime() {
        PlaybackState s = PlaybackState.vodStart(DURATION, T0).play(T0);

        assertThat(s.positionAt(T0.plusMillis(12_345))).isEqualTo(12_345);
    }

    @Test
    void pauseFreezesPositionAndBumpsVersion() {
        PlaybackState s = PlaybackState.vodStart(DURATION, T0).play(T0).pause(T0.plusSeconds(10));

        assertThat(s.status()).isEqualTo(PlaybackStatus.PAUSED);
        assertThat(s.version()).isEqualTo(2);
        assertThat(s.positionAt(T0.plusSeconds(50))).isEqualTo(10_000);
    }

    @Test
    void playWhilePlayingAndPauseWhilePausedAreNoOps() {
        PlaybackState paused = PlaybackState.vodStart(DURATION, T0);
        PlaybackState playing = paused.play(T0);

        assertThat(paused.pause(T0.plusSeconds(5))).isSameAs(paused);
        assertThat(playing.play(T0.plusSeconds(5))).isSameAs(playing);
    }

    @Test
    void seekKeepsStatusAndReanchors() {
        PlaybackState playing = PlaybackState.vodStart(DURATION, T0).play(T0).seek(40_000, T0.plusSeconds(5));
        PlaybackState paused = PlaybackState.vodStart(DURATION, T0).seek(40_000, T0);

        assertThat(playing.status()).isEqualTo(PlaybackStatus.PLAYING);
        assertThat(playing.positionAt(T0.plusSeconds(7))).isEqualTo(42_000);
        assertThat(paused.status()).isEqualTo(PlaybackStatus.PAUSED);
        assertThat(paused.positionAt(T0.plusSeconds(7))).isEqualTo(40_000);
    }

    @Test
    void vodPositionIsClampedToDuration() {
        PlaybackState s = PlaybackState.vodStart(DURATION, T0).play(T0);

        assertThat(s.positionAt(T0.plus(Duration.ofHours(2)))).isEqualTo(DURATION);
    }

    @Test
    void seekRejectsOutOfRangePosition() {
        PlaybackState s = PlaybackState.vodStart(DURATION, T0);

        assertThatThrownBy(() -> s.seek(-1, T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.seek(DURATION + 1, T0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void livePositionIsTimeSinceStreamStartAndNeverNegative() {
        PlaybackState s = PlaybackState.liveStart(T0);

        assertThat(s.status()).isEqualTo(PlaybackStatus.PLAYING);
        assertThat(s.positionAt(T0.plus(Duration.ofMinutes(90)))).isEqualTo(Duration.ofMinutes(90).toMillis());
        assertThat(s.positionAt(T0.minusSeconds(5))).isZero();
    }
}
