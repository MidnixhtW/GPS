# Real-host checks

These steps cannot run in the build container (no Docker daemon with registry
access, no route to Geofabrik, 511GA, Let's Encrypt). Work through them on the
first real host and record measured times and sizes here.

- [ ] `docker compose -f bundle/docker-compose.yml build` succeeds for `router`, `photon`, `builder`, `hub` (and `tiles`); the router and photon health checks turn healthy (photon's check uses `wget`; confirm the Temurin image has it)
