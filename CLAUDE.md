# CLAUDE.md

Interview project: build an in-memory service with correct concurrency and a clear scalability story.
Time is short: correctness and clarity beat features.

## Stack
- Java 17, Gradle (Kotlin DSL), JUnit 5 + AssertJ. **No Spring, no DB, no extra libraries** unless I ask.
- Build & test: `./gradlew test` (single test: `./gradlew test --tests '*ClassName'`).
- Top-level packages directly under `src/main/java` (no `org.example` prefix).

## Working agreement (follow strictly)
1. **Brief design first.** Read the requirements in `DESIGN.md`. Propose your approach in **under 15 lines,
   no code**, and **stop for my OK**. Do not edit `DESIGN.md` unless I ask (I'll ask for a summary at the end).
2. **Thin vertical slices.** Implement one feature at a time: interface → implementation → tests.
   After each slice run `./gradlew test` and report the result. Keep every commit-sized step green.
3. **Never weaken a test to make it pass.** If a test looks wrong, tell me why and wait.
4. **Small diffs.** Don't rewrite files you weren't asked to touch. No speculative features.
5. **State assumptions** explicitly in your reply instead of guessing silently.
6. If a requirement is ambiguous, ask me one focused question rather than picking silently.
7. Keep `README.md` current: tick off features in "What's implemented" as each slice lands, and
   fill in the service name, summary and known limitations.

8. **Review before commit.** After each slice passes `./gradlew test`, show me a short summary of the diff
   and wait for my OK. Then commit.
9. **Meaningful commits.** One commit per slice, imperative message saying what and why
   (e.g. "Add device-limited join with per-party atomic update"). Never commit failing tests.

## Code conventions
- Layout (packages under `src/main/java`):
  `model/` (records / immutable domain types), `service/` (services), `store/` (in-memory repositories),
  `exception/` (domain exceptions),
  `observability/` (metrics/logging hooks, e.g. counters for allowed/rejected requests),
  `Main.java` (demo driver). Tests mirror this; helpers in `testutil/`.
- Program to interfaces (`RateLimiter`, `KeyValueStore`, ...) so strategies/backends are swappable.
  **Put each interface in the same package as the classes that implement it.**
- Prefer immutable `record`s for data; validate inputs at the service boundary
  (`Objects.requireNonNull`, `IllegalArgumentException`), throw domain exceptions for business errors.
- Money: `BigDecimal` or `long` minor units (paise/cents), **never `double`**.
- Time: inject `java.time.Clock` (never call `System.currentTimeMillis()` directly) so tests are deterministic.
- IDs: `UUID` or `AtomicLong` counter. No static mutable state.

## Concurrency rules
- Shared maps: `ConcurrentHashMap`; use atomic ops (`compute`, `merge`, `computeIfAbsent`) — never
  check-then-act across two calls.
- Counters: `AtomicLong` / `LongAdder`.
- Lock at the **smallest granularity** (per key / per entity), not a global `synchronized` on the service.
  Per-key locking: `ConcurrentHashMap<K, ReentrantLock>` or `compute` on the entry.
- Multi-entity updates (e.g. a transfer touching two balances): acquire locks in a **consistent global
  order** (e.g. sorted by id) to avoid deadlock.
- Read-heavy structures: `ReentrantReadWriteLock` or copy-on-write; say why in your reply.
- Background work (TTL eviction, workflow steps): `ScheduledExecutorService` / `ExecutorService`,
  always shut down cleanly; no raw `new Thread()`.
- Every concurrency claim needs a test: N threads hammering the same key via
  `ConcurrencyTestUtil.runConcurrently`, then assert invariants (no lost updates, limits never exceeded).

## Tests
- One test class per service. Cover: happy path, validation errors, edge cases, concurrency invariants.
- Use `MutableClock` (test util) for anything time-based — no `Thread.sleep` in tests.
- Test names describe behaviour: `rejectsRequestsOverLimitWithinWindow()`.
