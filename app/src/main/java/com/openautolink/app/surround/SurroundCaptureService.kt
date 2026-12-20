package com.openautolink.app.surround

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Fork addition: shared state for the surround capture test/recorder. */
object SurroundCapture {
    /** GM's camera screen: exported, no permission, renders the EVS feed into an ordinary SurfaceView. */
    val GM_CAMERA = ComponentName("com.gm.hmi.camera", "com.gm.hmi.camera.presentation.main.CameraMainActivity")

    const val MODE_TEST = "test"
    const val MODE_RECORD = "record"
    const val EXTRA_MODE = "mode"
    const val EXTRA_RESULT_CODE = "resultCode"
    const val EXTRA_DATA = "data"
    const val EXTRA_SECONDS = "seconds"

    data class Status(
        val busy: Boolean = false,
        val phase: String = "",
        val verdict: String = "",
        val report: String = "",
        val files: List<File> = emptyList(),
        val previewFile: File? = null,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    internal fun update(transform: (Status) -> Status) { _status.value = transform(_status.value) }

    fun outputDir(context: Context): File = File(context.filesDir, "surround").apply { mkdirs() }

    /** Starts GM's camera screen. Returns null on success or the error text. */
    fun openGmCamera(context: Context): String? = try {
        context.startActivity(Intent().setComponent(GM_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (t: Throwable) {
        "${t.javaClass.simpleName}: ${t.message}"
    }
}

/**
 * Fork addition: screen capture through MediaProjection while GM's camera view is on screen.
 * Test mode samples frames for [EXTRA_SECONDS] and keeps the most picture-like one as a PNG;
 * record mode writes an MP4. The user's consent comes from the system's own prompt.
 */
class SurroundCaptureService : Service() {

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private val report = StringBuilder()
    private var finished = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || projection != null) return START_NOT_STICKY
        startAsForeground()
        val mode = intent.getStringExtra(SurroundCapture.EXTRA_MODE) ?: SurroundCapture.MODE_TEST
        val seconds = intent.getIntExtra(SurroundCapture.EXTRA_SECONDS, if (mode == SurroundCapture.MODE_TEST) 15 else 30)
        val resultCode = intent.getIntExtra(SurroundCapture.EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val data: Intent? = intent.getParcelableExtra(SurroundCapture.EXTRA_DATA)

        val t = HandlerThread("oal-surround").apply { start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        report.setLength(0)
        report.append("Surround capture ").append(mode).append(" — ").append(stamp()).append('\n')

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try {
            if (data == null) null else mpm.getMediaProjection(resultCode, data)
        } catch (e: Throwable) {
            report.append("getMediaProjection failed: ").append(e.javaClass.simpleName).append(": ").append(e.message).append('\n')
            null
        }
        if (mp == null) {
            finish("Screen capture wasn't granted.")
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { h.post { finish("Capture stopped by the system.") } }
        }, h)

        val metrics = DisplayMetrics()
        val dm = getSystemService(DisplayManager::class.java)
        @Suppress("DEPRECATION")
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        report.append("display ").append(metrics.widthPixels).append('x').append(metrics.heightPixels)
            .append(" @").append(metrics.densityDpi).append("dpi\n")

        try {
            if (mode == SurroundCapture.MODE_RECORD) startRecording(mp, metrics, seconds, h)
            else startTest(mp, metrics, seconds, h)
        } catch (e: Throwable) {
            report.append("setup failed: ").append(e.javaClass.simpleName).append(": ").append(e.message).append('\n')
            finish("Capture setup failed: ${e.javaClass.simpleName}")
        }
        return START_NOT_STICKY
    }

    private fun startTest(mp: MediaProjection, metrics: DisplayMetrics, seconds: Int, h: Handler) {
        val w = (metrics.widthPixels / 2).coerceAtLeast(2)
        val hgt = (metrics.heightPixels / 2).coerceAtLeast(2)
        val ir = ImageReader.newInstance(w, hgt, PixelFormat.RGBA_8888, 3)
        reader = ir
        display = mp.createVirtualDisplay("oal-surround-test", w, hgt, metrics.densityDpi / 2,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, h)
        SurroundCapture.update { it.copy(busy = true, phase = "Capturing for $seconds s — make sure GM's camera view is showing.") }

        var best: Bitmap? = null
        var bestStats: FrameStats? = null
        var last: Bitmap? = null
        var tick = 0
        val runnable = object : Runnable {
            override fun run() {
                if (finished) return
                tick++
                val bmp = grab(ir)
                if (bmp != null) {
                    val px = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    val stats = FrameStats.of(px, bmp.width, bmp.height)
                    report.append(String.format(Locale.US, "t=%2ds  luma=%5.1f  nonBlack=%4.0f%%  texture=%5.1f%s\n",
                        tick, stats.meanLuma, stats.nonBlackFraction * 100, stats.lumaStdDev, if (stats.looksLikeVideo) "  picture" else ""))
                    val score = stats.nonBlackFraction * stats.lumaStdDev
                    if (bestStats == null || score > bestStats!!.nonBlackFraction * bestStats!!.lumaStdDev) {
                        best?.recycle(); best = bmp.copy(Bitmap.Config.ARGB_8888, false); bestStats = stats
                    }
                    last?.recycle(); last = bmp
                } else {
                    report.append("t=").append(tick).append("s  no frame\n")
                }
                if (tick >= seconds) {
                    val out = SurroundCapture.outputDir(this@SurroundCaptureService)
                    val files = ArrayList<File>()
                    val st = stamp()
                    best?.let { files += savePng(it, File(out, "surround-best-$st.png")) }
                    last?.let { files += savePng(it, File(out, "surround-last-$st.png")) }
                    val s = bestStats
                    val verdict = when {
                        s == null -> "No frames were captured."
                        s.looksLikeVideo -> "Got picture content. Check the saved image to confirm it's the camera feed."
                        s.nonBlackFraction < 0.05 -> "The centre of the screen captured black: the camera video is probably capture-protected."
                        else -> "Captured mostly flat content. Check the saved image."
                    }
                    finish(verdict, files)
                } else h.postDelayed(this, 1000)
            }
        }
        h.postDelayed(runnable, 1000)
    }

    private fun startRecording(mp: MediaProjection, metrics: DisplayMetrics, seconds: Int, h: Handler) {
        // Scale to at most 1280 wide, even dimensions for the encoder.
        val scale = (1280.0 / metrics.widthPixels).coerceAtMost(1.0)
        val w = ((metrics.widthPixels * scale).toInt() / 2) * 2
        val hgt = ((metrics.heightPixels * scale).toInt() / 2) * 2
        val file = File(SurroundCapture.outputDir(this), "surround-${stamp()}.mp4")
        val mr = MediaRecorder(this).apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            setVideoSize(w, hgt)
            setVideoFrameRate(30)
            setVideoEncodingBitRate(6_000_000)
            setOutputFile(file.absolutePath)
            prepare()
        }
        recorder = mr
        display = mp.createVirtualDisplay("oal-surround-rec", w, hgt, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, mr.surface, null, h)
        mr.start()
        report.append("recording ").append(w).append('x').append(hgt).append(" for ").append(seconds).append(" s to ").append(file.name).append('\n')
        SurroundCapture.update { it.copy(busy = true, phase = "Recording $seconds s…") }
        h.postDelayed({
            if (finished) return@postDelayed
            val ok = runCatching { mr.stop() }.isSuccess
            report.append("stop ").append(if (ok) "ok" else "failed").append(", size ").append(file.length()).append(" bytes\n")
            finish(if (ok && file.length() > 0) "Saved ${file.name}." else "Recording failed.", if (file.exists()) listOf(file) else emptyList())
        }, seconds * 1000L)
    }

    private fun grab(ir: ImageReader): Bitmap? {
        val image = ir.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * image.width
            val padded = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            if (cropped !== padded) padded.recycle()
            cropped
        } catch (e: Throwable) {
            Log.w(TAG, "grab failed", e)
            null
        } finally {
            image.close()
        }
    }

    private fun savePng(bmp: Bitmap, file: File): File {
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun finish(verdict: String, files: List<File> = emptyList()) {
        if (finished) return
        finished = true
        val dir = SurroundCapture.outputDir(this)
        val reportFile = File(dir, "surround-report-${stamp()}.txt")
        report.append("\nverdict: ").append(verdict).append('\n')
        runCatching { reportFile.writeText(report.toString()) }
        SurroundCapture.update {
            it.copy(busy = false, phase = "", verdict = verdict, report = report.toString(),
                files = files + reportFile, previewFile = files.firstOrNull { f -> f.name.endsWith(".png") })
        }
        runCatching { recorder?.release() }
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        recorder = null; display = null; reader = null; projection = null
        // Bring the hub back so the result is visible; silently ignored if the system disallows it.
        runCatching {
            startActivity(Intent().setClassName(packageName, "com.openautolink.app.hub.HubActivity")
                .putExtra("page", "surround").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        thread?.quitSafely()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Surround capture", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("OpenAutoLink is capturing the screen")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    companion object {
        private const val TAG = "OalSurround"
        private const val CHANNEL = "oal_surround"
        private const val NOTIFICATION_ID = 0x5A11
    }
}
