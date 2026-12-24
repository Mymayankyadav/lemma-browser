// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.lemma.browser.agent.CompanionJpeg
import org.lemma.browser.agent.CompanionPixels
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import java.net.URI
import java.util.concurrent.Executors

internal fun cameraAddress(raw: String?): String? {
    val url = raw?.takeIf { it.length in 1..2048 && it.none { c -> c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt() } }
        ?: return null
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    return url.takeIf { uri.scheme in setOf("https", "http") && uri.host != null && uri.rawUserInfo == null &&
        uri.port in -1..65535 && !url.contains('\\') }
}

internal fun readCameraCode(pixels: IntArray, width: Int, height: Int): String? {
    if (width <= 0 || height <= 0 || width.toLong() * height != pixels.size.toLong()) return null
    return runCatching {
        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
        cameraAddress(QRCodeReader().decode(image).text)
    }.getOrNull()
}

/** A local preview. Codes have no navigation effect until the owner chooses a destination. */
internal class CameraLook(
    private val activity: Activity, private val current: () -> Boolean, private val connected: () -> Boolean,
    private val privateAvailable: Boolean, private val open: (String, Boolean) -> Unit,
    private val stage: (CompanionJpeg, Int) -> Unit, private val finished: () -> Unit,
) : FrameLayout(activity), AutoCloseable, TextureView.SurfaceTextureListener {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var device: CameraDevice? = null
    private var stream: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var busy = false
    private var done = false
    private var mode = R.string.line_camera_codes
    private var target: String? = null
    private val preview = TextureView(activity)
    private val controls = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = context.lineShape(LineFill.sheet, 30)
        val pad = context.lineDp(18)
        setPadding(pad, pad, pad, pad)
    }

    init {
        setBackgroundColor(LineFill.camera.of(activity))
        isClickable = true
        isSaveFromParentEnabled = false
        preview.surfaceTextureListener = this
        addView(preview, MATCH_PARENT, MATCH_PARENT)
        addView(object : View(activity) {
            override fun onDraw(canvas: Canvas) {
                val span = minOf(width, height) * .26f
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = LineWords.white.of(context)
                    strokeWidth = context.lineDp(6).toFloat()
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.translate(width / 2f, height * .44f)
                repeat(4) {
                    canvas.drawPath(Path().apply {
                        moveTo(-span, -span / 2)
                        lineTo(-span, -span * .83f)
                        quadTo(-span, -span, -span * .83f, -span)
                        lineTo(-span / 2, -span)
                    }, stroke)
                    canvas.rotate(90f)
                }
            }
        }, MATCH_PARENT, MATCH_PARENT)
        addView(activity.lineIconButton(activity.getText(Signs.string.line_close), Signs.drawable.line_icon_close,
            tint = LineWords.barWords, fill = LineFill.bar, onTap = ::close),
            LayoutParams(activity.lineDp(48), activity.lineDp(48), Gravity.TOP or Gravity.START))
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun live() = !done && current() && isAttachedToWindow && activity.hasWindowFocus() && isShown
    private fun render() {
        controls.removeAllViews()
        val address = target
        if (address != null) {
            controls.addView(context.lineWords(context.getText(R.string.line_camera_link), LineTypes.section))
            controls.addView(context.lineWords(address, LineTypes.second))
            val actions = LinearLayout(context)
            fun action(label: Int, privateTab: Boolean) {
                actions.addView(LineButtons.button(context, context.getText(label), if (privateTab)
                    LineButtons.Style.SECOND else LineButtons.Style.MAIN) {
                    if (live() && target == address) { close(); open(address, privateTab) }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            if (privateAvailable) action(R.string.line_camera_private, true)
            action(R.string.line_camera_open, false)
            controls.addView(actions)
        }
        if (mode != R.string.line_camera_codes && connected()) {
            controls.addView(LineButtons.button(context, context.getText(R.string.line_camera_take)) { capture(true) })
        }
        val modes = listOf(R.string.line_camera_codes, R.string.line_camera_words, R.string.line_camera_maths,
            R.string.line_camera_thing)
        val row = LinearLayout(context)
        for (option in if (connected()) modes else modes.take(1)) {
            val label = context.getText(option)
            row.addView(LineButtons.button(context, label,
                if (option == mode) LineButtons.Style.CHOSEN else LineButtons.Style.CHIP) {
                if (live() && !busy && (option == R.string.line_camera_codes || connected())) {
                    target = null
                    mode = option
                    render()
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        controls.addView(row)
    }

    @Suppress("DEPRECATION")
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (!live() || activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            close()
            return
        }
        render()
        val cameras = activity.getSystemService(CameraManager::class.java) ?: return close()
        runCatching {
            val id = cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameras.cameraIdList.first()
            val sizes = cameras.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java) ?: error("No preview")
            val size = sizes.minBy { kotlin.math.abs(it.width * it.height - 1280 * 720) }
            texture.setDefaultBufferSize(size.width, size.height)
            val output = Surface(texture)
            surface = output
            cameras.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onDisconnected(camera: CameraDevice) { camera.close(); close() }
                override fun onError(camera: CameraDevice, error: Int) { camera.close(); close() }
                override fun onOpened(camera: CameraDevice) {
                    if (!live()) { camera.close(); close(); return }
                    device = camera
                    runCatching {
                        camera.createCaptureSession(listOf(output), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigureFailed(session: CameraCaptureSession) { close() }
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (!live()) { session.close(); close(); return }
                                stream = session
                                runCatching {
                                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    request.addTarget(output)
                                    session.setRepeatingRequest(request.build(), null, ui)
                                    ui.post(tick)
                                }.onFailure { close() }
                            }
                        }, ui)
                    }.onFailure { close() }
                }
            }, ui)
        }.onFailure { close() }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!live()) return close()
            if (!connected() && mode != R.string.line_camera_codes) { mode = R.string.line_camera_codes; render() }
            if (target == null && mode == R.string.line_camera_codes) capture(false)
            ui.postDelayed(this, 500)
        }
    }

    private fun capture(photo: Boolean) {
        if (!live() || busy || stream == null || photo && !connected()) return
        val modeAtTap = mode
        val scale = minOf(1f, (if (photo) 1280f else 720f) / maxOf(preview.width, preview.height))
        val bitmap = preview.getBitmap((preview.width * scale).toInt().coerceAtLeast(1),
            (preview.height * scale).toInt().coerceAtLeast(1)) ?: return
        busy = true
        worker.execute {
            var captured: CompanionJpeg? = null
            var address: String? = null
            try {
                if (photo) captured = CompanionPixels.file(bitmap)
                else {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    address = readCameraCode(pixels, bitmap.width, bitmap.height)
                    pixels.fill(0)
                }
            } finally {
                bitmap.recycle()
                ui.post {
                    busy = false
                    if (live() && modeAtTap == mode) {
                        if (photo && connected()) captured?.let { close(); stage(it, modeAtTap) }
                        else if (!photo && address != null) { target = address; render() }
                    }
                }
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { close(); return true }
    override fun onWindowFocusChanged(focused: Boolean) { super.onWindowFocusChanged(focused); if (!focused) close() }
    override fun onDetachedFromWindow() { close(); super.onDetachedFromWindow() }
    override fun close() {
        if (done) return
        done = true
        ui.removeCallbacks(tick)
        preview.surfaceTextureListener = null
        stream?.close()
        device?.close()
        surface?.release()
        worker.shutdown()
        (parent as? ViewGroup)?.removeView(this)
        finished()
    }
}
