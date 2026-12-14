# Decisions made by the project-owner stand-in

Each line is a decision the stand-in skill made for the owner. Reverse any of them by saying so.

- 2026-12-14 — Server bundle first region → Georgia (owner said so directly) — recorded for reference
- 2026-12-14 — App design: share road speeds on or off by default? → On, with a visible switch on the first-run location screen and in Settings — judgment call: traffic depends on it and spec rule 5 already makes speeds unlinkable; shown up front so it is a choice, not a buried default
- 2026-12-14 — App design: remember recent destinations? → Off by default; when on, kept on the phone only — rule 3 of "How to decide" (more private)
- 2026-12-14 — App design: Report from the map screen too, not only while navigating? → Yes, same sheet — judgment call: useful when parked, sends nothing new
- 2026-12-14 — App design: what happens when a "Still there?" or faster-route prompt gets no answer? → Close after 10 s; send nothing / keep current route — more private and the safe default while driving
- 2026-12-14 — App design: switch to a faster route automatically? → No, offer it with Keep / Switch — matches the spec's "offers a faster route"
- 2026-12-14 — App design: confirm reports before sending? → No dialog; hold the report on the phone for a 5 s Undo, then send — fewer distractions, and Undo never needs a second request
- 2026-12-14 — App design: how does first run show what each server covers without contacting every server? → The bundled community list file carries each server's name, area name and coverage outline — follows "choosing a server contacts no one but that server"
- 2026-12-14 — App design: how is a manually added second server used? → Only inside its own area, only after the user adds it; the app never picks one — follows "no automatic server switching" and "a user can add a second server manually"
- 2026-12-14 — App design: typeface? → Atkinson Hyperlegible Next, bundled (OFL) — judgment call: legibility at a glance; no font download
- 2026-12-14 — App design: Auto theme trigger? → Sunrise/sunset computed on the phone — no network, no light-sensor flicker
- 2026-12-14 — App UX design doc and mockup → Approved — serves the goals, follows the privacy rules and screen list
