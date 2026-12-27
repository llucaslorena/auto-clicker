package com.example.autob1.script

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/**
 * Takes one photo or records one video for a script's photo / video action (phase 7), then closes.
 *
 * Android only lets an app use the camera while it is visible, so this is a small window in the
 * corner with the camera preview, in its own task so the app's other screens stay hidden. It
 * opens the camera, applies the zoom, lets exposure and focus settle, then takes the photo (with
 * the chosen flash) or records for the set time (light and sound as chosen), saves to the Gallery
 * and reports back to [take].
 */
class CameraActivity : Activity() {

    companion object {
        private const val TAG = "CameraActivity"
        private const val EXTRA_REQUEST = "request"
        private const val EXTRA_CAMERA = "camera"
        private const val EXTRA_FLASH = "flash"
        private const val EXTRA_ZOOM = "zoom"
        private const val EXTRA_VIDEO_MS = "video_ms"
        private const val EXTRA_LIGHT = "light"
        private const val EXTRA_SOUND = "sound"
        private const val SETTLE_MS = 1200L
        private const val FLASH_METERING_MS = 900L
        /** Time kept for opening the camera and saving a video, out of the time left. */
        const val VIDEO_OVERHEAD_MS = 3000L
        /** A video stopped right as it starts still records this long, so the file is usable. */
        private const val SHORTEST_VIDEO_MS = 1000L
        /** The camera is opened again this many times when it fails before the photo / recording. */
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 700L
        /** A capture that delivers no photo by then is tried again. */
        private const val PHOTO_TIMEOUT_MS = 4000L
        /** The window must be showing by then (it can't while the screen is off or locked). */
        private const val SHOW_TIMEOUT_MS = 3000L

        private val nextId = AtomicLong(1)
        /** Waiting runs, by request id: null result = saved, else the problem. */
        private val pending = HashMap<Long, CompletableDeferred<String?>>()
        @Volatile private var current: CameraActivity? = null
        /** Requests whose video should end now (the while it follows stopped being true). */
        private val stopWanted = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

        /** Takes a photo; returns null when saved, otherwise a short problem. Cancelling closes the camera. */
        suspend fun takePhoto(context: Context, step: Step.Photo, timeoutMs: Long): String? =
            take(context, timeoutMs.coerceAtMost(30_000)) {
                it.putExtra(EXTRA_CAMERA, step.camera).putExtra(EXTRA_FLASH, step.flash.name).putExtra(EXTRA_ZOOM, step.zoom)
            }

        /**
         * Records a video for its duration, or less when the script has less time left. Cancelling
         * (Stop) ends the recording early and still saves it, and so does [until] returning (a `follow`
         * video whose while stopped being true); a video ended before it started is still about 1 s long.
         */
        suspend fun recordVideo(context: Context, step: Step.Video, remainingMs: Long, until: (suspend () -> Unit)? = null): String? {
            val length = minOf(step.durationMs, remainingMs - VIDEO_OVERHEAD_MS)
            if (length < Script.MIN_VIDEO_MS) return "video: not enough time left before the time limit"
            return take(context, length + 15_000, until) {
                it.putExtra(EXTRA_CAMERA, step.camera).putExtra(EXTRA_ZOOM, step.zoom).putExtra(EXTRA_VIDEO_MS, length)
                    .putExtra(EXTRA_LIGHT, step.light).putExtra(EXTRA_SOUND, step.sound)
            }
        }

        private suspend fun take(context: Context, timeoutMs: Long, until: (suspend () -> Unit)? = null, extras: (Intent) -> Intent): String? {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                return "camera permission missing (add the step again in the editor to allow it)"
            }
            val id = nextId.getAndIncrement()
            val done = CompletableDeferred<String?>()
            synchronized(pending) { pending[id] = done }
            try {
                Log.i(TAG, "request $id: starting the camera window")
                // CLEAR_TASK: always a fresh window. With NEW_TASK alone, a camera window still in its
                // task (e.g. closing after the last step) would just be brought to the front and this
                // request would never arrive.
                context.startActivity(extras(Intent(context, CameraActivity::class.java))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    .putExtra(EXTRA_REQUEST, id))
                return coroutineScope {
                    val watch = until?.let { u ->
                        launch {
                            u()
                            Log.i(TAG, "request $id: its while ended, stopping the video")
                            stopWanted.add(id) // seen by a recording that starts later
                            current?.let { a -> a.runOnUiThread { a.stopVideo(id) } }
                        }
                    }
                    try {
                        withTimeoutOrNull(timeoutMs) { done.await() } ?: "the camera didn't answer in time"
                    } finally { watch?.cancel() }
                }
            } finally {
                synchronized(pending) { pending.remove(id) }
                stopWanted.remove(id)
                // Stopped or timed out: end now (a video in progress is still saved).
                current?.let { a -> a.runOnUiThread { a.endEarly() } }
            }
        }
    }

    private var requestId = 0L
    @Volatile private var reported = false
    @Volatile private var ended = false
    /** Counts camera opens; callbacks from an older open are ignored. */
    @Volatile private var attempt = 0
    /** Opens the camera again for the current photo / video, after a failure. */
    private var restart: (() -> Unit)? = null
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null

    // Video
    private var recorder: MediaRecorder? = null
    @Volatile private var recording = false
    private var videoUri: Uri? = null
    private var videoFile: File? = null
    private var videoFd: ParcelFileDescriptor? = null
    private var noSoundNote: String? = null
    private var zoomNote: String? = null
    private var previewView: TextureView? = null
    private var fullScreen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        requestId = intent.getLongExtra(EXTRA_REQUEST, 0)
        Log.i(TAG, "request $requestId: window created")
        val camera = intent.getStringExtra(EXTRA_CAMERA) ?: "0"
        val flash = runCatching { Step.Flash.valueOf(intent.getStringExtra(EXTRA_FLASH) ?: "OFF") }.getOrDefault(Step.Flash.OFF)
        val zoom = intent.getFloatExtra(EXTRA_ZOOM, 1f)
        val videoMs = intent.getLongExtra(EXTRA_VIDEO_MS, 0L)
        val light = intent.getBooleanExtra(EXTRA_LIGHT, false)
        val sound = intent.getBooleanExtra(EXTRA_SOUND, true)

        thread = HandlerThread("camera").apply { start() }
        handler = Handler(thread.looper)

        val preview = TextureView(this)
        previewView = preview
        fullScreen = com.example.autob1.AppSettings.cameraFullScreen(this)
        setContentView(android.widget.FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(preview, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        })

        // Settings choose a small window in the corner (touches outside it go to the app behind) or the
        // whole screen. This must come after setContentView: for a dialog theme, setContentView resets
        // the size to "wrap content", which the theme then widens to most of the screen.
        val dp = resources.displayMetrics.density
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK)) // no dialog padding
        if (fullScreen) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            window.setGravity(Gravity.CENTER)
        } else {
            window.setLayout((48 * dp).toInt(), (64 * dp).toInt())
            window.setGravity(Gravity.BOTTOM or Gravity.END)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setFinishOnTouchOutside(false)
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                Log.i(TAG, "request $requestId: preview ready")
                if (videoMs > 0) openForVideo(camera, zoom, videoMs, light, sound, st)
                else openForPhoto(camera, flash, zoom, st)
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        handler.postDelayed({
            if (attempt == 0 && !ended) endWith("the camera window couldn't show (is the screen on and unlocked?)")
        }, SHOW_TIMEOUT_MS)
    }

    /**
     * Something failed before the photo was saved or the recording started: open the camera again
     * (up to [MAX_ATTEMPTS] times), or give up with [reason]. Runs on the camera thread.
     */
    private fun fail(reason: String) {
        Log.w(TAG, "request $requestId, attempt $attempt: $reason")
        if (ended || reported) return
        val again = restart
        if (recording || again == null || attempt >= MAX_ATTEMPTS) { endWith(reason); return }
        closeCamera()
        val failed = attempt
        handler.postDelayed({ if (!ended && !reported && attempt == failed) again() }, RETRY_DELAY_MS)
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { device?.close() } catch (_: Exception) {}
        device = null
    }

    // ── Common ───────────────────────────────────────────────────────────

    private class Ids(val logical: String, val physical: String?)

    private fun ids(cameraId: String) =
        Ids(cameraId.substringBefore(':'), cameraId.substringAfter(':', "").ifEmpty { null })

    private fun characteristics(ids: Ids): CameraCharacteristics? = try {
        getSystemService(CameraManager::class.java).getCameraCharacteristics(ids.physical ?: ids.logical)
    } catch (_: Exception) { null }

    private fun previewSurface(chars: CameraCharacteristics, st: SurfaceTexture): Surface {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val size = map?.getOutputSizes(SurfaceTexture::class.java)
            ?.filter { it.width <= 1280 && it.height <= 1280 }
            ?.maxByOrNull { it.width * it.height } ?: Size(640, 480)
        st.setDefaultBufferSize(size.width, size.height)
        if (fullScreen) fitPreview(chars, size)
        return Surface(st)
    }

    private fun openCamera(ids: Ids, onOpened: (CameraDevice) -> Unit) {
        val token = ++attempt
        Log.i(TAG, "request $requestId: opening camera ${ids.logical} (attempt $token)")
        try {
            getSystemService(CameraManager::class.java).openCamera(ids.logical, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    // Opened after the window ended or after a newer attempt: never leave it open.
                    if (ended || reported || token != attempt) { d.close(); return }
                    device = d
                    onOpened(d)
                }
                override fun onDisconnected(d: CameraDevice) {
                    d.close()
                    if (token == attempt) fail("the camera was disconnected (another app or the last step may still have it)")
                }
                override fun onError(d: CameraDevice, error: Int) {
                    d.close()
                    if (token == attempt) fail("camera error $error")
                }
            }, handler)
        } catch (e: SecurityException) {
            endWith("camera permission missing")
        } catch (e: Exception) {
            fail("can't open camera ${ids.logical} (${e.message})")
        }
    }

    /** Runs [block] later on the camera thread, unless the window ended or a newer attempt started. */
    private fun later(ms: Long, block: () -> Unit) {
        val token = attempt
        handler.postDelayed({ if (!ended && !reported && token == attempt) block() }, ms)
    }

    private fun createSession(d: CameraDevice, ids: Ids, surfaces: List<Surface>, onReady: (CameraCaptureSession) -> Unit) {
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (ended || reported) { s.close(); return }
                session = s
                try { onReady(s) } catch (e: Exception) { fail("camera error (${e.message})") }
            }
            override fun onConfigureFailed(s: CameraCaptureSession) = fail("the camera refused the setup")
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val outputs = surfaces.map { OutputConfiguration(it).apply { ids.physical?.let { p -> setPhysicalCameraId(p) } } }
                d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, Executor { handler.post(it) }, callback))
            } else {
                @Suppress("DEPRECATION")
                d.createCaptureSession(surfaces, callback, handler)
            }
        } catch (e: Exception) {
            fail("camera error (${e.message})")
        }
    }

    /** Digital zoom: the zoom ratio on Android 11+, a centered crop before. Capped at the camera's maximum. */
    private fun applyZoom(b: CaptureRequest.Builder, chars: CameraCharacteristics, zoom: Float) {
        if (zoom <= 1f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (range != null) {
                val z = zoom.coerceIn(range.lower, range.upper)
                if (z < zoom) zoomNote = "zoom limited to ${ActionCatalog.formatZoom(z)} on this camera"
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
                return
            }
        }
        val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val max = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        val z = zoom.coerceIn(1f, max)
        if (z < zoom) zoomNote = "zoom limited to ${ActionCatalog.formatZoom(z)} on this camera"
        val w = (active.width() / z).toInt(); val h = (active.height() / z).toInt()
        val left = (active.width() - w) / 2; val top = (active.height() - h) / 2
        b.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + w, top + h))
    }

    /** Rotation that makes the photo or video upright for how the phone is held now. */
    /** Full screen: sizes the preview to the camera's shape, as big as fits, so it isn't stretched. */
    private fun fitPreview(chars: CameraCharacteristics, size: Size) {
        // The preview is shown upright, so a sensor turned 90° gives a frame that is taller than wide.
        val sideways = (chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) % 180 != 0
        @Suppress("DEPRECATION")
        val displayTurned = windowManager.defaultDisplay.rotation.let { it == Surface.ROTATION_90 || it == Surface.ROTATION_270 }
        val (fw, fh) = if (sideways != displayTurned) size.height to size.width else size.width to size.height
        runOnUiThread {
            val view = previewView ?: return@runOnUiThread
            val parent = view.parent as? android.view.View ?: return@runOnUiThread
            parent.post {
                val pw = parent.width.takeIf { it > 0 } ?: return@post
                val ph = parent.height.takeIf { it > 0 } ?: return@post
                val scale = minOf(pw.toFloat() / fw, ph.toFloat() / fh)
                view.layoutParams = android.widget.FrameLayout.LayoutParams((fw * scale).toInt(), (fh * scale).toInt(), Gravity.CENTER)
            }
        }
    }

    private fun orientation(chars: CameraCharacteristics): Int {
        val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        @Suppress("DEPRECATION")
        val rotation = when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
        }
        val front = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return if (front) (sensor + rotation) % 360 else (sensor - rotation + 360) % 360
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    // ── Photo ────────────────────────────────────────────────────────────

    private fun openForPhoto(cameraId: String, flash: Step.Flash, zoom: Float, st: SurfaceTexture) {
        val ids = ids(cameraId)
        val chars = characteristics(ids) ?: run { endWith("camera $cameraId not found on this phone"); return }
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpeg = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            ?: run { endWith("camera $cameraId can't take photos"); return }
        val preview = previewSurface(chars, st)
        val r = ImageReader.newInstance(jpeg.width, jpeg.height, ImageFormat.JPEG, 1)
        reader = r
        r.setOnImageAvailableListener({ ir ->
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            val bytes = try {
                val buf = image.planes[0].buffer
                ByteArray(buf.remaining()).also { buf.get(it) }
            } finally { image.close() }
            if (reported) return@setOnImageAvailableListener
            Log.i(TAG, "request $requestId: photo received (${bytes.size} bytes)")
            endWith(savePhoto(bytes) ?: zoomNote)
        }, handler)

        restart = { startPhoto(ids, chars, preview, r, flash, zoom) }
        startPhoto(ids, chars, preview, r, flash, zoom)
    }

    private fun startPhoto(ids: Ids, chars: CameraCharacteristics, preview: Surface, r: ImageReader, flash: Step.Flash, zoom: Float) {
        openCamera(ids) { d ->
            createSession(d, ids, listOf(preview, r.surface)) { s ->
                val req = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(preview)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    applyFlash(this, flash)
                    applyZoom(this, chars, zoom)
                }
                s.setRepeatingRequest(req.build(), null, handler)
                // Let exposure and focus settle, meter for the flash if it may fire, then take it.
                later(SETTLE_MS) {
                    if (flash != Step.Flash.OFF) {
                        try {
                            val pre = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview)
                                applyFlash(this, flash)
                                applyZoom(this, chars, zoom)
                                set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                            }
                            s.capture(pre.build(), null, handler)
                        } catch (e: Exception) { Log.w(TAG, "precapture failed", e) }
                        later(FLASH_METERING_MS) { capturePhoto(d, s, r.surface, chars, flash, zoom) }
                    } else capturePhoto(d, s, r.surface, chars, flash, zoom)
                }
            }
        }
    }

    private fun applyFlash(b: CaptureRequest.Builder, flash: Step.Flash) {
        when (flash) {
            Step.Flash.OFF -> {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            Step.Flash.ON -> b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
            Step.Flash.AUTO -> b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
        }
    }

    private fun capturePhoto(
        d: CameraDevice, s: CameraCaptureSession, still: Surface,
        chars: CameraCharacteristics, flash: Step.Flash, zoom: Float
    ) {
        try {
            val req = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(still)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                applyFlash(this, flash)
                applyZoom(this, chars, zoom)
                set(CaptureRequest.JPEG_ORIENTATION, orientation(chars))
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }
            Log.i(TAG, "request $requestId: capturing")
            s.capture(req.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                    fail("the camera failed to take the photo (reason ${failure.reason})")
                }
            }, handler)
            // A capture that never delivers is tried again too.
            later(PHOTO_TIMEOUT_MS) { fail("the camera took no photo") }
        } catch (e: Exception) {
            fail("couldn't take the photo (${e.message})")
        }
    }

    /** Saves to Pictures/AutoClicker; returns null when saved, else the problem. */
    private fun savePhoto(bytes: ByteArray): String? {
        val name = "AutoClicker_${stamp()}.jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AutoClicker")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return "couldn't add the photo to the Gallery"
                contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } else {
                // Before Android 10 the shared folder needs a storage permission; keep it in the app's folder.
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "AutoClicker").apply { mkdirs() }
                File(dir, name).writeBytes(bytes)
            }
            null
        } catch (e: Exception) {
            "couldn't save the photo (${e.message})"
        }
    }

    // ── Video ────────────────────────────────────────────────────────────

    private fun openForVideo(cameraId: String, zoom: Float, lengthMs: Long, light: Boolean, sound: Boolean, st: SurfaceTexture) {
        val ids = ids(cameraId)
        val chars = characteristics(ids) ?: run { endWith("camera $cameraId not found on this phone"); return }
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        // Full HD when possible, else the biggest size up to it.
        val size = sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.filter { it.width <= 1920 && it.height <= 1080 }.maxByOrNull { it.width * it.height }
            ?: run { endWith("camera $cameraId can't record video"); return }

        val withSound = sound && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (sound && !withSound) noSoundNote = "video recorded without sound (microphone permission missing)"

        val rec = try { prepareRecorder(size, withSound, orientation(chars)) } catch (e: Exception) {
            endWith("couldn't start the video (${e.message})"); return
        }
        recorder = rec
        val preview = previewSurface(chars, st)
        // Until the recording starts, a failed camera is opened again with the same recorder.
        restart = { startVideo(ids, chars, preview, rec, zoom, lengthMs, light) }
        startVideo(ids, chars, preview, rec, zoom, lengthMs, light)
    }

    private fun startVideo(ids: Ids, chars: CameraCharacteristics, preview: Surface, rec: MediaRecorder, zoom: Float, lengthMs: Long, light: Boolean) {
        openCamera(ids) { d ->
            createSession(d, ids, listOf(preview, rec.surface)) { s ->
                val req = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                    addTarget(preview)
                    addTarget(rec.surface)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.FLASH_MODE, if (light) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                    fps30(chars)?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                    applyZoom(this, chars, zoom)
                }
                s.setRepeatingRequest(req.build(), null, handler)
                try {
                    rec.start()
                    recording = true
                    Log.i(TAG, "request $requestId: recording")
                    // Its while ended while the camera was starting: keep a short clip.
                    if (requestId in stopWanted) later(SHORTEST_VIDEO_MS) { runOnUiThread { endEarly() } }
                } catch (e: Exception) {
                    endWith("couldn't start the video (${e.message})")
                    return@createSession
                }
                later(lengthMs) { runOnUiThread { endEarly() } }
            }
        }
    }

    private fun fps30(chars: CameraCharacteristics): Range<Int>? =
        chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.filter { 30 in it }?.minByOrNull { it.upper - it.lower }

    private fun prepareRecorder(size: Size, withSound: Boolean, rotation: Int): MediaRecorder {
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        if (withSound) rec.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        val name = "AutoClicker_${stamp()}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/AutoClicker")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("couldn't add the video to the Gallery")
            videoUri = uri
            val fd = contentResolver.openFileDescriptor(uri, "w") ?: throw IllegalStateException("can't write the video")
            videoFd = fd
            rec.setOutputFile(fd.fileDescriptor)
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "AutoClicker").apply { mkdirs() }
            val f = File(dir, name)
            videoFile = f
            rec.setOutputFile(f.absolutePath)
        }
        rec.setVideoEncodingBitRate(12_000_000)
        rec.setVideoFrameRate(30)
        rec.setVideoSize(size.width, size.height)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (withSound) {
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(128_000)
            rec.setAudioSamplingRate(44_100)
        }
        rec.setOrientationHint(rotation)
        rec.prepare()
        return rec
    }

    /** Stops the recording and publishes the file; returns the problem, if any. */
    private fun finishVideo(): String? {
        val rec = recorder ?: return null
        recorder = null
        var problem: String? = null
        if (recording) {
            recording = false
            try { session?.stopRepeating() } catch (_: Exception) {}
            try { rec.stop() } catch (e: Exception) {
                // Happens when stopped right after starting: nothing usable was recorded.
                problem = "the video was too short to save"
            }
        } else problem = problem ?: "the video didn't start"
        try { rec.release() } catch (_: Exception) {}
        try { videoFd?.close() } catch (_: Exception) {}
        videoFd = null
        val uri = videoUri
        if (uri != null) {
            try {
                if (problem == null) {
                    val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, values, null, null)
                } else contentResolver.delete(uri, null, null)
            } catch (e: Exception) {
                problem = problem ?: "couldn't save the video (${e.message})"
            }
        } else if (problem != null) videoFile?.delete()
        return problem ?: noSoundNote ?: zoomNote
    }

    // ── Ending ───────────────────────────────────────────────────────────

    /** The while the video follows ended: stop now if recording (else it stops shortly after it starts). */
    private fun stopVideo(id: Long) {
        if (id == requestId && recording && !ended) endEarly()
    }

    /** Ends now: a video being recorded is stopped and saved; a photo not yet taken is dropped. */
    private fun endEarly() {
        if (ended) return
        endWith(if (recorder != null) finishVideo() else if (!reported) "stopped before the photo was taken" else null)
    }

    /** Reports once, then closes the camera and the window. Safe from any thread. */
    private fun endWith(problem: String?) {
        if (!reported) {
            reported = true
            synchronized(pending) { pending[requestId] }?.complete(problem)
        }
        runOnUiThread {
            if (ended) return@runOnUiThread
            ended = true
            if (recorder != null) finishVideo()
            finish()
        }
    }

    override fun onDestroy() {
        if (recorder != null) {
            val p = finishVideo()
            if (!reported) { reported = true; synchronized(pending) { pending[requestId] }?.complete(p) }
        }
        if (!reported) { reported = true; synchronized(pending) { pending[requestId] }?.complete("the camera window was closed") }
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        if (::thread.isInitialized) thread.quitSafely()
        if (current === this) current = null
        super.onDestroy()
    }
}
