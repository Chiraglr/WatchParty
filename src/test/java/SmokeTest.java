import testutil.ConcurrencyTestUtil;
import testutil.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the template + test utilities work. Delete once real tests exist. */
class SmokeTest {

    @Test
    void concurrencyUtilRunsAllThreads() throws Exception {
        AtomicInteger counter = new AtomicInteger();
        List<Integer> results = ConcurrencyTestUtil.runConcurrently(50, i -> counter.incrementAndGet());
        assertThat(results).hasSize(50);
        assertThat(counter.get()).isEqualTo(50);
    }

    @Test
    void mutableClockAdvances() {
        MutableClock clock = new MutableClock();
        var t0 = clock.instant();
        clock.advance(Duration.ofSeconds(5));
        assertThat(Duration.between(t0, clock.instant())).isEqualTo(Duration.ofSeconds(5));
    }
}
