# Design: WatchParty

Follow-up to the JioHotstar design round. This is an **in-memory, single-process** implementation of the core
of the design: membership, synchronized playback, chat/emoji, and metrics. The distributed parts discussed in the
interview (gateways, Cassandra, caching, consistent hashing) are described in "Scaling beyond one process" and are not coded.

## Functional requirements
1. A user creates a watch party for one content item (VOD or live). The creator becomes the **host** and gets an **invite link**.
2. Anyone with the link can join. **Late joiners start at the party's current playback position.**
3. Participants can leave. When the last participant leaves, the party ends.
4. A user can join from several devices, up to `maxDevicesPerUser` (default 3).
5. The host controls playback: play, pause, seek (VOD only).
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
PlaybackState(status PLAYING|PAUSED, positionAtAnchorMs, anchorTime, version)

position(now) = PLAYING ? positionAtAnchorMs + (now - anchorTime)   // clamped to [0, duration] for VOD
                        : positionAtAnchorMs
```

- **Late join:** compute `position(clock.now())`. No special case.
- **Play / pause / seek** replace the anchor and increment `version`. A command must carry the version it was based on.
  If that version is stale, it is rejected (`StalePlaybackVersionException`), so concurrent controls never silently overwrite each other.
- **Heartbeat:** a device reports its position. The server returns `IN_SYNC`, or `SEEK` to the expected position when drift > threshold.
- **Live:** the anchor is the stream start, and the status is always PLAYING. Same formula, no pause/seek.
- **Why:** no background threads, no clock drift on the server, O(1) state per party, trivially testable with `MutableClock`.
  In production the anchor is tiny and lives in Redis. Clients receive it on change via push and compute the position locally.

## External interfaces (in-memory now, real backend later)
| Interface | Production backend | Holds |
|---|---|---|
| `PartyStore` | Postgres | parties, participants |
| `PlaybackStateStore` | Redis | playback anchor + version per party |
| `MessageStore` | Cassandra | chat/emoji, ordered per party |
| `ContentCatalog` | Content service | VOD/live metadata |
| `PartyEventPublisher` | WebSocket gateway + Redis pub/sub | pushes playback/join/chat events to devices |
| `WatchPartyMetrics` | Metrics pipeline | counters |
| `Clock` | System time | time (controllable in tests) |

## Core entities (code)
| Type | Kind | Fields |
|---|---|---|
| `Content` | record | contentId, title, `ContentType` (VOD/LIVE), durationMs (VOD), liveStartedAt (LIVE) |
| `WatchParty` | record | partyId, inviteCode, contentId, hostUserId, createdAt, `PartyStatus` |
| `Participant` | record | userId, deviceId, joinedAt |
| `PlaybackState` | record | status, positionAtAnchorMs, anchorTime, version; `positionAt(Instant)` |
| `PartyMessage` | record | seq, partyId, userId, `MessageType` (CHAT/EMOJI), body, sentAt |
| `SyncAdvice` | record | expectedPositionMs, driftMs, action (IN_SYNC/SEEK), version |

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
| Many devices of one user join at once | All membership changes for a party run inside one `ConcurrentHashMap.compute` on that party's entry (a per-party lock, no global lock) | Exactly `maxDevicesPerUser` succeed |
| Join vs. last leave / party ending | Same per-party `compute`; an ended party rejects joins | Never a participant in an ENDED party |
| Two playback commands at once | Compare-and-set on `version` via `compute` on the party's entry in `PlaybackStateStore` | Exactly one command per version wins; version increases by 1 per success |
| Concurrent chat/emoji | Separate store: per-party `AtomicLong` sequence + bounded deque, **not** behind the membership lock | Sequences unique and gapless; nothing lost (within the cap) |
| Metrics | `LongAdder` counters | Counts match operations performed |

Party state is **immutable records replaced atomically**: readers never see a half-updated party and need no lock.

## Project structure
```
src/main/java/
  Main.java                         demo: create, join late, pause/seek, heartbeat drift, chat
  model/        Content, ContentType, WatchParty, PartyStatus, Participant, PlaybackState,
                PlaybackStatus, PlaybackCommand, PartyMessage, MessageType, SyncAdvice, SyncAction
  store/        ContentCatalog + InMemoryContentCatalog
                PartyStore + InMemoryPartyStore          (party, participants)
                PlaybackStateStore + InMemoryPlaybackStateStore (anchor + version per party)
                MessageStore + InMemoryMessageStore      (per-party sequence + bounded buffer)
  service/      WatchPartyService + DefaultWatchPartyService
                PlaybackSyncService + DefaultPlaybackSyncService
                PartyChatService + DefaultPartyChatService
                WatchPartyConfig (maxDevicesPerUser, driftThresholdMs, messageBufferSize, linkBaseUrl)
  exception/    WatchPartyException (base), PartyNotFoundException, PartyEndedException,
                NotAParticipantException, NotHostException, DeviceLimitExceededException,
                StalePlaybackVersionException, UnsupportedPlaybackCommandException
  service/      PartyEventPublisher + InMemoryPartyEventPublisher (records events; tests assert on them)
  observability/ WatchPartyMetrics + InMemoryWatchPartyMetrics (LongAdder counters)
src/test/java/
  service/      WatchPartyServiceTest, PlaybackSyncServiceTest, PartyChatServiceTest
  model/        PlaybackStateTest (pure anchor math)
  testutil/     ConcurrencyTestUtil, MutableClock
```

## Implementation plan (thin slices, each ends green)
1. **Create & get party:** content catalog, invite link, `get`. Tests: happy path, unknown content.
2. **Join / leave / multi-device:** device limit, host handoff, party ends when empty. Concurrency test on the device limit.
3. **Playback sync:** `PlaybackState` anchor math, host-only play/pause/seek with versions, late join, live rules. Concurrency test on versions.
4. **Heartbeat drift correction** + metrics counters.
5. **Chat & emoji:** ordered sequence, bounded buffer, `messagesAfter`. Concurrency test on sequences.
6. **Main demo, README, final DESIGN summary.**

Slices 1–3 are the must-have core. 4–6 are added if time allows, in that order.

## Scaling beyond one process (discussion only)
- **Real-time connections:** clients hold WebSockets to a gateway tier. Route by `partyId` with consistent hashing so a party's
  sockets mostly land on few nodes. Fan-out to other nodes via pub/sub (Redis/Kafka) keyed by party.
- **Party + playback state:** small and hot, so it lives in Redis (anchor + version, compare-and-set via Lua/`WATCH`). The source of record is a relational DB
  (users, parties, membership), matching the schema from the round.
- **Chat:** high write and read throughput, so Cassandra partitioned by `party_id`, clustered by a snowflake ID (time-ordered).
- **Video:** served from the CDN as today. The party only syncs the *position*, never the bytes. Live uses the HLS/DASH live edge.
- **Traffic spikes (e.g. a cricket final):** aggregate emoji per party per second (send counts, not every event), rate-limit chat
  per user, and autoscale gateways. Load-test with simulated parties of realistic sizes before big events.
- **Metrics:** counters exported to the metrics pipeline. Heartbeat drift distribution is the key sync-quality signal.

## Out of scope
Persistence, auth, HTTP/WebSocket layer, video delivery, scheduled parties, moderation.
