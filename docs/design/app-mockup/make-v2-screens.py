#!/usr/bin/env python3
"""Writes screens/v2-*.html (the v2 mockup screens). Edit here, then run: python3 make-v2-screens.py"""
import os
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "screens")
def ico(i, cls="icon"): return f'<svg class="{cls}" aria-hidden="true"><use href="#{i}"/></svg>'
ST = '<div data-status></div>'
GEST = '<div class="gesture" aria-hidden="true"></div>'
def appbar(title, back=True):
    b = f'<button class="iconbtn" aria-label="Back">{ico("i-back")}</button>' if back else ''
    return f'<div class="appbar">{b}<h1>{title}</h1></div>'
def page(inner): return f'<div class="phone"><div class="page">{ST}{inner}{GEST}</div></div>'
def onmap(inner, kind="plain", label="Map of Midtown Atlanta"):
    return f'<div class="phone"><div class="map" data-map="{kind}" data-label="{label}"></div>{ST}{inner}{GEST}</div>'
def variant(cap, note, phone): return f'<figure class="variant"><figcaption>{cap}<span>{note}</span></figcaption>{phone}</figure>'
def doc(fname, title, intro, variants):
    html = f'''<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Private Nav v2: {title}</title>
<!-- Self-contained: no external requests. Day and Night copies are made by v2.js. -->
<link rel="stylesheet" href="v2.css">
</head>
<body>
<main class="doc">
<header><h1>v2: {title}</h1><p>{intro}</p><a href="../index.html">Back to all screens</a></header>
{"".join(variants)}
</main>
<script src="v2.js"></script>
</body>
</html>
'''
    open(os.path.join(OUT, fname), "w").write(html)

SEARCHBAR = f'<div class="searchbar"><button class="q" aria-label="Where to? Search">Where to?</button><button class="iconbtn" aria-label="Settings">{ico("i-settings")}</button></div>'
CHIP = f'<button class="mapchip" aria-label="Georgia map, on this phone. See what we send.">{ico("i-phone")}Georgia map, on this phone</button>'
CHIP_HUB = f'<button class="mapchip" aria-label="Georgia map, on this phone. Hub: Georgia Community. See what we send.">{ico("i-phone")}Georgia map, on this phone<span class="sep" aria-hidden="true"></span>{ico("i-hub")}Georgia Community</button>'
REPORT = f'<button class="report-btn rb-map" aria-label="Report something on the road">{ico("g-report")}Report</button>'
LOCATE = '<button class="fab" style="right:16px;bottom:40px" aria-label="Show my location"><svg class="icon" aria-hidden="true"><use href="#i-locate"/></svg></button>'
ATTR = '<div class="attribution">© OpenStreetMap contributors</div>'

# 1 Welcome
doc("v2-welcome.html", "Welcome", "First run, step 1. Promise line 1 changes to say where the work happens (spec §7.8). The rest of the v1 welcome is unchanged.", [variant("Welcome", "Order after this: Get your map, Allow location, Reports and traffic (optional), then the map.", page(f'''
<div class="signhero" role="img" aria-label="Private Nav. Directions that don't track you."><div class="name">Private Nav</div><div class="row"><span class="t-drive-m">Directions that don't track you</span><svg aria-hidden="true"><use href="#a-right"/></svg></div></div>
<ul class="points">
<li>{ico("i-phone")}<span>Maps, search and directions run on this phone.</span></li>
<li>{ico("i-person")}<span>No account, no phone number, no email.</span></li>
<li>{ico("i-shield")}<span>No ads, no tracking, no trip history.</span></li>
</ul>
<div class="bottomactions"><button class="btn btn-primary btn-block btn-xl">Get started</button><p class="t-label muted" style="text-align:center">Free and open source</p></div>'''))])

# 2 Get your map
def getmap(sel):
    rows = [("Georgia", "About 900 MB"), ("Florida", "About 1.6 GB"), ("North Carolina", "About 1.1 GB")]
    items = "".join(f'<button class="item" role="radio" aria-checked="{"true" if i==sel else "false"}" aria-label="{n}, {s}"><span class="radio {"on" if i==sel else ""}"></span><span class="txt"><b>{n}</b><span>{s}</span></span></button>' for i,(n,s) in enumerate(rows))
    btn = '<button class="btn btn-primary btn-block btn-xl">Get the Georgia map</button>' if sel is not None else '<button class="btn btn-primary btn-block btn-xl" disabled>Choose a map</button>'
    return page(f'''<div class="section" style="padding-top:16px"><h1 class="t-head">Get your map</h1>
<p class="t-body muted" style="margin-top:8px">Your map lives on this phone, so search and directions work without a server. Pick the state you drive in.</p></div>
<div role="radiogroup" aria-label="Maps" style="margin-top:8px">{items}</div>
<button class="item list-btn">{ico("i-file")}<span class="txt"><b>Import a map file</b><span>A .pnpack file you got some other way</span></span></button>
<button class="item list-btn">{ico("i-server")}<span class="txt"><b>I use my own server</b><span>Set up the app with a full Private Nav server</span></span></button>
<p class="t-label muted" style="margin:8px 16px">This list comes with the app. Reading it contacts no one.</p>
<div class="bottomactions">{btn}</div>''')
doc("v2-get-map.html", "Get your map", "First run, step 2. The list is the bundled catalog snapshot (spec §15.1), so showing it contacts no one. The primary button names the choice; nothing is downloaded until the disclosure sheet.", [
    variant("None chosen", "The button is disabled and says what to do.", getmap(None)),
    variant("Georgia chosen", "Tapping the button opens the download disclosure sheet.", getmap(0))])

# 3 Disclosure
def disclosure(host, hostline):
    return onmap(f'''<div class="scrim" aria-hidden="true"></div>
<div class="sheet" role="dialog" aria-modal="true" aria-labelledby="dl-t"><div class="handle" aria-hidden="true"></div>
<h2 class="t-title" id="dl-t">Download the Georgia map</h2>
<p class="t-label">About 900 MB. Needs about 1.4 GB free while it installs.</p>
<p><b>What {host} sees:</b> {hostline}</p>
<p>Don't want that? Download from another source, or import a map file you got some other way.</p>
<div class="stack"><button class="btn btn-primary">Download over Wi-Fi</button>
<button class="btn btn-tonal">Download now, using mobile data</button>
<div style="display:flex;gap:8px;justify-content:center"><button class="btn-text">Other source</button><button class="btn-text">Import a file</button></div></div></div>''')
doc("v2-disclosure.html", "Download disclosure sheet", "Shown before the first contact with a pack host (the first catalog read for a source), again whenever the source changes, and before the first update check from a new source (spec §7.7). Copy is verbatim from §7.7. Dismissing it (Back or scrim) contacts no one.", [
    variant("GitHub (default source)", "Download over Wi-Fi is primary and waits for unmetered Wi-Fi when the phone is on mobile data. Mobile data is a separate, explicit tap.", disclosure("GitHub", "the download comes from GitHub (owned by Microsoft). Like any website, it sees your phone's internet address (IP), that you downloaded the Georgia map, and when. It doesn't see your searches, routes or where you are. Those stay on this phone.")),
    variant("Custom mirror", "The sheet names the mirror's host instead of GitHub.", disclosure("maps.example.org", "the download comes from maps.example.org. Like any website, it sees your phone's internet address (IP), that you downloaded the Georgia map, and when. It doesn't see your searches, routes or where you are. Those stay on this phone."))])

# 4 Downloading
def dl(paused):
    pct = 38
    state = "Paused. It will pick up where it stopped." if paused else "Downloading. 340 MB of 905 MB."
    acts = '<button class="btn btn-primary">Resume</button><button class="btn btn-outline">Cancel</button>' if paused else '<button class="btn btn-tonal">Pause</button><button class="btn btn-outline">Cancel</button>'
    return page(f'''{appbar("Maps")}
<div class="pack"><div class="top">{ico("i-download")}<div class="txt"><b>Georgia</b><span>January 2, 2027</span></div></div>
<div class="progress{" paused" if paused else ""}" role="progressbar" aria-label="Georgia map download" aria-valuemin="0" aria-valuemax="100" aria-valuenow="{pct}"><i style="width:{pct}%"></i></div>
<div class="state" role="status">{state}</div>
<div class="acts">{acts}</div></div>
<div class="note-row">{ico("i-phone")}<span>You can leave this screen. The download keeps going, and the notification shows its progress.</span></div>''')
doc("v2-downloading.html", "Downloading", "Progress shows on the Maps screen and in a notification (\"Downloading the Georgia map\", with a progress bar, Pause and Cancel). A download resumes after a pause, a dropped connection or a restart (HTTP Range). Nothing is installed until every file's hash checks.", [
    variant("Downloading", "Status text is a polite live region; the bar is a progressbar with its value.", dl(False)),
    variant("Paused", "Paused keeps the part already downloaded. Cancel deletes it.", dl(True))])

# 5 Install failed / rolled back
def fail(title, body, btn):
    return page(f'''{appbar("Maps")}
<div class="banner" role="alert" style="margin:8px 16px">{ico("i-warn")}<div><b>{title}</b>{body}</div></div>
<div class="pack"><div class="top">{ico("i-map")}<div class="txt"><b>Georgia</b><span>{"December 1, 2026. 1.3 GB" if "Still using" in body else "Not installed"}</span></div></div>
<div class="acts">{btn}</div></div>''')
doc("v2-install-failed.html", "Install failed or rolled back", "The previous map is kept until the new one has opened every database, loaded its style and routed its test trip. If any check fails, the app goes back to the old map (spec §7.2). Errors say what happened and what to do; none of them blames the user.", [
    variant("Rolled back", "Copy verbatim from §7.2. The old map keeps working.", fail("Update not installed", "The new Georgia map didn't pass its checks. Still using the map from December 1, 2026.", '<button class="btn btn-tonal">Check for updates</button>')),
    variant("Download stopped", "The part already downloaded is kept, so Try again resumes.", fail("Download stopped", "The connection dropped. Try again to pick up where it stopped.", '<button class="btn btn-primary">Try again</button>')),
    variant("Not enough space", "Checked before anything downloads.", fail("Not enough space", "The Georgia map needs about 1.4 GB free while it installs. Free up space and try again.", '<button class="btn btn-primary">Try again</button>')),
    variant("Signature check failed", "A map that doesn't verify against a trusted key is never installed.", fail("Map not installed", "This map isn't signed by a key the app trusts, so it wasn't installed. Your current map is unchanged.", '<button class="btn btn-tonal">Download source</button>'))])

# 6 Reports and traffic
COMMUNITY = [("Georgia Community", "Hub for Georgia, USA"), ("Carolinas Open Roads", "Hub for North and South Carolina, USA")]
doc("v2-reports-traffic.html", "Reports and traffic (optional)", "First run, the last step before the map. Copy from spec §7.8. Not now is a full answer: everything except reports and live traffic works, and nothing while driving hints that something is missing.", [variant("Reports and traffic", "Choosing a hub contacts only that hub.", page(f'''<div class="section" style="padding-top:16px"><h1 class="t-head">Reports and traffic</h1><p class="t-label muted" style="margin-top:4px">Optional</p>
<p class="t-body" style="margin-top:8px">Add a hub to see hazard reports and live traffic from other drivers. Optional. Everything else works without one.</p></div>
<div class="section"><h2>Community hubs</h2></div>
{"".join(f'<button class="item" aria-label="{n}, {a}. Add">{ico("i-hub")}<span class="txt"><b>{n}</b><span>{a}</span></span><span class="btn btn-outline" style="min-height:48px;padding:0 16px;font-size:15px">Add</span></button>' for n,a in COMMUNITY)}
<button class="item list-btn">{ico("i-server")}<span class="txt"><b>Add by address</b><span>Type a hub's address</span></span></button>
<p class="t-label muted" style="margin:8px 16px">This list comes with the app. Adding a hub contacts only that hub.</p>
<div class="bottomactions"><button class="btn btn-outline btn-block btn-xl">Not now</button></div>'''))])

# 7 Maps
def maps(state):
    if state == "installed":
        packstate, acts = '', '<button class="btn btn-tonal">Update</button><button class="btn btn-outline">Delete</button>'
        check = '<button class="item list-btn"><span class="txt"><b>Check for updates</b><span>Last checked December 14, 2026. Your map is up to date.</span></span></button>'
    elif state == "update":
        packstate, acts = '<span class="tag-update">Update available: February 2, 2027</span>', '<button class="btn btn-primary">Update</button><button class="btn btn-outline">Delete</button>'
        check = '<button class="item list-btn"><span class="txt"><b>Check for updates</b><span>Last checked just now</span></span></button>'
    else:
        packstate, acts = '', '<button class="btn btn-tonal" disabled>Update</button><button class="btn btn-outline">Delete</button>'
        check = '<div class="item" role="status"><span class="txt"><b>Checking for updates…</b><span>Reading the map list from GitHub</span></span></div>'
    sw = lambda on: f'<span class="switch{" on" if on else ""}" aria-hidden="true"></span>'
    return page(f'''{appbar("Maps")}
<div class="section"><h2>On this phone</h2></div>
<div class="pack"><div class="top">{ico("i-map")}<div class="txt"><b>Georgia</b><span>January 2, 2027. 1.3 GB</span>{packstate}</div><button class="iconbtn" aria-label="Georgia map details">{ico("i-chev")}</button></div><div class="acts">{acts}</div></div>
{check}
<button class="item" role="switch" aria-checked="false"><span class="txt"><b>Check automatically</b><span>Once a month, on Wi-Fi. Each check tells the download source which map you have.</span></span>{sw(False)}</button>
<button class="item" role="switch" aria-checked="true"><span class="txt"><b>Wi-Fi only</b><span>Downloads wait for Wi-Fi.</span></span>{sw(True)}</button>
<button class="item"><span class="txt"><b>Download source</b><span>GitHub</span></span>{ico("i-chev")}</button>
<button class="item"><span class="txt"><b>Import a map file</b><span>A .pnpack file</span></span>{ico("i-chev")}</button>
<div class="section"><h2>Advanced</h2></div>
<button class="item"><span class="txt"><b>Trusted map keys</b><span>Only the app's own key</span></span>{ico("i-chev")}</button>''')
doc("v2-maps.html", "Maps", "Settings › Maps, the new top row of Settings (spec §7.8). Update checks are manual by default; the automatic check is off (§6.6). Delete removes the map's files at once and shows \"Georgia map deleted.\"", [
    variant("Installed", "", maps("installed")), variant("Update available", "Update downloads only the files that changed.", maps("update")), variant("Checking", "Update is disabled while the check runs; the status line is a live region.", maps("checking"))])

# 8 Pack details
doc("v2-pack-details.html", "Pack details", "Settings › Maps › Georgia. The live-traffic line is the result of the on-phone traffic check (spec §7.4). Install older map is the only way past the anti-rollback rule (§7.7).", [
    variant("Georgia details", "The traffic line reads one of: \"On\", \"On (refreshes every 2 min)\" or \"Not available on this phone\".", page(f'''{appbar("Georgia")}
<dl class="wws" style="margin:0"><div class="block">{ico("i-map")}<dt>Map from</dt><dd>January 2, 2027 (OpenStreetMap data from January 1)</dd></div>
<div class="block">{ico("i-phone")}<dt>On this phone</dt><dd>1.3 GB</dd></div>
<div class="block">{ico("i-speed")}<dt>Live traffic in routes</dt><dd>On (refreshes every 2 min)</dd></div>
<div class="block">{ico("i-key")}<dt>Signed by</dt><dd>Private Nav (the app's own key)</dd></div></dl>
<button class="item"><span class="txt"><b>Install older map</b><span>Only if a newer map causes trouble</span></span>{ico("i-chev")}</button>
<p class="t-label muted" style="margin:8px 16px">© OpenStreetMap contributors (ODbL). Map style © Protomaps (BSD-3).</p>
<div style="margin:8px 16px"><button class="btn btn-outline btn-block">Delete Georgia map</button></div>'''))])

# 9 Source
def src(sel):
    opts = [("GitHub", "The project's releases. GitHub is owned by Microsoft."), ("Georgia Community's copy", "Hub mirror on georgia.privatenav.example"), ("Custom address", "A mirror you trust")]
    items = "".join(f'<button class="item" role="radio" aria-checked="{"true" if i==sel else "false"}"><span class="radio {"on" if i==sel else ""}"></span><span class="txt"><b>{n}</b><span>{d}</span></span></button>' for i,(n,d) in enumerate(opts))
    field = '''<div class="field"><label for="src-url">Map list address</label><div class="row"><input id="src-url" value="https://maps.example.org/catalog.json"></div><div class="help">The app checks every map against a trusted key, whoever serves it.</div></div>''' if sel == 2 else ''
    return page(f'''{appbar("Download source")}<p class="t-body muted" style="margin:0 16px 8px">Where maps download from. The source sees your internet address, which map and when. Nothing about your trips.</p>
<div role="radiogroup" aria-label="Download source">{items}</div>{field}
<p class="t-label muted" style="margin:8px 16px">After you change the source, the app shows what the new source sees before it contacts it.</p>''')
doc("v2-source.html", "Download source", "Settings › Maps › Download source: GitHub, a hub's mirror (only listed when a saved hub offers one), or a custom address (https only). Changing it brings the disclosure sheet back before the first contact.", [
    variant("GitHub (default)", "", src(0)), variant("Custom address", "The address field appears only for Custom.", src(2))])

# 10 Trusted keys
doc("v2-trusted-keys.html", "Trusted map keys", "Settings › Maps › Advanced › Trusted map keys. For people who build and sign their own maps. The app's own key is always trusted and can't be removed.", [
    variant("List", "", page(f'''{appbar("Trusted map keys")}
<div class="item"><span class="txt"><b>Private Nav</b><span>Built into the app</span></span></div>
<div class="item"><span class="txt"><b>My own maps</b><span class="mono">key id: pn-home-1</span></span><button class="btn-text" aria-label="Remove key My own maps">Remove</button></div>
<div style="margin:8px 16px"><button class="btn btn-tonal btn-block">Add a key</button></div>''')),
    variant("Add a key (warning)", "The warning is shown above the fields before anything can be added.", page(f'''{appbar("Add a key")}
<div class="warnbox" role="note">{ico("i-warn")}<span><b>Only add a key from someone you trust.</b> The app installs any map signed with a trusted key. A map can show wrong roads or send you the wrong way.</span></div>
<div class="field"><label for="k-name">Name</label><div class="row"><input id="k-name" value="My own maps"></div></div>
<div class="field"><label for="k-id">Key id</label><div class="row"><input id="k-id" value="pn-home-1"></div></div>
<div class="field"><label for="k-pub">Public key</label><div class="row"><input id="k-pub" value="q8Jw…(base64, 32 bytes)"></div><div class="help">From tools/pack-key.sh new.</div></div>
<div style="margin:16px"><button class="btn btn-primary btn-block">Trust this key</button></div>'''))])

# 11 Map with chip
doc("v2-map-chip.html", "Map with the pack chip", "The server chip becomes the map chip: the pack name with a phone glyph (spec §7.8). With a hub it also names the hub. It still opens What We Send. Outside the pack the map is plain land with the hatched edge labelled \"Outside your Georgia map\" (§7.5).", [
    variant("No hub", "No Report button: with no hub there are no reports to send or show.", onmap(SEARCHBAR + CHIP + LOCATE + ATTR, "plain")),
    variant("With a hub", "", onmap(SEARCHBAR + CHIP_HUB + REPORT + LOCATE + ATTR, "plain")),
    variant("At the map's edge", "The hatch, dashed edge and label together, so color is not the only signal.", onmap(SEARCHBAR + CHIP + LOCATE + ATTR, "edge", "Map at the edge of the Georgia map"))])

# 12 Migration + stale notice
doc("v2-map-notices.html", "Map notices", "Two quiet cards in the spot above the bottom controls, each shown once. Neither contacts anyone by itself.", [
    variant("Migration card (v1.1 users)", "Copy from spec §10. Until a map is installed everything works as v1.1 did.", onmap(SEARCHBAR + f'<button class="serverchip" aria-label="Connected to Georgia Community. See what we send.">{ico("i-shield")}Georgia Community</button>' + f'''<div class="notice" role="region" aria-label="Maps can now run on this phone"><p>Maps can now run on this phone. Download the Georgia map so your searches and routes stay here.</p><div class="acts"><button class="btn btn-text">Not now</button><button class="btn btn-primary">Get the map</button></div></div>''' + REPORT + ATTR)),
    variant("60-day notice", "Shown once when the map is more than 60 days old, computed on the phone (§6.6, §7.8).", onmap(SEARCHBAR + CHIP + f'''<div class="notice" role="region" aria-label="Map age"><p>Your Georgia map is from January.</p><div class="acts"><button class="btn btn-text" aria-label="Dismiss">Not now</button><button class="btn btn-tonal">Check for updates</button></div></div>''' + LOCATE + ATTR))])

# 13 Search
def search(server):
    rows = [("Piedmont Park", "Park, Atlanta", "0.8 mi"), ("Piedmont Atlanta Hospital", "Hospital, Atlanta", "2.9 mi"), ("Piedmont Ave NE", "Street, Atlanta", "0.3 mi")]
    res = "".join(f'<button class="result">{ico("i-pin")}<span class="txt"><b>{n}</b><span>{d}</span></span><span class="dist">{x}</span></button>' for n,d,x in rows)
    extra = f'<button class="result">{ico("i-search")}<span class="txt"><b>Search Georgia Community instead</b><span>Sends what you typed to Georgia Community</span></span></button>' if server else ''
    return page(f'''<div class="searchfield"><button class="iconbtn" aria-label="Back">{ico("i-back")}</button><label for="q-{int(server)}" class="t-label" style="position:absolute;left:-9999px">Search</label><input id="q-{int(server)}" value="{"piedmont" if not server else "zzq cafe"}"></div>
{res if not server else '<p class="t-body muted" style="margin:16px">No places match "zzq cafe" in your maps. Check the spelling, or try a nearby street or town.</p>'}{extra}
<div class="note-row">{ico("i-phone")}<span>Searches stay on this phone.</span></div>''')
doc("v2-search.html", "Search", "Local search over every installed map, ranked by distance from the phone (spec §7.6). The note changes to \"Searches stay on this phone.\" With a full server saved and no local result, one row offers \"Search {server} instead\"; it is never automatic (§7.3).", [
    variant("Results", "", search(False)), variant("No local result, full server saved", "The row names the server and says what it would send.", search(True))])

# 14 Route outside maps
doc("v2-route-outside.html", "Route outside your maps", "Shown in route preview when no installed map's routing area holds the start and every stop, and no full server covers the trip (spec §7.3). Copy verbatim. With a full server that covers it, the v1 server route and its disclosures are used instead.", [
    variant("Outside your maps", "", onmap(f'''<div class="sheet"><div class="handle" aria-hidden="true"></div><div class="banner" role="alert">{ico("i-edge")}<div><b>No route</b>This trip goes outside your maps. Directions work within Georgia and up to about 15 miles past its border.</div></div>
<div class="stack"><button class="btn btn-tonal">Get another map</button><button class="btn btn-outline">Change destination</button></div></div>''', "outside", "Map with a destination outside the Georgia map"))])

# 15 Driving, no hub
doc("v2-driving-no-hub.html", "Driving with no hub", "With no hub there is no Report button, no traffic colors and no hands-free report. Nothing is greyed out while driving (spec §7.8). Find along the route stays: fuel, charging and parking come from the map on the phone.", [
    variant("Navigating, no hub", "Targets: End, overview, voice and Find are 64 dp.", f'''<div class="phone"><div class="map" data-map="nav" data-label="Driving map"></div>
<div class="turncard" role="group" aria-label="Next turn: in 500 feet, turn right onto Ponce de Leon Ave"><div data-status class="on-guide"></div><div class="row"><svg class="arrow" aria-hidden="true"><use href="#a-right"/></svg><div><div class="t-drive-xl">500 ft</div><div class="what">Turn right</div><div class="street">onto Ponce de Leon Ave</div></div></div></div>
<button class="fab voicebtn" aria-label="Voice guidance on. Tap to mute.">{ico("i-volume")}</button>
<div class="speed" aria-label="Your speed 34 miles per hour. Speed limit 35."><div class="now"><div><b>34</b><span>mph</span></div></div><div class="limit"><div>SPEED<br>LIMIT<b>35</b></div></div></div>
<button class="fab findbtn" style="right:16px;bottom:132px;width:64px;height:64px;border-radius:32px" aria-label="Find along the route">{ico("i-pin")}Find</button>
<div class="tripbar"><button class="round end" aria-label="End trip">End</button><div class="mid"><span class="t-drive-l">14 min</span><span class="sub">6.2 mi, arrive 9:55</span></div><button class="round" aria-label="Show whole route">{ico("i-overview")}</button></div>
{GEST}</div>''')])

# 16 What We Send
def wws(mode):
    rows = []
    if mode == "none":
        intro = "Your map, searches and routes stay on this phone. The app goes online only when you download or update a map."
    elif mode == "hub":
        intro = "Your map, searches and routes stay on this phone. Reports and traffic go to <b>Georgia Community</b> (georgia.privatenav.example)."
    else:
        intro = "Your map, searches and routes stay on this phone while you're inside your maps. Reports, traffic and trips outside your maps go to <b>Georgia Community</b> (georgia.privatenav.example)."
    rows.append(("i-download", "When you download or update a map", "GitHub sees your internet address, which map (Georgia) and when. Nothing about your trips."))
    rows.append(("i-search", "When you search", "Nothing leaves this phone."))
    rows.append(("i-route", "When you plan a route", "Nothing leaves this phone when the trip is inside your maps." + (" Outside them, Georgia Community gets your start, stops and destination." if mode == "full" else "")))
    rows.append(("i-tiles", "To draw the map", "Nothing leaves this phone."))
    if mode != "none":
        rows.append(("i-eye", "To show reports and traffic", "Map squares along your route plus a few random ones nearby, so the list doesn't trace where you're going."))
        rows.append(("i-speed", "While you drive", "A piece of road and your speed on it. Each one is sent alone, 30 seconds to 5 minutes later. Never the first or last third of a mile of a trip. You can turn this off."))
        rows.append(("g-report", "When you report", "What it is, where (rounded to about 30 feet), and when (rounded to the minute)."))
    body = "".join(f'<div class="block">{ico(i)}<dt>{t}</dt><dd>{d}</dd></div>' for i,t,d in rows)
    never = "<li>Your name, phone number or email. There is no account.</li><li>Any ID for you or this phone.</li><li>Your trip history. The app doesn't keep one.</li><li>Your searches and routes, when they're inside your maps.</li><li>Anything to advertisers, analytics or Google.</li>"
    hub = '<div class="section"><h2>What the hub could see</h2><p class="t-body">Georgia Community sees the reports you send, your votes, and map squares around your route plus random ones. It never gets your searches or routes.</p></div>' if mode == "hub" else ''
    if mode == "full":
        hub = '<div class="section"><h2>What the server could see</h2><p class="t-body">Georgia Community sees the reports you send, your votes, and map squares around your route plus random ones. For trips outside your maps it also sees your route requests. It\'s set to keep no logs, but whoever runs it could change that.</p></div>'
    return page(f'''{appbar("What We Send")}<p class="t-body" style="margin:0 16px 8px">{intro}</p><dl class="wws">{body}</dl>
<div class="never"><b>Never sent</b><ul>{never}</ul></div>{hub}''')
doc("v2-what-we-send.html", "What We Send", "Rows from spec §8.2; each row appears only when its condition holds. The download row is always shown. The full rewrite is plan Task 48; Task 13 adds the download row.", [
    variant("No hub", "", wws("none")), variant("Hub", "", wws("hub")), variant("Hub and full server", "", wws("full"))])
print("ok")
