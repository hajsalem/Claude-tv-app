# Wheel Remote

A phone app that turns your screen into a classic click-wheel music player that remotely
controls whatever is playing on the phone: Spotify, YouTube Music, or any other app that
shows media controls in the notification shade.

## What it does

- **Touch click wheel.** Slide around the ring to scroll, with a click sound and a haptic
  tick on every step. Tap the top of the ring for **Menu** (back), right for **Next**,
  left for **Previous** and bottom for **Play/Pause**. The centre button is **Select**.
- **Menus:** Now Playing, Up Next, Recently Played, Sources, Settings.
- **Now Playing:** cover art, a scrolling title, artist, album and a progress bar.
  Turning the wheel changes the volume, including on a Cast or Connect device. Press the
  centre button to scrub through the song with the wheel.
- **Up Next:** the playing queue. Select a song to jump to it.
  - **YouTube Music** and most local players share their queue with Android, so this
    works out of the box.
  - **Spotify** doesn't share its queue that way. Connect your Spotify account
    (*Settings → Spotify Up Next*) and the queue is read from Spotify's Web API instead.
    Selecting a song there skips forward to it.
- **Recently Played:** every song the app has seen play since it was opened.
- **Sources:** follow whatever is playing (the default), or stick to one app.
- **Themes:** Classic White, Black, Silver, Red, Blue and Midnight (dark screen).
- **Settings:** click sound on/off and volume, haptics, wheel speed, keep screen on.

The click sounds are synthesised by the app itself (`Clicker.java`). No sound files are
copied from any device.

## First run

1. Install `wheel-remote.apk` from the repo's [latest release](../../../releases/latest).
2. Open it and choose **Allow access**, then turn on *Wheel Remote* under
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
4. In Wheel Remote, open *Settings → Spotify Up Next → Client ID*, paste it, then choose
   **Connect** and approve in the browser.

The app only asks for permission to read playback state. Sign-in uses PKCE, so no client
secret is stored. A Spotify app in development mode only works for accounts you add under
its *User Management*. If you get "Spotify refused", add your account there.

## Limits

- What Up Next and the controls can do depends on the music app. Some apps ignore seek
  or don't publish a queue; for those, Up Next says so and Recently Played still works.
- Pressing Play when no app has an active session sends a normal "play" media key, which
  usually resumes the last music app.

## Code

| File | What |
| --- | --- |
| `MediaHub.java` | Finds the playing app's media session, its metadata, queue, art and controls, plus volume. |
| `MediaListener.java` | Empty notification listener; it only exists so access can be granted. |
| `SpotifyQueue.java` | Optional Spotify Web API sign-in (PKCE) and `GET /me/player/queue`. |
| `ClickWheelView.java` | The wheel: turns angle into steps and taps into buttons; drawing. |
| `ScreenView.java` | The screen: bezel, status bar, menu lists, marquee text, slide transitions. |
| `NowPlayingPage.java` | The Now Playing screen, with volume and scrubbing. |
| `Clicker.java` | Synthesised click sounds (SoundPool) and haptics. |
| `Theme.java` | Colour themes. |
| `MainActivity.java` | Glue: menus, settings, Spotify sign-in redirect. |

`PreviewRenderTest` (unit test, Robolectric) renders screenshots with a fake playing
session into `wheel/build/previews/`. CI uploads them as the `wheel-previews` artifact.

Build locally with `./gradlew :wheel:assembleRelease`.
