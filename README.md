# <Service Name>

One-line summary of what this service does.

## Run
Requires JDK 17+.
```bash
./gradlew test   # run all tests
./gradlew run    # run the demo scenario in Main.java
```

## What's implemented
- [ ] Feature 1
- [ ] Feature 2
- [ ] Thread-safe under concurrent access (see concurrency tests)

## Project layout
```
src/main/java/
  model/          immutable domain types (records)
  service/        services
  store/          in-memory repositories
  exception/      domain exceptions
  observability/  metrics / logging hooks
  Main.java       demo driver
src/test/java/
  testutil/       ConcurrencyTestUtil (contention tests), MutableClock (time control)
```

## Design
See [DESIGN.md](DESIGN.md) for requirements, assumptions, the concurrency model, and how this scales
beyond a single process.

## Known limitations / next steps
- In-memory only; no persistence.
- 
