# WatchParty

In-memory service for synchronized group viewing. Users create a party for a VOD or live title, share an invite link,
and everyone watches at the same playback position while chatting and reacting in real time.

## Run
Requires JDK 17+.
```bash
./gradlew test   # run all tests
./gradlew run    # run the demo scenario in Main.java
```

## What's implemented
- [x] Create a party and get an invite link
- [x] Join / leave, including multiple devices per user up to a limit
- [x] Host handoff when the host leaves; party ends when empty
- [x] Synchronized playback (anchor model): late join, host play/pause/seek, live rules
- [x] Heartbeat drift correction
- [x] Chat and emoji with a consistent order for everyone
- [x] Metrics counters
- [x] Thread-safe under concurrent access (see concurrency tests)

## Concurrency at a glance
| Shared state | Mechanism | Proven by |
|---|---|---|
| Party + participants | Immutable snapshot replaced via per-party `ConcurrentHashMap.computeIfPresent` | `WatchPartyServiceTest`: device limit under parallel joins; join vs. last leave |
| Playback anchor | Version compare-and-set inside per-party `computeIfPresent`; repeated play/pause is an idempotent no-op | `PlaybackSyncServiceTest`: one winner per version; gapless versions under toggling |
| Chat/emoji log | Per-party `ReentrantReadWriteLock`: seq assignment + append in one step; polls share the read lock | `PartyChatServiceTest`: gapless seqs; polling reader never sees gaps |
| Metrics | `LongAdder` counters, recorded outside any lock | Counter assertions in the concurrency tests |

No global lock: different parties never contend, and heartbeats and chat never wait on membership or playback writes.

`HighConcurrencyTest` stress-tests every API with 50 threads: joins/leaves/churn, playback command races (including a
transition-chain check under a moving clock), heartbeats during changing commands, chat ordering, a random mixed
workload across parties, and isolation between parties.

## Project layout
```
src/main/java/
  model/          immutable domain types (records)
  service/        WatchPartyService, PlaybackSyncService, PartyChatService
  store/          in-memory repositories (content, parties, playback, messages)
  exception/      domain exceptions
  observability/  metrics counters
  Main.java       demo driver
src/test/java/
  model/          PlaybackStateTest (pure anchor math)
  service/        one test class per service (happy path, validation, edge cases, concurrency)
                  HighConcurrencyTest (50-thread stress tests across all APIs)
  store/          InMemoryPartyStoreTest
  testutil/       ConcurrencyTestUtil (contention tests), MutableClock (time control)
```

## Design
See [DESIGN.md](DESIGN.md) for requirements, assumptions, the playback sync model, the concurrency model, and how this
scales beyond a single process.

## Known limitations / next steps
- In-memory only; no persistence. State is lost on restart.
- No HTTP/WebSocket layer: clients pull messages and send heartbeats by calling services directly.
- No event push yet: `PartyEventPublisher` (playback/join/chat events to devices) from DESIGN.md is not implemented.
- Single process: cross-node fan-out, Redis and Cassandra are described in DESIGN.md, not implemented.
- Chat keeps only the last N messages per party in memory. A client more than N messages behind silently gets
  only the newest N (no "you missed messages" signal yet).
- Playback commands check "is host?" with a lock-free read of the party, separately from the playback
  compare-and-set. A host handoff racing a command may let the old host land one last command
  (availability over consistency). A fix is to bind host identity into the playback version.
