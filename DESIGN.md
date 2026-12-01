# Design: WatchParty

Follow-up to the JioHotstar design round. This is an **in-memory, single-process** implementation of the core
of the design: membership, synchronized playback, chat/emoji, and metrics. The distributed parts discussed in the
interview (gateways, Cassandra, caching, consistent hashing) are described in "Scaling beyond one process" and are not coded.

## Functional requirements
1. A user creates a watch party for one content item (VOD or live). The creator becomes the **host** and gets an **invite link**.
2. Anyone with the link can join. **Late joiners start at the party's current playback position.**
3. Participants can leave. When the last participant leaves, the party ends.
4. A user can join from several devices, up to `maxDevicesPerUser` (default 3).
5. The host controls playback: play, and pause/seek (VOD only).
6. All participants stay at the same playback position. Devices send heartbeats and are told to correct drift.
7. Participants send chat messages and emoji reactions, and everyone sees them in the same order.
8. Metrics: parties created, active participants, joins accepted/rejected, messages sent, heartbeats, drift corrections.

## Non-functional requirements
- **Availability over consistency.** A participant list a few seconds stale is acceptable.
- **Playback drift stays under 2s** between participants (threshold configurable).
- **Chat/emoji are low latency** and never wait behind membership or playback updates.
- Thread-safe under concurrent access. Memory is bounded (chat keeps the last 500 messages per party).
- Deterministic tests: time is injected via `java.time.Clock`.

## Assumptions (decided after the interview)
- Only the **host** can play/pause/seek. If the host leaves, host passes to the earliest-joined remaining participant.
- **Live content:** the position follows the live stream (time since the stream started). Pause and seek are rejected.
- **Device limit:** joining from device N+1 is rejected (`DeviceLimitExceededException`). Re-joining from the same device is a no-op.
- The invite link carries a random **invite code**, separate from the internal party ID.
- Clients **pull** new messages with "everything after sequence X". In production this is a WebSocket push.
- Statuses in code are `ONGOING` and `ENDED` only. Scheduled parties are out of scope.
- Users are not modelled beyond a `userId` string. Auth is out of scope.

## Playback sync: the anchor model
The server does **not** tick a cursor every second. It stores one fact, the *anchor*, and computes the position on demand:

```
PlaybackState(status PLAYING|PAUSED, positionAtAnchorMs, anchorTime, version, durationMs)

position(now) = PLAYING ? positionAtAnchorMs + (now - anchorTime)   // clamped to [0, durationMs]
                        : positionAtAnchorMs
```

- **VOD starts PAUSED at 0** (version 0); the host presses play.
- **Late join:** compute `position(clock.now())`. No special case.
- **Play / pause / seek** replace the anchor and increment `version`. A command must carry the version it was based on.
  If that version is stale, it is rejected (`StalePlaybackVersionException`), so concurrent controls never silently overwrite each other.
- **Repeated PLAY (while playing) or PAUSE (while paused) is an idempotent no-op:** it returns the current state with no
  version bump, and is checked *before* the version, so double-taps and retries with a stale version succeed harmlessly.
  SEEK always re-anchors.
- **Heartbeat:** a device reports its position. The server returns `IN_SYNC`, or `SEEK` to the expected position when drift > threshold.
- **Live:** the anchor is the stream start, the status is always PLAYING and `durationMs` is unbounded. Same formula, no pause/seek.
- **Why:** no background threads, no clock drift on the server, O(1) state per party, trivially testable with `MutableClock`.
  In production the anchor is tiny and lives in Redis. Clients receive it on change via push and compute the position locally.

## External interfaces (in-memory now, real backend later)
| Interface | Production backend | Holds |
|---|---|---|
| `PartyStore` | Postgres | parties, participants |
| `PlaybackStateStore` | Redis | playback anchor + version per party |
| `MessageStore` | Cassandra | chat/emoji, ordered per party |
| `ContentCatalog` | Content service | VOD/live metadata |
| `PartyEventPublisher` (**not implemented**) | WebSocket gateway + Redis pub/sub | pushes playback/join/chat events to devices |
| `WatchPartyMetrics` | Metrics pipeline | counters |
| `Clock` | System time | time (controllable in tests) |

## Core entities (code)
| Type | Kind | Fields |
|---|---|---|
| `Content` | record | contentId, title, `ContentType` (VOD/LIVE), durationMs (VOD), liveStartedAt (LIVE) |
| `WatchParty` | record | partyId, inviteCode, contentId, hostUserId, createdAt, `PartyStatus` |
| `Participant` | record | userId, deviceId, joinedAt |
| `PartySnapshot` | record | party + participants (join order); the unit replaced atomically |
| `PlaybackState` | record | status, positionAtAnchorMs, anchorTime, version, durationMs; `positionAt(Instant)`, `play`/`pause`/`seek` |
| `PartyMessage` | record | seq, partyId, userId, `MessageType` (CHAT/EMOJI), body, sentAt |
| `SyncAdvice` | record | expectedPositionMs, driftMs, action (IN_SYNC/SEEK), version |
| `CreatedParty` / `JoinResult` | record | party + invite link / party + playback + start positionMs |

## API → service mapping
| REST | Service method |
|---|---|
| `POST /watch_party` `{contentId}` | `WatchPartyService.create(userId, contentId)` → party + link |
| `GET /watch_party/{id}` | `WatchPartyService.get(partyId)` |
| `POST /watch_party/join/{inviteCode}` `{deviceId}` | `WatchPartyService.join(inviteCode, userId, deviceId)` → party + current playback |
| `POST /watch_party/{id}/leave` `{deviceId}` | `WatchPartyService.leave(partyId, userId, deviceId)` |
| `GET /watch_party/{id}/participants` | `WatchPartyService.participants(partyId)` |
| `GET /watch_party/{id}/playback` | `PlaybackSyncService.current(partyId)` |
| `POST /watch_party/{id}/playback` `{command, positionMs?, expectedVersion}` | `PlaybackSyncService.control(...)` |
| `POST /watch_party/{id}/heartbeat` `{deviceId, positionMs}` | `PlaybackSyncService.heartbeat(...)` → `SyncAdvice` |
| `POST /watch_party/{id}/chat` / `.../emoji` | `PartyChatService.sendChat(...)` / `sendEmoji(...)` |
| `GET /watch_party/{id}/messages?afterSeq=` | `PartyChatService.messagesAfter(partyId, afterSeq)` |

## Concurrency model
| Race | Mechanism | Test asserts |
|---|---|---|
| Many devices of one user join at once | All membership changes for a party run inside one `ConcurrentHashMap.computeIfPresent` on that party's entry (a per-party lock, no global lock) | Exactly `maxDevicesPerUser` succeed |
| Join vs. last leave / party ending | Same per-party `compute`; an ended party rejects joins | Never a participant in an ENDED party |
| Two playback commands at once | No-op check, then compare-and-set on `version`, inside one `computeIfPresent` on the party's entry in `PlaybackStateStore` | Exactly one state per version; versions gapless; each version a valid transition from the previous |
| Concurrent chat/emoji | Separate store, **not** behind the membership lock: per-party `ReentrantReadWriteLock`. Seq assignment + append happen in one step under the write lock (an `AtomicLong` alone could expose seq N+1 before N, and a poller would skip N); polls share the read lock | Sequences unique and gapless; buffer keeps the newest in order; polling readers never see gaps |
| Metrics | `LongAdder` counters | Counts match operations performed |

Party state is **immutable records replaced atomically**: readers (heartbeat, chat membership check, playback host
check) never see a half-updated party and need no lock. Known trade-off: the host check is a lock-free read separate
from the playback CAS, so a racing host handoff may let the old host land one last command (see README).
All of the above is also stress-tested with 50 threads in `HighConcurrencyTest`.

## Project structure
```
src/main/java/
  Main.java                         demo: create, join late, pause/seek, heartbeat drift, chat, device limit, host handoff
  model/        Content, ContentType, WatchParty, PartyStatus, Participant, PartySnapshot, CreatedParty, JoinResult,
                PlaybackState, PlaybackStatus, PlaybackCommand, PartyMessage, MessageType, SyncAdvice, SyncAction
  store/        ContentCatalog + InMemoryContentCatalog
                PartyStore + InMemoryPartyStore                  (party + participants, invite-code index)
                PlaybackStateStore + InMemoryPlaybackStateStore  (anchor + version per party)
                MessageStore + InMemoryMessageStore              (per-party RW-locked bounded log)
  service/      WatchPartyService + DefaultWatchPartyService
                PlaybackSyncService + DefaultPlaybackSyncService
                PartyChatService + DefaultPartyChatService
                WatchPartyConfig (maxDevicesPerUser, driftThresholdMs, messageBufferSize, linkBaseUrl), Validation
  exception/    WatchPartyException (base), ContentNotFoundException, PartyNotFoundException, PartyEndedException,
                NotAParticipantException, NotHostException, DeviceLimitExceededException,
                StalePlaybackVersionException, UnsupportedPlaybackCommandException
  observability/ WatchPartyMetrics + InMemoryWatchPartyMetrics (LongAdder counters)
src/test/java/
  model/        PlaybackStateTest (pure anchor math)
  service/      WatchPartyServiceTest, PlaybackSyncServiceTest, PartyChatServiceTest,
                HighConcurrencyTest (50-thread stress tests across all APIs)
  store/        InMemoryPartyStoreTest
  testutil/     ConcurrencyTestUtil, MutableClock
```

## Build order
Built as thin vertical slices, one commit each, every step green:
1. Create & get party (content catalog, invite link).
2. Join / leave / multi-device, host handoff, party ends when empty.
3. Playback sync (anchor model, versioned host commands, late join, live rules); then repeated play/pause made idempotent.
4. Heartbeat drift correction + metrics counters.
5. Chat & emoji (gapless per-party sequence, bounded buffer, `messagesAfter`).
6. Main demo and README; then `HighConcurrencyTest`.

## Scaling beyond one process (discussion only)
- **Real-time connections:** clients hold WebSockets to a gateway tier. Route by `partyId` with consistent hashing so a party's
  sockets mostly land on few nodes. Fan-out to other nodes via pub/sub (Redis/Kafka) keyed by party.
- **Party + playback state:** small and hot, so it lives in Redis (anchor + version, compare-and-set via Lua/`WATCH`). The source of record is a relational DB
  (users, parties, membership), matching the schema from the round.
- **Chat:** high write and read throughput, so Cassandra partitioned by `party_id`, clustered by a snowflake ID (time-ordered).
  Snowflake IDs are ordered but not gapless (unlike the in-memory seq); clients still read "everything after X".
- **Video:** served from the CDN as today. The party only syncs the *position*, never the bytes. Live uses the HLS/DASH live edge.
- **Traffic spikes (e.g. a cricket final):** aggregate emoji per party per second (send counts, not every event), rate-limit chat
  per user, and autoscale gateways. Load-test with simulated parties of realistic sizes before big events.
- **Metrics:** counters exported to the metrics pipeline. Heartbeat drift distribution is the key sync-quality signal.

## Out of scope
Persistence, auth, HTTP/WebSocket layer, video delivery, scheduled parties, moderation.
