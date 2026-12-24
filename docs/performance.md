# Performance: SufferedGram next to the official client

Measured on 2026-12-24 on a Motorola razr 40 ultra (Android 16, 120 Hz), the same account signed in to both apps.
SufferedGram 0.2.7, installed with `tools/install_release.sh` (fully compiled ahead of time), against the official
client 13.4.6 as the phone had it. Repeat these after a notable change and add a dated column or section.

## Speed (`tools/compare_clients.py`, 3 rounds, 10 cold starts)

| | SufferedGram | Official |
|---|---|---|
| Cold start to the first frame, median (range), ms | 202 (172–291) | 470 (400–645) |
| Chat list frame time P50 / P90 / P99, ms | 4.3 / 6.0 / 9.6 | 6.6 / 8.9 / 13.4 |
| Chat list, frames on screen per second | 119 | 94.6 |
| Chat list, frames that missed the deadline because of the app | 0.5% | 0.7% |
| Feed frame time P50 / P90 / P99, ms | 4.8 / 6.9 / 11.2 | 13.6 / 15.1 / 17.1 |
| Feed, frames on screen per second | 117.9 | 117.2 |
| Feed, frames that missed the deadline because of the app | 0.5% | 0.6% |
| Opening a chat until it settles, animation included, ms | 447 | 1266 |
| CPU time, the same list scrolling, ms | 4976 | 8305 |
| CPU time, the same feed scrolling, ms | 7077 | 10338 |

The official client's long feed frames are mostly waiting for a free buffer. The feed looks equally smooth in both.

## Memory and size

| | SufferedGram | Official |
|---|---|---|
| Memory in the foreground (PSS), MB | 161 | 292 |
| Memory in the background (RSS), MB | 242 | 303 |
| Threads | 54 | 94 |
| App / data / cache on disk, MB | 110 / 1644 / 87 | 115 / 2982 / 152 |

## Energy and network (`tools/compare_power.py active`, 2 rounds; Android's estimate, without the screen)

| | SufferedGram | Official |
|---|---|---|
| Cold start, first 10 s: energy, mAh | 0.041 | 0.099 |
| Cold start: CPU, ms | 2036 | 5491 |
| Cold start: received / sent, KB | 97 / 38 | 369 / 65 |
| Scrolling the list and a feed: energy, mAh | 0.362 | 0.574 |
| Scrolling: CPU, s | 22.8 | 32.4 |
| Scrolling, media mostly cached: received / sent, KB | 477 / 35 | 376 / 421 |
| Scrolling, less cached (one run): received / sent, KB | 5207 / 167 | 14453 / 1009 |

Received bytes depend on what each app already had: 56 and 897 KB in SufferedGram's two rounds.

## Sending and connection

| | SufferedGram | Official |
|---|---|---|
| Text, 10 messages each, tap to tick | under 0.15 s | under 0.15 s |
| Picture of 1.8 MB, 3 each | 0.3–0.55 s | about 0.6 s |
| Connected again after 8 s in airplane mode, from the signal (one run) | about 1 s | up to 0.5 s |

## In the background (`tools/compare_power.py idle`, both apps at once, 10 minutes, screen off, one run)

| | SufferedGram | Official |
|---|---|---|
| Energy, mAh | 0.039 | 0.076 |
| CPU, ms | 4659 | 8572 |
| Received / sent, KB | 2210 / 106 | 2647 / 110 |
| Wakelocks, ms | 245 | 382 |
| Wakeup alarms | 0 | 0 |

Energy that Google Play services spend on delivering the official client's pushes is not in its numbers.
Short traces right after leaving the app say the opposite: 10.1 ms of CPU per second (5.6, 10.1, 12.5 by round) against 0,
because Android had frozen the official client at that moment. Over ten minutes it woke up and used more than ours.
SufferedGram keeps a foreground service and its own connection.

## Our benchmarks (`tools/run_benchmarks.sh`)

| | No precompilation | Baseline profile |
|---|---|---|
| Cold start to the first frame / to the list, median ms | 395 / 609 | 392 / 552 |
| Chat list frame CPU time P50 / P90 / P99, ms | 4.6 / 7.9 / 28.2 | 4.5 / 9.7 / 14.1 |
| Feed frame CPU time P50 / P90 / P99, ms | 4.9 / 10.1 / 14.1 | 4.8 / 10.5 / 13.5 |

The profile in the repository dates from 2026-12-18 and is behind the code.

## Where our time goes

- Cold start: about 40% of the CPU samples are inside TDLib, on its own threads: reading chats, file records and featured
  sticker sets from its encrypted database, and writing file records back.
- The longest main-thread frame at start is about 54 ms, when the whole chat list arrives.
- Start also decodes 32 avatars (161 ms) and uploads 47 bitmaps (208 ms), off the main thread.
- Feed scrolling: 53% of the CPU is the render thread, and about a fifth of that is text drawing.

## Not measured

Media loading from an empty cache (both caches would have to be cleared), video playback (the system decodes it, so the
apps are hardly billed for it), notification delay, calls, disk writes (Android's counters also held our benchmark runs).
