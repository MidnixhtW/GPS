# Hub core: decisions and open items from the build

## Decisions made during the build
- Tile test value corrected to y=1540 (the plan's 1539 was a hand-calculation error).
- `anyhow` and `async-trait` crates allowed.
- Example config listens on 0.0.0.0:8080.
- Boundary test strengthened to submit a raw coordinate that rounds across a tile edge.
- Votes on official (government) incidents are accepted but change nothing; the feed is the authority.
- Official incident ids are stable (UUIDv5 of feed, type, location); times are the fetch minute.
- A report that merges into a nearby one returns 201 with the existing id (documented in README).
- Optional `source` config field shows the source-code link in the server info (AGPL §13).
- A feed's incidents are dropped after 24 h with no successful fetch.

## Open items (not blocking)
- Merge lookup does not wrap across the antimeridian.
- Out-of-order speed bucket insert path untested; poisoned-mutex unwrap in speeds.rs.
- No cap on distinct rate-limit keys per hour (reverse proxy in plan 2 helps).
- Coverage polygon coordinates not validated beyond type.
- Rate limit counted after validation for reports, before validation for speeds.
- Feed client follows redirects; consider refusing http:// URLs that carry an API key.
- Feed fetch size cap and key attachment have no tests.
- Poll interval uses default burst on missed ticks; purge errors share one message; no dependency-cache layer in the Dockerfile.
- `is_removed` u32 overflow at ~4 billion votes.
- Staleness clock for feeds resets on restart.
- Docker image build not yet verified (no Docker daemon in the build environment).
