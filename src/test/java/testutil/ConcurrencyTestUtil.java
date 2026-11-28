package testutil;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/** Runs a task from many threads that all start at the same instant, to maximise contention. */
public final class ConcurrencyTestUtil {
    private ConcurrencyTestUtil() {}

    @FunctionalInterface
    public interface ThrowingTask<T> {
        T run(int threadIndex) throws Exception;
    }

    /**
     * Starts {@code threads} workers behind a shared start gate, runs {@code task} once per worker,
     * and returns the results in thread-index order. Any exception from a worker fails the call.
     */
    public static <T> List<T> runConcurrently(int threads, ThrowingTask<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.run(idx);
                }));
            }
            ready.await();
            start.countDown();
            List<T> results = new ArrayList<>(threads);
            for (Future<T> f : futures) {
                try {
                    results.add(f.get(10, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof Exception ex) throw ex;
                    throw e;
                }
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
