package com.pocketstrike.ar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random

/**
 * The whole game: a transparent view drawn on top of the live camera feed.
 *
 * World model: the player stands at the origin. Every enemy / ammo crate is a direction
 * (yaw, pitch) in the sensor's world frame plus a distance. Each frame those directions are
 * projected through the phone's current orientation, so targets stay "pinned" to the room
 * while you swing the phone around.
 */
class GameView(
    ctx: Context,
    private val ori: Orientation,
    private val sfx: Sfx,
    private val cfg: GameConfig = GameConfig()
) : View(ctx) {

    enum class State { PLAYING, PAUSED, OVER }

    var onZoom: ((Float) -> Unit)? = null
    var onQuit: (() -> Unit)? = null
    var hasCamera = true
    var state = State.PLAYING
        private set

    companion object {
        /** Horizontal field of view of the rear camera preview, in degrees. Tweak per device if targets "swim". */
        const val HFOV_DEG = 66f
        const val ENEMY_HEIGHT_M = 1.6f
        const val PLAYER_HEIGHT_M = 1.7f
        /** Hue angle (degrees, camera Cb/Cr plane) of each player colour: red, blue, green, yellow. */
        val COLOR_HUES = floatArrayOf(108.7f, 350.6f, 232f, 170.6f)
        val COLOR_RGB = intArrayOf(0xFFFF4B3E.toInt(), 0xFF3D8BFF.toInt(), 0xFF3DDC6A.toInt(), 0xFFFFD93D.toInt())
        val COLOR_NAMES = arrayOf("RED", "BLUE", "GREEN", "YELLOW")
        /** Player-vs-player damage is scaled down so duels last a few seconds. */
        const val PVP_DAMAGE_SCALE = 0.45f
        const val PLAYER_MAX_HP = 100f
        private const val D2R = 0.017453292f
    }

    // ---------------------------------------------------------------- model classes

    private class Weapon(
        val name: String,
        val magSize: Int,
        val damage: Float,
        val rps: Float,
        val auto: Boolean,
        val reloadTime: Float,
        var mag: Int,
        var reserve: Int
    )

    private class Enemy(var yaw: Float, val pitch: Float, val dist: Float, val maxHp: Float) {
        var hp = maxHp
        var strafe = if (Random.nextBoolean()) 1f else -1f
        var strafeT = 1.5f + Random.nextFloat() * 2f
        var atk = 1.5f + Random.nextFloat() * 2f
        var windup = 0f
        var muzzle = 0f
        var hitFlash = 0f
        var spawnT = 0f
        var dead = false
        var deathT = 0f
        var sx = 0f
        var sy = 0f
        var ph = 0f
        var ang = 0f
        var visible = false
        var onScreen = false
    }

    private class Crate(val yaw: Float, val pitch: Float, val dist: Float) {
        var progress = 0f
        var life = 25f
        var sx = 0f
        var sy = 0f
        var size = 0f
        var visible = false
    }

    private class Popup(val text: String, var x: Float, var y: Float, val color: Int, val size: Float) {
        var t = 0f
    }

    // ---------------------------------------------------------------- game state

    private val dp = ctx.resources.displayMetrics.density
    private val prefs = ctx.getSharedPreferences("pocketstrike", Context.MODE_PRIVATE)
    private var best = prefs.getInt("best", 0)
    private var newBest = false

    private val enemies = ArrayList<Enemy>()
    private val crates = ArrayList<Crate>()
    private val popups = ArrayList<Popup>()

    private val rifle = Weapon("RIFLE", 30, 20f, 9f, true, 1.7f, 30, 90)
    private val pistol = Weapon("PISTOL", 12, 35f, 3.5f, false, 1.2f, 12, 48)
    private var weapon = rifle
    private var pending = rifle

    private var hp = PLAYER_MAX_HP
    private var score = 0
    private var kills = 0
    private var wave = 0
    private var waveBreak = 1f
    private var spawnQueue = 0
    private var spawnTimer = 0f
    private var elapsed = 0f
    private var lastDamageAt = -10f
    private var hurt = 0f
    private var hitMark = 0f
    private var hitKill = false
    private var cooldown = 0f
    private var reloadT = 0f
    private var swapT = 0f
    private var recoil = 0f
    private var flash = 0f
    private var ads = false
    private var adsT = 0f
    private var zoom = 1f
    private var zoomTarget = 1f
    private var bannerText = ""
    private var bannerT = 0f
    private var swayX = 0f
    private var swayY = 0f
    private val lastFwd = FloatArray(3)
    private var haveLast = false
    private var overSince = 0L
    private var last = SystemClock.uptimeMillis()

    // multiplayer (free-for-all against friends through the laptop server)
    private val mp = cfg.multiplayer
    var net: NetClient? = null
    private var connected = false
    private var myId = -1
    private var myColor = 0
    private var phase = "waiting"
    private var myReady = false
    private val players = ArrayList<PlayerInfo>()
    private val seen = ArrayList<Seen>()
    private var lastFrame: DetFrame? = null
    private var lastDetAt = 0L
    private var countdown = 0
    private var countdownT = 0f
    private var endTitle = ""
    private var endLine = ""
    private var endWin = false

    // touch
    private var firing = false
    private var fireId = -1
    private var dragId = -1
    private var lastTx = 0f
    private var lastTy = 0f

    // layout
    private var iL = 0f
    private var iT = 0f
    private var iR = 0f
    private var iB = 0f
    private var rFire = 0f
    private var rSmall = 0f
    private var fireX = 0f
    private var fireY = 0f
    private var reloadX = 0f
    private var reloadY = 0f
    private var swapX = 0f
    private var swapY = 0f
    private var adsX = 0f
    private var adsY = 0f
    private var pauseX = 0f
    private var pauseY = 0f
    private var readyX = 0f
    private var readyY = 0f

    // overlay buttons: rect + action id (1 resume, 2 restart, 3 quit)
    private val ovRects = ArrayList<RectF>()
    private val ovIds = ArrayList<Int>()

    // ---------------------------------------------------------------- paints / cached shaders

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private var drawAlpha = 1f

    private val tfItalic: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC)
    private val tfBold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

    private var vignetteShader: Shader? = null
    private var rifleShader: Shader? = null
    private var pistolShader: Shader? = null
    private var bgShader: Shader? = null
    private var flashShader: Shader? = null

    private val pt = FloatArray(3)

    init {
        setBackgroundColor(Color.TRANSPARENT)
        if (mp) showBanner("CONNECTING TO SERVER...", 3f)
        else showBanner("SWEEP THE ROOM - SHOOT THE TOY SOLDIERS", 4f)
    }

    // ---------------------------------------------------------------- public API

    fun setInsets(l: Int, t: Int, r: Int, b: Int) {
        iL = l.toFloat(); iT = t.toFloat(); iR = r.toFloat(); iB = b.toFloat()
        layoutButtons()
        invalidate()
    }

    fun pause() {
        if (state == State.PLAYING) {
            state = State.PAUSED
            firing = false
            fireId = -1
            dragId = -1
        }
    }

    private fun resume() {
        if (state == State.PAUSED) {
            state = State.PLAYING
            last = SystemClock.uptimeMillis()
        }
    }

    private fun restart() {
        enemies.clear(); crates.clear(); popups.clear()
        rifle.mag = rifle.magSize; rifle.reserve = 90
        pistol.mag = pistol.magSize; pistol.reserve = 48
        weapon = rifle; pending = rifle
        hp = PLAYER_MAX_HP; score = 0; kills = 0; wave = 0; waveBreak = 1f
        spawnQueue = 0; spawnTimer = 0f; elapsed = 0f; lastDamageAt = -10f
        hurt = 0f; hitMark = 0f; cooldown = 0f; reloadT = 0f; swapT = 0f
        recoil = 0f; flash = 0f; newBest = false
        if (ads) toggleAds()
        firing = false; fireId = -1; dragId = -1
        state = State.PLAYING
        last = SystemClock.uptimeMillis()
        showBanner("GET READY", 2f)
    }

    // ---------------------------------------------------------------- layout

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutButtons()
        val wf = w.toFloat()
        val hf = h.toFloat()
        vignetteShader = RadialGradient(
            wf / 2f, hf / 2f, hypot(wf, hf) * 0.55f,
            intArrayOf(0x00FF0000, 0x00FF0000, 0xCCFF1010.toInt()),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        rifleShader = LinearGradient(
            0f, 0.56f * hf, 0f, 1.05f * hf,
            intArrayOf(0xFFA3A9B1.toInt(), 0xFF6A7078.toInt(), 0xFF2E3236.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        pistolShader = LinearGradient(
            0f, 0.56f * hf, 0f, 0.98f * hf,
            intArrayOf(0xFFB5BAC1.toInt(), 0xFF70767E.toInt(), 0xFF383C41.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        bgShader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(0xFF1D2430.toInt(), 0xFF0B0E13.toInt()),
            null, Shader.TileMode.CLAMP
        )
        flashShader = RadialGradient(
            0f, 0f, 0.14f * hf,
            intArrayOf(0xFFFFFFE0.toInt(), 0xCCFFC840.toInt(), 0x00FF8000),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
        )
    }

    private fun layoutButtons() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f) return
        val m = 14 * dp
        rFire = 38 * dp
        rSmall = 28 * dp
        fireX = w - iR - m - rFire - 8 * dp
        fireY = h - iB - m - rFire
        reloadX = fireX
        reloadY = fireY - rFire - rSmall - 12 * dp
        swapX = fireX
        swapY = reloadY - rSmall * 2 - 12 * dp
        adsX = iL + m + rSmall + 10 * dp
        adsY = h - iB - m - rSmall - 6 * dp
        readyX = adsX
        readyY = adsY - rSmall * 2 - 12 * dp
        pauseX = iL + m + 20 * dp
        pauseY = iT + m + 20 * dp
    }

    // ---------------------------------------------------------------- camera / projection

    private fun focal(): Float =
        (width / 2f) / tan(HFOV_DEG * D2R / 2f) * zoom

    private fun camYaw(): Float = atan2(ori.fwd[0], ori.fwd[1])

    private fun angDiff(a: Float, b: Float): Float = atan2(sin(a - b), cos(a - b))

    /** Projects a world direction. Returns depth factor (cos of angle to view axis); <= 0.08 means not visible. */
    private fun project(yaw: Float, pitch: Float, out: FloatArray): Float {
        val cp = cos(pitch)
        val dx = sin(yaw) * cp
        val dy = cos(yaw) * cp
        val dz = sin(pitch)
        val f = ori.fwd
        val r = ori.right
        val u = ori.up
        val zc = dx * f[0] + dy * f[1] + dz * f[2]
        val xc = dx * r[0] + dy * r[1] + dz * r[2]
        val yc = dx * u[0] + dy * u[1] + dz * u[2]
        out[2] = atan2(yc, xc)
        if (zc < 0.08f) return zc
        val fo = focal()
        out[0] = width / 2f + fo * xc / zc
        out[1] = height / 2f - fo * yc / zc
        return zc
    }

    private fun projectAll() {
        val w = width.toFloat()
        val h = height.toFloat()
        val fo = focal()
        for (e in enemies) {
            val zc = project(e.yaw, e.pitch, pt)
            e.ang = pt[2]
            if (zc < 0.08f) {
                e.visible = false
                e.onScreen = false
                continue
            }
            e.sx = pt[0]
            e.sy = pt[1]
            e.ph = fo * ENEMY_HEIGHT_M / (e.dist * zc)
            e.visible = e.sx > -e.ph && e.sx < w + e.ph && e.sy > -e.ph && e.sy < h + e.ph
            e.onScreen = e.sx > 0f && e.sx < w && e.sy > 0f && e.sy < h
        }
        for (c in crates) {
            val zc = project(c.yaw, c.pitch, pt)
            if (zc < 0.08f) {
                c.visible = false
                continue
            }
            c.sx = pt[0]
            c.sy = pt[1]
            c.size = fo * 0.45f / (c.dist * zc)
            c.visible = c.sx > -c.size && c.sx < w + c.size && c.sy > -c.size && c.sy < h + c.size
        }
    }

    // ---------------------------------------------------------------- main loop

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        if (width > 0 && height > 0) {
            projectAll()
            if (mp) refreshSeen()
            if (state == State.PLAYING) update(max(dt, 0.001f))
            render(c)
        }
        postInvalidateOnAnimation()
    }

    private fun update(dt: Float) {
        elapsed += dt

        // --- gun sway: the viewmodel lags behind head movement
        val f = ori.fwd
        val r = ori.right
        val u = ori.up
        if (haveLast) {
            val idt = 1f / max(dt, 0.004f)
            val dx = f[0] - lastFwd[0]
            val dy = f[1] - lastFwd[1]
            val dz = f[2] - lastFwd[2]
            val vYaw = (dx * r[0] + dy * r[1] + dz * r[2]) * idt
            val vPit = (dx * u[0] + dy * u[1] + dz * u[2]) * idt
            val lim = height * 0.05f
            val tx = (-vYaw * height * 0.035f).coerceIn(-lim, lim)
            val ty = (vPit * height * 0.035f).coerceIn(-lim, lim)
            val k = min(1f, dt * 9f)
            swayX += (tx - swayX) * k
            swayY += (ty - swayY) * k
        }
        lastFwd[0] = f[0]; lastFwd[1] = f[1]; lastFwd[2] = f[2]
        haveLast = true

        // --- timers
        cooldown = max(0f, cooldown - dt)
        flash = max(0f, flash - dt)
        recoil = max(0f, recoil - dt * 7f)
        hurt = max(0f, hurt - dt * 1.6f)
        hitMark = max(0f, hitMark - dt)
        if (bannerT > 0f) bannerT -= dt
        if (countdownT > 0f) countdownT -= dt
        adsT += ((if (ads) 1f else 0f) - adsT) * min(1f, dt * 10f)
        zoom += (zoomTarget - zoom) * min(1f, dt * 10f)

        if (swapT > 0f) {
            val before = swapT
            swapT = max(0f, swapT - dt)
            if (before > 0.15f && swapT <= 0.15f) weapon = pending
        }
        if (reloadT > 0f) {
            reloadT -= dt
            if (reloadT <= 0f) {
                reloadT = 0f
                finishReload()
            }
        }
        if (firing && weapon.auto) tryFire()

        if (!mp) {
        // --- waves
        var alive = 0
        for (e in enemies) if (!e.dead) alive++
        if (spawnQueue > 0) {
            spawnTimer -= dt
            if (spawnTimer <= 0f) {
                spawnEnemy()
                spawnQueue--
                spawnTimer = 1.4f
            }
        } else if (alive == 0) {
            waveBreak -= dt
            if (waveBreak <= 0f) startWave()
        }

        // --- enemies
        for (e in enemies) {
            if (e.dead) {
                e.deathT += dt
                continue
            }
            e.spawnT = min(1f, e.spawnT + dt * 2f)
            e.hitFlash = max(0f, e.hitFlash - dt)
            e.muzzle = max(0f, e.muzzle - dt)
            e.strafeT -= dt
            if (e.strafeT <= 0f) {
                e.strafe = if (Random.nextInt(3) == 0) e.strafe else -e.strafe
                e.strafeT = 1.5f + Random.nextFloat() * 2.5f
            }
            if (e.windup <= 0f) e.yaw += e.strafe * 0.10f * dt
            if (e.windup > 0f) {
                e.windup -= dt
                if (e.windup <= 0f) {
                    e.windup = 0f
                    enemyShoot(e)
                    e.atk = max(1.2f, 3.0f - 0.15f * wave) + Random.nextFloat() * 1.5f
                }
            } else if (e.spawnT >= 1f) {
                e.atk -= dt
                if (e.atk <= 0f) e.windup = max(0.5f, 0.9f - 0.04f * wave)
            }
        }
        enemies.removeAll { it.dead && it.deathT > 1f }
        }

        // --- ammo crates on the floor
        val total = weapon.mag + weapon.reserve
        val low = total <= weapon.magSize
        if (low && crates.isEmpty() && swapT <= 0f) spawnCrate()
        val cx = width / 2f
        val cy = height / 2f
        val it2 = crates.iterator()
        while (it2.hasNext()) {
            val cr = it2.next()
            cr.life -= dt
            if (cr.visible && hypot(cr.sx - cx, cr.sy - cy) < 0.13f * height + cr.size * 0.5f) {
                cr.progress += dt / 0.7f
            } else {
                cr.progress = max(0f, cr.progress - dt * 1.5f)
            }
            if (cr.progress >= 1f) {
                rifle.reserve += rifle.magSize
                pistol.reserve += pistol.magSize
                score += 25
                showBanner("+1 MAGAZINE", 1.8f)
                sfx.pickup()
                it2.remove()
            } else if (cr.life <= 0f) {
                it2.remove()
            }
        }

        // --- floating text
        for (p in popups) {
            p.t += dt
            p.y -= 36f * dp * dt
        }
        popups.removeAll { it.t > 1f }

        // --- player
        if (!mp && elapsed - lastDamageAt > 5f && hp < PLAYER_MAX_HP) {
            hp = min(PLAYER_MAX_HP, hp + 4f * dt)
        }
        if (!mp && hp <= 0f) gameOver()
    }

    private fun startWave() {
        wave++
        spawnQueue = min(2 + wave, 7)
        spawnTimer = 0.5f
        waveBreak = 3f
        showBanner("WAVE $wave", 2.5f)
        sfx.wave()
    }

    private fun spawnEnemy() {
        val base = camYaw()
        var yaw = base
        for (i in 0 until 8) {
            val off = (40f + Random.nextFloat() * 140f) * (if (Random.nextBoolean()) 1f else -1f)
            yaw = base + off * D2R
            var clash = false
            for (o in enemies) {
                if (!o.dead && abs(angDiff(o.yaw, yaw)) < 0.3f) clash = true
            }
            if (!clash) break
        }
        val pitch = (-6f + Random.nextFloat() * 14f) * D2R
        val dist = 5f + Random.nextFloat() * 5f
        val hpMax = min(60f + wave * 8f, 140f)
        enemies.add(Enemy(yaw, pitch, dist, hpMax))
    }

    private fun spawnCrate() {
        val yaw = camYaw() + (Random.nextFloat() * 100f - 50f) * D2R
        val pitchDeg = -(35f + Random.nextFloat() * 20f)
        val pitch = pitchDeg * D2R
        val dist = 1.4f / sin(-pitch)
        crates.add(Crate(yaw, pitch, dist))
    }

    private fun enemyShoot(e: Enemy) {
        e.muzzle = 0.15f
        sfx.enemyShot()
        if (Random.nextFloat() < 0.7f) {
            val dmg = min(7f + wave, 18f)
            hp -= dmg
            hurt = 1f
            lastDamageAt = elapsed
            sfx.hurt()
            sfx.haptic(45)
        }
    }

    private fun gameOver() {
        state = State.OVER
        overSince = SystemClock.uptimeMillis()
        firing = false
        fireId = -1
        dragId = -1
        if (ads) toggleAds()
        if (score > best) {
            best = score
            newBest = true
            prefs.edit().putInt("best", best).apply()
        }
        sfx.hurt()
    }

    // ---------------------------------------------------------------- player actions

    private fun showBanner(s: String, sec: Float) {
        bannerText = s
        bannerT = sec
    }

    private fun toggleAds() {
        ads = !ads
        // multiplayer: stronger zoom so faces 10 m away are big enough for the detector
        zoomTarget = if (ads) (if (mp) 2.5f else 1.6f) else 1f
        onZoom?.invoke(zoomTarget)
    }

    private fun switchWeapon() {
        if (swapT > 0f) return
        pending = if (weapon === rifle) pistol else rifle
        swapT = 0.3f
        reloadT = 0f
        sfx.swap()
    }

    private fun startReload() {
        val wp = weapon
        if (reloadT > 0f || swapT > 0f || wp.mag >= wp.magSize || wp.reserve <= 0) return
        reloadT = wp.reloadTime
        sfx.reload()
    }

    private fun finishReload() {
        val wp = weapon
        val take = min(wp.magSize - wp.mag, wp.reserve)
        wp.mag += take
        wp.reserve -= take
    }

    private fun tryFire() {
        val wp = weapon
        if (swapT > 0f || reloadT > 0f || cooldown > 0f || state != State.PLAYING) return
        if (wp.mag <= 0) {
            sfx.click()
            cooldown = 0.3f
            startReload()
            return
        }
        wp.mag--
        cooldown = 1f / wp.rps
        recoil = 1f
        flash = 0.06f
        sfx.shot(wp === rifle)
        sfx.haptic(if (wp === rifle) 12 else 20)
        if (mp) {
            hitscanOpp(wp)
            net?.send(JSONObject().put("t", "shot"))
        } else {
            hitscan(wp)
        }
    }

    private fun hitscan(wp: Weapon) {
        val cx = width / 2f
        val cy = height / 2f
        var target: Enemy? = null
        var head = false
        var bestDist = Float.MAX_VALUE
        for (e in enemies) {
            if (e.dead || !e.visible || e.spawnT < 0.6f) continue
            val pw = e.ph * 0.42f * 1.3f + 10f * dp // slightly generous: aiming with a gyro is hard
            val top = e.sy - e.ph / 2f
            if (abs(cx - e.sx) <= pw / 2f && cy >= top - 6f * dp && cy <= e.sy + e.ph / 2f) {
                if (e.dist < bestDist) {
                    bestDist = e.dist
                    target = e
                    head = cy <= top + e.ph * 0.24f
                }
            }
        }
        val e = target ?: return
        val dmg = wp.damage * (if (head) 2f else 1f)
        e.hp -= dmg
        e.hitFlash = 0.12f
        if (e.windup > 0f) { // being shot spoils their aim
            e.windup = 0f
            e.atk = 1f + Random.nextFloat()
        }
        hitMark = 0.14f
        val px = e.sx
        val py = e.sy - e.ph * 0.35f
        if (e.hp <= 0f) {
            e.dead = true
            e.deathT = 0f
            kills++
            val pts = 100 + (if (head) 50 else 0)
            score += pts
            hitKill = true
            popups.add(Popup(if (head) "HEADSHOT +$pts" else "+$pts", px, py, 0xFFFFD54A.toInt(), 20f))
            sfx.kill()
        } else {
            score += 10
            hitKill = false
            popups.add(
                Popup(
                    if (head) "HEADSHOT +10" else "+10", px, py,
                    if (head) 0xFFFF8A65.toInt() else Color.WHITE, if (head) 16f else 14f
                )
            )
            sfx.hit()
        }
    }

    // ---------------------------------------------------------------- multiplayer

    private class PlayerInfo(val id: Int, val name: String, val color: Int, val hp: Int, val ready: Boolean)

    /** A person the camera sees: face box in screen pixels, and which player we think it is (-1 = unknown). */
    private class Seen(val l: Float, val t: Float, val r: Float, val b: Float, val pid: Int)

    private fun myColorRgb(): Int = COLOR_RGB[myColor.coerceIn(0, 3)]

    private fun playerById(id: Int): PlayerInfo? {
        for (p in players) if (p.id == id) return p
        return null
    }

    private fun toggleReady() {
        if (state != State.PLAYING || phase != "waiting" || !connected) return
        myReady = !myReady
        net?.send(JSONObject().put("t", "ready").put("on", myReady))
        sfx.pickup()
    }

    /** Called (main thread) every time the camera analysis finds people. */
    fun onDetections(frame: DetFrame) {
        lastFrame = frame
        lastDetAt = SystemClock.uptimeMillis()
    }

    private fun hueDiff(a: Float, b: Float): Float {
        var d = abs(a - b) % 360f
        if (d > 180f) d = 360f - d
        return d
    }

    /** Which opponent wears the colour seen under this face? */
    private fun identify(d: Det): Int {
        if (d.chroma < 14f) return -1
        var best = -1
        var bestDiff = 50f
        for (p in players) {
            if (p.id == myId) continue
            val diff = hueDiff(d.hue, COLOR_HUES[p.color.coerceIn(0, 3)])
            if (diff < bestDiff) {
                bestDiff = diff
                best = p.id
            }
        }
        return best
    }

    /** Convert the latest camera detections to screen pixels (the preview is centre-cropped to fill the screen). */
    private fun refreshSeen() {
        seen.clear()
        val fr = lastFrame ?: return
        if (SystemClock.uptimeMillis() - lastDetAt > 500L) return
        val w = width.toFloat()
        val h = height.toFloat()
        val scale = max(w / fr.w, h / fr.h)
        for (d in fr.dets) {
            val l = w / 2f + (d.l - 0.5f) * fr.w * scale
            val t = h / 2f + (d.t - 0.5f) * fr.h * scale
            val r = w / 2f + (d.r - 0.5f) * fr.w * scale
            val b = h / 2f + (d.b - 0.5f) * fr.h * scale
            seen.add(Seen(l, t, r, b, identify(d)))
        }
    }

    private fun hitscanOpp(wp: Weapon) {
        if (phase != "playing") return
        val cx = width / 2f
        val cy = height / 2f
        var target: Seen? = null
        var head = false
        var bestSize = 0f
        for (s in seen) {
            if (s.pid < 0) continue
            val fw = s.r - s.l
            val fh = s.b - s.t
            val mx = (s.l + s.r) / 2f
            val headHit = cx >= s.l - fw * 0.3f && cx <= s.r + fw * 0.3f &&
                cy >= s.t - fh * 0.3f && cy <= s.b + fh * 0.15f
            val bodyHit = abs(cx - mx) <= fw * 1.5f && cy >= s.b - fh * 0.1f && cy <= s.b + fh * 5.0f
            if ((headHit || bodyHit) && fw > bestSize) {
                bestSize = fw
                target = s
                head = headHit
            }
        }
        val s = target ?: return
        val dmg = wp.damage * PVP_DAMAGE_SCALE * (if (head) 2f else 1f)
        net?.send(JSONObject().put("t", "hit").put("victim", s.pid).put("dmg", dmg.toInt()).put("head", head))
        hitMark = 0.14f
        hitKill = false
        popups.add(
            Popup(
                if (head) "HEADSHOT" else "HIT", (s.l + s.r) / 2f, s.t - 8f * dp,
                if (head) 0xFFFF8A65.toInt() else Color.WHITE, if (head) 16f else 14f
            )
        )
        sfx.hit()
    }

    fun onNetOpen() {
        connected = true
        net?.send(JSONObject().put("t", "join").put("name", cfg.name))
    }

    fun onNetClosed(reason: String) {
        connected = false
        if (state == State.OVER) return // expected: we were killed, or the match ended
        endMatch("DISCONNECTED", reason, false)
    }

    fun onNetMessage(m: JSONObject) {
        when (m.optString("t")) {
            "welcome" -> {
                myId = m.optInt("id", -1)
                myColor = m.optInt("color", 0)
            }
            "full" -> endMatch("CAN'T JOIN", "The server is full (4 players) or a match is already running.", false)
            "state" -> applyState(m)
            "countdown" -> {
                countdown = m.optInt("n")
                countdownT = 1f
                sfx.wave()
            }
            "go" -> {
                countdown = 0
                showBanner("FIGHT!", 2f)
                sfx.wave()
            }
            "shot" -> sfx.enemyShot()
            "hurt" -> {
                hp = m.optInt("hp").toFloat()
                hurt = 1f
                sfx.hurt()
                sfx.haptic(60)
            }
            "kill" -> {
                showBanner(m.optString("killer").uppercase() + " ELIMINATED " + m.optString("victim").uppercase(), 3f)
                sfx.kill()
            }
            "left" -> showBanner(m.optString("name").uppercase() + " LEFT THE GAME", 3f)
            "dead" -> endMatch(
                "YOU WERE KILLED",
                m.optString("by") + " got you. You have been removed from the server.",
                false
            )
            "win" -> endMatch(
                "YOU WIN!",
                if (m.optString("reason") == "left") "Everyone else left the server."
                else "You took down " + m.optString("victim") + ". Last one standing!",
                true
            )
        }
    }

    private fun applyState(m: JSONObject) {
        phase = m.optString("phase", "waiting")
        players.clear()
        val arr = m.optJSONArray("players")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val info = PlayerInfo(
                    p.optInt("id"), p.optString("name", "Player"), p.optInt("color"),
                    p.optInt("hp"), p.optBoolean("ready")
                )
                players.add(info)
                if (info.id == myId) {
                    hp = info.hp.toFloat()
                    myReady = info.ready
                    myColor = info.color
                }
            }
        }
    }

    private fun endMatch(title: String, line: String, win: Boolean) {
        endTitle = title
        endLine = line
        endWin = win
        state = State.OVER
        overSince = SystemClock.uptimeMillis()
        firing = false
        fireId = -1
        dragId = -1
        if (ads) toggleAds()
        if (win) sfx.pickup() else sfx.hurt()
    }

    // ---------------------------------------------------------------- touch
    // ---------------------------------------------------------------- touch

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val idx = e.actionIndex
        val id = e.getPointerId(idx)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> down(id, e.getX(idx), e.getY(idx))
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    if (e.getPointerId(i) == dragId && !ori.hasSensor) {
                        val mx = e.getX(i)
                        val my = e.getY(i)
                        val sc = HFOV_DEG * D2R / width / zoom
                        ori.nudge((mx - lastTx) * sc, -(my - lastTy) * sc)
                        lastTx = mx
                        lastTy = my
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> up(id)
            MotionEvent.ACTION_CANCEL -> {
                firing = false
                fireId = -1
                dragId = -1
            }
        }
        return true
    }

    private fun hit(cx: Float, cy: Float, r: Float, x: Float, y: Float): Boolean =
        hypot(x - cx, y - cy) <= r + 10f * dp

    private fun down(id: Int, x: Float, y: Float) {
        if (state != State.PLAYING) {
            overlayTap(x, y)
            return
        }
        when {
            hit(pauseX, pauseY, 20f * dp, x, y) -> pause()
            hit(fireX, fireY, rFire, x, y) -> startFire(id)
            hit(reloadX, reloadY, rSmall, x, y) -> startReload()
            hit(swapX, swapY, rSmall, x, y) -> switchWeapon()
            mp && phase == "waiting" && hit(readyX, readyY, rSmall, x, y) -> toggleReady()
            hit(adsX, adsY, rSmall, x, y) -> toggleAds()
            ori.hasSensor || mp -> startFire(id) // tap anywhere to shoot
            else -> {
                dragId = id
                lastTx = x
                lastTy = y
            }
        }
    }

    private fun startFire(id: Int) {
        if (fireId == -1) {
            fireId = id
            firing = true
        }
        tryFire()
    }

    private fun up(id: Int) {
        if (id == fireId) {
            fireId = -1
            firing = false
        }
        if (id == dragId) dragId = -1
    }

    private fun overlayTap(x: Float, y: Float) {
        if (state == State.OVER && SystemClock.uptimeMillis() - overSince < 800) return
        for (i in ovRects.indices) {
            if (ovRects[i].contains(x, y)) {
                when (ovIds[i]) {
                    1 -> resume()
                    2 -> restart()
                    3 -> onQuit?.invoke()
                }
                return
            }
        }
    }

    // ---------------------------------------------------------------- rendering helpers

    private fun f(color: Int): Paint {
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = color
        fill.alpha = (Color.alpha(color) * drawAlpha).toInt()
        return fill
    }

    private fun strokeP(color: Int, width: Float): Paint {
        line.shader = null
        line.color = color
        line.alpha = (Color.alpha(color) * drawAlpha).toInt()
        line.strokeWidth = width
        return line
    }

    private fun text(
        c: Canvas, s: String, x: Float, y: Float, sizeDp: Float, color: Int,
        align: Paint.Align = Paint.Align.LEFT, italic: Boolean = true
    ) {
        txt.typeface = if (italic) tfItalic else tfBold
        txt.textSize = sizeDp * dp
        txt.textAlign = align
        txt.color = color
        txt.alpha = (Color.alpha(color) * drawAlpha).toInt()
        c.drawText(s, x, y, txt)
    }

    private fun pill(c: Canvas, s: String, cx: Float, top: Float): Float {
        txt.typeface = tfItalic
        txt.textSize = 12f * dp
        val tw = txt.measureText(s)
        val padX = 14f * dp
        val hgt = 24f * dp
        rect.set(cx - tw / 2f - padX, top, cx + tw / 2f + padX, top + hgt)
        c.drawRoundRect(rect, 6f * dp, 6f * dp, f(0xB0202428.toInt()))
        c.drawRoundRect(rect, 6f * dp, 6f * dp, strokeP(0x66FFFFFF, 1f * dp))
        text(c, s, cx, top + hgt * 0.70f, 12f, Color.WHITE, Paint.Align.CENTER)
        return top + hgt + 6f * dp
    }

    // ---------------------------------------------------------------- rendering

    private fun render(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        drawAlpha = 1f

        if (!hasCamera) {
            shaderPaint.shader = bgShader
            c.drawRect(0f, 0f, w, h, shaderPaint)
            shaderPaint.shader = null
            text(c, "NO CAMERA - AR BACKGROUND OFF", w / 2f, h * 0.12f, 12f, 0x88FFFFFF.toInt(), Paint.Align.CENTER)
        }

        // crates (floor), then enemies far -> near
        for (cr in crates) if (cr.visible) drawCrate(c, cr)
        if (enemies.size > 1) enemies.sortByDescending { it.dist }
        for (e in enemies) if (e.visible) drawEnemy(c, e)
        drawDetections(c)

        drawOffscreenArrows(c)
        drawGun(c)
        drawCrosshair(c)

        for (p in popups) {
            val a = (1f - p.t).coerceIn(0f, 1f)
            drawAlpha = a
            text(c, p.text, p.x, p.y, p.size, p.color, Paint.Align.CENTER)
        }
        drawAlpha = 1f

        if (hurt > 0f) {
            shaderPaint.shader = vignetteShader
            shaderPaint.alpha = (hurt.coerceIn(0f, 1f) * 255).toInt()
            c.drawRect(0f, 0f, w, h, shaderPaint)
            shaderPaint.shader = null
            shaderPaint.alpha = 255
        }

        drawHud(c)
        drawCountdown(c)

        ovRects.clear()
        ovIds.clear()
        if (state == State.PAUSED) drawPause(c)
        if (state == State.OVER) drawGameOver(c)
    }

    private fun drawCrate(c: Canvas, cr: Crate) {
        val s = cr.size
        if (s < 3f) return
        val x = cr.sx
        val y = cr.sy
        // soft pulsing ring so it is easy to spot
        val pulse = 0.5f + 0.5f * sin(elapsed * 5f)
        c.drawCircle(x, y, s * (0.85f + 0.12f * pulse), strokeP(Color.argb((90 + 90 * pulse).toInt(), 140, 255, 120), 2f * dp))
        // shadow + body
        rect.set(x - s * 0.62f, y + s * 0.22f, x + s * 0.62f, y + s * 0.46f)
        c.drawOval(rect, f(0x55000000))
        rect.set(x - s * 0.5f, y - s * 0.32f, x + s * 0.5f, y + s * 0.34f)
        c.drawRoundRect(rect, s * 0.08f, s * 0.08f, f(0xFF3F7D2C.toInt()))
        rect.set(x - s * 0.5f, y - s * 0.32f, x + s * 0.5f, y - s * 0.12f)
        c.drawRoundRect(rect, s * 0.08f, s * 0.08f, f(0xFF5FA845.toInt()))
        c.drawRect(x - s * 0.06f, y - s * 0.22f, x + s * 0.06f, y + s * 0.26f, f(0xFFEFF5E4.toInt()))
        c.drawRect(x - s * 0.22f, y - s * 0.04f, x + s * 0.22f, y + s * 0.08f, f(0xFFEFF5E4.toInt()))
        if (cr.progress > 0f) {
            rect.set(x - s * 0.8f, y - s * 0.8f, x + s * 0.8f, y + s * 0.8f)
            c.drawArc(rect, -90f, 360f * cr.progress.coerceIn(0f, 1f), false, strokeP(0xFFB6FF7A.toInt(), 4f * dp))
        }
    }

    private fun drawEnemy(c: Canvas, e: Enemy) {
        val ph = e.ph
        if (ph < 3f) return
        val pw = ph * 0.42f
        var alpha = e.spawnT
        var angle = 0f
        if (e.dead) {
            alpha *= (1f - e.deathT / 0.9f).coerceIn(0f, 1f)
            angle = e.strafe * min(1f, e.deathT / 0.3f) * 85f
        }
        drawAlpha = alpha

        c.save()
        c.translate(e.sx, e.sy + ph / 2f) // origin at the soldier's feet
        c.rotate(angle)

        val body = if (e.hitFlash > 0f) 0xFFF4FFE0.toInt() else 0xFF7DB843.toInt()
        val dark = if (e.hitFlash > 0f) 0xFFD6E8B8.toInt() else 0xFF4F7F2A.toInt()

        if (!e.dead && e.windup > 0f) {
            val a = (0.25f + 0.2f * sin(elapsed * 30f)).coerceIn(0f, 1f)
            c.drawCircle(0f, -ph * 0.55f, ph * 0.62f, f(Color.argb((a * 255).toInt(), 255, 40, 40)))
        }

        // base plate, legs, torso, belt, arms
        c.drawRoundRect(-pw * 0.62f, -ph * 0.04f, pw * 0.62f, 0f, ph * 0.02f, ph * 0.02f, f(dark))
        c.drawRect(-pw * 0.30f, -ph * 0.36f, -pw * 0.04f, -ph * 0.035f, f(body))
        c.drawRect(pw * 0.04f, -ph * 0.36f, pw * 0.30f, -ph * 0.035f, f(body))
        c.drawRoundRect(-pw * 0.36f, -ph * 0.72f, pw * 0.36f, -ph * 0.33f, pw * 0.1f, pw * 0.1f, f(body))
        c.drawRect(-pw * 0.36f, -ph * 0.42f, pw * 0.36f, -ph * 0.38f, f(dark))
        c.drawRoundRect(-pw * 0.56f, -ph * 0.70f, -pw * 0.34f, -ph * 0.44f, pw * 0.1f, pw * 0.1f, f(body))
        c.drawRoundRect(pw * 0.34f, -ph * 0.70f, pw * 0.56f, -ph * 0.44f, pw * 0.1f, pw * 0.1f, f(body))

        // rifle across the chest
        c.save()
        c.translate(0f, -ph * 0.52f)
        c.rotate(-14f)
        c.drawRoundRect(-pw * 0.62f, -ph * 0.025f, pw * 0.62f, ph * 0.025f, ph * 0.01f, ph * 0.01f, f(0xFF2B2E31.toInt()))
        c.drawRect(-pw * 0.66f, -ph * 0.04f, -pw * 0.42f, ph * 0.04f, f(0xFF3A2F26.toInt()))
        if (e.muzzle > 0f) c.drawCircle(pw * 0.68f, 0f, ph * 0.08f, f(0xFFFFE066.toInt()))
        c.restore()

        // head + helmet
        c.drawCircle(0f, -ph * 0.835f, ph * 0.085f, f(body))
        rect.set(-ph * 0.115f, -ph * 1.0f, ph * 0.115f, -ph * 0.80f)
        c.drawArc(rect, 180f, 180f, true, f(dark))
        c.drawRect(-ph * 0.125f, -ph * 0.905f, ph * 0.125f, -ph * 0.885f, f(dark))

        c.restore()

        if (!e.dead) {
            if (e.hp < e.maxHp) {
                val bw = max(pw, 28f * dp)
                val by = e.sy - ph / 2f - 10f * dp
                c.drawRect(e.sx - bw / 2f, by, e.sx + bw / 2f, by + 4f * dp, f(0x88000000.toInt()))
                c.drawRect(e.sx - bw / 2f, by, e.sx - bw / 2f + bw * (e.hp / e.maxHp).coerceIn(0f, 1f), by + 4f * dp, f(0xFFFF5A4A.toInt()))
            }
            if (e.windup > 0f) {
                text(c, "!", e.sx, e.sy - ph / 2f - 16f * dp, 24f, 0xFFFF3B30.toInt(), Paint.Align.CENTER)
            }
        }
        drawAlpha = 1f
    }

    private fun drawOffscreenArrows(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val rad = min(w, h) * 0.40f
        for (e in enemies) {
            if (e.dead || e.onScreen) continue
            val a = e.ang
            val px = cx + cos(a) * rad
            val py = cy - sin(a) * rad
            val alert = e.windup > 0f
            val col = if (alert) {
                Color.argb((150 + 100 * sin(elapsed * 20f)).toInt().coerceIn(0, 255), 255, 50, 40)
            } else {
                0x77FF6A5A
            }
            c.save()
            c.translate(px, py)
            c.rotate(-a / D2R)
            path.reset()
            path.moveTo(15f * dp, 0f)
            path.lineTo(-9f * dp, -10f * dp)
            path.lineTo(-9f * dp, 10f * dp)
            path.close()
            c.drawPath(path, f(col))
            c.restore()
        }
    }

    private fun drawCrosshair(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val h = height.toFloat()
        val spread = 0.03f * h + recoil * 0.025f * h
        val adsF = adsT
        val a = (1f - adsF * 0.6f)
        drawAlpha = a
        val g = spread * (1f - adsF * 0.6f)
        val len = 0.025f * h
        val p = strokeP(0xDDFFFFFF.toInt(), 2f * dp)
        c.drawLine(cx - g - len, cy, cx - g, cy, p)
        c.drawLine(cx + g, cy, cx + g + len, cy, p)
        c.drawLine(cx, cy - g - len, cx, cy - g, p)
        c.drawLine(cx, cy + g, cx, cy + g + len, p)
        drawAlpha = 1f
        c.drawCircle(cx, cy, 1.8f * dp, f(0xFFFF4B3E.toInt()))

        if (hitMark > 0f) {
            val col = if (hitKill) 0xFFFF3B30.toInt() else Color.WHITE
            val hp2 = strokeP(col, 2.5f * dp)
            val i = 7f * dp
            val o = 15f * dp
            c.drawLine(cx - o, cy - o, cx - i, cy - i, hp2)
            c.drawLine(cx + o, cy - o, cx + i, cy - i, hp2)
            c.drawLine(cx - o, cy + o, cx - i, cy + i, hp2)
            c.drawLine(cx + o, cy + o, cx + i, cy + i, hp2)
        }
    }

    // ----- viewmodel (first-person weapon, iron sights lined up on the crosshair)

    private fun drawGun(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()

        var drop = 0f
        if (swapT > 0f) drop = (1f - abs(swapT - 0.15f) / 0.15f).coerceIn(0f, 1f)
        if (reloadT > 0f) {
            val prog = 1f - reloadT / weapon.reloadTime
            drop = max(drop, sin(prog * Math.PI.toFloat()) * 0.85f)
        }
        val breathe = sin(elapsed * 1.6f) * 0.003f * h
        val ox = w / 2f + swayX * (1f - 0.6f * adsT)
        val oy = swayY * (1f - 0.6f * adsT) + breathe + recoil * 0.03f * h + drop * 0.45f * h + adsT * 0.05f * h

        c.save()
        c.translate(ox, oy)
        if (weapon === rifle) drawRifle(c, h) else drawPistol(c, h)

        if (flash > 0f) {
            c.save()
            c.translate(0f, 0.5f * h)
            shaderPaint.shader = flashShader
            shaderPaint.alpha = (flash / 0.06f * 255f).toInt().coerceIn(0, 255)
            c.drawCircle(0f, 0f, 0.14f * h, shaderPaint)
            shaderPaint.shader = null
            shaderPaint.alpha = 255
            c.restore()
        }
        c.restore()
    }

    private fun drawRifle(c: Canvas, h: Float) {
        // handguard + receiver, drawn as a perspective trapezoid
        path.reset()
        path.moveTo(-0.045f * h, 0.56f * h)
        path.lineTo(0.045f * h, 0.56f * h)
        path.lineTo(0.26f * h, 1.05f * h)
        path.lineTo(-0.26f * h, 1.05f * h)
        path.close()
        shaderPaint.shader = rifleShader
        c.drawPath(path, shaderPaint)
        shaderPaint.shader = null

        drawAlpha = 1f
        // top rail
        c.drawRect(-0.012f * h, 0.57f * h, 0.012f * h, 0.98f * h, f(0xFFB9BEC5.toInt()))
        for (i in 0 until 9) {
            val y = (0.60f + i * 0.042f) * h
            c.drawRect(-0.012f * h, y, 0.012f * h, y + 0.006f * h, f(0xFF50555B.toInt()))
        }
        // handguard vents
        for (i in 0 until 3) {
            val y = (0.66f + i * 0.08f) * h
            val off = (0.05f + i * 0.035f) * h
            c.drawRoundRect(-off - 0.03f * h, y, -off, y + 0.018f * h, 0.008f * h, 0.008f * h, f(0xFF23272B.toInt()))
            c.drawRoundRect(off, y, off + 0.03f * h, y + 0.018f * h, 0.008f * h, 0.008f * h, f(0xFF23272B.toInt()))
        }
        // receiver block
        c.drawRect(-0.14f * h, 0.94f * h, 0.14f * h, 1.06f * h, f(0xFF25282C.toInt()))

        // front sight: hood + post, post tip sits exactly on the crosshair
        c.drawRect(-0.03f * h, 0.54f * h, -0.02f * h, 0.585f * h, f(0xFF1E2124.toInt()))
        c.drawRect(0.02f * h, 0.54f * h, 0.03f * h, 0.585f * h, f(0xFF1E2124.toInt()))
        c.drawRect(-0.03f * h, 0.575f * h, 0.03f * h, 0.59f * h, f(0xFF1E2124.toInt()))
        c.drawRect(-0.005f * h, 0.498f * h, 0.005f * h, 0.58f * h, f(0xFF15181A.toInt()))

        // rear sight: two ears and a base
        c.drawRect(-0.09f * h, 0.865f * h, 0.09f * h, 0.915f * h, f(0xFF1E2124.toInt()))
        c.drawRect(-0.078f * h, 0.79f * h, -0.05f * h, 0.90f * h, f(0xFF15181A.toInt()))
        c.drawRect(0.05f * h, 0.79f * h, 0.078f * h, 0.90f * h, f(0xFF15181A.toInt()))
    }

    private fun drawPistol(c: Canvas, h: Float) {
        // slide
        path.reset()
        path.moveTo(-0.03f * h, 0.56f * h)
        path.lineTo(0.03f * h, 0.56f * h)
        path.lineTo(0.085f * h, 0.98f * h)
        path.lineTo(-0.085f * h, 0.98f * h)
        path.close()
        shaderPaint.shader = pistolShader
        c.drawPath(path, shaderPaint)
        shaderPaint.shader = null

        drawAlpha = 1f
        // serrations
        for (i in 0 until 4) {
            val y = (0.86f + i * 0.024f) * h
            c.drawRect(-0.07f * h, y, -0.052f * h, y + 0.008f * h, f(0xFF2C3034.toInt()))
            c.drawRect(0.052f * h, y, 0.07f * h, y + 0.008f * h, f(0xFF2C3034.toInt()))
        }
        // grip
        c.drawRect(-0.065f * h, 0.97f * h, 0.065f * h, 1.06f * h, f(0xFF25282C.toInt()))
        // front post + rear notch
        c.drawRect(-0.006f * h, 0.498f * h, 0.006f * h, 0.575f * h, f(0xFF15181A.toInt()))
        c.drawRect(-0.06f * h, 0.84f * h, -0.024f * h, 0.89f * h, f(0xFF15181A.toInt()))
        c.drawRect(0.024f * h, 0.84f * h, 0.06f * h, 0.89f * h, f(0xFF15181A.toInt()))
    }

    // ----- HUD

    private fun mmss(): String {
        val t = elapsed.toInt()
        return String.format("%02d:%02d", t / 60, t % 60)
    }

    private fun circleBtn(c: Canvas, x: Float, y: Float, r: Float, pressed: Boolean, alpha: Float = 1f) {
        drawAlpha = alpha
        c.drawCircle(x, y, r, f(if (pressed) 0x55FFFFFF else 0x22FFFFFF))
        c.drawCircle(x, y, r, strokeP(0xCCFFFFFF.toInt(), 1.6f * dp))
        drawAlpha = 1f
    }

    private fun drawHud(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val white = Color.WHITE

        // --- top-left: pause, timer, score, wave
        circleBtn(c, pauseX, pauseY, 18f * dp, false)
        c.drawRect(pauseX - 5f * dp, pauseY - 6f * dp, pauseX - 2f * dp, pauseY + 6f * dp, f(white))
        c.drawRect(pauseX + 2f * dp, pauseY - 6f * dp, pauseX + 5f * dp, pauseY + 6f * dp, f(white))
        text(c, mmss(), pauseX + 28f * dp, pauseY + 5f * dp, 15f, 0xDDFFFFFF.toInt())
        text(c, "$score", pauseX - 16f * dp, pauseY + 42f * dp, 22f, white)
        if (mp) {
            drawScoreboard(c, pauseX - 16f * dp, pauseY + 58f * dp)
            c.drawCircle(pauseX + 92f * dp, pauseY, 6f * dp, f(myColorRgb()))
        } else {
            text(c, "WAVE ${max(wave, 1)}", pauseX - 16f * dp, pauseY + 58f * dp, 11f, 0xAAFFFFFF.toInt())
        }

        // --- left: health bar
        val barX = iL + 14f * dp
        val barTop = pauseY + (if (mp) 122f else 76f) * dp
        val barBot = (if (mp) readyY else adsY) - rSmall - 22f * dp
        if (barBot - barTop > 40f * dp) {
            val frac = (hp / PLAYER_MAX_HP).coerceIn(0f, 1f)
            c.drawRoundRect(barX, barTop, barX + 5f * dp, barBot, 2f * dp, 2f * dp, f(0x44FFFFFF))
            val col = if (frac > 0.5f) 0xFF7BE05A.toInt() else if (frac > 0.25f) 0xFFFFC53D.toInt() else 0xFFFF4B3E.toInt()
            c.drawRoundRect(barX, barBot - (barBot - barTop) * frac, barX + 5f * dp, barBot, 2f * dp, 2f * dp, f(col))
            text(c, "HP", barX - 2f * dp, barTop - 6f * dp, 10f, 0xAAFFFFFF.toInt())
        }

        // --- bottom-left: aim button
        circleBtn(c, adsX, adsY, rSmall, ads)
        val s = rSmall * 0.45f
        c.drawCircle(adsX, adsY, s, strokeP(white, 1.6f * dp))
        c.drawCircle(adsX, adsY, 2f * dp, f(white))
        c.drawLine(adsX - s * 1.5f, adsY, adsX - s * 0.6f, adsY, strokeP(white, 1.6f * dp))
        c.drawLine(adsX + s * 0.6f, adsY, adsX + s * 1.5f, adsY, strokeP(white, 1.6f * dp))
        c.drawLine(adsX, adsY - s * 1.5f, adsX, adsY - s * 0.6f, strokeP(white, 1.6f * dp))
        c.drawLine(adsX, adsY + s * 0.6f, adsX, adsY + s * 1.5f, strokeP(white, 1.6f * dp))

        if (mp && phase == "waiting") {
            circleBtn(c, readyX, readyY, rSmall, myReady)
            if (!myReady && players.size >= 2) {
                c.drawCircle(readyX, readyY, rSmall + 4f * dp + 3f * dp * sin(elapsed * 6f), strokeP(0xAA3DDCFF.toInt(), 2f * dp))
            }
            text(c, "READY", readyX, readyY + 4f * dp, 11f,
                if (myReady) 0xFF7BE05A.toInt() else 0xFF3DDCFF.toInt(), Paint.Align.CENTER)
        }

        // --- right: ammo + mag bar
        val wp = weapon
        val lowMag = wp.mag <= max(1, wp.magSize / 5)
        val ax = w - iR - 26f * dp
        text(c, wp.name, ax, iT + 18f * dp, 10f, 0xAAFFFFFF.toInt(), Paint.Align.RIGHT)
        text(c, "${wp.mag} / ${wp.reserve}", ax, iT + 40f * dp, 20f,
            if (lowMag) 0xFFFF5A4A.toInt() else white, Paint.Align.RIGHT)
        val bx = w - iR - 9f * dp
        val bTop = iT + 56f * dp
        val bBot = h - iB - 20f * dp
        val magFrac = if (reloadT > 0f) 1f - reloadT / wp.reloadTime else wp.mag / wp.magSize.toFloat()
        c.drawRoundRect(bx - 2f * dp, bTop, bx + 2f * dp, bBot, 2f * dp, 2f * dp, f(0x44FFFFFF))
        c.drawRoundRect(bx - 2f * dp, bBot - (bBot - bTop) * magFrac.coerceIn(0f, 1f), bx + 2f * dp, bBot, 2f * dp, 2f * dp,
            f(if (reloadT > 0f) 0xFFFFC53D.toInt() else white))

        // --- right: swap / reload / fire
        circleBtn(c, swapX, swapY, rSmall, swapT > 0f)
        drawWeaponIcon(c, swapX, swapY, rSmall * 0.55f, weapon === rifle)
        val canReload = wp.mag < wp.magSize && wp.reserve > 0
        circleBtn(c, reloadX, reloadY, rSmall, reloadT > 0f, if (canReload || reloadT > 0f) 1f else 0.4f)
        drawReloadIcon(c, reloadX, reloadY, rSmall * 0.42f)
        circleBtn(c, fireX, fireY, rFire, firing)
        text(c, "FIRE", fireX, fireY + 5f * dp, 14f, white, Paint.Align.CENTER)

        // --- top-center: banner + prompts
        var y = iT + 10f * dp
        if (bannerT > 0f) y = pill(c, bannerText, w / 2f, y)
        if (mp && state == State.PLAYING) {
            y = mpPrompts(c, y)
            if (weapon.mag + weapon.reserve <= weapon.magSize) pill(c, "SCAN THE FLOOR FOR AMMO", w / 2f, y)
        } else if (state == State.PLAYING) {
            if (weapon.mag + weapon.reserve <= weapon.magSize) y = pill(c, "SCAN THE FLOOR FOR AMMO", w / 2f, y)
            var alive = 0
            var seen = 0
            for (e in enemies) if (!e.dead) {
                alive++
                if (e.onScreen) seen++
            }
            if (alive > 0 && seen == 0) pill(c, "KEEP THE ENEMY IN VIEW", w / 2f, y)
        }
    }

    /** Shows the weapon you would swap TO. */
    private fun drawWeaponIcon(c: Canvas, x: Float, y: Float, s: Float, currentlyRifle: Boolean) {
        val p = f(Color.WHITE)
        if (currentlyRifle) { // -> pistol icon
            c.drawRect(x - s, y - s * 0.6f, x + s * 0.8f, y - s * 0.05f, p)
            c.drawRect(x - s * 0.55f, y - s * 0.05f, x - s * 0.1f, y + s * 0.9f, p)
        } else { // -> rifle icon
            c.drawRect(x - s * 1.2f, y - s * 0.25f, x + s * 1.2f, y + s * 0.15f, p)
            c.drawRect(x - s * 1.2f, y - s * 0.1f, x - s * 0.6f, y + s * 0.5f, p)
            c.drawRect(x - s * 0.2f, y + s * 0.1f, x + s * 0.2f, y + s * 0.8f, p)
        }
    }

    private fun drawReloadIcon(c: Canvas, x: Float, y: Float, s: Float) {
        rect.set(x - s, y - s, x + s, y + s)
        c.drawArc(rect, 40f, 280f, false, strokeP(Color.WHITE, 2f * dp))
        val a = -40f * D2R
        val ex = x + cos(a) * s
        val ey = y + sin(a) * s
        val tx = -sin(a)
        val ty = cos(a)
        val nx = cos(a)
        val ny = sin(a)
        path.reset()
        path.moveTo(ex + tx * s * 0.6f, ey + ty * s * 0.6f)
        path.lineTo(ex + nx * s * 0.45f, ey + ny * s * 0.45f)
        path.lineTo(ex - nx * s * 0.45f, ey - ny * s * 0.45f)
        path.close()
        c.drawPath(path, f(Color.WHITE))
    }

    // ----- multiplayer drawing

    private fun mpPrompts(c: Canvas, y0: Float): Float {
        val cx = width / 2f
        var y = y0
        when {
            !connected -> y = pill(c, "CONNECTING TO SERVER...", cx, y)
            players.size < 2 -> y = pill(c, "WAITING FOR PLAYERS (${players.size}/4)", cx, y)
            phase == "waiting" && !myReady -> y = pill(c, "EVERYONE HERE? TAP READY", cx, y)
            phase == "waiting" -> y = pill(c, "WAITING FOR EVERYONE TO TAP READY", cx, y)
        }
        if (phase == "waiting" && connected) {
            val cn = COLOR_NAMES[myColor.coerceIn(0, 3)]
            y = pill(c, "YOUR COLOUR: $cn - WEAR SOMETHING $cn", cx, y)
            y = pill(c, "FAR AWAY? TAP THE AIM BUTTON TO ZOOM IN (BEST FOR 6-10 M)", cx, y)
        }
        return y
    }

    private fun drawDetections(c: Canvas) {
        if (!mp) return
        for (s in seen) {
            val pl = playerById(s.pid)
            val col = if (pl != null) COLOR_RGB[pl.color.coerceIn(0, 3)] else 0xAAB0B0B0.toInt()
            val fw = s.r - s.l
            val fh = s.b - s.t
            val mx = (s.l + s.r) / 2f
            val l = mx - fw * 1.5f
            val r = mx + fw * 1.5f
            val t = s.t - fh * 0.2f
            val b = s.b + fh * 5.0f
            val len = min(r - l, b - t) * 0.12f
            val p = strokeP(col, 2.5f * dp)
            c.drawLine(l, t, l + len, t, p)
            c.drawLine(l, t, l, t + len, p)
            c.drawLine(r, t, r - len, t, p)
            c.drawLine(r, t, r, t + len, p)
            c.drawLine(l, b, l + len, b, p)
            c.drawLine(l, b, l, b - len, p)
            c.drawLine(r, b, r - len, b, p)
            c.drawLine(r, b, r, b - len, p)
            c.drawRect(s.l, s.t, s.r, s.b, strokeP(col, 1.5f * dp)) // head zone

            val label = if (pl != null) pl.name.uppercase() else "?"
            if (pl != null) {
                val bw = max(r - l, 60f * dp)
                val by = t - 14f * dp
                c.drawRect(mx - bw / 2f, by, mx + bw / 2f, by + 5f * dp, f(0x88000000.toInt()))
                c.drawRect(mx - bw / 2f, by, mx - bw / 2f + bw * (pl.hp / 100f).coerceIn(0f, 1f), by + 5f * dp, f(col))
                text(c, label, mx, by - 4f * dp, 12f, Color.WHITE, Paint.Align.CENTER)
            } else {
                text(c, label, mx, t - 6f * dp, 12f, 0xCCFFFFFF.toInt(), Paint.Align.CENTER)
            }
        }
    }

    private fun drawScoreboard(c: Canvas, x: Float, y: Float) {
        var yy = y
        for (p in players) {
            if (p.id == myId) continue
            val col = COLOR_RGB[p.color.coerceIn(0, 3)]
            c.drawCircle(x + 4f * dp, yy - 4f * dp, 3.5f * dp, f(col))
            val tag = if (phase == "waiting" && p.ready) " READY" else if (phase == "waiting") "" else " ${p.hp}"
            text(c, p.name.uppercase() + tag, x + 12f * dp, yy, 11f, Color.WHITE)
            yy += 14f * dp
        }
    }

    private fun drawCountdown(c: Canvas) {
        if (!mp || countdown <= 0 || countdownT <= 0f) return
        drawAlpha = countdownT.coerceIn(0f, 1f)
        text(c, "$countdown", width / 2f, height * 0.5f + 30f * dp, 90f, Color.WHITE, Paint.Align.CENTER)
        drawAlpha = 1f
    }

    private fun drawMpOver(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, f(if (endWin) 0xBB052A10.toInt() else 0xBB300000.toInt()))
        text(c, endTitle, w / 2f, h * 0.34f, 38f,
            if (endWin) 0xFF7BE05A.toInt() else 0xFFFF5A4A.toInt(), Paint.Align.CENTER)
        text(c, endLine, w / 2f, h * 0.46f, 14f, Color.WHITE, Paint.Align.CENTER)
        overlayButton(c, "BACK TO MENU", 3, w / 2f, h * 0.64f, 200f * dp)
    }

    // ----- overlays
    // ----- overlays

    private fun overlayButton(c: Canvas, label: String, id: Int, cx: Float, cy: Float, bw: Float) {
        val bh = 44f * dp
        val r = RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
        c.drawRoundRect(r, 8f * dp, 8f * dp, f(0x33FFFFFF))
        c.drawRoundRect(r, 8f * dp, 8f * dp, strokeP(0xCCFFFFFF.toInt(), 1.5f * dp))
        text(c, label, cx, cy + 5f * dp, 15f, Color.WHITE, Paint.Align.CENTER)
        ovRects.add(r)
        ovIds.add(id)
    }

    private fun drawPause(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, f(0xAA000000.toInt()))
        text(c, "PAUSED", w / 2f, h * 0.36f, 38f, Color.WHITE, Paint.Align.CENTER)
        text(c, "SCORE $score   WAVE ${max(wave, 1)}   ${mmss()}", w / 2f, h * 0.46f, 14f, 0xCCFFFFFF.toInt(), Paint.Align.CENTER)
        val bw = 140f * dp
        val gap = 14f * dp
        val cy = h * 0.62f
        if (mp) {
            overlayButton(c, "RESUME", 1, w / 2f - bw / 2f - gap / 2f, cy, bw)
            overlayButton(c, "LEAVE GAME", 3, w / 2f + bw / 2f + gap / 2f, cy, bw)
        } else {
            overlayButton(c, "RESUME", 1, w / 2f - bw - gap, cy, bw)
            overlayButton(c, "RESTART", 2, w / 2f, cy, bw)
            overlayButton(c, "MENU", 3, w / 2f + bw + gap, cy, bw)
        }
    }

    private fun drawGameOver(c: Canvas) {
        if (mp) {
            drawMpOver(c)
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, f(0xBB300000.toInt()))
        text(c, "GAME OVER", w / 2f, h * 0.32f, 40f, 0xFFFF5A4A.toInt(), Paint.Align.CENTER)
        text(c, "SCORE $score     KILLS $kills     WAVE ${max(wave, 1)}     ${mmss()}", w / 2f, h * 0.43f, 14f, Color.WHITE, Paint.Align.CENTER)
        text(c, if (newBest) "NEW BEST!" else "BEST $best", w / 2f, h * 0.51f, 16f,
            if (newBest) 0xFFFFD54A.toInt() else 0xCCFFFFFF.toInt(), Paint.Align.CENTER)
        val bw = 160f * dp
        val gap = 14f * dp
        val cy = h * 0.66f
        overlayButton(c, "PLAY AGAIN", 2, w / 2f - bw / 2f - gap / 2f, cy, bw)
        overlayButton(c, "MENU", 3, w / 2f + bw / 2f + gap / 2f, cy, bw)
    }
}

/** Chosen in the start menu. Solo = toy soldiers; multiplayer = duel against a friend via the laptop server. */
data class GameConfig(
    val multiplayer: Boolean = false,
    val name: String = "Player"
)
