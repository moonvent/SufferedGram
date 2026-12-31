# History of notable steps

The dated notes that used to sit in AGENTS.md, newest first, unchanged. Agents don't read this file by default:
search it (`grep -n "round video" docs/history.md`) when the reason behind some code matters, or when a phone check
listed as open is about to be done. Entries say what was true on their date.

- 2026-12-28 (Claude, erasing deleted messages; released as 0.2.13, version code 15):
  - Deleting a message that is marked as deleted ("Delete permanently", with the usual undo) removes it from the archive with its versions, its
    export data and its media files, unless another message has the same file: `MessageArchive.erase`, `ArchiveMediaStore.erase`.
    With a mixed selection the live messages become deleted ones and the deleted ones are erased. Copies in TDLib's own media cache stay.
  - Checked: unit tests, release build, the demo on the emulator (undo, deleting twice within the undo time, a mixed selection, a restart, the media
    file of a round video); the user confirmed it on the phone. Not reported separately: albums, a deletion in an open comment thread.

- 2026-12-28 (Claude, volume of voices, own profile with a QR code, locations; no version bump):
  - `media/NoteVolume.kt`: voice and video messages have their own media volume, one per kind of output (speaker, headphones ...). The earlier
    level returns 450 ms after the last one, before `PlaybackFocus` gives the sound back to music. A muted phone stays muted.
    Setting "note_volume", on by default. To change the volume from adb: `cmd audio set-volume 3 N` (`cmd media_session volume --set` does nothing).
  - Accounts: a tap on the active account opens the own profile (`ProfileDestination.ownPerson`, not Saved Messages), its QR button the code.
    The code is in every profile with a public link. Without a username the server gives a temporary link, renewed while the screen is open.
  - Locations: maps are pictures from `GetMapThumbnailFile` (`MapPictures`), there is no map library. The server refuses files over 1 MB, then
    the picture is asked for with half the resolution. `LocationPicker` moves the last picture until the next one is here.
    The archive keeps coordinates in the title, but not of live locations: every move would count as an edit. Sending live locations is left out.
  - Before the next upload to Play: the location entry in the Data safety form, and the published copy of `docs/privacy-policy.html`
    (on the site) needs its new line about location.
  - Checked: unit tests, release build, the demo on the emulator (volume through pause, the next voice and a restart; QR screen; permission refusal,
    dragging, zooming, sending, opening the maps app); the user confirmed on the phone that all of it works. Not reported separately:
    headphones, the temporary link of an account without a username, the bot button that asks for a location.

- 2026-12-27 (Claude, 0.2.12, version code 14, the first GitHub release):
  - `tools/release.sh` replaces separate builds. A local script and not CI: a workflow would need the signing key and the API keys on GitHub,
    and would have to build TDLib and the call audio there.
  - The APK on GitHub is signed with the upload key for good: another key would stop updates. It does not install over the Play version
    (Google's key) or over the user's phone build (debug key), and removing an app loses its local archive and login.
  - The user confirmed on the phone: an archived chat stays archived on a real account, and a sent share does not come back.
  - The API keys can be extracted from the public APK and the Play bundle. The user knows and keeps them (2026-12-28): one phone number
    gets only one `api_id`, so vimgram shares it. If it is ever limited, both clients are affected.

- 2026-12-27 (Claude, camera, arranging, changing the chat, archive; no version bump):
  - `CaptureCamera.kt`: the app's own camera for attachments, any number of photos and videos in one visit (one "Camera" entry in the menu).
    Photo and video use cases take turns, because not every camera can bind both.
  - `StagedAttachments` holds the order and the albums (`albumStarts`, at most 10 each), `AttachmentArranger.kt` edits them. Its drag reads
    touches in the initial pass: the ready-made long-press drag detector loses them to the scrolling of the grid.
    If an album after the first one fails, the unsent rest stays above the input field (`ComposerState.unsent`).
  - "Change chat" (`ShareRouting`) copies what is staged into a new `ShareRequest` and shows the chat picker. Back in a chat opened by a share
    returns to the picker until something is sent. The forward picker shows the chosen chats as chips.
  - `ComposerStaging` belongs to the screen, not to the composer: the composer goes away while messages are selected, and used to come back
    with an already sent share, or without the staged photos.
  - `ArchiveKeeper`: the server takes a chat out of the archive when the user writes there, so the app puts it back.
    Setting "Keep archived chats in the archive", on by default. The demo backend imitates the server.
  - Checked: unit tests, release build, the demo on the emulator; the user confirmed the camera, arranging, changing the chat and the profile
    on the phone. Not checked: a failure between two albums.

- 2026-12-27 (Claude, media of a chat, deleting and blocking chats; no version bump):
  - `messages/SharedMedia.kt` (`session.sharedMedia`) loads everything of one kind through `SearchChatMessages`; `SharedMediaUi.kt` shows it over
    the chat in tabs. "Show in chat" is on every item and in the viewer's menu, not for archived copies. Media of messages kept after deletion is not listed.
  - Selected chats: Block, Delete chat, Leave in the bar's menu, always confirmed by `ChatRemovalDialog`. Groups are never deleted with `revoke`:
    for an owner that would delete the group for everyone.
  - Checked: 350 unit tests, release build, the demo on the emulator; the user confirmed it on the phone.

- 2026-12-26 (Claude, support bot; 0.2.11, version code 13):
  - The "Contact developer" entry is back and opens the bot. The site is deployed with the bot and the matching privacy policy.
  - Checked: 344 unit tests, release build, the entry in the demo; the live webhook refuses requests without its secret and accepts Telegram's.
    Not checked: opening the bot from the entry on a live account, a real message from a person and the answer to it.
  - Open: three new policy paragraphs are in English on the site's other languages until its translation script runs (Codex's weekly limit was at 93%).
  - Signed bundle `~/Downloads/SufferedGram-0.2.11-13.aab`. The user uploads it.

- 2026-12-26 (Claude, buttons inside posts; 0.2.10, version code 12):
  - A post (rich message) can carry its own buttons, `PageBlockButtonRow`, for example "Take part" in a giveaway. They were shown as
    "[Unsupported block]". `RichContent.Buttons` and `PostButtons` draw them, `BotActions.inline` handles the press like that of a bot's button.
    A button within a line of text (`RichTextButton`) used to vanish: now it is text, with its link if it has one.
  - Checked: 344 unit tests, release build, a temporary demo post on the emulator (press, answer, alert, colours, a disabled button).
    The user pressed the button of a forwarded giveaway post on the phone: it works. Not checked: links and mini apps from such a button.
  - Signed bundle `~/Downloads/SufferedGram-0.2.10-12.aab`. The user uploads it (0.2.9 is uploaded).
  - Still "[Unsupported block]": tables, documents and chat links inside posts.

- 2026-12-26 (Claude, Play build): SufferedGram 0.2.9 (version code 11), signed bundle `~/Downloads/SufferedGram-0.2.9-11.aab`: everything
  since 0.2.8. "What's new" has notes with id 4. The user uploads it.

- 2026-12-26 (Claude, one line for all playback, sharp previews of deleted videos and four more requests; no version bump):
  - `MediaSeekBar`: one line for the player bar, audio files and videos in the viewer. It looks like Material's slider, but is drawn by hand,
    because a chat can show many. Voice messages in a chat keep their waveform (`VoiceSeekBar`; the user missed it), round videos their ring.
  - Music goes on after a voice message, a round video or a video: `PlaybackFocus` asks for the audio focus for a while only. ExoPlayer's own
    handling asks for it for good when the usage is media, so do not turn that on again. The focus is given back 0.7 s after a pause or the end,
    so that music does not come in between two messages. After headphones are unplugged music stays off.
  - Viewer: the post's text is at the bottom, three lines, a tap opens all of it over the picture. The only text of an album is shown on all of
    its pictures (`viewerCaptionSource`). It hides while the picture is zoomed.
  - Recording: a zoom made with fingers goes back when they lift, the button's zoom stays. What the recording paused plays on after it, also
    after cancelling, but not after a call (`pauseForCall`).
  - When playback goes on to the next message by itself, the chat moves to it, unless the finished one was no longer on the screen.
  - The keyboard hides at once for the viewer, a round video, a profile, the start of a swipe back and any other screen
    (`rememberKeyboardDismissal`). It used to wait until the text field left the screen, and stayed over the viewer.
  - Deleted round videos, videos and GIFs show the first frame of the saved file (`files/VideoFrame.kt`) instead of the blurred miniature.
    Without a saved file the miniature stays.
  - Checked: 342 unit tests, release build, the demo on the emulator (each point; the deleted round video with a temporary demo message; music
    with a small test app that logs its audio focus). Not checked: a real music app, unplugging headphones, deleted ordinary videos and GIFs, a
    call during a recording, the text hiding on zoom, the dark theme, TalkBack.

- 2026-12-26 (Claude, round videos as wide as the screen, one player at the bottom; no version bump):
  - The player is always above the bottom bar, in an open chat too. Round videos used to have theirs over the top of the feed there. The list
    moves up by the player's height when it appears, as it did for voice messages.
  - Round videos take the whole width, in every chat and while recording (at most 540 dp, and 70% of the screen's height in the chat). In groups
    the author's avatar stays beside them. The video itself is still 480x480.
  - "Newest chats at the bottom" is on by default. Whoever switched it off keeps it off.
  - Checked: unit tests, release build, the demo on the emulator (a round video in the chat and back in the list, a start without a saved
    choice, the setting off after a restart, recording and playing at the new size). Installed on the phone. Not checked: someone else's
    round video (in the demo only sent ones were seen), a phone held sideways.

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

- 2026-12-25 (Claude, newest chats at the bottom; no version bump):
  - Settings > Chats > "Newest chats at the bottom" (`SettingsPreferences.newestAtBottom`, off by default) lays the chat list out from
    the bottom. Pickers of a chat to send to (forwarding, sharing into the app, sharing a contact) do the same and move the search
    and the header with its Forward button below the list (`fromBottom` in `ProfileChatPicker.kt`). Pickers in settings stay as they were.
  - Beside the keyboard on a small screen the header hides while searching and returns when a chat is chosen (`searchOnlyHeight`).
  - Checked: unit tests, release build, the demo on the emulator (list, a short folder, forwarding with search and a comment, sharing a
    text, cold start, the setting off again). Not checked: a live account, folders as a side rail, sharing a contact.

- 2026-12-25 (Claude, links and first new post; no version bump):
  - A chat with unread messages opens with the first of them at the top (`ScrollAlign.Top`). The list is laid out from the bottom, so
    it used to be at the bottom edge and a long post showed its end. `keepItemAtTop` holds it while the bar below appears.
  - t.me and `tg:` links from other apps open here. The domains are not ours, so the user turns them on: Settings > Chats > "Open t.me
    links here" (`LinkSetting.kt`). An installed official client is verified for t.me and wins until its own switch is off.
    A link this app can't show goes to an official client or a browser (`openInOtherApp`).
  - The user's watch (HUAWEI WATCH GT 3 Pro, app Huawei Health 16.1.1) shows its own messages icon instead of ours. Not fixable here, as
    far as we know: Huawei Health has a built-in list of package names (the official client is in it, we are not) and sends other
    apps' icons only to a watch that reports support; its log shows no such attempt. Tried: a plain bitmap as the
    application icon (one of its code paths drops adaptive icons). It did not help and was removed.
  - Installed on the phone (still 0.2.8, code 10).
  - Checked: 329 unit tests, release build, the demo on the emulator (a post taller than the screen, 7 new posts, the next channel, a
    t.me link cold and warm, an unknown one into Chrome, the settings row). Not checked: a live account, `tg:` and share links to
    their end (the demo does not resolve them), a phone with an official client, a link while signed out.

- 2026-12-25 (Claude, Play build): SufferedGram 0.2.8 (version code 10), signed bundle `~/Downloads/SufferedGram-0.2.8-10.aab`: the
  performance work below and a fix for incoming calls, which crashed the app: Android refuses a `CallStyle` notification without a
  full-screen intent. It is now an ordinary one with Decline and Accept that rings until answered (at most 90 s). A full-screen
  call needs `USE_FULL_SCREEN_INTENT` and a declaration in Play Console: the user chose to start without it.
  Checked: the old notification crashes on the emulator and the new one does not, both buttons. Not checked: a real incoming call.

- 2026-12-24 (Claude, performance work), numbers in `docs/performance.md`:
  - Done: `MessageSession.kt` and `MessageScreen.kt` split into parts (Layout above); TDLib hears about network changes,
    reconnecting in the background went from 5.4 s to 0.2 s.
  - `ChatListScreen` adds the neighbouring folders' lists 0.7 s after the first draw or at the first swipe (`sidePages`);
    avatars decode without hardware buffers (half the decoding time). Baseline and startup profiles regenerated.
  - Checked: unit tests, release build, the final build on the phone, the demo on the emulator before the avatar change (chats, folders, reply, edit, delete and
    undo, forward, poll, reactions, draft, viewer). Not checked: jumping to a mention, selecting several messages for an action.

- 2026-12-24 (Claude, Play build): SufferedGram 0.2.7 (version code 9), signed bundle `~/Downloads/SufferedGram-0.2.7-9.aab`: folders,
  account settings and the forward list below. Same upload certificate as 0.2.6, JAR signature verified, TDLib and both call
  libraries inside. No What's new notes for it. The user uploads it.

- 2026-12-24 (Claude, forward list): "Forward to" lists Saved Messages, then chats by their last message
  (pinned chats no longer come first). Archived chats are left out of the list and its search unless Settings > Chats >
  "Archived chats when forwarding" is on (`forwardToArchived`, off by default). Sharing from other apps and sharing a contact still offer them.
  Checked: unit tests, release build, the demo on the emulator with the setting off and on. Not checked: a live account.

- 2026-12-24 (Claude, folders, account settings, support bot; not committed, no version bump):
  - `chats/ChatFolders.kt`, `FolderScreens.kt`: create, rename, choose an icon and chats, delete. Opened by a long press on a folder
    tab, from Settings > Edit folders, and by Add to folder when chats are selected.
  - `account/`: the pages of Settings > Privacy and security, and Premium and Stars. `PrivacyRules.kt` maps a choice with its exceptions to
    TDLib rules and back. Subscribing to Premium opens the server's payment link: check Google Play's payment policy
    before a Play release.
  - `profile/ProfileFields.kt`: username, phone (with a code), birthday and personal channel, opened from Edit profile.
  - "Pause music for voice" and "Pause music for media" (both on): off means the player takes no audio focus and sounds mix.
  - Fixed a crash of the folder pager when a folder appeared: the page count and the keys read lists of different age. A folder
    added on another device could hit it before this change too. A pager's count and `key` must read the same state.
  - `docs/privacy-policy.html` now describes the support bot. The published copy is the site's (its migration 0037).
  - `tools/ui.py` drives the demo on the emulator by visible texts, e.g. `tools/ui.py tap:Menu tap:Settings shot:a.png`.
  - New strings are English only: the app always uses English.
  - Checked: 321 unit tests, release build, every page above in the demo on the emulator, audio focus in `dumpsys audio` for a voice message
    and a round video, each switch on and off. Not checked: anything on a live account or with another app's music.

- 2026-12-24 (Claude, Play build): SufferedGram 0.2.6 (version code 8), signed bundle `~/Downloads/SufferedGram-0.2.6-8.aab`.
  0.2.5 plus the album selection change. Same upload certificate, JAR signature verified, TDLib and both call libraries
  inside. The in-app What's new has no notes for it. The user uploads it.

- 2026-12-24 (Claude, albums): a long press on an album selects it at once, like any other message. The sheet with
  Save media and Select album is gone, since the selection panel has Save media.
  Checked: unit tests, release build, the demo on the emulator (photo and caption). Installed on the razr, not yet checked there by the user.

- 2026-12-23 (Claude, #tg notes: hold speed, vertical dial, smaller ads):
  - Holding the right side (or +1 s) plays at 2x, and at 3x when 2x or more is chosen (`boostSpeed`), in the feed, the player
    bar and the video viewer. It ignores the "Maximum speed" setting, which limits only the chosen speed.
  - The speed and volume dials are turned by dragging down (more) or up (less): the scale follows the finger, as the user
    asked (the opposite direction felt wrong). The dial is a half disc beside the button, on
    the side with more room, so the finger never covers it. Near the window's edge the steps get shorter (`dragPerStep`).
  - A sponsored card is compact: 40 dp thumbnail, label with title, small text (never cut, the view counts only when
    all of it is visible) and menu, with a thin full-width button below (beside the text it left too little room). A tap anywhere on the card opens the link.
  - Checked: unit tests, release build, the demo on the emulator (both dials both ways, holds at 0.75x and 2x, ads with a
    temporary patch). Not checked: the phone, the video viewer, a live ad.

- 2026-12-23 (Claude, Play build): SufferedGram 0.2.5 (version code 7), signed bundle `~/Downloads/SufferedGram-0.2.5-7.aab`.
  Same upload certificate as 0.2.4. No What's new notes for this one. The user uploads it.

- 2026-12-22 (Claude, Play build): SufferedGram 0.2.4 (version code 6), signed bundle `~/Downloads/SufferedGram-0.2.4-6.aab`.
  Same upload certificate as 0.2.3, JAR signature verified, TDLib and both call libraries inside. The user uploads it.

- 2026-12-22 (Claude, mention suggestions, forward time, reaction text):
  - `messages/MentionSuggestions.kt`: members of the chat are suggested from three characters after the @ (`MIN_QUERY`), in the
    composer and while editing. A person without a username is written by first name with a `TextEntityTypeMentionName`.
  - `MessageSession.draftContent` is a FormattedText now, so mentions and formatting of a draft survive typing, sending and closing.
    The composer restarts from `draftText`: typed text used to vanish from the field when a message was selected.
  - The original time of a forward sits at the lower right of its card, under the content for stickers and round videos.
  - A reaction notification of a private chat has the name in the title only (`reacted_to_*` strings). Groups keep it in the text.
  - Checked: 305 unit tests, release build, the demo on the emulator. The demo posts no reaction notifications, so those were
    seen with a temporary patch. Not checked: live reactions and member search on a real account, suggestions while editing.
  - The `review` emulator crashed at start with `-gpu swiftshader_indirect`. `-gpu host -no-snapshot` works.

- 2026-12-22 (Claude, Stars): `stars/`: balance, chat price, payment form, dialogs.
  - `MessageSendOptions.paidMessageStarCount` is the total of a request, not a price per message: albums and forwards multiply.
    `MessageSession.approvePrice` asks before every send path; "don't ask again" lasts until the chat is closed. The server
    refuses a wrong price. A message that failed for its price is offered again (`onUnpaid`). Paid messages can't be
    scheduled. Notification replies and shared contacts are refused in paid chats, because nothing can ask there.
  - Paid media: a blurred `LockedMedia` card before the purchase, a `RichPage` gallery after it. The user pays the amount of the
    server's form, after a tap on a button that names it.
  - Checked: unit tests with a fake backend, and the screens on the emulator with a temporary demo patch (buying, viewer,
    cancel, remember, forward, low balance). Not checked: anything with real Stars, a resend after a price change.
- 2026-12-22 (Claude, new chats, mentions, limits):
  - `newchat/`: New group and New channel in the chat list menu. `NewChats.create` makes the chat first, then applies the
    description, public link and photo one by one and reports what failed. It asks for an invite link, since a new chat has
    none until somebody requests it. The demo supports it all; chats created there last until the app restarts.
  - `notifications/MissedMentions.kt`: TDLib checks the author's private chat (or the private chats default) instead of the
    group when it decides whether a mention is silent, and never treats a channel post as a mention. `missesMention` finds
    those, and `MessageNotifications` posts them in groups of its own with negative IDs, which TDLib never sees.
  - Mentions in messages, captions and polls are links (`LocalMentionOpen`): people open their profile, the rest their chat.
    A profile opened outside its chat loads itself now (`outsideChat`); before, those of poll voters and bots stayed empty.
  - `ui/LimitedTextField.kt`: text may grow past its limit, the excess and the counter turn red, saving is off meanwhile.
  - Confirmed by the user on the phone: live mini apps including Tribute, microphone switching, a join by link.
  - Checked: unit tests, release build, demo on the emulator (both kinds of chats, mentions, bio limit, forwards in both
    themes, a group with a photo). The skipped-mention rule has unit tests only. Not checked: a live notification from a
    muted chat or channel, creating a real chat.

- 2026-12-22 (Claude, profile, mini apps, quotes, forwards, mentions, GIFs, Codex review):
  - `profile/EditProfile.kt`, `PhotoCrop.kt`: name, bio and photo (Settings > Account, own profile).
  - `webapps/`: mini apps in a WebView dialog behind a confirmation that names the data the app gets. `WebAppBridge.kt`
    parses events: theme, viewport, main, secondary and back buttons, popups, links, phone and write access.
    Payments, clipboard, location, QR and biometry are answered as unsupported. t.me and tg:// links resolve in the
    app, including `/app?startapp=`, bot start parameters and invite links, which is what Tribute uses. Reset a page's
    buttons before a navigation, never in `onPageStarted`: a fast page sets them before that callback.
  - `messages/ReplyQuotes.kt`: quote a part of a message; a tap on a quote jumps to it and marks it. Forwards sit in
    a `ForwardFrame` with the original time. Mentions and replies have their own notification channel and setting.
  - `stickers/Gifs.kt`, `media/LoopingMedia.kt`: saved GIFs, search through Telegram's GIF bot, autoplay in the feed (up to
    10 MiB). A picked .gif is sent as an animation (it became a still JPEG before). A player is prepared only once its
    surface exists: a decoder moved to a late surface lost frames and could stay black. The GIF search is hosted by the
    composer, since the keyboard closes the sticker panel. Not supported: GIFs inserted from the system keyboard.
  - Codex review, fixed: round video preparation blocked the composer and closing the chat (it runs on its own now);
    a voice message was dropped while another send ran; transparent WEBM stickers had a black background (Media3 and
    MediaExtractor ignore VP9 alpha, so `WebmClip.kt` parses the file and `AlphaVideo.kt` decodes both layers);
    a cancelled press could stop a locked recording; the voice recorder polled while paused; a slow download was not
    raised for playback; video notes were prefetched one at a time; camera captures were never deleted (now per account);
    Bluetooth microphones were never routed; stickers were clipped to a circle.
  - Checked: 287 unit tests, release build. Demo on the emulator: profile and crop, quotes, forwards, mini app, GIF
    sending, a round video with text sent meanwhile. On the phone: a transparent sticker, GIF search, the Tribute chat
    and its confirmation. Not checked: a live mini app past the confirmation, mention notifications on a live chat,
    invite links, a Bluetooth microphone.
  - Benchmarks on the razr, None / Baseline: cold start to chat list 571 / 525 ms. Chat list frame CPU P90 6.1 / 10.9 ms, feed
    6.9 / 9.4 ms. The Baseline P90s come from single iterations in which every frame is late by about 5 ms; None had one too.
    The other four chat list iterations are at 5.4-5.9 ms. The build before these changes against this one, both fully
    compiled: cold start (`am start -W`) about 170-200 ms in both, chat list P90 6-7 / 6 ms, 1-2 janky frames of about
    2_280. What's new covers the list after an update: tap Continue before measuring by hand.

- 2026-12-22 (Codex, default app language): The activity, application, and notification services
  use English resources regardless of Android's language. Textual dates use the app locale, and
  clock format still follows the phone's setting. All nine translations remain packaged.
  The Android 15 emulator verified English chat UI under Urdu and Japanese, English notification
  actions in the demo under Urdu, and the foreground service channel name under Japanese.
  Both APK builds, release signature verification, and all 264 unit tests passed.

- 2026-12-22 (Codex, profile moderation and translations): The private profile menu supports
  blocking, unblocking, and reporting users. TDLib determines the eligible profiles and messages
  and supplies any follow-up steps for a report. The offline demo verified blocking, unblocking,
  and selecting messages for a simulated report. Live Telegram moderation still needs a check.
  The ten UI languages follow the system locale and cover the leading 2025 Google Play markets
  by downloads. English is the fallback. Hindi, Brazilian Portuguese, Japanese, Indonesian,
  Spanish, Russian, Turkish, Urdu, and Filipino cover the main and call resources. Automated
  translations had a targeted review. The emulator verified system locale switching and the
  profile menu in Russian, Urdu, and Filipino, including right-to-left layout in Urdu.
  All 264 unit tests and both APK builds passed. Full release lint reports ten errors in
  existing call and playback code.

- 2026-12-22 (Codex, Play build): Built SufferedGram 0.2.3 (version code 5) with the latest
  message layout, playback dial, recording, and local deletion fixes. The signed bundle is
  `~/Downloads/SufferedGram-0.2.3-5.aab`. Release lint, bundletool validation, and JAR signature
  verification passed. The manifest has the Play package ID, the upload certificate matches 0.2.2,
  and the bundle contains ARM64 TDLib and both call audio libraries. Play Console upload is pending.

- 2026-12-22 (Codex, message metadata and playback dials): All message bubbles align
  timestamps and edit or deletion status at the lower right. The speed and volume dials
  read pointer movement before consuming it. The Android emulator demo verified incoming
  and outgoing metadata, both archive statuses, and dragging both dials in both directions.
  All 263 unit tests, both builds, and release signature verification passed. Installed
  the release on the Motorola for manual testing.

- 2026-12-22 (Codex, recording pause and Back): Locked recording controls show Cancel,
  the microphone chooser when available, Pause or Resume, and camera flip for video, with
  Send at the right. CameraX pause and resume events drive the separate AAC recorder, and
  the timer excludes paused intervals. System Back and the thread's Back button pause an
  active recording and keep the chat open. Repeated Back keeps the recording paused.
  The emulator demo verified both timers, voice resume, camera flip during a pause, and
  sending a paused video with H.264 and AAC tracks. All 263 tests, both builds, and release
  signature verification passed. Installed on the Motorola. External microphone selection
  and the thread Back button remain for manual phone testing.

- 2026-12-22 (Codex, recordings and local deletion): The timer starts the recording row.
  Voice puts Pause before Cancel. Video puts Cancel before the microphone chooser and camera
  flip. The chooser uses a microphone with a dropdown chevron. Multi-part video notes submit
  each clip as it is prepared. Compatible square H.264 recordings split at sync samples without
  transcoding. Other recordings still use the existing crop and encode path. Archived messages
  show the deleted status during the Undo window and remain in place while the archive writes.
  All 263 unit tests, both builds, and release signature verification passed. The emulator
  sent two parts from a 720x720 recording about five seconds apart, with the first ready after
  about 16 seconds. An Android probe split a compatible 70-second recording into two H.264/AAC
  clips in under half a second. Demo deletion persisted after restart, and Undo restored a
  pending deletion. Installed the release on the Motorola. Live Telegram sends and external
  microphone selection await the user's phone check.

- 2026-12-21 (Codex, message layout and recording controls): Outgoing and channel metadata
  aligns at the lower right. Channel views and timestamps share their original font size.
  Round videos keep a fixed size, and their player controls overlay the top of the feed in
  chats. The editing composer uses a writing hand. Round video capture keeps its preview
  between the latest messages and the shared recording controls. A microphone menu appears
  when Android exposes multiple recording sources. The default applies to voice and round
  video, falls back while disconnected, and is restored on reconnect. A recording-level choice
  applies to that capture. CameraX records the video while MediaRecorder captures the routed
  audio, and the tracks are muxed before regular splitting and sending.
  All 263 tests passed, both APKs built, and the release signature verified. The Android 15
  demo confirmed fixed playback bounds, new messages above the preview, sending after a simulated
  call, and voice capture with an unavailable USB default and a hidden microphone menu. A long
  capture with a camera flip produced two round videos with AAC audio. Reconnecting an actual
  headset remains unverified.

- 2026-12-21 (Codex, recording interruptions and permanent round video archive): Observed
  round videos start downloading immediately with their own priority. The archive retains them
  locally after deletion, including in channels, independently of the gallery and channel cache.
  The archive also tries to recover older deleted clips when the chat opens. Settings >
  Notifications can mute message and reaction sounds during a voice message while preserving
  channel vibration. The developer contact entry is hidden. Locked voice recordings can pause
  and resume. An incoming call pauses voice recording and stops round video capture for review.
  Recordings longer than a minute are split into consecutive round videos when sent.
  All 263 unit tests passed, both APKs built, and the release signature verified. Installed
  0.2.2 on the Motorola. On the Android 15 demo, a deleted round video played from the archive
  with its original file removed. Manual voice pause and resume and simulated call interruptions
  worked. A continuous recording produced two round videos of 59.5 and 21.8 seconds. Live
  Telegram calls, notification vibration, and paired watch notifications remain unverified.

- 2026-12-21 (Codex, recordings, Replies and notifications): The archive prefetches observed
  round videos in channels as well as chats. Save media can request a deleted round video's
  file again when TDLib still has access. Settings > Media selects the voice message microphone.
  The attachment menu stages photos and videos from the system camera. Ordinary videos support
  the round player's hold gestures, and the round bubble has no side fullscreen button. Replies
  links target the original comment and hide the bot command button on that route. Message and
  reaction alerts are silent while a voice message plays. Bridged message notifications include
  sender details and app artwork. Message times and delivery icons are 30% larger at the lower
  left, with revised editing and archive markers. All 261 unit tests and the debug and release
  builds passed. Release APK signature verification passed. The Android 15 demo sent a captured
  photo and video without captions, held video playback at 2x and restored 1.5x on release, and
  saved a deleted round video to the gallery. The microphone selection survived an app restart.
  Debug lint reports existing WebRTC and Compose errors. A physical phone, paired watch, and live
  Replies navigation still need checks.

- 2026-12-21 (Codex, Play build): Bumped the release to 0.2.2 (version code 4) and ran
  `tools/build_play_bundle.sh`. The output is `~/Downloads/SufferedGram-0.2.2-4.aab`.
  Bundletool validation and JAR signature verification passed. The upload certificate matched
  the preceding Play bundle. The manifest has the Play package ID, and the arm64 bundle
  contains TDLib and both call audio libraries. Play Console upload was not performed.
  The phone still has the tested 0.2.1 build with the same feature changes.

- 2026-12-21 (Codex, performance audit): Compared the previous commit and the current
  release on the same Android 15 emulator in the offline demo, in two alternating runs per
  version. Cold startup medians were 320 and 394 ms before, and 601 and 287 ms after.
  Feed scroll frame time at the 95th percentile was 44-61 ms before and 48-61 ms after.
  The runs did not establish a repeatable slowdown. The default archive can now prefetch
  larger video notes using two low-priority workers. Multiple visible WEBM stickers can
  use software decoders. CPU, battery, and live download costs for these cases were not
  measured on the phone.

- 2026-12-21 (Codex, sticker suggestion order): Known emoji matches rank TGS first, then
  favorites and recently sent stickers within each format group, following the official
  Android client's local sort. The account shares the rank index across chats and replaces
  it from TDLib updates. The index is seeded lazily from TDLib's existing lists when needed.
  Public fallback results keep TDLib's order and use its existing search cache. All 260 unit
  tests and the release build passed. Installed on the Motorola. Live ordering on the phone
  still needs a check.

- 2026-12-21 (Codex, sticker playback): Feed playback tracks individual stickers inside the
  list viewport and limits playback to six visible stickers. WEBM playback prefers software
  decoding and restarts explicitly at the end in both the feed and preview. Android 15 emulator
  checks covered repeated TGS and durationless WEBM playback, player release on scroll and
  backgrounding, and restart on return. All 259 unit tests and both builds passed. Installed
  the release on the Motorola. The original sticker still needs a check on that phone.

- 2026-12-21 (Codex, feedback and sticker suggestions): Settings > About > Contact developer
  resolves @objectivpythonbot on production accounts, checks for a private bot chat and opens
  it without sending anything. Ticket IDs and forwarding replies need a bot backend.
  A single emoji in the composer shows matching stickers after 150 ms. TDLib searches
  public sets if there are no known matches. Tap to send or hold for a preview and send options.
  All 258 unit tests and the release build passed. Installed on the razr. Live bot navigation
  and emoji suggestions still need a phone check.

- 2026-12-21 (Codex, media, stickers and replies): Known-size videos, video documents with
  previews, MP4 animations, voice, round video and audio can play from TDLib ranges. A concurrent
  save feeds the player from its growing file. Viewer errors show the TDLib or player reason.
  Retry refreshes file state, and failed streams offer a separate full download. Retained
  media without a caption can be selected for Save media. Round videos bypass the archive's
  8 MiB prefetch limit and follow the private gallery setting. The sticker picker offers
  Recommended sets and a long-press preview. Tap tiles in a set to preview them. WEBM uses
  muted Media3 playback with thumbnail fallback. VP9 transparency may appear black.
  Swipe left to reply. During a playback reply the buttons send a timed reply, a plain reply,
  or a standalone message from left to right. The Android 15 review emulator in read-only
  mode verified the swipe, all three sends and the Recommended tab in the offline demo.
  All 256 unit tests, debug and release builds and release APK signature verification passed.
  Phone checks remain for live streaming and seeking, retry, sticker playback and recommendations,
  and deletion followed by gallery export.

- 2026-12-20 (Codex, bot support phase 1): Inline keyboards follow message edits and route
  button actions through the chat. The composer supports reply keyboards, force replies, and bot
  commands in private chats and groups. Empty bot chats show Start and blocked bots show Restart.
  Mini app buttons share one unsupported action. The offline demo includes Demo Bot with inline
  and reply keyboards, commands, and canned answers. All 244 unit tests and the release build
  passed with zero Kotlin warnings. Phone checks remain for live bot actions, keyboard and IME
  transitions, command interactions, Start and Restart, and TalkBack.
  Claude, same day: a tap on a /command or on monospace text in a message copies it (the user's
  choice; commands are sent from the "/" menu and suggestions). Reply keyboards open by themselves
  only when TDLib marks them isPersonal; a used one-time keyboard stays behind the toggle. Reply
  with several messages selected forwards them into the same chat.

- 2026-12-19 (Codex, voice call audio): Phone builds can use the tgcalls reference engine
  for protocol versions 11.0.0 and 10.0.0, with WebRTC's Android audio device module.
  The account controller serializes native operations on IO and displays the media connection
  state. The route defaults to a connected headset or the earpiece and supports speaker and
  mute. The pinned build script produces separate stripped ARM64 tgcalls and JNI shared libraries.
  Their sizes are 9,432,432 and 52,736 bytes. All 237 unit tests passed with audio enabled,
  and the fallback release also built. The Play bundle passed inspection for the absence of
  call libraries, code, manifest components, resources, and notices. Phone checks remain for
  official-client calls, audio routing, muting, hang-up, background capture, and network handover.

- 2026-12-19 (Codex, voice call signaling): Phone builds select the calls source and resource
  directories and merge the call manifest library. Play uploads select the stub by default.
  The account controller and root call screen handle signaling, microphone permission, and
  incoming and ongoing call notifications. The silent media engine advertises an empty library
  version list. The connected screen explains that call audio is unavailable. All 234 unit tests,
  including five call tests, passed via direct JUnit with the Gradle-compiled classes because
  the workspace sandbox blocks Gradle's local test socket. The debug and release APKs and the
  Play-configured bundle built offline with zero Kotlin warnings. Package inspection found the
  app call classes, resources, and manifest entries in both APKs and confirmed their absence from
  the Play bundle. The local bundle used debug signing. Phone checks remain for live signaling and call
  controls, microphone permission and demo errors, and foreground and background notifications.

- 2026-12-19 (Claude, Play listing): store assets for review are in `~/Downloads/SufferedGram-store/`
  (en-US only; the user relies on Play's machine translations): short and full description, 8 phone
  screenshots 1080x1920 from the demo account on the `review` emulator (`wm size 1080x1920`, demo
  status bar, Hide demo badge), `feature_graphic_1024x500.png` from `tools/make_feature_graphic.py`.
  Privacy policy URL: https://murbenchik.com/projects/sufferedgram/privacy/android (source text in
  `docs/privacy-policy.html`). The Play API answers 404 until the first AAB is uploaded by hand and the
  service account has access; then upload the listing with playconsole_update (preview, user reviews,
  then stage/commit only with the user).

(Briefly: what is done, what is broken, what is next. Newest first.)

- 2026-12-19 (Claude): visible counts use `grouped()` (1_234_567; TalkBack strings keep plain
  digits); hidden link targets shown as "text [url]" (`withLinkTargets`); every external link
  asks first (`rememberGuardedUriHandler`); rich link previews (`LinkPreviewCard`); channel video
  notes fill the post width and open full screen; seek pills next to pause. Phone: installed as
  dev.sufferedgram, needs a fresh sign-in; the features are not yet checked by the user.
- 2026-12-19 (Claude): sponsored messages in channels (Telegram API terms 3.3): `ChannelAds`
  asks once after the history shows, waits for the media download, shows one card below the
  newest post, marks it viewed only when the whole text is on screen; click, About and report.
  Not yet seen on a live channel. New launcher icon (ghost paper plane, adaptive with a themed
  monochrome layer). Public repo: github.com/moonvent/SufferedGram (history scanned: no keys).
- 2026-12-19 (Codex, sent media originals): Real accounts keep up to 500 original URI
  references per slot under no-backup storage. Upload success links the final TDLib file's
  unique ID to the URI. Full-size viewing, playback, and export prefer the TDLib copy, then a
  readable, size-matched original, then a download. Chat exports embed photos from the same
  source. Background prefetch skips mapped files and checks readability when a consumer opens
  them. Eviction and account wipe release grants after the last reference. Voice and round-video
  recordings move into TDLib's managed media folders before sending. All 199 unit tests and the
  release build passed with zero Kotlin source warnings. Phone checks remain for picker and share
  grants, restart and missing originals, gallery saves, playback, and cleanup.

- 2026-12-19 (Codex, promotional demo): The offline demo seeds 14 chats with relative dates,
  Personal, Work, and Channels folders, a playable 0:04 voice reply, a poll and quiz, a linked
  comment thread, and an edit and deletion in the local archive. Bundled assets total 966,726
  bytes. Demo Settings saves Hide demo badge per slot. Log out of the demo and use Try demo
  from sign-in for a fresh seed. Reopening or switching to an existing demo preserves local
  changes and the badge preference. All 199 unit tests and the release build passed with zero
  Kotlin warnings. Phone checks remain for offline entry and reset, chat and folder rendering,
  badge persistence, media and timestamp playback, voting, comments, and the archive examples.

- 2026-12-18 (Codex, playback and timecode controls): The composer and video viewer offer
  separate plain and timestamped replies. Both composer buttons support silent and scheduled
  sends, including attachment captions. Closing the composer chip cancels the reply. The
  mini-player and viewer step one second per tap and repeat on hold. Voice, round video, and
  audio playback controls expose both steps to TalkBack. All 189 unit tests and the release
  build passed with zero Kotlin warnings. Phone checks remain for both send paths and playback
  resume, draft and chip behavior, tap and hold seeking at the bounds, and TalkBack.

- 2026-12-18 (Codex, Settings): Settings now uses one lazy list with category headings,
  dividers, and a persistent search field. Search matches word prefixes in titles, current
  summaries, and keywords, ignoring case and accents. Accessibility controls and the font
  preview are inline. Accounts uses the existing switcher sheet, and About opens font licenses.
  All 190 unit tests and the release build passed with zero Kotlin warnings. Phone checks remain
  for layout, TalkBack, search and Back, and the existing setting actions.

- 2026-12-18 (Codex, startup speed): TDLib key preparation overlaps active graph construction
  and JNI startup on IO. The first chat-list draw releases queued archive and notification work,
  album previews, folder icon lookups, and secondary notification sessions. Headless and slow
  launches have a three-second fallback. Shortcut publishing keeps its 15-second delay, and
  channel cleanup waits 60 seconds after authorization. Chat rows use inline JPEGs and fetch
  only visible small avatars at priority 4. Channel archive prefetch waits for the feed layout
  and covers the visible rows plus two on each side. Perfetto sections use the `tg:` prefix.
  All 185 unit tests, the release build, and the baseline profile build passed with zero Kotlin
  warnings. Phone checks remain for cold startup, scrolling and folders, downloads, account
  switching and notifications, and encrypted archive retention.

- 2026-12-18 (Codex, timecode replies): Typing during shared voice, round video, or audio
  playback pauses the item and adds a timestamp reply. The chip follows seeks and playback
  and freezes if the player switches while the draft has text. Playback resumes once TDLib accepts the message. Unsent drafts save the
  timestamp as plain text with the reply. Standard videos offer a reply field in the viewer.
  Received TDLib timestamp links seek loaded media. All 182 unit tests, including the demo
  send test, and the release build passed with zero Kotlin warnings. Phone checks remain for
  chip and viewer behavior, live timestamp links, TalkBack, and send variants.

- 2026-12-18 (Codex, local encryption t32): Real slots use Keystore-wrapped TDLib and
  SQLCipher archive keys. Settings reports migration, restart, and archive failures. The
  archive verifies schema version and row counts before replacement, and key loss offers a
  confirmed slot reset. All 173 unit tests, the host SQLCipher export smoke test, and the
  release build passed with zero Kotlin warnings. Phone checks remain for existing session
  and archive retention, restart and locked-screen notifications, recovery on a disposable
  account, and demo isolation and startup timings.

- 2026-12-18 (Codex, t34): Channel posts and discussion-group messages open comment and
  reply threads in the existing message screen. The footer uses cached commenter avatars and
  live reply counts. The thread scope applies to history, drafts, sends, read receipts, pins,
  and media paging. The archive stores thread IDs for observed messages and retains older
  deletions in the discussion chat archive. All 160 unit tests, the SQLite archive migration
  and filtering checks, and the release build passed with zero Kotlin warnings. Phone checks
  remain for footer updates and unread state, paging and isolation, sending and recording,
  message actions, and archive retention.

- 2026-12-18 (Codex, t33): Android shares enter MainActivity and open the searchable chat picker
  for the active account. The picker puts Saved Messages first and allows account switching.
  Incoming files are copied on IO under the temporary read grant, and the composer uses its normal
  attachment, caption, and send modes. Direct Share publishes up to eight recent chats once per
  minute using cached avatars and opens a valid destination directly. Back closes a cold share
  task and returns to app navigation for a warm share. All 155 unit tests and the release build
  passed with zero Kotlin warnings. Phone checks remain for mixed shares, large copy and cancel,
  returning from cold and warm shares, sign-in, disclaimer, demo, account switching, and Direct Share.

- 2026-12-18 (Codex, t32): Single and multi-row selections share the action order. Reply and
  Edit stay visible and disable for multiple rows. Batch reactions use the common choices,
  and batch pins use one dialog, pin oldest first, and notify at most once. Permission loads
  debounce and run concurrently for up to 100 actionable IDs. Batch deletion checks all its
  message IDs, including album members. All 147 unit tests and the release build passed with zero
  Kotlin warnings. Phone checks remain for layout, reactions and expansion, pin order and
  notifications, rapid selection changes, and existing batch actions.

- 2026-12-18 (Codex, t31): Try demo on sign-in and Add account opens one offline slot.
  The local backend drives the existing chats, folders, composer, search and media screens
  with bundled data. It saves reviewer changes to a slot-local JSON snapshot and posts
  Alex's background replies through the normal notification renderer. Log out and Delete
  account remove the demo slot's internal data. All 141 unit tests and the release build passed
  with zero Kotlin warnings. Phone checks remain for offline entry and account switching, playback
  and recording, message actions and search, reply notifications, restart persistence and cleanup.

- 2026-12-18 (Codex, t30): The chat-list title uses the folder tabs' icons. With multiple
  signed-in accounts, the active avatar and first name open the switcher and yield width
  to the folder title. The disclaimer accept button appears only after tapping THIS.
  The expanded tap target uses the text layout, and reduced motion skips the reveal and
  scroll animations. All 135 unit tests and the release build passed with zero Kotlin
  warnings. Phone checks remain for folder icon matching, account switcher taps and title
  truncation, and the disclaimer reveal on first launch and from Settings.

- 2026-12-18 (Codex, t29): The account registry reserves slots 0 and 1 for the existing
  production and test paths. Settings and a long press on the chat-list title open the
  switcher. Switching rebinds Compose in the same activity, while signed-in TDLib clients
  stay connected under one foreground service. Notification groups and actions use slot
  IDs. Cancelling login, logging out, and deleting an account remove that slot's local data
  and return to a signed-in account when available. All 132 unit tests and the release build passed
  with zero Kotlin warnings. Phone checks remain for legacy migration, adding and cancelling
  reviewer accounts, duplicate detection, unread badges and notification routing, and account
  removal and fallback.

- 2026-12-18 (Codex, t28): Settings opens a full-screen account deletion page with Telegram's
  web link, an optional reason, typed confirmation, and a final dialog. Auth checks for 2-step
  verification before requesting deletion, handles password retries, and shows server waits.
  Successful deletion follows the existing logout flow and clears the active environment's TDLib
  data, archive, recordings, camera preview, and account preferences. All 125 unit tests and the
  release build passed with zero Kotlin warnings. Phone checks remain for the confirmation and web
  link, password retries and server errors, and login and data isolation after deletion. Use only
  a test account.

- 2026-12-18 (Codex, t27): Unauthenticated login routes the test-number prefix to TDLib's
  test servers after the existing client closes. The selected environment persists, and
  leaving test login or logging out of a test account returns to production. Each environment
  has its own TDLib directories, archive database, media cache and account preferences.
  Registration shows the server's terms and minimum age and accepts an optional last name.
  All 121 unit tests and the release build passed with zero Kotlin warnings. Phone checks remain
  for reviewer login, restart and return to production, existing production sessions, registration,
  and background notification delivery and actions.

- 2026-12-18 (Codex, t26): The composer shows Send beside the recorder for a blank reply
  when text sending is allowed. Blank replies send a period with the existing silent and
  scheduled options. Staged attachments use their regular Send action. All 117 unit tests
  and the release build passed with zero Kotlin warnings. Phone checks remain for reply
  controls, recording, send modes, editing, and restricted chats.

- 2026-12-18 (Codex, t25): Accessibility settings persist the bundled fonts, reading scale and
  spacing, reduced motion, colour palette, and haptics. Message and chat summaries expose
  TalkBack actions, playback position, and recording without a hold. The viewer shows captions
  in the selected font. All 112 unit tests and the release build passed with zero Kotlin warnings.
  Phone checks remain for glyph fallback and scaling, palette readability, TalkBack navigation
  and recording, and reduced motion and haptics.

- 2026-12-18 (Codex, t24): Save media in the selection panel and album action sheet saves
  full-size photos, videos, animations and video notes to the viewer's gallery folders. Voice,
  audio and documents go to Downloads/SufferedGram. Up to three workers download missing files
  at low priority. The snackbar shows progress, cancellation and totals for saved, failed and
  protected files. Exports keep known names and add suffixes for duplicates. All 108 unit
  tests and the release build passed with zero Kotlin warnings. Phone checks remain for album
  membership, gallery and Downloads output, mixed results and cancellation.

- 2026-12-18 (Codex, t23): voice and video capture start on finger-down. The timer uses the
  down timestamp, and the controls appear at 120 ms for a drag or 150 ms for a stationary
  hold. A short tap discards the capture and switches mode. Voice preparation runs on IO
  and the square camera preview is laid out before a press. `RecordStart` logs recorder
  starts, the first cold preview frame, and the first recorded video frame for each capture.
  Plain message taps enter selection and interactive controls keep their gestures. Batch
  deletion shows the common TDLib scopes, uses one Delete label for a single scope and one
  Undo for the batch, and retains archive copies. All 103 unit tests and the release build
  passed with zero Kotlin warnings. Phone checks remain for startup timings, tap cleanup,
  recording gestures and sends, selection and scrolling, and deletion, Undo, and retention.

- 2026-12-17 (Codex, t22): chat rows show a heart badge for unread reactions and can
  preview a newer reaction when TDLib supplies the reactor and message. The feed jumps to
  the oldest unread reaction, pulses its chip when viewed, and marks all reactions read on
  a long press. Folder totals continue to use TDLib unread-chat counts. Pinned TDLib skips
  reaction push notifications, so the app posts from live unread-reaction updates using
  the account reaction settings. Count-only increases resolve a notification target when
  the new message can be identified. Tapping the notification centers and highlights that
  message. All 99 unit tests and the release build passed with zero Kotlin warnings.
  Phone checks remain for live badges and previews, folder counts, jumps and pulses, mark-all,
  and background notification delivery and navigation.

- 2026-12-17 (Codex, t21): centered message jumps stop at the feed edges. Latest notification
  taps open at the composer, and incoming messages keep the feed pinned when it is at the
  bottom. Settings offers a Right rail. Message selection shows the deletion scopes allowed by
  TDLib and offers four-second Undo. Leaving the chat or backgrounding the app commits pending
  deletions. Lock and Cancel stay armed past their targets until the drag retreats below the
  threshold. Captioned media uses local thumbnails or accent labels in the chat list and shares
  text previews with notifications. All 97 unit tests and the release build passed with zero
  Kotlin warnings. Phone checks remain for jump entry points and live arrivals, rail insets,
  deletion and archive behavior, recording gestures, and media previews.

- 2026-12-17 (Codex, t20): voice and video note holds start at 200 ms. The record button
  follows the finger at 1.5x scale, and releasing on Lock or Cancel selects that action.
  The cancel chip slides left. The archive keeps completed media and prefetches eligible
  photos and notes up to 8 MiB. Channel copies expire under the channel cache setting and
  are removed by its clear action. Deleted notes use the shared player, photos and videos
  use the media viewer, and retained files use the attachment actions. Settings shows
  saved media size and sets the shared chat and message selection alignment. A horizontal
  swipe saves the new side. All 86 unit tests and the release build passed with zero
  Kotlin warnings. Phone checks remain for gestures and camera startup, playback and file
  actions after deletion, cache expiry, and selection alignment and persistence.

- 2026-12-17 (Codex, t19): Settings replays the interactive disclaimer. Declining clears
  acceptance and closes the app. Message jumps center and highlight the target row, including
  albums and retained deletions. Missing targets show a short snackbar. Notification taps
  target the latest message. Bottom tabs are the default when no folder position is saved,
  and the now-playing bar and selection actions sit at the bottom. The chat header opens
  the profile from the avatar and title. Still top-placed for the next UI pass are titles,
  connection status, search, overflow menus, the pinned-message bar, and optional Top tabs.
  All 82 unit tests and the release build passed with zero Kotlin warnings. Phone checks remain
  for both disclaimer outcomes, centered jumps and missing targets, bottom controls, and chat
  header navigation.

- 2026-12-17 (Codex, t18): opening a chat or sending immediately clears its manual unread mark.
  Folder badges follow TDLib unread counts. Notification replies and mark-read actions also clear
  the flag, while notification groups still follow actual unread messages. Polls render live
  question and option text, votes, quiz feedback, closing timers, and paged public voter lists.
  The attachment menu creates polls in eligible chats with the existing silent and scheduled send
  options. Polls that permit new options expose Add option, and option changes show service rows.
  Previews use the poll question, and retained poll options and known counts appear in HTML/PDF
  exports. All 78 unit tests and the release build passed with zero Kotlin warnings in changed
  files. Phone checks remain for unread marks and notifications, poll display and voting, voter
  paging and profiles, creation permissions and send modes, and retained poll exports.

- 2026-12-17 (Codex, t17): rich messages render cached blocks for formatted text, quotes, lists,
  dividers, photos, videos, animations, audio, voice notes, covers, collages, slideshows, embedded
  posts, maps, details and related articles. Thumbnails start loading when visible. Visual media
  shares the viewer in reading order, and TDLib-marked streamable videos with known sizes use
  range downloads. Maps open by coordinate, and unsupported blocks show a placeholder. Chat
  previews and notifications use flattened text. All 69 unit tests and the release build passed
  with zero Kotlin warnings. Phone checks remain for rendering and links, thumbnail loading
  while scrolling, viewer paging and seeking, sound controls and maps.

- 2026-12-17 (Codex, t16): the feed shows WEBP with Coil, TGS with Lottie Compose, animated emoji,
  and static WEBM thumbnails. TGS parsing runs on one worker and caches 32 compositions. At most six
  visible stickers loop when the chat is active and Autoplay stickers is enabled. The composer grid
  opens recent and installed stickers and shares silent and scheduled send controls. Feed long-press
  opens the set for installation or removal. Retained deletions use the emoji-prefixed sticker label.
  All 64 unit tests and the release build passed with zero Kotlin warnings in the changed files.
  Phone checks remain for rendering and previews, scroll frame times and pause/resume, the keyboard
  handoff, direct/silent/scheduled sends, and adding/removing sets.

- 2026-12-17 (Claude): compile everything ahead of time. Install with `tools/install_release.sh` (installRelease +
  `cmd package compile -m speed -f`). `app/src/main/baseline-prof.txt` holds wildcard rules for all app and
  library code (~48k rules after R8), so Play installs compile everything at install. A sideloaded APK installs
  as `verify` (checked on the phone): profileinstaller hands over the profile on first launch and ART compiles
  it at the next background dexopt; an app cannot trigger compilation itself.

- 2026-12-17 (Codex, t15): the viewer keeps Share, Copy, and Save, pins open at the newest end,
  and the single-line composer centers its text with the controls. Profile descriptions reuse
  message links, cache parsed group descriptions, and copy on long press. Next-channel pull
  resolves the current folder on release and logs why a release did not open a channel.
  The first launch displays the disclaimer before login or chats until accepted. Settings
  offers a read-only copy. Accept the disclaimer by hand on a fresh install before generating
  baseline profiles or running benchmarks. All 60 unit tests and the release build passed
  with zero Kotlin warnings. Phone checks remain for viewer actions, pin paging, composer
  alignment, profile links and copying, channel pulls, and disclaimer acceptance and settings.

- 2026-12-17 step 7 done on the phone (razr 40 ultra, Android 16): baseline + startup profiles generated
  (app/src/release/generated/baselineProfiles, commit c06535d). Benchmarks, median / percentiles, None -> Baseline:
  cold start to chat list (full display) 545 -> 483 ms, initial display ~380 ms both;
  chat list scroll frame CPU P90 10.7 -> 6.5 ms, P99 26.7 -> 14.2 ms, overrun P90 +5.1 -> -2.4 ms (no jank);
  message feed scroll about equal (P90 7.1 -> 6.6 ms, P99 13.2 -> 13.3 ms). Regenerate the profile after big
  UI changes (stickers, rich media) with the user present.

- 2026-12-17 (Codex, t14): app, tdlib and baselineprofile use minSdk 31, and the TDLib JNI build
  targets API 31. `notifications/BackgroundConnection.kt` treats the runtime notification permission
  as granted on 31-32 and uses an untyped foreground service on 31-33, with `specialUse` from 34.
  `TgApplication.kt` registers the clock receiver through AndroidX. All 54 unit tests and both app
  release and baseline-profile builds passed with zero Kotlin warnings. The app APK contains the
  API 31 JNI library with 16 KB alignment.
  Release lint passed with no `NewApi`, `InlinedApi` or `ObsoleteSdkInt` findings. Its baseline tracks
  19 existing errors. Phone checks remain for startup, background notifications and reboot, bars and
  keyboard, picker and file actions, recording, and playback.

- 2026-12-17 (Codex): staged photo and video batches default to As media and can switch to
  original-quality files. Media videos move trailing MP4 metadata ahead of media data without
  re-encoding, set TDLib streaming support, and upload a cached frame thumbnail. The upload
  tracker cleans up the thumbnail with its video. All 53 unit tests and the release build passed
  with zero Kotlin warnings. A real H.264/AAC MP4 decoded after rewriting with identical packet
  hashes and timestamps. Phone checks remain for recipient streaming, thumbnails, and both send modes.

- 2026-12-17 (Codex): immediate voice and text sends slide up from the composer, and video
  notes move and scale from the recorded preview bounds. The feed keeps the temporary row key
  through TDLib confirmation so each send animates once with graphics layers. The chat list
  title crossfades to the current folder in both layouts and ellipsizes long names. All 50 unit
  tests and the release build passed with zero Kotlin warnings. Phone checks remain for preview
  alignment, send animation smoothness at 60 and 120 Hz, scroll and reopen behavior, and folder
  titles during taps and swipes.

- 2026-12-17 (Codex): video-note CameraX setup is warmed in eligible chats. Only a record press
  binds the camera. The preview stays bound for five seconds after recording, and a dimmed,
  blurred last frame or pulsing gradient fades out on the first live frame. Settings offers
  30 or 60 fps when a lens supports 60 fps for the selected quality. TgCamera logs bind and
  preview timings, measured FPS, and square crop time. All 48 unit tests and the release build
  passed with zero Kotlin warnings. Phone checks remain for privacy indicator timing, cold and
  repeat starts, gestures, lens switching, and recorded and cropped FPS.

- 2026-12-17 (Codex): the next-channel footer appears below the newest post as the feed moves up
  with resistance. Both move through graphics layers, with a spring return on release. The 192 dp
  pull reaches a 96 dp reveal, ticks once, and opens the next channel only on release. All 48 unit
  tests and the release build passed with zero Kotlin warnings. Phone checks remain for footer
  placement, gesture behavior, the channel transition, and frame rate.

- 2026-12-17 (Codex, t9): the next-channel gesture takes a 192 dp pull, ticks once at full progress,
  and opens on release. Top folder tabs use the pager's snap spring and a continuous indicator.
  The viewer copies full-size photos through FileProvider and shows download progress. Hashtags
  and cashtags open search scoped to the current chat, all chats, and eligible public posts.
  Silent forwarding records send marks for both the forwards and the optional comment.
  All 47 unit tests and the release build passed with zero Kotlin warnings. Phone checks remain for
  the pull threshold and haptics, folder animation, clipboard paste, live tag search, and silent forwarding.

- 2026-12-17 (Codex, t8): document and audio bubbles support download progress, cancellation,
  opening via the system chooser, sharing, and saving numbered copies under Downloads/SufferedGram.
  Document previews in the media viewer offer the same file actions. Top folders use a horizontal
  pager with individual scroll positions and pause paging during chat selection. A rightward drag
  in a chat reveals the current folder and returns to it when dismissed. Forwarding can send a
  separate comment before the forwarded messages in each destination. Long-press message selection
  uses a bottom panel for reactions and actions, including multi-message copy with sender and time.
  All 43 unit tests and the release build passed with zero Kotlin warnings in changed files. Phone
  checks remain for file actions, folder paging, gesture arbitration and frame rate, forward ordering,
  and selection actions.

- 2026-12-17 (Codex, t7): the composer edits text and captions, including scheduled messages,
  while preserving formatting entities. Message actions and selection offer deletion at the scopes
  allowed by TDLib, and retained deletions keep their trash mark. At the newest channel message,
  pulling up opens the next unread channel in the current folder, wrapping at the end. Saved Messages
  uses a bookmark avatar, and the reaction picker uses 32 dp custom emoji. All TDLib message-content
  types have preview labels. HTML and PDF export show archived deletions and earlier versions in time
  order, including older messages deleted during the selected period. All 40 unit tests, the SQLite
  export query check, and the release build passed with zero Kotlin warnings in changed files. Phone
  checks remain for edits, deletion scopes and retention, channel pulls, Saved Messages, reaction and
  fallback bubbles, and both export formats.

- 2026-12-17 (Codex, t6): the composer supports silent and scheduled sends for text, attachments,
  and locked voice and video notes. Attachments wait for Send so the same options are available.
  The clock opens a live scheduled list with edit, send now, and delete. Archive schema 5 keeps
  send marks and metadata for exporting messages later deleted. Scheduled delivery uses TDLib's
  explicit video publication update where available and a one-minute content match otherwise.
  The chat header exports HTML or A4 PDF to Documents/SufferedGram with cancellable history paging.
  HTML embeds included photos and saves JPEG copies in the media folder. All 32 tests and the release
  build passed with zero Kotlin warnings in changed files. SQLite migrations from versions 1 to 4
  passed. Phone checks remain for composer gestures, live scheduled delivery, notification marks,
  and opening, sharing, and cancelling exports.

- 2026-12-17 (Codex, t5): global search combines local chats and contacts, public and server chats,
  exact usernames, and paged message results with highlighted snippets and anchored navigation.
  TDLib stores up to ten recently opened search results per account. Settings controls playback
  step and maximum, and a long press opens a speed picker for voice messages, video notes, and
  videos. All 29 unit tests and the release build passed with zero Kotlin warnings in the changed
  files. Phone checks remain for live search, paging and anchors, recent chats, and speed changes
  and persistence across all three playback surfaces.

- 2026-12-17 (Codex, t4): the archive links or copies completed private and group media into
  `filesDir/archive_media` and uses those paths for deleted rows and edit history. Turning off
  retention offers to keep or delete the saved media. Private and Saved Messages photos and videos
  export to the gallery by default, with deduplication by TDLib file unique ID. Settings shows
  TDLib storage and sets or clears the channel-only cache. All 23 unit tests and the release build
  passed with zero Kotlin warnings in the changed files. SQLite migration checks passed from archive
  schema versions 1, 2, and 3. Phone checks remain for archive rendering and cleanup, gallery
  deduplication, and channel-only eviction.

- 2026-12-17 (Codex, t3): feed photos, videos, animations and document previews open in a full-screen
  pager. Albums seed the pager and TDLib supplies neighboring photos and videos in both directions.
  The viewer reuses the playback speed and supports gallery export, sharing and forwarding. The
  composer sends picker media in groups of up to ten and sends documents individually. The first
  item takes the caption, pending rows show cancellable upload progress, and the upload tracker keeps
  source copies until TDLib succeeds or deletes the pending message. All 20 unit tests and the release
  build passed with zero Kotlin warnings in the changed files. Phone checks remain for gestures, playback,
  gallery and share actions, mixed albums, document picking, and mid-upload cancellation.

- 2026-12-17 (Codex, t2): message actions add a long-press sheet, quick reactions, reaction chips and
  paged reactor lists, forwarding to multiple chats, and a live pinned bar with a paged pinned list.
  TDLib message properties gate reply, forwarding and pinning. Reaction updates replace the affected
  cached row. All 16 unit tests and the release build passed with zero Kotlin warnings in the
  changed files. Phone checks remain for gestures, reaction permissions, forwarding attribution,
  and live pinning across private chats, groups and channels.

- 2026-12-17 (Codex, t1): chat rows grow with their text, Settings holds background connection and archive
  options, and folders can switch between the left rail and top tabs. Both layouts include Archive even
  with no custom folders. Long-press selection supports mute, read/unread, pin and archive. Profiles and
  channel bars share the mute duration picker. The archive DB migrates and prunes activity to five events
  per user. Unit tests, a SQLite migration/pruning check, and the release build passed with zero Kotlin
  warnings. Phone checks remain for text scaling, settings and folder layout, bulk actions, timed mute
  expiry, and activity history.

- 2026-12-17 (user feedback round 2, phone away): deleted/observed activity/edit history work. Queue for Codex,
  one task at a time, Claude reviews + commits each (briefs in the Claude scratchpad b2/, runner run_task.sh):
  t1 chat list (taller rows, Settings screen, folders left/top setting, multi-select: mute 15m/30m/1h/8h/forever,
  read/unread, pin, archive; same mute choice in profile/channel bar; activity history max 5);
  t2 message actions (long-press sheet, reactions + who reacted, forwarding, pinned bar + all pinned);
  t3 media viewer (zoom, pager, video) + attachments (photo picker, files, albums);
  t4 storage (deleted media kept by archive — a deleted screenshot did not load; private media to
  Pictures/SufferedGram; channel media cache 1-2 days via OptimizeStorage);
  t5 global search (chats, usernames, messages) + speed step setting, max 3x;
  t6 send silent / scheduled with marks in the feed (own always; incoming silent only via TDLib Notification.isSilent,
  incoming scheduled is not exposed by Telegram) + scheduled list; chat export HTML/PDF, last 1/7/15/30/180/360 days.
  All six done and committed 2026-12-17 (af0e1d3, aa8769f, 511ecbb, 6877645, 73d7170, then t6); none checked on
  the phone yet: next session installs and walks the phone checks listed in each Codex entry above.
  Phone check 2026-12-17 (Claude): rows, Settings, top folders, search, pinned bar, deleted/edited marks,
  edit history, action sheet, viewer paging, silent send + mark, PDF export all work. Notifications are NOT
  broken: TDLib delays them 30 s (server option notification_cloud_delay_ms, not client-writable) while another
  client (desktop) is online, and drops them if the message is read there meanwhile — same as official apps.
  Debug recipe: `Client.execute(SetLogTagVerbosityLevel("notifications", 1))` -> logcat tag DLTD. Fixed: the app
  now sets option "online" while on screen (5c60f3f). Test message "test_silent" left in Saved Messages: delete
  it once delete exists (t7). t7 queued: edit/delete, next-channel gesture, Saved Messages title, reaction size,
  export deleted, unsupported content types (#tg notes in Saved Messages are the user's feature requests).

- 2026-12-17: archive (`archive/`, Codex): own SQLite DB (not Room), updates queued without suspending and
  written in batches on IO; deleted messages stay in the feed with a trash mark, edited ones open a
  version history sheet; archive size and the "Keep deleted messages" toggle in the chat list menu.
  Observed activity (`profile/ObservedActivity.kt`) in private chat headers when last seen is hidden, and
  in profiles. Verified by Codex: edit x2 + delete in Saved Messages kept all 3 versions in the DB.
  Unverified on screen (phone was locked): deleted row look, history sheet, activity line, media retention.
  Next: user checks these; step 7 benchmarks with the user present.

- 2026-12-17: notifications (`notifications/`, Codex): `BackgroundConnectionService` (specialUse FGS, MIN/LOW
  channel, restarts on boot and package replace, "Background connection" toggle in the chat list menu,
  one-time POST_NOTIFICATIONS + battery optimization prompts), TDLib notification API rendered as
  MessagingStyle per chat with Reply and Mark as read, tap opens the chat (`NotificationChatNavigation`).
  A chat on screen gets no notifications: `MessageScreen` reports itself through `LocalOpenChatTracker`
  (Claude). Verified: service foreground, chat notifications posted. Unverified: reboot, the prompts,
  tap and actions. Note for scripts: grep logs for Codex's real limit message, not "usage limit" (this
  file contains the phrase).

- 2026-12-16: folders rail (`chats/ChatFolderRail.kt`), chat header with status/typing (`profile/ChatActionTracker`),
  profile screen (phone spoiler, usernames, share contact/link, mute), channel mute bar — by Codex; both runs
  hit the Codex Plus usage limit (resets 00:59) during their final checks, Claude verified on the phone.
  Claude added `td/RichMessageText.kt`: TDLib 1.8.71 `MessageRichMessage` (page blocks) flattened to
  FormattedText for previews and the feed (media blocks skipped for now); rail labels auto-shrink.
  Next: archive of deleted/edited messages + observed activity, notifications (briefs ready).

- 2026-12-16: fixes (Codex): live updates — TdClient now emits into a buffered SharedFlow with tryEmit (a
  recording-cleanup collector awaited storage and stalled delivery for everyone); the chat list keeps new
  arrivals visible when scrolled to the top. RULE: collectors of `updates` never suspend; awaiting work goes
  into a separate job. Also: connection-state line, mini-player tap jumps to the message, mute icon,
  adaptive launcher icon.

- 2026-12-16: step 7 prepared (Codex), not yet run on the phone: `:baselineprofile` module (generator journey +
  6 macrobenchmarks), profileinstaller, Compose stability fixes, startup IO off main. Runbook:
  `baselineprofile/README.md`. ALWAYS pass `-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true`
  to connected tasks, otherwise AGP uninstalls the app and the login (TDLib DB) is lost. Run only with the
  phone unlocked and the user present. The journey opens the first two chats, which marks them read.

- 2026-12-16: step 6 written (Codex): video note bubble (circle, ring seek, speeds, auto-advance voice<->video),
  recording overlay with CameraX (square ViewPort, Media3 Transformer 384x384 fallback), recordings deleted
  after send/cancel. Builds, unit tests pass. NOT verified on the phone (it was locked): recording
  dimensions, crop path, flip camera, sending of voice and video. The user tests recording themselves
  (agents must not switch on the camera/mic of the user's phone unattended).

- 2026-12-16: step 5 done (Codex): `media/MediaPlaybackController` (one ExoPlayer, global speed 1x/1.5x/2x,
  persisted), voice bubble with waveform and seeking, mini-player, auto-advance, hold-to-record with
  cancel/lock, 5-bit waveform codec with unit tests. Verified on the phone: playback, seeking, speeds.
  Not yet verified: recording and sending.

- 2026-12-16: step 4 done (Codex): package `messages/` (MessageSession = data, MessageTimeline/Screen/Bubble = UI).
  UI moved to English strings.xml. Checked on the phone: channel feed with photos, formatting, links,
  views, signatures, replies. Not yet checked: sending, first-unread positioning, long photo-heavy scroll.

- 2026-12-16: the user logged in on the phone, the chat list works ("looks good at first glance").
  The user asked: everything in English (UI text too, via strings.xml), no country-specific defaults.
- 2026-12-16: steps 2–3 written by Codex: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, Compose BOM 2026.06.01,
  runs on JDK 25. Release APK 37 MB (almost all of it libtdjni.so).
- 2026-12-16: TDLib v1.8.71 (b04fce43) built for arm64: `./tools/build_tdlib.sh`, ~2.5 min;
  libtdjni.so 33 MB, 16 KB alignment verified. The script builds gperf and missing Perl modules
  itself in build-tdlib/, no sudo needed.
- 2026-12-16: project created, plan approved by the user.
