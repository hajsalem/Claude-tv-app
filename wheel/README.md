# ClickWheel: Retro Music Remote

A phone app that turns your screen into a classic click-wheel music player that remotely
controls whatever is playing on the phone: Spotify, YouTube Music, or any other app that
shows media controls in the notification shade.

## What it does

- **Touch click wheel.** Slide around the ring to scroll, with a click sound and a haptic
  tick on every step. Tap the top of the ring for **Menu** (back), right for **Next**,
  left for **Previous** and bottom for **Play/Pause**. The centre button is **Select**.
- **Menus:** Now Playing, Search, Library, Up Next, Recently Played, Shuffle, Repeat, Sources,
  Settings.
- **Now Playing:** cover art, a scrolling title, artist, album and a progress bar, plus
  shuffle and repeat icons when they're on. Turning the wheel changes the volume,
  including on a Cast or Connect device. Pressing the centre button changes what the
  wheel does, in this order: scrub through the song, Shuffle (Off / Songs), Repeat
  (Off / One / All), then back to volume. After a few idle seconds it returns to volume
  on its own.
- **Shuffle and Repeat:** also on the main menu, where pressing them switches them.
  This uses the standard Android commands, which most players support. If an app doesn't,
  its own shuffle/repeat button (from its notification) is pressed instead. For Spotify,
  the Web API is used when your account is connected (needs Premium). If an app
  ignores the request, a message says so.
- **Shuffle stays on:** music apps (YouTube Music especially) switch shuffle off when you
  start another playlist or album. Once you switch shuffle on, ClickWheel switches it
  back on after every such reset, including while the app is closed, until you turn it
  off. Turning shuffle off in the music app itself (without changing what's playing)
  also counts as turning it off. You can switch this off with *Settings → Keep shuffle on*.
- **Library:** browse the folders and playlists of the music apps on your phone and play
  them, through the same Android interface Android Auto uses. Many players (podcast apps,
  local music players) allow this. **Spotify and YouTube Music only allow approved apps**
  such as Android Auto, so for them Library says it was refused.
  - **Spotify playlists:** with your Spotify account connected, Library → Spotify shows
    your playlists from the Web API: Play, Shuffle play, or pick a song. Starting
    playback from another app needs **Premium**. Without it, the playlist opens in Spotify
    instead.
  - **YouTube Music** has no public API for your library that this app can use, so its
    playlists can't be browsed here.
- **Up Next:** the playing queue. Select a song to jump to it.
  - **YouTube Music** and most local players share their queue with Android, so this
    works out of the box.
  - **Spotify** doesn't share its queue that way. Connect your Spotify account
    (*Settings → Spotify Up Next*) and the queue is read from Spotify's Web API instead.
    Selecting a song there skips forward to it.
  - **Remove songs from this playback:** hold the centre button on a song (or pick
    *Remove songs…* at the bottom) to start selecting. The centre button ticks or unticks
    songs; *Remove N songs* at the top takes them out, and Menu cancels. This only changes
    what is playing now: the playlist saved in the music app is never touched.
    - Apps that accept queue edits from other apps drop the songs for real.
    - For the rest (Spotify included) ClickWheel leaves them out of Up Next and skips
      them: it jumps past them just before the song ahead ends when it can see the
      queue, and otherwise skips a removed song as soon as it starts, so you may hear a
      moment of it. This works with the app closed too.
    - Removals are forgotten when another app plays, when the app moves on to another
      playlist, or when you start something new from ClickWheel. *Restore removed
      songs* at the bottom of Up Next brings them back sooner.
- **Recently Played:** every song the app has seen play since it was opened.
- **Search:** like the classic players: scroll along the strip of letters at the bottom
  and press the centre to add one (hold the centre to delete; *Keyboard* opens the phone
  keyboard). Results fill in above. Scroll back past **A** to *Results* and press the
  centre to go into them; Menu goes back to typing. Results include:
  - **Play "…"**, which asks the playing app to find and play the best match (works
    with YouTube Music, which shares no search results);
  - the playing app's own search results, for apps that allow it (not Spotify or
    YouTube Music);
  - Spotify songs and playlists, with your account connected;
  - matches in Recently Played.
- **Workout card:** your workouts as plain text, in a card above the player on the same
  screen, so the whole player stays in view while you train.
  - **Several workouts:** tap the name at the top (e.g. *Push day ▾*) to switch, or pick
    *New workout…* for Push, Pull, Leg day, Upper, Lower, Full body, Cardio, Core,
    Mobility, Rest day or a name of your own. Rename and Delete are in the same menu.
  - **Tick off exercises:** one exercise per line; tap a line to tick it (it's crossed
    out) or untick it. Lines starting with `#` are headings. The top shows "3 of 8 done";
    *Reset* clears the ticks, and a new day starts every workout with nothing ticked.
  - **Edit:** opens the text for typing (the player steps aside for the keyboard);
    **Done** or Back saves it on the phone.
  - *Settings → Workout card* turns it off, and *Workout text* sets the text size. While
    it's on, the player sits at the bottom of the screen.
- **Sources:** follow whatever is playing (the default), or stick to one app.
- **Themes:** Classic White, Black, Silver, Red, Blue and Midnight (dark screen).
- **Settings:** click sound on/off and volume, haptics, wheel speed, layout (Low puts
  the screen and wheel at the bottom, within reach of your thumb; Centered is the original
  layout), keep screen on.

The click sounds are synthesised by the app itself (`Clicker.java`). No sound files are
copied from any device.

## First run

1. Install `wheel-remote.apk` from the repo's [latest release](../../../releases/latest).
2. Open it and choose **Allow access**, then turn on *ClickWheel* under
   *Notification access*. Android only lets apps see and control other apps' music
   through this permission. The app never reads your notifications.
3. Play something in Spotify or YouTube Music and come back.

## Spotify "Up Next" (optional)

Spotify's queue is only available through its Web API, which needs your own free
developer app:

1. Go to <https://developer.spotify.com/dashboard>, choose **Create app** and tick
   **Web API**.
2. Add this exact **Redirect URI**: `wheelremote://spotify-callback`
3. Copy the app's **Client ID**.
4. In ClickWheel, open *Settings → Spotify Up Next → Client ID*, paste it, then choose
   **Connect** and approve in the browser.

The app asks to read playback state and your playlists, and to control playback (for
Play and Shuffle/Repeat). Sign-in uses PKCE, so no client secret is stored. If you
connected before playlists were added, choose **Reconnect** in the same menu. A Spotify app in development mode only works for accounts you add under
its *User Management*. If you get "Spotify refused", add your account there.

## Limits

- What Up Next and the controls can do depends on the music app. Some apps ignore seek
  or don't publish a queue; for those, Up Next says so and Recently Played still works.
- Pressing Play when no app has an active session sends a normal "play" media key, which
  usually resumes the last music app.

## Free and Pro

The Google Play version is free, with a one-time **Pro** unlock (in-app product id
`pro_unlock`, bought through Google Play billing).

- **Free:** the click wheel, Now Playing, Up Next, Recently Played, shuffle and repeat,
  Sources, the Classic White and Black themes, and one workout with ticking.
- **Pro:** all 6 themes, unlimited workouts, removing songs from Up Next, Search, Library,
  Spotify Up Next and playlists, and Keep shuffle on.

Locked rows say *Pro* and open the Pro page (also under *Settings → ClickWheel Pro* and at
the bottom of the main menu). Pro is remembered for offline use and checked with Google
Play on every start, so a refund takes it away again.

Builds:

- `wheel-remote.apk` (the `personal` build type): sideload APK with everything unlocked.
- `clickwheel-play.aab` (`bundleRelease`): the upload for Google Play, signed with the
  private upload key from the repo secrets `UPLOAD_KEYSTORE_B64`, `UPLOAD_STORE_PASSWORD`,
  `UPLOAD_KEY_ALIAS` and `UPLOAD_KEY_PASSWORD`. Without them CI skips it.

## Name

The app is called **ClickWheel: Retro Music Remote** (app info, notification access, store
listing) and shows as **ClickWheel** under the home screen icon, where long names get cut off.
The package id stays `app.wheelremote`, so updates install over earlier builds.

## Code

| File | What |
| --- | --- |
| `MediaHub.java` | Finds the playing app's media session, its metadata, queue, art and controls, plus volume, shuffle and repeat. |
| `MediaListener.java` | Notification listener: needed for access, and keeps the session watch running in the background. |
| `Core.java` | Shared hub, Spotify, shuffle and queue-trimming objects for the screen and the background listener. |
| `QueueTrimmer.java` | Songs removed from the current playback in Up Next: removed by the app where it allows it, otherwise skipped. |
| `ShuffleKeeper.java` | Shuffle across sources, and keeping it on when an app resets it on a new playlist. |
| `SpotifyApi.java` | Optional Spotify Web API: sign-in (PKCE), queue, playlists, play, shuffle/repeat. |
| `LibraryBrowser.java` | Browses other apps' libraries through `MediaBrowserService`. |
| `ClickWheelView.java` | The wheel: turns angle into steps and taps into buttons; drawing. |
| `ScreenView.java` | The screen: bezel, status bar, menu lists, marquee text, slide transitions. |
| `NowPlayingPage.java` | The Now Playing screen, with volume and scrubbing. |
| `Clicker.java` | Synthesised click sounds (SoundPool) and haptics. |
| `WorkoutPanel.java` | The workout card above the player: tick-off lines, workout switching, in-place editing. |
| `Pro.java` | The one-time Pro unlock through Google Play billing. |
| `Workouts.java` | The saved workouts and today's ticks. |
| `Theme.java` | Colour themes. |
| `MainActivity.java` | Glue: menus, settings, Spotify sign-in redirect. |

`PreviewRenderTest` (unit test, Robolectric) renders screenshots with a fake playing
session into `wheel/build/previews/`. CI uploads them as the `wheel-previews` artifact.

Build locally with `./gradlew :wheel:assembleRelease`.
