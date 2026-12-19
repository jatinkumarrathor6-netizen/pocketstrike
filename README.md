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
