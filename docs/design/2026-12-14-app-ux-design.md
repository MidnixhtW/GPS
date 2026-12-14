# Private Nav: Android App UX Design

*Status: approved by the project-owner stand-in (see docs/decisions/owner-proxy-log.md). Date: 2026-12-14.*
*Binding inputs: docs/superpowers/specs/2026-12-14-private-nav-design.md (goals, anti-goals, privacy rules, threat model, screen list).*

Clickable mockup: `docs/design/app-mockup/index.html` (one self-contained file, no network requests, stylised SVG map, Day/Night switch). Screenshots of every screen in both themes: `docs/design/app-mockup/screens/<screen>-<day|night>.png` (deviceScaleFactor 2).

## 1. How this was made

Skills run in order, each applied:

| Skill | What it contributed |
|---|---|
| design-council:design-council | The direction in section 2: the map is the room, driving is a different room, the UI borrows road-sign language, delight only where it also works. |
| app-ui-design:app-ui-design | Material 3 structure, token set (color, type, spacing, radius, elevation), 48 dp floor, dark theme that isn't inverted. |
| design-skills:interaction-design | Report flow, "Still there?" and faster-route prompts as timed microinteractions, undo instead of confirm, the navigation state machine (section 6). |
| design-skills:ux-writing | All copy (section 7) and the What We Send screen. |
| frontend-design:frontend-design | Visual identity: guide-sign green, warning yellow, route blue; avoided generated-page defaults (no cream/terracotta, no middle-dot meta strings, no all-caps eyebrows). |
| design-skills:accessibility-audit | Automated target-size and accessible-name sweep over all 23 screens, contrast math for 38 color pairs, fixes (section 8). |
| design-skills:design-critique | Heuristic critique of the result, then fixes (section 9). |

No skill failed to load.

## 2. Principles

The council's five lenses, settled into rules for this app:

1. **Two rooms.** Planning (map, search, preview, settings) is calm and roomy. Driving is a different room: three type sizes only (48 / 28 / 20 sp), the fewest controls, everything at the edges, the map in the middle. (Hadid)
2. **Speak road signs.** People already read road signs at speed. The next-turn card is a green guide sign with white type. Report is warning-sign yellow. Report badges borrow sign shapes: circle (crash, police), diamond (hazard, construction, stalled car), octagon (road closed). Your route is the only blue line. (Ive: material truth; Norman: existing mental model)
3. **Glance, then act with one tap.** No action while driving needs reading. Every driving action is one tap on a target at least 64 dp; the Report button is 88 dp. Prompts are spoken aloud and time out on their own. (Norman, Fitts)
4. **Undo, don't confirm.** Reports and ending a trip happen at once, with Undo/Resume for a few seconds. No "Are you sure?" while moving. (Interaction design: modeless feedback)
5. **Say who you're talking to.** The server's name is visible on the map (server chip), in search, in every coverage message, and on What We Send. The chip is also the door to What We Send. (Ingels: dual-purpose element; spec privacy rule 7)
6. **Nothing that isn't navigation.** No account, profile, points, ads, feed, or social anything. Settings is one short page. (Rams; spec anti-goals)
7. **End quietly.** Arrival says "You've arrived" and "Private Nav keeps no record of this trip." (Peak-end rule; it restates the reason the app exists.)

## 3. Design tokens

### Color

| Token | Day | Night | Use |
|---|---|---|---|
| surface | #FFFFFF | #1A2420 | Sheets, cards, pages |
| surface-2 | #EEF2EF | #222E29 | Tonal buttons, list fills |
| surface-3 | #E2E8E4 | #2C3A34 | Chips, inactive tags |
| on-surface | #16201C | #E6ECE8 | Primary text |
| on-surface-2 | #4A5752 | #A9B5AF | Secondary text |
| outline | #C3CCC7 | #43514A | Borders, dividers |
| guide | #0A6B45 | #0B5E3D | Next-turn sign, primary buttons, selected states |
| on-guide | #FFFFFF | #F2F7F4 | Text on guide |
| report | #FFC629 | #F5BE1F | Report button (with 2.5 dp dark ring) |
| on-report | #1D1A10 | #1D1A10 | Text and glyph on report |
| route / route-casing | #2F5BEA / #1D3FB0 | #7F9CFF / #3E5BC4 | Your route |
| route-alt | #9AA6B2 | #5B6873 | Alternative route |
| slow | #B87200 | #F0A92A | Slow traffic: solid on roads, dashed over your route |
| jam | #D23B2E | #FF7866 | Stopped traffic: always dashed |
| crash / police / hazard / construction / closed / stalled | #C62F28 / #2856D0 / #F2B705 / #E8650F / #B3221B / #6E4FC4 | #E0473F / #4C78F0 / #F2B705 / #EE7425 / #D23A31 / #8C70E0 | Report badges |
| danger | #B3261E | #F2B8B5 | End trip |
| map land / park / water | #E7ECE5 / #CBE2C3 / #AFD0E6 | #131B18 / #17281E / #10263A | Map base |
| map road / minor / highway | #FFFFFF / #F6F7F3 / #FBE29A | #34413B / #222D28 / #4A3F22 | Map roads |

Night is a desaturated dark green-grey, not black and not inverted. Day map is low-chroma so route, traffic and reports are the only saturated things on it. Theme "Auto" switches at local sunset and sunrise, computed on the phone (no network).

### Type

Typeface: **Atkinson Hyperlegible Next** (SIL Open Font License, bundled in the APK; designed for low-vision legibility, with distinct 0/O, 1/l/I). Tabular numbers everywhere. The mockup falls back to Inter because it can't load fonts.

| Role | Size / weight | Where |
|---|---|---|
| drive-xl | 48 sp / 800 | Distance to next turn |
| drive-l | 28 sp / 800 | Time left, prompt questions |
| drive-m | 20 sp / 600 | Street name, prompt subject, trip details |
| head | 28 sp / 800 | Page titles on first run |
| title | 22 sp / 700 | App bar, sheet titles |
| body | 16 sp / 400 | Everything else (minimum body size) |
| label | 14 sp / 600 | Secondary lines, notes |

Font scaling: planning screens scale fully to 200%. Driving text scales to 130% at most (it already starts at 20 to 48 sp); the street name truncates with an ellipsis, the distance never truncates.

### Spacing, radius, elevation

- Spacing: 4, 8, 12, 16, 24, 32, 48 dp. Screen edge margin 16 dp (12 dp for floating map controls).
- Radius: sm 8, md 12, lg 20, xl 28 (sheets, turn sign corners), full (pills, round buttons).
- Elevation: one shadow for floating controls (`0 2 10 / 18%` day, `0 2 12 / 55%` night), one stronger for prompts. No other shadows.
- Motion: 200 ms for sheets and prompts; prompt timers are a thin draining bar. Reduced-motion turns the bar off (timers still run).

### Targets

| Context | Minimum |
|---|---|
| Anywhere | 48 × 48 dp |
| While driving | 64 × 64 dp |
| Report (driving) | 88 dp round |
| Report tiles | ~150 × 112 dp |
| Yes / Gone, Keep / Switch | full half-width × 72 dp |

## 4. Components

- **Search bar**: 60 dp pill, "Where to?", settings button inside on the right.
- **Server chip**: shield icon + server name; opens What We Send.
- **Report button**: yellow circle with warning glyph and the word "Report" (72 dp on the map, 88 dp while driving), dark ring so it holds 3:1 against a light map.
- **Report badge**: sign-shaped (circle / diamond / octagon) with a glyph and white ring. Official reports get an extra outer ring on the map and say "From Georgia DOT" (the feed's name) in their details.
- **Turn sign**: green card at top. Arrow 72 dp, distance (drive-xl), maneuver (24 sp bold), street name (one line). Lane row when the map has lanes: active lane filled white.
- **Speed**: current speed in an 80 dp disc, speed limit sign next to it when OSM has a limit (US style for miles, round EU style for kilometers).
- **Trip bar**: End (left), time left + distance + arrival (center), whole-route view (right). 64 dp buttons.
- **Prompt**: bottom card in the trip bar's place. Badge, subject, question, two equal buttons, draining timer bar. All driving interruptions use this one spot.
- **Route card**: time (28 sp), tag (Fastest / +3 min), distance and road, chips for incidents and slowdowns written in words.
- **Banner**: icon + bold title + plain sentence + one action. Used for coverage and errors.
- **List item, switch, segmented button, text field**: Material 3 shapes, 64 dp rows, labels above fields.

## 5. Screens

Each screen is in the mockup (left rail) in Day and Night.

| Screen | Layout | States designed |
|---|---|---|
| **First run: Welcome** | Guide-sign hero "Private Nav / Directions that don't track you", three plain promises, Get started. | |
| **First run: Choose a server** | Bundled community list (name + area), "Use another server", note that choosing contacts only that server, primary button names the choice. | none selected (button disabled: "Choose a server"), selected |
| **First run: Allow location** | Why location is needed, when it leaves the phone, Share road speeds switch (on), link to What We Send, Allow location / Not now. | Not now: map works, centered on server area; blue dot absent |
| **Map** | Full-bleed map; search bar; server chip; Report (bottom left, thumb side for most right-hand drivers' passengers and parked use); Locate (bottom right); OSM credit. | resting, report details sheet, server unreachable (banner + Try again), trip ended (Resume) |
| **Search** | Field with back; results with distance; outside-area results marked with the coverage icon and "Outside Georgia Community's area"; note "Searches go to Georgia Community and nowhere else. Nothing you search is saved." | empty, typing, results, no results, offline |
| **Report details** | Sheet: badge, type, "Reported 12 min ago. Last confirmed 4 min ago.", source line, Still there? Gone / Yes. | driver report, official report (source named, no vote buttons for official closures) |
| **Route preview** | Map fitted above the sheet; up to 3 route cards; Go (72 dp). | one route, alternatives, outside coverage (banner + hatched map area labelled "Outside your server's area"), route error |
| **Navigating** | Turn sign top, voice button right, speed bottom left, Report bottom right, trip bar bottom. Map heading-up, following. | normal, report sheet, report sent (Undo), Still there?, faster route, left server area, outside area, arrived, off route, server unreachable |
| **Settings** | Server, What we send, Voice guidance (All / Alerts only / Off), Voice, Units, Map colors (Auto / Day / Night), Share road speeds, Remember recent places, Map data credit, Source code. | |
| **Servers** | Your servers; add by address (Check → found card with name, area, logging, Add this server); community list with Add / Added. | checking, found, not reachable, not a Private Nav server, outside-area second server |
| **What We Send** | One sentence naming the server; seven "when → what" rows; Never sent box; What the server could see. | |

## 6. Interaction flows

### Navigation state machine

```
[Preview] --Go--> [Guiding]
[Guiding] --approach report (~0.3 mi ahead)--> [Asking: Still there?] --Yes/Gone/10 s--> [Guiding]
[Guiding] --faster route found (check every few min)--> [Offering: Faster route] --Switch--> [Guiding(new route)]
                                                                                  --Keep/10 s--> [Guiding]
[Guiding] --tap Report--> [Reporting] --tap type--> [Sent: Undo 5 s] --5 s--> [Guiding]
                                                                     --Undo--> [Guiding] (nothing sent)
                                      --Cancel/scrim/10 s--> [Guiding]
[Guiding] --off route, inside area--> [Rerouting] --> [Guiding]
[Guiding] --cross coverage edge--> [Notice: left area] --OK--> [Outside]
[Outside] --off route--> [Outside: "Head back to the blue line"] (no reroute)
[Outside] --re-enter area--> [Guiding] (spoken: "You're back in your server's area"; see Spoken wording below)
[Guiding|Outside] --server unreachable--> same state + pill "Can't reach Georgia Community. Reports and traffic paused." (directions continue)
[Guiding|Outside] --arrive--> [Arrived] --Done--> [Map]
[Guiding|Outside] --End--> [Map + "Trip ended" Resume 8 s]
```

Rules:
- Resume (from "Trip ended") opens route preview for the stops still ahead, with fresh routes from where you are now; it does not restart guidance directly. Starting a new trip, or arriving, drops the ended trip.
- Only one prompt at a time. Priority: left area > Still there? > faster route. A lower one waits; a Still there? that waits past the report is dropped.
- No prompt during the last 300 m before a maneuver; it waits until after the turn.
- Prompts never take focus from the turn sign; the sign stays above every sheet and scrim.

### Report (one tap to open, one tap to report)

1. Trigger: Report button (driving or map). Position and time are captured at this moment, so a slow choice still reports the right spot.
2. Sheet with six 2×3 tiles. One tap sends: type + location rounded to ~10 m + time rounded to the minute.
3. Feedback: prompt-spot card "Crash reported" with Undo for 5 s, plus a short tone. The reporter sees their own badge immediately; others see it after a second report or confirmation (spec anti-abuse).
4. The report waits on the phone during the 5 s Undo window and is sent only after it. Undo means nothing was ever sent, so there is no "withdraw" request to link to the report.
5. No answer in 10 s closes the sheet with nothing sent.
6. Outside the server's area the Report button is hidden and the pill explains why.

### "Still there?"

- Trigger: route passes within ~0.3 mi of a visible driver report, inside the area. Official reports are not asked about.
- Voice: "Crash reported ahead. Still there?" (bundled clips: type + "reported ahead" + "still there?").
- Gone (left) and Yes (right), equal size and weight, so the layout doesn't lean on the answer. 10 s timeout = no answer, nothing sent. Answer shows "Thanks. Marked gone." for 3 s.
- Asked at most once per report per trip.

### Faster route

- Offer, never switch silently. Says how much it saves and why ("Saves 6 min. Crash on your route."). Keep on the left, Switch on the right; timeout keeps the current route. Only offered when it saves at least 3 minutes or avoids a closure.

### Leaving coverage

- Before the trip: route preview banner and hatched map area.
- At the edge: one notice card (spoken: "You've left Georgia Community's area. Directions continue."), then a persistent pill "Outside your server's area". Directions keep running on the phone. Reports, traffic, Still there? and rerouting stop. The app does not switch servers.
- If the user has added a second server that covers the area, the app uses it there, because the user chose it. It still never picks one by itself.

## 7. Copy

Voice: plain, calm, specific, never cute. Sentence case. Name the server, not "the server", wherever there's room. Never "we track", "we care about your privacy" or other claims; say what happens.

| Where | Copy |
|---|---|
| Welcome | **Private Nav** / Directions that don't track you / Turn-by-turn directions, live traffic and hazard reports from other drivers. / No account, no phone number, no email. / No ads, no tracking, no trip history. / [Get started] / Free and open source |
| Choose a server | **Choose a server** / Your server gives you maps, search, routes and reports. Pick one that covers where you drive. You can change it later. / Use another server: Type its address / This list comes with the app. Choosing a server contacts only that server. / [Use Georgia Community] (disabled: [Choose a server]) |
| Location | **Allow location** / Private Nav uses your location on this phone to show where you are and to guide you. / It goes to Georgia Community only when you plan a route or send a report. It never goes anywhere else. / Share road speeds: Helps everyone see traffic. Each speed is sent on its own, never tied to you or your trip. / See exactly what we send / [Allow location] [Not now] |
| Location denied later | Location is off. Turn it on to see where you are and get directions. [Open settings] |
| Approximate location only (Android 12+) | Precise location is off. Private Nav needs it to show where you are and guide you. Turn it on in settings. [Open settings] (opens the app's settings page). Route preview: Precise location is off. Turn it on in settings to get directions. [Try again] |
| Map | Where to? / Report / © OpenStreetMap contributors |
| Server unreachable | **Can't reach Georgia Community** / Map areas you've already seen still show. Reports and traffic will come back when it does. [Try again] |
| Search empty | Search for an address or place. Nothing you search is saved. |
| Search no results | No places match "{query}". Check the spelling, or try a nearby street or town. |
| Search note | Searches go to Georgia Community and nowhere else. Nothing you search is saved. |
| Outside result | Outside Georgia Community's area |
| Report details | Crash / Reported 12 min ago. Last confirmed 4 min ago. / From drivers. *or* From Georgia DOT / Still there? [Gone] [Yes] |
| Route card | 14 min / Fastest / 6.2 mi via Ponce de Leon Ave / 1 crash reported / Slow for 3 min / 7.0 mi via North Ave. No reports. / [Go] |
| Route outside | **Part of this trip is outside Georgia Community's area** / Directions keep working there. Reports, traffic and rerouting stop at the edge. / Add another server |
| Route error | Couldn't find a route. Georgia Community didn't answer. [Try again] / No route found to this place by car. |
| Turn sign | 500 ft / Turn right / onto Ponce de Leon Ave |
| Trip bar | End / 14 min / 6.2 mi, arrive 9:55 |
| Report sheet | Report / At the spot where you opened this / Crash, Police, Hazard, Road closed, Construction, Stalled car / [Cancel] |
| Report sent | Crash reported [Undo] → Report canceled |
| Still there? | Crash reported ahead / Still there? [Gone] [Yes] → Thanks. Marked gone. / Thanks. Marked still there. |
| Faster route | Faster route / Saves 6 min. Crash on your route. [Keep] [Switch] → Switched to faster route |
| Off route | Rerouting… / Outside your server's area: You're off route. Rerouting isn't available here. Head back to the blue line. |
| Left area | **You've left Georgia Community's area** / Directions continue. Reports, traffic and rerouting are paused until you're back. [OK] / pill: Outside your server's area |
| Back in area | (pill for 4 s) You're back in Georgia Community's area. Spoken: "You're back in your server's area." |
| Arrived | Arrived / Piedmont Park / You've arrived / Private Nav keeps no record of this trip. [Done] |
| Trip ended | Trip ended [Resume] |
| Settings | Server / What we send: Exactly what leaves this phone, and where it goes / Driving / Voice guidance: All, Alerts only, Off / Voice / Units: Miles, Kilometers / Map colors: Auto, Day, Night / Privacy / Share road speeds: Helps everyone see traffic. Never tied to you or your trip. / Remember recent places: Kept on this phone only. Off by default. / About / Map data: © OpenStreetMap contributors / Source code: GPL-3.0 |
| Servers | Your servers / The app talks to a server only while you're inside its area. It never picks a server for you. / Add by address / Server address [Check] / Tri-County Nav: Covers …. Logs off. [Add this server] / Community list [Add] / Added / This list comes with the app. Adding a server contacts only that server. |
| Server check errors | Checking… / Couldn't reach that address. Check the spelling and try again. / That address isn't a Private Nav server. / This server doesn't say its logs are off. You can still add it. |

**TalkBack labels** (selection): Report button "Report something on the road"; tiles "Report crash" etc.; End "End trip"; overview "Show whole route"; voice "Voice guidance on. Tap to mute."; turn sign announced as one unit "Next turn: in 500 feet, turn right onto Ponce de Leon Ave"; lanes "Use the right lane"; speed "Your speed 34 miles per hour. Speed limit 35."; server chip "Connected to Georgia Community. See what we send."; map badges "Crash report. Open details."; prompts are `alertdialog`s whose label is the full question; toasts and banners are live `status` regions.

### What We Send (full text)

> **What We Send**
> Everything goes to one place: **Georgia Community** (georgia.privatenav.example). Nothing goes to anyone else.
>
> **When you search** — The words you type.
> **When you plan a route** — Your start and end points. The server needs them to find the way.
> **To draw the map** — Which map squares you're looking at.
> **To show reports** — Map squares along your route plus a few random ones nearby, so the list doesn't trace where you're going.
> **When you report** — What it is, where (rounded to about 30 feet), and when (rounded to the minute).
> **While you drive** — A piece of road and your speed on it. Each one is sent alone, 30 seconds to 5 minutes later. Never the first or last third of a mile of a trip. You can turn this off.
> **When you answer "Still there?"** — Which report, and your answer.
>
> **Never sent**: Your name, phone number or email. There is no account. / Any ID for you or this phone. / Your trip history. The app doesn't keep one. / Anything to advertisers, analytics or Google.
>
> **What the server could see**: The server sees your searches and route requests when you make them. It's set to keep no logs, but whoever runs it could change that. Choose a server run by people you trust.

(Units follow the Units setting: "about 10 meters", "the first or last 500 meters".) Each row maps to a privacy rule in the spec (2, 3, 4, 5); the last paragraph is the v1 threat model stated plainly.

## 8. Accessibility results

Method: scripted sweep with Playwright over all 23 screens (every button, input and role=button: size and accessible name), WCAG contrast math on 38 token pairs, and visual review of all 46 screenshots.

| Check | Result |
|---|---|
| Targets ≥ 48 dp everywhere | Pass after fix (map badges were 30 dp; added a 48 dp invisible hit area) |
| Targets ≥ 64 dp while driving | Pass after fix (report sheet Cancel was 56 dp, now 64) |
| Accessible names | Pass: every control has one |
| Text contrast (4.5:1) | Pass in both themes. Lowest: night white on guide 7.2, day secondary on surface-2 6.7, night secondary on surface-2 6.65 |
| Non-text contrast (3:1) | Fixed three failures: day Report yellow vs map 1.3 → dark 2.5 dp ring; day slow amber vs road 2.4 → #B87200 (3.9); night jam vs highway 2.7 → #FF7866 on #4A3F22 (4.0). Badge glyphs 3.8 to 9.6. |
| Sunlight | Day theme keeps all driving text ≥ 6.5:1 and uses heavy weights (800) for numbers. Turn sign is a saturated dark green, which holds up under glare better than a pale card. Auto theme uses sunrise/sunset, not ambient light, to avoid flicker under bridges. |
| Night | No pure white surfaces while driving; turn sign is a dark green; map land is near-black green. No bright full-screen flashes on prompts. |
| Color not the only signal | Report types: shape + glyph + color + label in sheet and details. Traffic: slow is solid / jam is dashed, and route cards say "Slow for 3 min". Coverage: hatch + dashed edge + text label. Selected route: 3 dp outline + "Fastest" tag. |
| No reading required to act | Every driving decision is announced by voice and answered with one tap on a large, iconed button; timeouts do the safe thing (send nothing, keep route). |
| Time limits (WCAG 2.2.1) | Timed prompts never send anything on timeout, so the limit removes no option; the same vote is available later from the report's badge. Undo lasts 5 s; trip Resume 8 s. |
| Reduced motion | Timer bars hidden; press-scale removed. |
| Font scaling | Planning screens to 200%; driving text capped at 130% (already large). |

Open item for build: verify TalkBack focus order on the driving screen (turn sign → prompt → trip bar → Report) on a device.

## 9. Critique and changes

Self-critique with Nielsen's heuristics and UX laws, after the first build:

| # | Finding | Heuristic / law | Severity | Change made |
|---|---|---|---|---|
| 1 | Report sheet's scrim dimmed the next-turn sign; the driver lost guidance while choosing. | H1 visibility | 3 | Turn sign now sits above every scrim and sheet. |
| 2 | Report sheet could stay open indefinitely while driving. | Interaction: modes | 3 | Sheet closes after 10 s with nothing sent. |
| 3 | End trip was one tap with no way back; easy to hit by accident at 64 dp. | H3 user control | 3 | "Trip ended" with Resume for 8 s, no dialog. |
| 4 | The report-sent toast floated over the speed and Report buttons. | Law of common region, H4 | 2 | Moved into the shared bottom prompt spot with a 64 dp Undo; Report hides during it. |
| 5 | Route preview map was hidden behind the route sheet. | H1, Krug "scanning" | 3 | Preview map refits the route into the space above the sheet. |
| 6 | Outside-area hatch used a color the SVG pattern couldn't resolve, rendering harsh black stripes. | H8 minimalism | 2 | Theme-aware hatch at 8 to 10% opacity plus a text label. |
| 7 | Speed widget peeked out from behind prompts. | H8 | 1 | Speed lifts above any prompt. |
| 8 | Paused (grey) Report button outside the area invited a tap that does nothing. | H5 error prevention | 2 | Report is hidden outside the area; the pill explains. |
| 9 | Long street names wrapped to three lines on the turn sign. | Glanceability | 2 | Street name is one line with ellipsis; maneuver on its own line. |
| 10 | Day map pins and Report button failed 3:1 against the light map. | WCAG 1.4.11 | 3 | Fixed (section 8). |
| 11 | "Server unreachable" was only designed for the map, not while driving. | H1 | 2 | Added the driving pill state to the state machine and copy. |

Council scores after changes (1 to 5): Ive material 4, Rams economy 4, Hadid flow 4, Ingels delight 3 (guide-sign welcome, server chip, quiet arrival), Norman clarity 5. Known weakness: delight is deliberately low; a driving app should be calm.

## 10. Decisions made for the owner

All logged in docs/decisions/owner-proxy-log.md. Summary: speed sharing on by default with a visible switch at first run; recent places off by default and on-device only; Report also available from the map; prompts time out to "no answer" / "keep route"; faster routes are offered, never automatic; the bundled community list carries each server's area so the app can show coverage without contacting anyone; a user-added second server is used only inside its own area; Atkinson Hyperlegible Next as the bundled typeface; theme Auto by on-device sunrise/sunset.

## 11. Left to the owner or the build

- **Project name.** "Private Nav" is the working name; the welcome sign is built to take any short name.
- **Voice names.** Settings lists voices by character ("Calm, US English"). The one v1 voice is the ElevenLabs library voice Odette, recorded 2026-12-14 under the owner's paid plan; see `android/voice/README.md`.
- **Spoken wording.** Voice prompts are prerecorded clips, so they cannot say a server's name. Where this doc has a spoken line naming the server, the clip says "your server" instead: "You're back in Georgia Community's area" is spoken as "You're back in your server's area", and "You've left Georgia Community's area. Directions continue." is spoken as "You've left your server's area." The on-screen text still names the server. Clip texts are in `android/voice/phrases.tsv`.
- **Community list contents.** Server names in the mockup are placeholders on `.example` addresses.
- **Speed sharing default.** Chosen "on" by the stand-in because traffic depends on it and the spec already makes it unlinkable; the real owner may prefer off.
- **Device testing.** Sunlight and night legibility, TalkBack order, and font scaling need checking on real phones once the app exists.

## 12. v1.1 additions

Spec: `docs/superpowers/specs/2026-12-14-v1.1-upgrade-design.md`. The driving screen keeps its two rooms (guidance on top, actions at the bottom); everything new either sits under the turn sign or opens from one new button.

### Components

| Component | Where | Size and look | States |
|---|---|---|---|
| Find button | Driving, bottom row, left of Report | 64 dp circle, surface fill, 1.5 dp outline, fuel-pump glyph and "Find" | Hidden while the report sheet or a report card is up |
| Along the route sheet | Bottom, like the report sheet; scrim behind | 2 × 2 tiles (112 dp): Fuel, Charging, Parking, Heads-up display; Cancel 64 dp | Menu → list (up to 3 rows of 72 dp) → closes on choice; closes after 10 s untouched; Back returns to tiles |
| Camera sign | Under the turn sign | White card, 4 dp red border, black camera glyph, "Speed camera" / "Red-light camera", distance, "Limit 35 mph" when tagged | Shown 0-500 m before a camera on the route; gone once passed |
| Junction view | Under the turn sign | 140 dp guide-green card: road in grey, branch to take in white, lanes with arrows (lanes to use filled white) | Within 800 m of a maneuver with 2+ lanes and the setting on; the turn sign's own lane row hides meanwhile |
| Heads-up display | Full screen | Black, mirrored left-right, white arrow 160 dp, distance at twice drive-xl (96 sp), speed, camera line; brightness at maximum | Tap anywhere to leave; brightness returns to the phone's setting |
| Save parking spot | Arrival card, under Done | Secondary button, 64 dp | Hidden once saved; toast "Parking spot saved on this phone." |
| Parking badge | Map, above the bottom row; also a "P" symbol at the spot | 56 dp blue "P" sign (white on #1F4FC4) | Shown while a spot is saved (7 days at most) |
| Parking sheet | Map, bottom | Title, "Saved at 9:55. Stored only on this phone.", "Directions sends it to your server like any destination.", Forget (secondary) and Directions (primary), 56 dp | Forget deletes the file; Directions opens route preview to the spot |
| Settings rows | Settings › Driving | Switch rows with one-line subtitles; "Report type" radio list under Hands-free when on | Camera alerts disabled with the server sentence when the server says no |

### Interaction rules

- Find: one tap opens, one tap picks a kind, one tap picks a place. Fuel and charging become the next stop; parking becomes the last stop. The route only changes once the new route has arrived; a failed request keeps the old route and says "Couldn't add the stop. Try again."
- Camera alerts: spoken once per camera per trip (`speed_camera_ahead` / `red_light_camera_ahead`), as an alert that waits for any turn instruction. Off by default; offered only when the server's info says `features.camera_alerts`.
- Hands-free report: an isolated double press of volume-down (two presses within 600 ms, no volume press in the second before and none in the 600 ms after, so tapping the volume down to quiet music never reports; every press still changes the volume) or one headset-button press, only on the driving screen with the setting on. It says the type and "sending in 5 seconds; press again to cancel", and shows the usual "Hazard reported [Undo]" card. Any single press of volume-down, volume-up or the headset button during those 5 s is Undo ("Report canceled"). The headset button is taken from the music player only when it started or canceled a report. No fix or outside the area: nothing happens. The launcher shortcut "Report hazard" always reports a hazard while a trip runs, and only opens the app otherwise.
- HUD: entered from the Find sheet; a mode the driver can always see (the whole screen changes) and leave with one tap anywhere.

### Copy

| Place | Text |
|---|---|
| Find button label | "Find along the route" |
| Sheet title | "Along the route" |
| Rows | "Corner Fuel / 1.2 mi ahead", "Charging station / 0.4 mi ahead · CCS, Type 2", "Parking / 0.1 mi from the end" |
| Empty | "No fuel stations found along the next part of your route." / "No charging stations found along the next part of your route." / "No parking found near your destination." |
| Outside the area | "You're outside {server}'s area, so there's nothing to show here." |
| After a choice | "Stop added: Corner Fuel" / "Parking set as your destination" |
| Camera sign | "Speed camera" / "Red-light camera", "0.2 mi", "Limit 35 mph" |
| Parking | "Save parking spot", "Parking spot saved on this phone.", "Your parking spot", "Saved at 9:55. Stored only on this phone.", "Directions sends it to your server like any destination.", "Forget", "Directions", "Parking spot forgotten." |
| Settings | "Camera alerts / Warns you of speed and red-light cameras on your route." · "{server} doesn't offer camera alerts in its area." · "Junction view / Shows the lanes and the road to take before a junction." · "Hands-free report / Press volume down twice, or the headset button, to report while driving. Press again within 5 seconds to cancel." · "Report type" |
| What We Send | Reports row adds "The same squares bring fuel, charging, parking and cameras along your route." Never sent adds "Your saved parking spot, unless you ask for directions to it. Then it goes to your server like any destination." |
| Shortcut | "Report hazard" (long: "Report a hazard while driving") |

New voice clips (recorded in the en-us voice, `android/voice/phrases.tsv` has the exact spoken text): `speed_camera_ahead` "Speed camera ahead", `red_light_camera_ahead` "Red-light camera ahead", `report_type_crash` … `report_type_stalled` "Crash" … "Stalled car", `report_sending_undo` "Sending in five seconds. Press again to cancel.", `report_canceled` "Report canceled."

### TalkBack labels

| Element | Label |
|---|---|
| Find button | "Find along the route", button |
| Find tiles | "Find fuel", "Find charging", "Find parking", "Heads-up display" |
| Find rows | "Corner Fuel, 1.2 miles ahead. Add as a stop." / "Charging station, 1.2 miles ahead, CCS, Type 2. Add as a stop." / "Parking, 0.1 miles from the end. Make it your destination." |
| Camera sign | Polite live region: "Speed camera in 0.2 miles" |
| Junction view | "Junction: Use the right 2 lanes" (the turn sign's lane sentence) |
| HUD | "Heads-up display. Tap to leave." (click label "Leave heads-up display") |
| Parking badge | "Your parking spot", button |

### Accessibility results (v1.1)

Method: Robolectric tests for every new control (size, label, click action, live region), WCAG contrast math for every new color pair, and a review of states and copy against the ux-writing and interaction-design checklists.

| Check | Result |
|---|---|
| Targets ≥ 64 dp while driving | Pass: Find 64, tiles 112, rows 72, Back/Cancel 64, Save parking spot 64 |
| Targets ≥ 48 dp elsewhere | Pass: parking badge 56, sheet buttons 56, map symbol 48 dp hit area |
| Accessible names | Pass: every new control has one (tests above) |
| Text contrast | Camera sign black on white 16.7; parking "P" white on blue 7.1; junction white on guide 6.6 day / 7.2 night; HUD white on black 21; Find tile text 14.8 day / 11.8 night |
| Non-text contrast | Camera sign red border on white 6.5; inactive lane arrows ~4:1 (shared with the turn sign). The grey road in the junction view is 1.4 on green and decorative only: the branch to take is drawn in white (6.6) and the lanes carry the information |
| Color not the only signal | Camera kind is spelled out; lanes to use are filled, not only colored; parking is a "P" shape plus label |
| Time limits | The Find sheet closes after 10 s and does nothing on timeout; Undo stays 5 s for hands-free reports |
| Mode visibility | HUD changes the whole screen and is left with one tap; no hidden modes |

Open items for a device: hands-free key delivery (some phones route volume and headset keys to the media session, and keys don't reach a backgrounded app), the launcher shortcut, HUD reflection legibility and brightness, and TalkBack order with the camera sign and junction card present (turn sign → junction → camera → prompt → trip bar → Find → Report).
