package com.example.front

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

class WallArActivity : Activity() {
    private var buildingMode = false
    private var needsGeospatial = false
    private var locationRequested = false
    private var session: Session? = null
    private var installRequested = false
    private var surfaceRunning = false
    private var privacyNotice: AlertDialog? = null
    private lateinit var surface: GLSurfaceView
    private lateinit var status: TextView
    private lateinit var renderer: WallCameraRenderer
    private val placement get() = intent.getBooleanExtra("placement", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = intent.getStringArrayListExtra("ids").orEmpty()
        val texts = intent.getStringArrayListExtra("texts").orEmpty()
        val photos = intent.getStringArrayListExtra("photos").orEmpty()
        buildingMode = intent.getBooleanExtra("building", false)
        needsGeospatial = buildingMode || ids.any { it.startsWith("geo1:") }
        val sizes = intent.getIntArrayExtra("sizes") ?: intArrayOf()
        val designs = intent.getStringArrayListExtra("designs").orEmpty()
        val mineOnly = intent.getBooleanExtra("mineOnly", false)
        val overlay = MemoOverlay(this, placement)
        status = TextView(this).apply {
            text = if (placement) "벽의 모서리나 무늬를 가운데에 두고 휴대폰을 옆으로 조금 움직이세요" else "메모를 붙인 벽을 비춰보세요"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(175, 0, 0, 0))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        var saveAction: Button? = null
        renderer = WallCameraRenderer(
            rotation = { windowManager.defaultDisplay.rotation },
            memos = ids.zip(texts).mapIndexed { index, (id, text) ->
                val photo = photos.getOrNull(index)?.takeIf(String::isNotBlank)
                id to WallMemo(text, photo,
                    memoBitmap(text, photo != null, designs.getOrNull(index) ?: "yellow"),
                    sizes.getOrNull(index) ?: 18)
            },
            draft = if (placement) memoBitmap(
                intent.getStringExtra("preview").orEmpty(),
                design = intent.getStringExtra("design") ?: "yellow",
            ) else null,
            buildingMode = buildingMode,
            draftSizeCm = intent.getIntExtra("size", 18),
            mineOnly = mineOnly,
            updateOverlay = overlay::show,
            updateTarget = overlay::showTarget,
            updateSaveButton = { enabled, label -> runOnUiThread {
                saveAction?.isEnabled = enabled
                saveAction?.text = label
            } },
            updateScanPoints = overlay::showScanPoints,
            updateStatus = { message -> runOnUiThread { status.text = message } },
            onHosted = ::finishWith,
        )

        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    if (placement) renderer.tap(event.x, event.y)
                    else overlay.memoAt(event.x, event.y)?.let(::openMemo)
                }
                true
            }
        }

        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(action("닫기") { finish() })
            if (placement) {
                saveAction = action("여기에 붙이기") { renderer.requestHost() }.apply { isEnabled = false }
                addView(saveAction)
            } else {
                addView(action("붙이기") { finishWith("compose") })
                addView(action("내 메모") { finishWith("mine") })
            }
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
            val statusLayout = FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
                setMargins(dp(12), dp(12), dp(12), 0)
            }
            val actionsLayout = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                bottomMargin = dp(12)
            }
            addView(status, statusLayout)
            val controls = LinearLayout(this@WallArActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                if (!placement) {
                    addView(action(if (mineOnly) "내 메모만 보는 중 · 전체 보기" else "내 메모만 보기") {
                        finishWith("toggleMine")
                    })
                }
                addView(actions)
            }
            addView(controls, actionsLayout)
            setOnApplyWindowInsetsListener { _, insets ->
                val top: Int
                val bottom: Int
                val left: Int
                val right: Int
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    top = bars.top
                    bottom = bars.bottom
                    left = bars.left
                    right = bars.right
                } else {
                    @Suppress("DEPRECATION")
                    top = insets.systemWindowInsetTop
                    @Suppress("DEPRECATION")
                    bottom = insets.systemWindowInsetBottom
                    @Suppress("DEPRECATION")
                    left = insets.systemWindowInsetLeft
                    @Suppress("DEPRECATION")
                    right = insets.systemWindowInsetRight
                }
                statusLayout.setMargins(left + dp(12), top + dp(12), right + dp(12), 0)
                actionsLayout.setMargins(left + dp(12), 0, right + dp(12), bottom + dp(12))
                status.layoutParams = statusLayout
                controls.layoutParams = actionsLayout
                insets
            }
            requestApplyInsets()
        })
    }

    override fun onResume() {
        super.onResume()
        if (!getPreferences(MODE_PRIVATE).getBoolean("cloud_anchor_notice_seen", false)) {
            showPrivacyNotice()
            return
        }
        requestCamera()
    }

    private fun showPrivacyNotice() {
        if (privacyNotice?.isShowing == true) return
        val dialog = AlertDialog.Builder(this)
            .setTitle("공유 AR 카메라")
            .setMessage("YOGI의 AR 기능은 Google Play Services for AR(ARCore)을 사용하며 Google 개인정보처리방침이 적용됩니다. 이 AR 기능을 제공하기 위해 Google에서 카메라와 위치 등의 센서 데이터를 처리합니다.")
            .setPositiveButton("계속") { _, _ ->
                getPreferences(MODE_PRIVATE).edit().putBoolean("cloud_anchor_notice_seen", true).apply()
                requestCamera()
            }
            .setNegativeButton("닫기") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .setNeutralButton("자세히 알아보기", null)
            .create()
        privacyNotice = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://support.google.com/ar?p=how-google-play-services-for-ar-handles-your-data")))
        }
    }

    private fun requestCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_REQUEST)
            return
        }
        if (buildingMode && !locationRequested &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationRequested = true
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION), LOCATION_REQUEST)
            return
        }
        startAr()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == LOCATION_REQUEST) {
            startAr()
            return
        }
        if (requestCode != CAMERA_REQUEST) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestCamera()
        else status.text = "설정에서 YOGI의 카메라 접근을 허용해주세요"
    }

    private fun startAr() {
        if (surfaceRunning) return
        try {
            val active = session ?: run {
                val install = ArCoreApk.getInstance().requestInstall(this, !installRequested)
                if (install == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return
                }
                if (needsGeospatial && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    if (buildingMode) {
                        status.text = "건물에 붙이려면 앱 설정에서 정확한 위치 권한을 허용해주세요"
                        return
                    }
                    needsGeospatial = false
                }
                Session(this).also { created ->
                    session = created
                    created.configure(Config(created).apply {
                        planeFindingMode = Config.PlaneFindingMode.VERTICAL
                        cloudAnchorMode = Config.CloudAnchorMode.ENABLED
                        focusMode = Config.FocusMode.AUTO
                        if (needsGeospatial && created.isGeospatialModeSupported(Config.GeospatialMode.ENABLED)) {
                            geospatialMode = Config.GeospatialMode.ENABLED
                            streetscapeGeometryMode = Config.StreetscapeGeometryMode.ENABLED
                        }
                        if (created.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                            depthMode = Config.DepthMode.AUTOMATIC
                        }
                    })
                }
            }
            active.resume()
            renderer.session = active
            surface.onResume()
            surfaceRunning = true
        } catch (error: Exception) {
            status.text = "AR 카메라를 시작할 수 없어요 (" + error.javaClass.simpleName + ")"
        }
    }

    override fun onPause() {
        if (surfaceRunning) {
            surface.onPause()
            session?.pause()
            surfaceRunning = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        renderer.session = null
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun finishWith(value: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            setResult(RESULT_OK, Intent().putExtra("result", value))
            finish()
        }
    }

    private fun openMemo(memo: WallMemo) {
        val dialog = Dialog(this)
        val ink = Color.rgb(36, 36, 31)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(28))
            background = GradientDrawable().apply {
                setColor(Color.rgb(255, 250, 230))
                cornerRadii = floatArrayOf(dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), 0f, 0f, 0f, 0f)
            }
            addView(TextView(context).apply {
                text = "붙여둔 메모"
                setTextColor(ink)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                textSize = 14f
                setPadding(0, 0, 0, dp(18))
            })
            addView(TextView(context).apply {
                text = memo.text
                textSize = 22f
                setTextColor(ink)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        }
        val scroll = ScrollView(this).apply {
            addView(body)
            isFillViewport = true
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.rgb(255, 250, 230))
                cornerRadii = floatArrayOf(dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), 0f, 0f, 0f, 0f)
            }
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(action("닫기") { dialog.dismiss() }.apply {
                setTextColor(ink)
            }, LinearLayout.LayoutParams(-1, dp(52)).apply {
                setMargins(dp(18), 0, dp(18), dp(12))
            })
        }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, (resources.displayMetrics.heightPixels * 0.62f).toInt())
        }
        val photo = memo.photoUrl ?: return
        val feedback = TextView(this).apply {
            text = "사진 불러오는 중"
            setTextColor(ink)
            setPadding(0, dp(12), 0, 0)
        }
        body.addView(feedback)
        Thread({
            val bitmap = runCatching { loadMemoPhoto(photo) }.getOrNull()
            runOnUiThread {
                if (!dialog.isShowing || isDestroyed) return@runOnUiThread
                if (bitmap == null) {
                    feedback.text = "사진을 불러올 수 없어요"
                } else {
                    body.removeView(feedback)
                    body.addView(ImageView(this).apply {
                        contentDescription = "첨부 사진"
                        adjustViewBounds = true
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(0, dp(12), 0, 0)
                        setImageBitmap(bitmap)
                    }, LinearLayout.LayoutParams(-1, -2))
                }
            }
        }, "yogi-memo-photo").start()
    }

    private fun action(label: String, run: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { run() }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()

    private companion object {
        const val CAMERA_REQUEST = 491
        const val LOCATION_REQUEST = 492
    }
}

internal data class WallMemo(val text: String, val photoUrl: String?, val preview: Bitmap, val sizeCm: Int)
internal data class ProjectedMemo(
    val bitmap: Bitmap,
    val corners: FloatArray,
    val distance: Float,
    val memo: WallMemo?,
)

private class MemoOverlay(activity: Activity, private val placement: Boolean) : View(activity) {
    @Volatile private var targetReady = false
    @Volatile private var scanPoints = emptyList<Pair<Float, Float>>()
    private val density = resources.displayMetrics.density
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(168, 255, 245, 157) }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 245, 157) }
    private val pinCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(65, 53, 20) }

    fun showScanPoints(points: List<Pair<Float, Float>>) {
        scanPoints = points
        postInvalidateOnAnimation()
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }

    fun showTarget(ready: Boolean) {
        if (targetReady == ready) return
        targetReady = ready
        postInvalidateOnAnimation()
    }
    @Volatile private var notes = emptyList<ProjectedMemo>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val size = MEMO_PIXELS.toFloat()
    private val source = floatArrayOf(0f, 0f, size, 0f, size, size, 0f, size)

    fun show(value: List<ProjectedMemo>) {
        notes = value
        postInvalidateOnAnimation()
    }

    fun memoAt(x: Float, y: Float): WallMemo? {
        val inverse = Matrix()
        val point = floatArrayOf(x, y)
        var nearest: WallMemo? = null
        var nearestDistance = Float.POSITIVE_INFINITY
        for (projected in notes.asReversed()) {
            val memo = projected.memo ?: continue
            if (!matrix.setPolyToPoly(source, 0, projected.corners, 0, 4) || !matrix.invert(inverse)) continue
            point[0] = x
            point[1] = y
            inverse.mapPoints(point)
            if (point[0] in 0f..size && point[1] in 0f..size) return memo
            val (cx, cy) = centerOf(projected)
            val radius = 24f * density
            if (cx !in 0f..width.toFloat() || cy !in 0f..height.toFloat()) continue
            val dx = x - cx
            val dy = y - cy
            val distance = dx * dx + dy * dy
            if (kotlin.math.abs(dx) <= radius && kotlin.math.abs(dy) <= radius && distance < nearestDistance) {
                nearest = memo
                nearestDistance = distance
            }
        }
        return nearest
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (placement && notes.isEmpty()) {
            val radius = 14f * resources.displayMetrics.density
            targetPaint.color = if (targetReady) Color.rgb(255, 245, 157) else Color.WHITE
            canvas.drawCircle(width / 2f, height / 2f, radius, targetPaint)
        }
        for ((x, y) in scanPoints) canvas.drawCircle(x, y, 2f * density, scanPaint)
        for (note in notes) {
            if (note.memo != null && isSmall(note)) {
                val (x, y) = centerOf(note)
                canvas.drawCircle(x, y, 12f * density, pinPaint)
                canvas.drawCircle(x, y, 3f * density, pinCenter)
                continue
            }
            if (matrix.setPolyToPoly(source, 0, note.corners, 0, 4)) {
                canvas.drawBitmap(note.bitmap, matrix, paint)
            }
        }
    }

    private fun centerOf(note: ProjectedMemo): Pair<Float, Float> {
        val center = floatArrayOf(size / 2f, size / 2f)
        if (matrix.setPolyToPoly(source, 0, note.corners, 0, 4)) matrix.mapPoints(center)
        return center[0] to center[1]
    }

    private fun isSmall(note: ProjectedMemo): Boolean {
        val c = note.corners
        val w = (0..3).maxOf { c[it * 2] } - (0..3).minOf { c[it * 2] }
        val h = (0..3).maxOf { c[it * 2 + 1] } - (0..3).minOf { c[it * 2 + 1] }
        return minOf(w, h) < 36f * density
    }
}

private const val MEMO_PIXELS = 384

private fun memoBitmap(text: String, hasPhoto: Boolean = false, design: String = "yellow"): Bitmap {
    val bitmap = Bitmap.createBitmap(MEMO_PIXELS, MEMO_PIXELS, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(when (design) {
        "mint" -> Color.rgb(204, 243, 219)
        "pink" -> Color.rgb(255, 221, 232)
        "blue" -> Color.rgb(214, 235, 255)
        "paper" -> Color.rgb(255, 248, 235)
        else -> Color.rgb(255, 245, 157)
    })
    if (design == "paper") {
        val line = Paint().apply { color = Color.argb(36, 81, 59, 42); strokeWidth = 2f }
        for (y in 65 until MEMO_PIXELS step 42) {
            canvas.drawLine(20f, y.toFloat(), (MEMO_PIXELS - 20).toFloat(), y.toFloat(), line)
        }
    }
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(45, 39, 19)
        textSize = 36f
    }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, MEMO_PIXELS - 56)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setMaxLines(if (hasPhoto) 5 else 7)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.translate(28f, 30f)
    layout.draw(canvas)
    if (hasPhoto) canvas.drawText("사진 있음", 0f, 310f, paint)
    return bitmap
}

private fun loadMemoPhoto(address: String): Bitmap? {
    val url = URI(address)
    if (url.scheme != "https") return null
    val connection = url.toURL().openConnection() as HttpsURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    connection.instanceFollowRedirects = false
    try {
        if (connection.responseCode != 200) return null
        val bytes = connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > 5 * 1024 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxSize = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxSize <= 0) return null
        val options = BitmapFactory.Options().apply {
            while (maxSize / inSampleSize.coerceAtLeast(1) > 1600) {
                inSampleSize = inSampleSize.coerceAtLeast(1) * 2
            }
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return applyPhotoOrientation(bitmap, bytes)
    } finally {
        connection.disconnect()
    }
}
private fun applyPhotoOrientation(bitmap: Bitmap, bytes: ByteArray): Bitmap {
    val orientation = runCatching {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val transform = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(270f); transform.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(270f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
}