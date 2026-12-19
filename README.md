# Pocket Strike AR

An Android AR shooter inspired by the "toy guns" video: the phone's camera is the battlefield,
you aim by moving the phone, and a first-person rifle with iron sights sits over the live feed.

## Build and run

1. Install **Android Studio** (Koala or newer) and open this folder (`PocketStrikeAR`).
2. Let Gradle sync (needs internet once, for AndroidX / CameraX).
3. Plug in a real Android phone (Android 7.0+, USB debugging on) and press **Run**.
   - Or: **Build > Build APK(s)**, then copy `app/build/outputs/apk/debug/app-debug.apk` to the phone.
4. Allow the camera when asked. Hold the phone in landscape.

A real phone is needed for proper play: the emulator has no live room to aim around in
(its virtual sensors work, though, and without a gyro the game falls back to drag-to-aim).

## How to play

* Move the phone to aim. The front-sight post is the crosshair; green toy soldiers are pinned to
  fixed spots in your room, so turn around to find them.
* **FIRE** button (or tap anywhere) shoots. Hold it for rifle auto-fire. Headshots do double damage.
* **Aim button** (bottom-left) zooms in (1.6x camera zoom).
* Right column: **weapon swap** (rifle / pistol), **reload**, **fire**.
* Red arrows at the screen edge show where off-screen enemies are. A flashing arrow and a red
  glow with "!" means an enemy is about to shoot. Shooting it first spoils its aim.
* Low on ammo? **Scan the floor**: tilt the phone down and hold the crosshair on the glowing
  crate until the ring fills to get **+1 MAGAZINE**.
* Health slowly regenerates if you stay out of trouble. Waves get bigger and tougher.
  Best score is saved on the phone.

## Code map (`app/src/main/java/com/pocketstrike/ar/`)

| File | What it does |
|---|---|
| `MainActivity.kt` | Camera permission, CameraX preview, immersive full screen, wiring |
| `GameView.kt` | The whole game: world, enemies, waves, ammo, projection, rendering, HUD, touch |
| `Orientation.kt` | Rotation-vector sensor -> camera forward/right/up in world space |
| `Sfx.kt` | Procedurally generated sound effects + vibration (no asset files) |

## Tuning

* `GameView.HFOV_DEG` (66) - horizontal field of view of your phone's camera. If targets seem to
  "slide" against the room when you turn, nudge this up or down by a few degrees.
* Weapon stats: `rifle` / `pistol` near the top of `GameView`.
* Difficulty: `startWave`, `spawnEnemy`, `enemyShoot` (enemy damage, count, HP, fire rate).

## Multiplayer (2 to 4 players, free-for-all)

One laptop is the server; everybody's phone connects to it over the **same Wi-Fi** (a phone hotspot works too).
School or office Wi-Fi often blocks devices from talking to each other - use a hotspot if it won't connect.

**1. Start the server on the laptop (one time: install Node.js from https://nodejs.org, LTS version)**
* Windows: double-click `server/start-server.bat`
* Mac / Linux: open a terminal in the `server` folder and run `node server.js`
* It prints your laptop's address, for example `192.168.1.5`. Keep that window open.
* If Windows Firewall asks about Node.js, tick **Private networks** and click **Allow access**.

**2. Join from every phone**
* Open the app, type a name and the laptop address, tap **JOIN GAME**.
* The server gives each player a colour: **red, blue, green or yellow**. The top of the screen tells you yours.
  **Wear something in that colour** (a T-shirt, a bib, a cap, or tape a big sheet of coloured paper on your chest).
  The phone looks at the colour under each face to know *who* it is aiming at.

**3. Check it works, then start**
* Before the match you can already see the coloured boxes on your friends. The box takes the friend's colour
  and shows his name and health. A grey box with "?" means the colour wasn't recognised - move closer, face the light,
  or wear a stronger colour.
* When everyone is in the room, everybody taps **READY**. A 3-2-1 countdown starts.

**4. Fight**
* Aim so the crosshair is on a friend's body or face and shoot. Everyone has 100 HP; headshots do double damage.
* Whoever reaches 0 HP is **removed from the server**. The last player standing wins.

**How the aiming works (and its limits)**
* No tagging and no Wi-Fi tracking: the phone's camera finds faces on the phone itself (Google ML Kit, no internet needed),
  so you can walk around.
* A person can only be hit while their **face is visible to your camera**. Someone turned away from you or wearing a mask
  cannot be hit - that is part of the game.
* **Range:** up to about 5 to 6 metres at normal zoom. For targets 6 to 10 metres away, press the **aim button**
  (bottom-left): it zooms the camera 2.5x so faces are big enough for the detector. If the phone is slow or the room
  is dim, long range gets less reliable.
* Colours get confused in very dim or coloured lighting, or if someone wears a lot of a second colour.
* Up to **4 players** (there are 4 colours the camera can reliably tell apart).

Server code: `server/server.js` (no packages to install, set `PORT=6000` to change the port from 5050).
