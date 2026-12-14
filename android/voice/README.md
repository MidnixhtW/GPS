# Voice clips

The app speaks by playing short prerecorded clips back to back, for example `in_500_feet` then `turn_left`
("In five hundred feet, turn left."). The distance always comes first, because the distance clips are recorded
ending on a comma. The clips are bundled in the APK. **The app never calls ElevenLabs or any other speech
service at runtime, and no voice audio is ever downloaded.** Playback is `app/src/main/kotlin/org/privatenav/app/voice/AssetClipPlayer.kt`.

## Files

| Path | What it is |
|---|---|
| `voice/clip-ids.txt` | Every clip id. Must equal `ClipIds.ALL` in `core` (a test checks). |
| `voice/phrases.tsv` | `clip_id<TAB>spoken text` for every spoken clip. |
| `app/src/main/assets/voice/en-us/<id>.wav` | The shipping voice: one WAV per id in `clip-ids.txt`. |

A test (`AssetClipsTest` in `app/src/test/.../voice/VoiceTest.kt`) fails the build if any id in `ClipIds.ALL` has
no WAV in the shipping voice folder.

`overspeed_tone` and `report_sent_tone` are tones, not speech, so they have no line in `phrases.tsv`. They are the
short 880 Hz beeps written by `tools/make_placeholder_clips.py` (16 kHz mono 16-bit), copied into `en-us/`.

## The en-us voice

- Voice: **Odette – Calm, Clear and Friendly**, an existing ElevenLabs library voice (no custom or cloned voice),
  voice id `gPyVBJsWqfJ2ebvj7Pse`
- Model: `eleven_multilingual_v2`
- Recorded: 2026-12-14
- Source audio: MP3, 44.1 kHz, as ElevenLabs returns it

Each clip was converted with ffmpeg: trim leading and trailing silence, loudness-normalize to −16 LUFS, then
write mono, 22050 Hz, 16-bit PCM WAV. A command that does those steps (thresholds may need tuning per clip):

```bash
ffmpeg -i in.mp3 \
  -af "silenceremove=start_periods=1:start_threshold=-50dB,areverse,silenceremove=start_periods=1:start_threshold=-50dB,areverse,loudnorm=I=-16:TP=-1.5:LRA=11" \
  -ac 1 -ar 22050 -c:a pcm_s16le out.wav
```

## Regenerating one clip

You need your own ElevenLabs account and API key. Generating audio spends credits.

1. Find the clip's text in `phrases.tsv`, for example `turn_left	Turn left.`
2. Generate it with the same voice and model:

   ```bash
   curl -sS -X POST "https://api.elevenlabs.io/v1/text-to-speech/gPyVBJsWqfJ2ebvj7Pse?output_format=mp3_44100_128" \
     -H "xi-api-key: $ELEVENLABS_API_KEY" -H "Content-Type: application/json" \
     -d '{"text": "Turn left.", "model_id": "eleven_multilingual_v2"}' \
     -o turn_left.mp3
   ```

3. Convert it with the ffmpeg command above to `app/src/main/assets/voice/en-us/turn_left.wav`.
4. Listen to it next to its neighbours (for example `in_500_feet` then `turn_left`) and run `./gradlew test`.

If you change a clip's wording, change `phrases.tsv` in the same commit. A new clip id goes in `clip-ids.txt`,
`ClipIds.ALL` and every voice folder.

## Wording limits

Clips are fixed audio, so they cannot say a server's name. The design's "You're back in Georgia Community's area"
is spoken as "You're back in your server's area", and "You've left Georgia Community's area" as "You've left your
server's area." The on-screen text can still name the server.

## Licensing

The audio in `app/src/main/assets/voice/en-us/` was generated with ElevenLabs under the project owner's paid
ElevenLabs plan (Creator), which grants commercial-use rights to the generated audio. **The audio is not covered by
the project's code licenses** (GPL-3.0 for the app, AGPL-3.0 for the hub). If you redistribute these clips, in this
app or elsewhere, check the current ElevenLabs terms yourself.
