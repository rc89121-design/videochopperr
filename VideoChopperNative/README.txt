VIDEO CHOPPER - NATIVE ANDROID APP
==================================
A real Android app (no Termux, no browser). It uses the phone's own storage,
video player and a built-in ffmpeg. Features: keep/skip pattern, start time,
cut-out parts (with a player that has sound and exact seeking), four zoom
choices, flip, noise reduction, volume in dB, an end video. Results are saved
to Movies/VideoChopper. (Links/URL downloads are not in this version.)

GET THE APK - NO PROGRAMS TO INSTALL (builds in the cloud, free)
 1. Make a free account at github.com and create a new repository.
 2. Unzip this project. Drag ALL the files and folders inside it into the repository's
    upload page (app, gradle, tests, settings.gradle, build.gradle, gradle.properties,
    README.txt and the hidden folder .github). Press "Commit changes".
    - If .github does not upload: Add file > Create new file, name it
      .github/workflows/build-apk.yml and paste the text from that file.
 3. Open the "Actions" tab. "Build APK" starts by itself (about 8 minutes the first time).
 4. When it has a green tick, open it and download "VideoChopper-APK" (a zip).
    Inside is app-debug.apk.
 5. Copy app-debug.apk to your phone, tap it, allow "Install unknown apps".
    Needs Android 10 or newer.

IF THE BUILD SHOWS A RED CROSS
 Open the failed run, click the red step, and send the last 30 lines of the
 message to whoever is helping you. The code was checked and the editing and
 noise-reduction logic was tested, but it could not be built on a real
 Android toolchain before delivery, so a small fix may be needed.

ALTERNATIVE: Android Studio on a PC/Mac
 Open this folder in Android Studio, wait for sync, then Build > Build APK(s).

USING THE APP
 - Choose a video. Press Play in the player to watch it.
 - To cut parts: pause, press "Mark cut START", pause later, press "Mark cut END".
   Repeat as needed. The times fill the box (you can edit them by hand).
 - Pick your options and press Start. Keep the app open and the screen on while it
   works. Phones are slower than computers; noise reduction adds extra time.
 - Share or play the finished video from the buttons at the bottom.

LICENCE NOTE
 This build uses the GPL edition of ffmpeg (for the x264 encoder). That is fine for
 personal use. If you ever share the app with others, GPL rules apply.
