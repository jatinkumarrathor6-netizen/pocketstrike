package com.pocketstrike.ar

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var gameHolder: FrameLayout
    private lateinit var menu: View
    private lateinit var orientation: Orientation
    private lateinit var sfx: Sfx

    private var game: GameView? = null
    private var net: NetClient? = null
    private var camera: Camera? = null
    private var previewUseCase: Preview? = null
    private var analysis: ImageAnalysis? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val detector = PersonDetector { frame -> game?.onDetections(frame) }
    private var rotationListener: DisplayManager.DisplayListener? = null
    private var cameraOk = true
    private val insets = IntArray(4)

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                cameraOk = false
                game?.hasCamera = false
                Toast.makeText(this, "Camera permission denied - playing without AR background", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        sfx = Sfx(this)
        orientation = Orientation(this) { displayRotation() }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        gameHolder = FrameLayout(this)
        menu = buildMenu()

        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(gameHolder, FrameLayout.LayoutParams(-1, -1))
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val i = ins.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            insets[0] = i.left
            insets[1] = i.top
            insets[2] = i.right
            insets[3] = i.bottom
            game?.setInsets(i.left, i.top, i.right, i.bottom)
            menu.setPadding(i.left, i.top, i.right, i.bottom)
            ins
        }

        WindowInsetsControllerCompat(window, root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val g = game
                if (menu.visibility == View.VISIBLE || g == null) {
                    finish()
                } else if (g.state == GameView.State.PLAYING) {
                    g.pause()
                } else {
                    showMenu()
                }
            }
        })

        registerRotationListener()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------------ menu

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD_ITALIC)
        return t
    }

    private fun button(text: String, color: Int): Button {
        val b = Button(this)
        b.text = text.uppercase()
        b.setTextColor(Color.WHITE)
        b.textSize = 15f
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val bg = GradientDrawable()
        bg.setColor(color)
        bg.cornerRadius = dp(8).toFloat()
        b.background = bg
        return b
    }

    private fun field(hint: String, value: String): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setSingleLine(true)
        e.setTextColor(Color.WHITE)
        e.setHintTextColor(0x88FFFFFF.toInt())
        e.textSize = 15f
        return e
    }

    private fun buildMenu(): View {
        val prefs = getSharedPreferences("pocketstrike", MODE_PRIVATE)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.setPadding(dp(24), dp(16), dp(24), dp(16))

        // ---- left: title + solo
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        left.gravity = Gravity.CENTER_VERTICAL
        left.addView(label("POCKET STRIKE AR", 28f, Color.WHITE, true))
        left.addView(label("Toy soldiers in your room, or a duel with a friend.", 13f, 0xAAFFFFFF.toInt()))
        val solo = button("Solo mode", 0xFF3F7D2C.toInt())
        solo.setOnClickListener { startGame(GameConfig(false, ""), "", 0) }
        val soloLp = LinearLayout.LayoutParams(-1, dp(48))
        soloLp.topMargin = dp(18)
        left.addView(solo, soloLp)
        row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))

        // ---- right: multiplayer
        val right = LinearLayout(this)
        right.orientation = LinearLayout.VERTICAL
        right.gravity = Gravity.CENTER_VERTICAL
        right.setPadding(dp(24), 0, 0, 0)
        right.addView(label("MULTIPLAYER - same Wi-Fi as the laptop", 13f, 0xFF3DDCFF.toInt(), true))

        val name = field("Your name", prefs.getString("name", "") ?: "")
        val host = field("Laptop IP, e.g. 192.168.1.5", prefs.getString("host", "") ?: "")
        host.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        right.addView(name)
        right.addView(host)

        right.addView(label("Up to 4 players. Each player gets a colour to wear, so the cameras can tell you apart.", 12f, 0xAAFFFFFF.toInt()))

        val join = button("Join game", 0xFF1F6FB5.toInt())
        join.setOnClickListener {
            val raw = host.text.toString().trim()
            if (raw.isEmpty()) {
                Toast.makeText(this, "Type the laptop's IP address first", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            var h = raw
            var port = 5050
            val idx = raw.lastIndexOf(':')
            if (idx > 0) {
                port = raw.substring(idx + 1).toIntOrNull() ?: 5050
                h = raw.substring(0, idx)
            }
            val nm = name.text.toString().trim().ifEmpty { "Player" }.take(16)
            prefs.edit().putString("name", nm).putString("host", raw).apply()
            startGame(GameConfig(true, nm), h, port)
        }
        val joinLp = LinearLayout.LayoutParams(-1, dp(48))
        joinLp.topMargin = dp(10)
        right.addView(join, joinLp)
        row.addView(right, LinearLayout.LayoutParams(0, -2, 1f))

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(0xF00B120A.toInt())
        scroll.isFillViewport = true
        scroll.addView(row, FrameLayout.LayoutParams(-1, -1))
        return scroll
    }

    // ------------------------------------------------------------------ game lifecycle

    private fun startGame(cfg: GameConfig, host: String, port: Int) {
        stopGame()
        val g = GameView(this, orientation, sfx, cfg)
        g.hasCamera = cameraOk
        g.onQuit = { showMenu() }
        g.onZoom = { r -> setCameraZoom(r) }
        g.setInsets(insets[0], insets[1], insets[2], insets[3])
        gameHolder.addView(g, FrameLayout.LayoutParams(-1, -1))
        game = g
        if (cfg.multiplayer) {
            val n = NetClient(
                host, port,
                onOpen = { g.onNetOpen() },
                onMessage = { m -> g.onNetMessage(m) },
                onClosed = { reason -> g.onNetClosed(reason) }
            )
            g.net = n
            net = n
            n.connect()
        }
        detector.enabled = cfg.multiplayer
        menu.visibility = View.GONE
        setCameraZoom(1f)
    }

    private fun stopGame() {
        detector.enabled = false
        net?.close()
        net = null
        game?.let { gameHolder.removeView(it) }
        game = null
    }

    private fun showMenu() {
        stopGame()
        setCameraZoom(1f)
        menu.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------ camera

    /** Keeps the camera frames upright when the phone flips between the two landscape sides. */
    private fun registerRotationListener() {
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                val r = displayRotation()
                analysis?.targetRotation = r
                previewUseCase?.targetRotation = r
            }
        }
        rotationListener = l
        dm.registerDisplayListener(l, Handler(Looper.getMainLooper()))
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val ia = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1920, 1440))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                ia.setAnalyzer(analysisExecutor, detector)
                ia.targetRotation = displayRotation()
                previewUseCase = preview
                analysis = ia
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, ia)
                cameraOk = true
                game?.hasCamera = true
            } catch (t: Throwable) {
                cameraOk = false
                game?.hasCamera = false
                Toast.makeText(this, "Could not start camera", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setCameraZoom(ratio: Float) {
        try {
            val cam = camera ?: return
            val zs = cam.cameraInfo.zoomState.value
            val r = if (zs != null) ratio.coerceIn(zs.minZoomRatio, zs.maxZoomRatio) else ratio
            cam.cameraControl.setZoomRatio(r)
        } catch (t: Throwable) {
        }
    }

    override fun onResume() {
        super.onResume()
        orientation.start()
    }

    override fun onPause() {
        super.onPause()
        orientation.stop()
        game?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        rotationListener?.let { (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(it) }
        analysisExecutor.shutdown()
        net?.close()
        sfx.release()
    }
}
