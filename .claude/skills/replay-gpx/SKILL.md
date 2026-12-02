---
name: replay-gpx
description: Replay a Soundscape GPX recording (e.g. a travel.gpx a user emailed in) through the production-equivalent callout replay and open the result on a local map, with the journey "Save my last journey" would make of it. Use when asked to replay, run, visualise, map or look at the callouts for a GPX/recording/trace, or to see the journey/route a recording would save.
---

# Replay a GPX recording

`scripts/replay-gpx.py` does the whole job: it picks and downloads the offline extract(s) covering
the track (cached in `~/.cache/soundscape-replay/extracts`), runs
`MvtTileTest.replayExternalGpx` against them, and writes
`app/build/test-output/replay/<name>.{geojson,txt,html}`. The HTML is a self-contained map with
the callout list, drawn over a base map built from the same extract (`scripts/replay_basemap.py`,
OpenMapTiles style). It fetches nothing when opened. See `docs/developers/debugging-geojson.md`.

The replay also runs the journey recorder, as the app does, and writes the journey "Save my last
journey" would make of the recording to `<name>.journey.{txt,geojson}`. The page shows it as
well, under "Journey it would save":
- **Waypoints** are numbered pins coloured green (start), orange (turn), blue (landmark passed)
  and red (destination). The sidebar lists each one's name and instruction.
- **Saved path** is the purple line. It is the stretches of map Way saved with the route, which
  let it be followed afterwards like a walking route. Stretches where another path could nearly
  as well have been walked are dashed in orange: following the journey warns about them until it
  has been checked (see `HindsightMatcher.match`).

The journey is worked out as the app saves it. When saving, the app matches the walked parts of
the track again with hindsight, against a grid of its own, so the path is one connected chain of
Ways with a turn worked out at each junction along it (`refineWithHindsight`).

`<name>.journey.txt` has the detail:
- the turns detected
- each waypoint with the gap from the one before and its reverse wording
- each stretch of the path with its OSM id, and `UNCERTAIN` where it is
- a `Recorded live:` line giving what live recording alone made of the journey, to compare against
- a `gap of` line wherever the saved path doesn't join up

Large gaps are rides or lost GPS. Short ones are places the map's path network doesn't connect,
such as station platforms or pedestrian squares. It only covers the *last* journey: the recording up to its last stop of five minutes
or more is left out, as in the app. The journey parts of this need a branch with
record-journey-as-route in it.

## Steps

1. **Find the file.** User recordings arrive by email and usually end up in `~/Downloads`
   (`ls -la --time-style=full-iso ~/Downloads/*.gpx`). If there are several overlapping files
   from one walk, merge them first with the `merge-gpx` skill. If it isn't clear which file is
   meant, ask.
2. **Run it.** The file is a download, so use `-I`:
   ```
   python3 -I scripts/replay-gpx.py ~/Downloads/travel.gpx
   ```
   - `--start N --end M` replays only part of the track (GPX point indices, as in the `[index]`
     markers in the callout text and the `index` property of each fix).
   - `--extract a.pmtiles ...` uses local extracts instead of the manifest.
   - `--no-open` skips opening the browser.
   - The first run for a new area downloads its extract, which can be hundreds of MB. A 503
     means the provider is building it; the script retries.
3. **Report.** Give the paths it prints, the callout count, any warning about points outside
   every extract, and the journey summary it prints: the last journey's distance, the number of
   waypoints and the saved path. If asked about specific callouts, read `<name>.txt`. If asked
   about the journey, read `<name>.journey.txt` and list the waypoints as it gives them.

## Don'ts

- Don't copy a user's GPX into `app/src/test/res/.../gpxFiles/` or commit it unless Dave asks.
  User recordings are private.
- Don't upload the GPX or the output anywhere, gists included.
- In anything written about a recording, describe its start and end neutrally (see the memory
  about never labelling recordings as home).
