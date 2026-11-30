# Stash → Muse taste sync (`taste-snapshot.v1`)

Taste sync is one-way: the Stash app tells the Muse Discord bot what one listener
likes, so Discord autoplay and "✨ Für dich" pick songs the way Stash's own autoplay
engine would. Account setup below is a separate Muse-to-phone exchange.

## Automatic Navidrome setup after pairing

The Muse endpoint is prefilled. Tap **Koppeln**, confirm the eight-digit code in
Discord under **/music → Geräte**, and Stash saves the pairing and automatically
requests `POST /companion/v1/navidrome/account` with the signed JSON body `{}`.
This uses the same bearer access token and `X-Muse-*` proof as taste sync, with
scope `navidrome:account` and gateway capability `navidrome_account`.

A `navidrome-account.v1` / `ready` response supplies the personal Navidrome
account plus an optional `ingest` upload connection. The common
`CompanionServerSetupSink` bridge stores these through the existing encrypted
`NavidromeServerPreferences` and `NavidromeExportPreferences`. Passwords and
tokens are never displayed or logged. Upload scheduling, network/charging
choices, and scrobbling toggles retain their existing values; automatic export
is **not enabled** by setup. If `ingest` is omitted, an existing upload connection
is kept. Both the account URL and the ingest URL must be HTTPS.

Setup survives the UI cancelling the pairing poll when credentials are saved.
Its outcome is reported independently, and setup failures never undo pairing.
On **Muse → Gerät & Sync**, **Navidrome einrichten** retries setup and shows the
account username, an unsupported-server notice, or an error. Missing
scope/capability and HTTP 403/404 mean unsupported (older pairings must re-pair
to gain the scope); HTTP 503 means Muse cannot provision the account yet.

Both **Your Navidrome** settings sections show
“Automatisch über die Muse-Kopplung eingerichtet” for connections supplied by
Muse. Manual editing remains available; saving manually or removing the
connection clears its provenance hint. Revoking the Muse device does not delete
the personal Navidrome account or the locally adopted connection.

## Opt-in and lifecycle

- Off by default. In Stash: **Muse → Geräte → "Geschmack mit Discord teilen"**.
- Requires the `taste:sync` scope. It is granted to the `sync_device` and
  `admin_download_node` roles (roles are cumulative: Worker ⊇ Sync ⊇ Remote).
  Devices paired before this scope existed must re-pair.
- `MuseTasteSyncWorker` sends a full snapshot right after opting in and then
  daily (unmetered network, battery not low). Each upload **replaces** the
  previous profile.
- Turning sharing off sends `DELETE`; revoking the device in Discord deletes the
  profile it uploaded.

## Transport

`PUT /companion/v1/taste/snapshot` (and `DELETE`), signed like every other
companion request (bearer access token + `X-Muse-*` proof headers). Body ≤ 2 MB.
The profile belongs to the device's Discord user, not to a guild.

Responses: `200 {contract, status: "stored"|"matching", trackCount, matchedCount}`;
`422 {error: "invalid_taste_snapshot", detail}`; `403` without the scope.
`status: "matching"` means library matching took longer than 8 s and continues
in the background.

## Document

```jsonc
{
  "contract": "taste-snapshot.v1",
  "generatedAt": "2026-11-30T10:00:00Z",
  "algorithm": {              // Stash AutoplayRanker / LibraryCandidateSource constants
    "engine": "stash-autoplay", "version": 1,
    "weights": {"session": 0.31, "affinity": 0.22, "transition": 0.18,
                "completion": 0.09, "lastFm": 0.08, "flow": 0.12},
    "temperature": 0.08, "artistGap": 3, "tagShare": 0.55,
    "lovedBoost": 0.2, "recentPenalty": 0.4
  },
  "tagVector": [{"tag": "nightcore", "weight": 0.8}],          // ≤ 100, L2-normalised
  "artists": [{"name": "Syrex", "affinity": 1.0,               // ≤ 100
               "neighbours": [{"name": "…", "match": 0.6}]}],  // Last.fm artist.getSimilar
  "tracks": [{                                                 // ≤ 5000
    "key": "syrex|inferno",           // canonical artist|title (Stash TrackMatcher)
    "artist": "Syrex", "title": "Inferno", "album": "…", "durationSec": 107,
    "libraryPath": "Stash/syrex/…/inferno.opus",   // when Stash exported the file
    "affinity": 0.6,      // TrackSignals.affinity + like boost, 0..1
    "completion": 0.75,   // plays / (plays + skips), 60 days; 0.5 = unknown
    "skipPenalty": 0.0,   // TrackSignals.skipPenalty, 14 days
    "liked": true,
    "tags": [{"tag": "nightcore", "weight": 1.0}],   // ≤ 10
    "lastPlayedAt": "2026-11-29T21:00:00Z"
  }],
  "transitions": [{"from": "a|x", "to": "b|y", "plays": 3}],  // B within 15 min after A, 180 days
  "blocklist": ["artist|title"]
}
```

Muse clamps every score into its range, drops duplicate keys and transitions
that reference unknown keys, and lower-cases keys and tags.

## Matching to the server library

Navidrome reports a constructed `Artist/Album/Title.ext` path, not the real
file path, so `libraryPath` is informational. Muse indexes the whole library
(empty `search3`, 500 songs per page, rebuilt every 30 min) and matches on
normalised artist + title (accents folded, "(feat. …)" removed), falling back
to the primary artist, and rejects candidates whose duration differs by more
than 4 s. Stash writes the same artist/title into the files it exports, so
exported songs match exactly.

## Ranking in Muse

Muse ports the Stash ranker (`src/services/taste-scoring.ts`):

```
score = w.session·sessionSim + w.affinity·affinity + w.transition·transition
      + w.completion·completion + w.lastFm·lastFmMatch + w.flow·flow
      − skipPenalty − recentPenalty
```

with Gumbel-top-k sampling at `temperature` and an artist gap of `artistGap`.
Audio flow uses the server-side analysis from `stash-ingest` (`GET /v1/features`).
With several opted-in listeners in the voice channel, slots are shared by a
smooth weighted round-robin so everybody's taste gets turns.
