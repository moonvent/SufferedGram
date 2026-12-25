# tg_client (SufferedGram): a personal Telegram client for Android

The project's main notes file. Claude Code reads it through CLAUDE.md, Codex reads it directly.
It holds the decisions, the plan and the current state. Update it after every notable step.

## Goal

A fast personal client for Android 12 through 16 (arm64), optimized for the user's Android 16 phone:
- chats, groups, channels: reading and sending;
- voice messages and video messages (round "circles"): recording and playback at 1x / 1.5x / 2x;
- the main requirement: everything must be fast (instant opening, smooth scrolling).

Out of scope: secret chats, Android versions below 12 and other ABIs.
One-to-one voice calls are in every build, the Play bundle included (since 2026-12-20, 0.2.0).
Their audio uses native libraries built by `tools/build_call_audio.sh` (not in git); the Play
bundle script refuses to build without them. `-Pcalls=false` leaves calls out.
Unsupported message types show a placeholder such as "[Sticker]".

## Language

Code, comments, source strings, notes, and commit messages are in English.
Keep UI text in Android string resources. The app defaults to English independently of the
Android system language. Localized `values-*` resources are retained for future use.
The app has no language picker.
Never use country-specific defaults or examples (no "+7" or any other specific phone code, no
locale assumptions): use neutral placeholders such as `+<country code> <number>`.
Numeric literals of five or more digits are grouped with underscores, as in Python (`86_400`,
`1_234_567L`; the user's request, 2026-12-19). On screen, numbers use the locale's grouping.

## Decisions (do not revisit without the user)

| What | Decision |
|---|---|
| Language | Kotlin |
| Protocol | TDLib (C++), built from source by `tools/build_tdlib.sh` |
| UI | Jetpack Compose + Material 3 (own look, Material only as a base) |
| Async | Coroutines + Flow; TDLib updates go into a SharedFlow |
| DI | no framework, a manual graph in the Application |
| Images | Coil 3 (files on disk, downloaded by TDLib) |
| Media | Media3 ExoPlayer (playback, speed), MediaRecorder OGG/Opus (voice), CameraX + Media3 Transformer (video messages) |
| minSdk / targetSdk | 31 (Android 12) / 36 (Android 16) |
| ABI | arm64-v8a only |
| Build | Gradle Kotlin DSL, version catalog, release with R8, Baseline Profile later |
| applicationId | `com.murbenchik.sufferedgram` since 2026-12-20 (the package Play Console fixed), before that `dev.sufferedgram` and `dev.tgclient`; Kotlin packages stay `dev.tgclient` (never use the name "Telegram" or its logo: Telegram API terms) |

## Environment (the user's machine: Fedora, Hyprland)

- Android SDK: `~/Android/Sdk` (platforms android-36, build-tools 36.1.0).
- NDK: `~/Android/Sdk/ndk/30.0.16248370`, CMake: `~/Android/Sdk/cmake/4.1.2` (and system `/usr/bin/cmake`).
- Java: system OpenJDK 25 (works with the current Gradle/AGP/Kotlin).
- No Android Studio: everything through the Gradle wrapper and the terminal. No global Gradle.
- Phone: Motorola razr 40 ultra (1080x2640), via adb (`adb devices`), screen on the PC via `scrcpy`.
  It has two displays (a small outer one): take screenshots with
  `adb shell screencap -d <id> -p /sdcard/x.png` + `adb pull` (`adb exec-out screencap` without `-d`
  corrupts the PNG with a warning). Display ids: `adb shell dumpsys SurfaceFlinger --display-id`.
- Install on the phone: `./gradlew :app:installRelease` (release with R8, signed with the debug key;
  much faster than debug). The user is logged in on the phone: do not log out.
- 16 cores, 60 GB RAM.
- Agents never run `sudo`: the user installs system packages; give them the exact command.

## Secrets

`secrets.properties` in the root (gitignored):
```
TG_API_ID=<id>
TG_API_HASH=<hash>
```
Template: `secrets.properties.example`. The build puts the values into BuildConfig.
Without the file the project still builds and the app says the API keys are missing.
Never write the key values into code, notes, logs or commit messages.
The keys are the same as in the user's other client, vimgram (`~/.config/vimgram/config.toml`).

Play upload key (2026-12-19): `~/.config/sufferedgram/upload-keystore.jks` (alias `upload`, PKCS12), its passwords in
`signing.properties` in the root (gitignored, chmod 600). Only `tools/build_play_bundle.sh` (`bundleRelease -PplayUpload`)
signs with it and copies the bundle to `~/Downloads`; phone builds keep the debug key so they install over the
app already there. Google re-signs with its own app signing key (Play App Signing). Upload certificate SHA-256
`72:C8:1B:82:...:7B:CF:EB`. Never print the passwords.

## Local database encryption

- Each real account and environment has independent random 256-bit TDLib and archive
  keys. AES-GCM wraps them under a per-slot Android Keystore key using StrongBox when
  available. The envelopes and TDLib migration phase live in the app's no-backup directory.
  The Keystore key requires no device authentication, so background connections can reopen.
- Existing sessions open with the empty TDLib key first. At authorization, the app records
  the wrapped replacement before asking TDLib to rekey the binlog, which holds TDLib's
  own SQLite cache key. The next launch opens with the new key. An interrupted rekey
  can reopen with the prepared key.
- The archive migrates on IO with SQLCipher. It checkpoints the old WAL, copies the archive,
  verifies schema version and row counts, then atomically replaces the plain file. If
  the copy fails, the plain archive can keep recording and the app retries on restart.
  Normal archive writes use WAL. Settings shows the active account's encryption status.
- If TDLib's key cannot be recovered, Sign in again confirms removal of that slot's local
  files and key and opens a fresh sign-in. Synced chats return after sign-in. Local-only
  deletions and edits are lost on reset. Demo databases, downloaded media, and standalone
  exports are outside database encryption.

## Layout

```
tools/build_tdlib.sh     builds TDLib for arm64-v8a (version pinned in tools/tdlib.version)
tdlib/                   Android library module: org.drinkless.tdlib (Client.java, TdApi.java, libtdjni.so)
                         generated files (TdApi.java, Client.java, .so) are not in git: run the script
app/                     the app, package dev.tgclient
  td/                    TdClient: suspend send(), updates as SharedFlow; NetworkMonitor tells TDLib about network changes
  auth/                  login state and screens
  chats/                 chat list
  messages/              the open chat. MessageSession owns it: loading, updates, the feed. Its parts (`session.draft`, `outbox`,
                         `deletions`, `polls`, `reactions` ...) extend OpenChatPart and share the state in OpenChat.kt.
                         The screen: MessageScreen, MessageList, MessageComposer, JumpButtons
  files/                 TDLib file downloads (avatars, media)
  ui/                    theme, shared components
```

## Who does what

- **User**: decisions, testing on the phone, `sudo` commands.
- **Claude Code** (Opus 5.5): architecture, briefs for Codex, review, look and smoothness, debugging on the phone.
- **Codex** (usually gpt-6.2-sol; the hardest parts gpt-6.3-astra; trivial ones gpt-6-luna): bulk and draft work from a brief.

Rules for all agents:
- Work only in the files of your task. Do not touch someone else's uncommitted changes.
- Do not commit unless asked. When committing: only your own paths, never `git add -A` / `git add .` / `git commit -a`.
- Build from the terminal: `./gradlew :app:assembleDebug` / `:app:assembleRelease`.
- New Android APIs above 31 need an SDK guard or an AndroidX compat call.
- Before saying "done": the project builds, and you say what was checked and what was not.

## Plan

Status: ⬜ not started, 🟡 in progress, ✅ done.

0. ✅ Setup: folder, git, this file, NDK and CMake.
1. ✅ TDLib build (`tools/build_tdlib.sh`), module `:tdlib`.
2. ✅ Skeleton: Gradle project, `:app` + `:tdlib`, TdClient (coroutines/Flow), login logic.
3. ✅ Login (number → code → 2FA) and the list of chats/groups/channels (avatar, last message, time, unread).
4. ✅ Message feed: formatted text, replies, forwards, photos, albums, service messages; history paging; sending text; read marks.
5. ✅ Voice: playback with waveform and speeds; recording (hold, swipe to cancel), sending.
6. ✅ Video messages: playback in the feed with speeds; CameraX recording, square crop to 384px, sending.
7. ✅ Speed: release + Baseline Profile, measuring on the phone, fixing jank.

8. 🟡 User requests (2026-12-16), in this order:
   - fixes: live updates bug, mini-player tap opens the message, mute icon in the list, launcher icon;
   - chat folders as a left rail (icons with labels), archive;
   - chat header: avatar, name, last seen, typing; profile screen (bio, phone as spoiler, usernames,
     birthdate, groups in common, share contact, mute); mute button in channels;
   - ✅ keep every message, also deleted ones, and every version of edited ones (own local DB);
   - ✅ "observed activity" for users whose last seen is hidden: when we saw them act (typing, a message,
     reading our message, online status) — the server hides real last seen, so this is derived;
   - ✅ notifications (foreground service keeping TDLib connected + TDLib notification API);
   - then: run step 7 benchmarks with the user present.

9. ⬜ Make new reactions clearly visible on the messages they belong to in the chat.
   Verify that viewing the message marks its reactions as read.

10. 🟡 Let users contact the developer from the app to report bugs or suggest fixes. The bot's webhook is ready in the site's
    repository (`~/Projects/python/devcard`, README "SufferedGram support bot"), not deployed. Next: the user creates the bot;
    then put its username into `developer_bot_username` (`strings.xml`). Settings hides the entry while it is empty.

11. ✅ User requests (2026-12-22): own profile editing, minimal mini apps and Tribute links, reply quotes,
    boxed forwards with the original time, @mention notifications, GIFs (saved, search, sending, autoplay),
    a review of the Codex code, opening the next channel at its first new post (2026-12-25).

12. ✅ User requests (2026-12-22): creating groups and channels, mention notifications in muted chats and channels,
    tappable @mentions, over-limit text in red, darker forward cards.
13. ✅ Stars (2026-12-22): paid messages and paid media, checked by the user with real Stars. Open: paying invoices in Stars (bots, mini apps, subscriptions by
    invite link). `starsForm` and `pay` take any `InputInvoice`; subscriptions need their own form type. No top-up here.
14. ✅ User requests (2026-12-24): folder editing, username, phone, birthday and personal channel, privacy rules, two-step
    verification, login email, auto-delete, blocked users, devices, Premium and Stars pages, two music switches.
    Left out: reordering folders, linking a device by QR code, buying Stars.

After that (optional): stickers (rlottie), reactions, search, media viewer, editing and deleting.

## Reference index

Pictures from the user, copied outside the repo to `~/Projects/kotlin/references/sufferedgram/`.
- `app_icon_ghost_paper_plane.webp` (from "Glossy Ghost Plane Icon.png", 2026-12-19): the app icon,
  a white screaming ghost shaped like a paper plane on a green rounded square. The launcher layers
  and the 512 px Play icon (`play_store_icon_512.png`, same folder) come from it:
  `tools/make_launcher_icon.py <artwork> app/src/main/res <play icon.png> [preview.png]`.

## Lessons (each one cost a bug or a lost hour)

- Collectors of `TdClient.updates` never suspend: one awaiting collector stalled delivery for everyone. Put waiting work into its own job.
- A pager's page count and its `key` must read the same state, or it crashes when a page appears.
- Prepare a player only once its surface exists: a decoder moved to a late surface loses frames and can stay black.
- Media3 and MediaExtractor ignore VP9 alpha: transparent WEBM goes through `WebmClip.kt` and `AlphaVideo.kt`.
- Mini apps: reset a page's buttons before a navigation, never in `onPageStarted`.
- `MessageSendOptions.paidMessageStarCount` is the total of a request, not a price per message.
- Notifications arriving 30 s late are normal: TDLib waits while another client is online (`notification_cloud_delay_ms`), and
  drops what is read there. To debug: `Client.execute(SetLogTagVerbosityLevel("notifications", 1))`, logcat tag DLTD.
- `notifications/MissedMentions.kt` posts mentions that TDLib wrongly treats as silent. Its groups have negative IDs.
- Connected Gradle tasks always get `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`, otherwise AGP removes the app
  and the login with it.
- Agents never switch on the camera or microphone of the user's phone unattended.

## Tools for checks

- `tools/install_release.sh <serial>`: release build on the phone, compiled ahead of time.
- `tools/ui.py`: drives the demo on the emulator by visible texts. Emulator: `emulator -avd review -gpu host -no-snapshot`
  (`swiftshader_indirect` crashes the app at start).
- `tools/run_benchmarks.sh <serial>`: the macrobenchmarks (`baselineprofile/README.md`). The phone must be unlocked. They open the first
  chat, which marks it read.
- `tools/compare_clients.py <serial> <out dir>`: the same gestures in this app and the official client, numbers from traces.
- `tools/compare_power.py <serial> active|idle`: energy, traffic and CPU time of both clients over USB, from batterystats.
- `tools/measure_reconnect.py <serial>`: time from the network coming back to TDLib's connection, after airplane mode. Works locked.
- `tools/measure_start.py <serial> <out dir>`: cold starts: main-thread frames, decoded images.
- `tools/battery_report.py`: battery use next to the official client since the last full charge.
- Play bundle: raise `versionCode` and `versionName`, then `tools/build_play_bundle.sh`. The user uploads it.

## State and notes

Only what is current. Older entries are in `docs/history.md`: when adding one here, move those beyond the latest three there.

- 2026-12-25 (Claude, zoom in round videos, sending them without a wait; no version bump):
  - Zoom while recording: a pinch, one finger up or down the circle (also with the button held), or the button "1×" (2× and back).
    Each lens keeps its zoom within a recording. Settings > Media > "Front camera zoom in video messages" is where the front one starts.
  - The user's phone offers apps two cameras only, the main one and the selfie one, both from 1× to 8×. The ultra-wide one is hidden from
    apps (`vendor.camera.aux.packagelist` names Motorola's own), so there is no choice of lens. On phones whose back camera goes below 1×
    the button includes that step. Round videos show all that the selfie lens sees.
  - The circle while recording is 1.5 times larger (up to 390 dp), with a 1280x960 preview. The recording itself stays 480x480.
  - The camera's sharpening is off (`EDGE_MODE_OFF`): the user saw lines beside white letters. The likely cause.
  - The composer returns as soon as a round video is sent. It used to wait until the sound was added (3 s for two minutes on the phone).
    The recorder hands over a `Deferred` file; the reply is taken at once and put back if there is nothing to send (`MessageDraft.putBack`).
  - Checked: unit tests, release build, the demo on the emulator with two cameras (all ways to zoom, flipping, the setting, typing at once, two
    recordings in a row, leaving the chat at once, a reply, recording with the keyboard open). The user then tried it on
    the phone: all works. Not checked: the time to the first frame with the larger preview, paid chats, a camera below 1×.

- 2026-12-25 (Claude, authors' profiles; no version bump):
  - In groups and comments, tapping an author's avatar or name opens their profile. In a reply the name does too, while its text still leads to
    the message. The name on a forward opens the profile when there is no original to open. Your own name leads nowhere
    (`MessageAuthors.kt`, `LocalAuthorProfiles`).
  - `ExactTouchTarget`: Compose widens a small tap target to 48 dp, and the name took the taps of the reply's text below it.
  - Checked: unit tests, release build, the demo on the emulator (avatar, name, reply, forward, long press, selecting). Not checked: a
    live account, anonymous admins and channels writing in a group, TalkBack.

- 2026-12-25 (Claude, round videos lost after error 400; no version bump):
  - TDLib refuses a round video above 12 MB with error 400, and a refused recording was deleted. Most likely cause: CameraX used the
    bitrate of the phone's camera profile. Not confirmed: the phone's log no longer covered it and the app showed only the code.
  - Now the camera is asked for 1.2 Mbit/s (`VIDEO_NOTE_BITRATE`). Android may raise that by itself, so a file above the limit is
    compressed again at a constant bitrate (`prepareVideoNotes`).
  - A refused round video or voice message stays in `UnsentRecordings` (per account, in the files directory), also after a restart. The
    chat shows "1 recording was not sent" with Delete and Send again. A resent one answers the same message, but without the quote.
  - The error shows TDLib's text (also in logcat, tag MessageOutbox) and goes away when the next round video is sent.
  - A reply in Saved Messages no longer names its topic: TDLib refuses that with 400 as well.
  - Checked: unit tests, release build, the demo on the emulator with refusals and a low size limit forced for the test (a round video, one of
    72 s in two parts, a voice message, a restart, sending again, deleting). The user then sent two round videos from the phone
    without an error. Not checked: a refusal on a live account.
