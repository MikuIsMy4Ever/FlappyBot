package ru.flappybot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import kotlin.math.abs

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var overlay: Button? = null
    private var running = false
    private var lastTap = 0L
    private var lastBirdY = -1f
    private var lastTime = 0L
    private var screenW = 0
    private var screenH = 0
    private var lastDecision = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(41, buildNotification())
        val dm = resources.displayMetrics
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        thread = HandlerThread("FlappyBotCapture").also { it.start() }
        handler = Handler(thread!!.looper)
        addOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                   else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (data != null) {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(code, data)
            startCapture()
        }
        return START_NOT_STICKY
    }

    private fun startCapture() {
        val p = projection ?: return
        reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ source ->
            val image = try { source.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try { process(image) } finally { image.close() }
        }, handler)
        display = p.createVirtualDisplay("FlappyBot", screenW, screenH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler)
    }

    private fun process(image: Image) {
        val now = System.currentTimeMillis()
        if (now - lastDecision < 75) return
        lastDecision = now
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val padded = android.graphics.Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, android.graphics.Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val frame = android.graphics.Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        val result = FrameDetector.detect(frame)
        frame.recycle()
        if (!running || result == null) return
        val service = TapAccessibilityService.instance ?: return

        // Simple feedback controller: tap when the bird is below the upcoming gap center,
        // with a cooldown to avoid repeated rapid gestures. This is an alpha controller.
        val error = result.birdY - result.gapCenterY
        val birdVelocity = if (lastBirdY >= 0f && lastTime > 0L) (result.birdY - lastBirdY) / (now - lastTime).coerceAtLeast(1) else 0f
        lastBirdY = result.birdY
        lastTime = now
        val threshold = screenH * 0.025f
        if (error > threshold && now - lastTap > 170 && birdVelocity > -0.15f) {
            service.tap(screenW * 0.42f, screenH * 0.52f)
            lastTap = now
        }
    }

    private fun addOverlay() {
        if (!Settings.canDrawOverlays(this)) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val button = Button(this).apply {
            text = "BOT: OFF"
            textSize = 12f
            setOnClickListener {
                running = !running
                text = if (running) "BOT: ON" else "BOT: OFF"
                if (!running) { lastBirdY = -1f; lastTime = 0L }
            }
            setOnLongClickListener { stopSelf(); true }
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 12; y = screenH / 3 }
        try { wm.addView(button, params); overlay = button } catch (_: Exception) { }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("flappybot", "FlappyBot screen capture", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "flappybot")
            .setContentTitle("FlappyBot работает").setContentText("Захват экрана активен. Долгое нажатие BOT останавливает сервис.")
            .setSmallIcon(android.R.drawable.ic_media_play).build()
        else @Suppress("DEPRECATION") Notification.Builder(this).setContentTitle("FlappyBot работает")
            .setSmallIcon(android.R.drawable.ic_media_play).build()
    }

    override fun onDestroy() {
        running = false
        try { overlay?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } } catch (_: Exception) { }
        display?.release(); reader?.close(); projection?.stop()
        thread?.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
    }
}
