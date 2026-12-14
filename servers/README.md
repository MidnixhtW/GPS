# Community server list

`community.json` is the list of Private Nav servers shown on first run and in Settings > Servers.

- It is copied into the Android app at build time. The app never downloads it, so choosing a server
  contacts no one but that server.
- Each entry carries the server's name, address, area name and coverage outline (GeoJSON Polygon or
  MultiPolygon, `[lon, lat]` order), so the app can show what a server covers without contacting it.
- New entries need the project owner's approval.
- The current `georgia.privatenav.example` entry is a placeholder: `.example` addresses never resolve.
  Replace it with the real Georgia server once one is running.
