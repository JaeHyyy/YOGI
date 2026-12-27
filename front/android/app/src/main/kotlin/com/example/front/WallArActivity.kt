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
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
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
import android.widget.Toast
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

class WallArActivity : Activity() {
    private val thumbnails = Executors.newFixedThreadPool(2)
    private val elevationWorker = Executors.newSingleThreadExecutor()
    private val elevation by lazy { TerrainElevation(assets) }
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
    private lateinit var wideButton: Button
    private var refreshZoomControls: (() -> Unit)? = null
    private var wideActive = false
    private val placement get() = intent.getBooleanExtra("placement", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = intent.getStringArrayListExtra("ids").orEmpty()
        val texts = intent.getStringArrayListExtra("texts").orEmpty()
        val photos = intent.getStringArrayListExtra("photos").orEmpty()
        buildingMode = intent.getBooleanExtra("building", false)
        needsGeospatial = buildingMode || ids.any { it.startsWith("geo1:") }
        val sizes = intent.getIntArrayExtra("sizes") ?: intArrayOf()
        val fonts = intent.getStringArrayListExtra("fonts").orEmpty()
        val designs = intent.getStringArrayListExtra("designs").orEmpty()
        val mineOnly = intent.getBooleanExtra("mineOnly", false)
        val focused = !placement && intent.getBooleanExtra("focused", false)
        val overlay = MemoOverlay(this, placement, focused) {
            status.post { status.text = "메모를 찾았어요. 눌러서 열어보세요" }
        }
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
                val design = designs.getOrNull(index) ?: "yellow"
                val font = fonts.getOrNull(index) ?: "default"
                id to WallMemo(text, photo, memoBitmap(text, photo != null, design, font = font),
                    sizes.getOrNull(index) ?: 18, design, font)
            },
            draft = if (placement) memoBitmap(
                intent.getStringExtra("preview").orEmpty(),
                design = intent.getStringExtra("design") ?: "yellow",
                font = intent.getStringExtra("font") ?: "default",
            ) else null,
            buildingMode = buildingMode,
            draftGlass = intent.getStringExtra("design") == "glass",
            draftSizeCm = intent.getIntExtra("size", 18),
            mineOnly = mineOnly,
            focused = focused,
            updateOverlay = { notes ->
                overlay.show(notes)
                notes.forEach { note ->
                    val c = note.corners
                    if ((0..3).any { c[it * 2] in 0f..overlay.width.toFloat() &&
                            c[it * 2 + 1] in 0f..overlay.height.toFloat() }) {
                        note.memo?.let(::loadThumbnail)
                    }
                }
            },
            lookupGroundAltitude = ::lookupGroundAltitude,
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
            } else if (!focused) {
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
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER
                    val levels = listOf(1f, 1.5f, 2f, 3f)
                    val labels = listOf("1×", "1.5×", "2×", "3×")
                    var current = 0
                    val decrease = Button(context).apply { text = "−"; contentDescription = "축소" }
                    val reset = Button(context).apply { contentDescription = "기본 배율로 돌아가기" }
                    val increase = Button(context).apply { text = "+"; contentDescription = "확대" }
                    wideButton = action("0.5×") { switchLens(wide = !wideActive) }.apply {
                        visibility = View.GONE
                    }
                    fun applyZoom(index: Int) {
                        current = index.coerceIn(levels.indices)
                        renderer.zoom = levels[current]
                        reset.text = if (wideActive && current == 0) "0.5×" else if (wideActive) {
                            listOf("0.5×", "0.75×", "1×", "1.5×")[current]
                        } else labels[current]
                        decrease.isEnabled = current > 0
                        increase.isEnabled = current < levels.lastIndex
                    }
                    decrease.setOnClickListener { applyZoom(current - 1) }
                    reset.setOnClickListener { applyZoom(0) }
                    increase.setOnClickListener { applyZoom(current + 1) }
                    addView(decrease)
                    addView(reset)
                    addView(increase)
                    addView(wideButton, LinearLayout.LayoutParams(dp(66), -2))
                    applyZoom(0)
                    refreshZoomControls = { applyZoom(current) }
                })
                if (!placement && !focused) {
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
                createArSession().also { session = it }
            }
            active.resume()
            renderer.session = active
            surface.onResume()
            surfaceRunning = true
        } catch (error: Exception) {
            if (wideActive) {
                intent.putExtra(WIDE_LENS, false)
                Toast.makeText(this, "초광각 AR을 열 수 없어 기본 렌즈로 돌아가요", Toast.LENGTH_SHORT).show()
                recreate()
                return
            }
            status.text = "AR 카메라를 시작할 수 없어요 (" + error.javaClass.simpleName + ")"
        }
    }

    private fun switchLens(wide: Boolean) {
        if (placement && !renderer.canChangeLens) {
            Toast.makeText(this, "렌즈는 메모 위치를 고르기 전에 바꿀 수 있어요", Toast.LENGTH_SHORT).show()
            return
        }
        wideButton.isEnabled = false
        intent.putExtra(WIDE_LENS, wide)
        recreate()
    }

    private fun createArSession(): Session {
        val created = Session(this)
        try {
            val standard = created.cameraConfig
            val ultraWide = runCatching { findUltraWideConfig(created, standard) }.getOrNull()
            wideActive = intent.getBooleanExtra(WIDE_LENS, false) && ultraWide != null
            if (wideActive && ultraWide != null) {
                try {
                    created.cameraConfig = ultraWide
                    check(!needsGeospatial || created.isGeospatialModeSupported(Config.GeospatialMode.ENABLED))
                    configureArSession(created)
                } catch (error: Exception) {
                    Log.w("YogiWallAR", "Ultra-wide AR settings unavailable", error)
                    wideActive = false
                    created.cameraConfig = standard
                    configureArSession(created)
                }
            } else {
                configureArSession(created)
            }
            intent.putExtra(WIDE_LENS, wideActive)
            wideButton.visibility = if (ultraWide != null) View.VISIBLE else View.GONE
            wideButton.text = if (wideActive) "1×" else "0.5×"
            wideButton.contentDescription = if (wideActive) "기본 렌즈" else "초광각 렌즈"
            refreshZoomControls?.invoke()
            return created
        } catch (error: Exception) {
            created.close()
            throw error
        }
    }

    private fun configureArSession(active: Session) {
        active.configure(Config(active).apply {
            planeFindingMode = Config.PlaneFindingMode.VERTICAL
            cloudAnchorMode = Config.CloudAnchorMode.ENABLED
            focusMode = Config.FocusMode.AUTO
            if (needsGeospatial && active.isGeospatialModeSupported(Config.GeospatialMode.ENABLED)) {
                geospatialMode = Config.GeospatialMode.ENABLED
                streetscapeGeometryMode = Config.StreetscapeGeometryMode.ENABLED
            }
            if (active.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                depthMode = Config.DepthMode.AUTOMATIC
            }
        })
    }

    private fun findUltraWideConfig(active: Session, standard: CameraConfig): CameraConfig? {
        val manager = getSystemService(CameraManager::class.java) ?: return null
        fun lensRatio(id: String): Float? = runCatching {
            val info = manager.getCameraCharacteristics(id)
            val sensor = info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@runCatching null
            val focal = info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
            if (sensor.width > 0f) focal?.div(sensor.width) else null
        }.getOrNull()
        val standardRatio = lensRatio(standard.cameraId) ?: return null
        val candidates = active.getSupportedCameraConfigs(
            CameraConfigFilter(active).setFacingDirection(CameraConfig.FacingDirection.BACK),
        )
        return candidates.asSequence()
            .filter { it.cameraId != standard.cameraId }
            .mapNotNull { config -> lensRatio(config.cameraId)?.let { config to it } }
            .filter { (_, ratio) -> ratio <= standardRatio * 0.70f }
            .minByOrNull { (_, ratio) -> ratio }?.first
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
        thumbnails.shutdownNow()
        elevationWorker.shutdownNow()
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

    private fun lookupGroundAltitude(latitude: Double, longitude: Double, onResult: (Double?) -> Unit) {
        try {
            elevationWorker.execute {
                val altitude = runCatching { elevation.groundAltitude(latitude, longitude) }
                    .onFailure { error -> Log.w("YogiWallAR", "Terrain tile lookup failed", error) }
                    .getOrNull()
                onResult(altitude)
            }
        } catch (_: RejectedExecutionException) {
            onResult(null)
        }
    }

    private fun loadThumbnail(memo: WallMemo) {
        val photo = memo.photoUrl ?: return
        if (!memo.thumbnailRequested.compareAndSet(false, true)) return
        try {
            thumbnails.execute {
                val bitmap = runCatching { loadMemoPhoto(photo, 480) }.getOrNull() ?: return@execute
                memo.photoPreview = memoBitmap(memo.text, true, memo.design, bitmap, memo.font)
            }
        } catch (_: RejectedExecutionException) {
            // The camera screen has closed.
        }
    }

    private fun openMemo(memo: WallMemo) {
        val dialog = Dialog(this)
        val ink = Color.rgb(46, 32, 36)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setPadding(dp(24), dp(12), dp(24), dp(18))
                typeface = memoTypeface(memo.font)
                text = memo.text
                textSize = 22f
                setTextColor(ink)
                setLineSpacing(dp(5).toFloat(), 1f)
            })
        }
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = (resources.displayMetrics.heightPixels * 0.72f).toInt()
                val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
                    limit else minOf(limit, MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(body)
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(memoColor(memo.design))
                cornerRadii = floatArrayOf(dp(30).toFloat(), dp(30).toFloat(), dp(30).toFloat(), dp(30).toFloat(), 0f, 0f, 0f, 0f)
            }
            val grip = View(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.rgb(214, 202, 198))
                    cornerRadius = dp(4).toFloat()
                }
            }
            addView(grip, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(4), dp(18), dp(4))
                addView(TextView(context).apply {
                    text = "붙여둔 메모"
                    textSize = 18f
                    setTextColor(ink)
                    setTypeface(typeface, Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(context).apply {
                    text = "×"
                    textSize = 26f
                    setTextColor(ink)
                    gravity = Gravity.CENTER
                    contentDescription = "닫기"
                    isFocusable = true
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(240, 232, 227))
                        shape = GradientDrawable.OVAL
                    }
                    setOnClickListener { dialog.dismiss() }
                }, LinearLayout.LayoutParams(dp(46), dp(46)))
            })
            clipToOutline = true
            addView(scroll, LinearLayout.LayoutParams(-1, -2))
        }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(-1, -2)
        }
        val photo = memo.photoUrl ?: return
        val feedback = TextView(this).apply {
            text = "사진 불러오는 중"
            setTextColor(ink)
            setPadding(dp(24), 0, dp(24), dp(18))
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
        const val WIDE_LENS = "yogi.useUltraWideLens"
        const val LOCATION_REQUEST = 492
    }
}

internal class WallMemo(
    val text: String,
    val photoUrl: String?,
    val preview: Bitmap,
    val sizeCm: Int,
    val design: String,
    val font: String,
) {
    val thumbnailRequested = AtomicBoolean(false)
    @Volatile var photoPreview: Bitmap? = null
}
internal data class ProjectedMemo(
    val bitmap: Bitmap,
    val corners: FloatArray,
    val distance: Float,
    val memo: WallMemo?,
    val provisional: Boolean,
)

private class MemoOverlay(
    activity: Activity,
    private val placement: Boolean,
    private val focused: Boolean,
    private val onFocusedMemoVisible: () -> Unit,
) : View(activity) {
    private var highlightedAt: Long? = null
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 237, 154)
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val outline = Path()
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
    private val previewLabel = "위치 맞추는 중"
    private val previewLabelBackground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(32, 40, 52) }
    private val previewLabelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * resources.displayMetrics.scaledDensity
    }
    private val matrix = Matrix()
    private val source = FloatArray(8)

    private fun mapNote(note: ProjectedMemo): Boolean {
        val w = note.bitmap.width.toFloat()
        val h = note.bitmap.height.toFloat()
        source[2] = w
        source[4] = w
        source[5] = h
        source[7] = h
        return matrix.setPolyToPoly(source, 0, note.corners, 0, 4)
    }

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
            if (!mapNote(projected) || !matrix.invert(inverse)) continue
            point[0] = x
            point[1] = y
            inverse.mapPoints(point)
            if (point[0] in 0f..projected.bitmap.width.toFloat() && point[1] in 0f..projected.bitmap.height.toFloat()) return memo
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
                if (note.provisional) drawPreviewLabel(canvas, note)
                else if (focused) highlightMemo(canvas, note)
                continue
            }
            if (mapNote(note)) {
                paint.alpha = if (note.provisional) 160 else 255
                canvas.drawBitmap(note.bitmap, matrix, paint)
            }
            if (note.provisional) drawPreviewLabel(canvas, note)
            else if (focused && note.memo != null) highlightMemo(canvas, note)
        }
    }

    private fun drawPreviewLabel(canvas: Canvas, note: ProjectedMemo) {
        val (x, y) = centerOf(note)
        if (x !in 0f..width.toFloat() || y !in 0f..height.toFloat()) return
        val padding = 8f * density
        val labelWidth = previewLabelText.measureText(previewLabel) + padding * 2
        val left = (x - labelWidth / 2f).coerceIn(0f, (width - labelWidth).coerceAtLeast(0f))
        val top = y + 12f * density
        val baseline = top + padding - previewLabelText.ascent()
        val bottom = baseline + previewLabelText.descent() + padding
        canvas.drawRoundRect(left, top, left + labelWidth, bottom, padding, padding, previewLabelBackground)
        canvas.drawText(previewLabel, left + padding, baseline, previewLabelText)
    }

    private fun highlightMemo(canvas: Canvas, note: ProjectedMemo) {
        val (x, y) = centerOf(note)
        if (x !in 0f..width.toFloat() || y !in 0f..height.toFloat()) return
        val now = SystemClock.elapsedRealtime()
        val start = highlightedAt ?: now.also {
            highlightedAt = it
            onFocusedMemoVisible()
        }
        val elapsed = now - start
        if (elapsed >= 1600L) return
        highlight.alpha = (255 * (1f - elapsed / 1600f)).toInt()
        highlight.strokeWidth = 3f * density
        if (isSmall(note)) {
            canvas.drawCircle(x, y, 19f * density, highlight)
        } else {
            val c = note.corners
            outline.reset()
            outline.moveTo(c[0], c[1])
            for (i in 1..3) outline.lineTo(c[i * 2], c[i * 2 + 1])
            outline.close()
            canvas.drawPath(outline, highlight)
        }
    }

    private fun centerOf(note: ProjectedMemo): Pair<Float, Float> {
        val center = floatArrayOf(note.bitmap.width / 2f, note.bitmap.height / 2f)
        if (mapNote(note)) matrix.mapPoints(center)
        return center[0] to center[1]
    }

    private fun isSmall(note: ProjectedMemo): Boolean {
        val c = note.corners
        val w = (0..3).maxOf { c[it * 2] } - (0..3).minOf { c[it * 2] }
        val h = (0..3).maxOf { c[it * 2 + 1] } - (0..3).minOf { c[it * 2 + 1] }
        return if (note.memo?.design == "strip") w < 13f * density || h < 35f * density else minOf(w, h) < 36f * density
    }
}

private const val MEMO_PIXELS = 384

private fun memoTypeface(font: String): Typeface = when (font) {
    "serif" -> Typeface.SERIF
    "mono" -> Typeface.MONOSPACE
    "bold" -> Typeface.DEFAULT_BOLD
    else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

private fun memoColor(design: String): Int = when (design) {
    "glass" -> Color.rgb(223, 239, 247)
    "strip" -> Color.rgb(249, 244, 239)
    "mint" -> Color.rgb(193, 237, 215)
    "pink" -> Color.rgb(255, 180, 203)
    "blue" -> Color.rgb(203, 225, 255)
    "paper" -> Color.rgb(255, 246, 229)
    else -> Color.rgb(255, 232, 142)
}

private fun memoBitmap(text: String, hasPhoto: Boolean = false, design: String = "yellow", photo: Bitmap? = null, font: String = "default"): Bitmap {
    if (design == "strip") {
        val strip = Bitmap.createBitmap(128, 384, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (photo != null) {
            canvas.drawBitmap(photo, null, RectF(0f, 0f, 128f, 384f), paint)
        } else {
            paint.color = memoColor(design)
            canvas.drawRoundRect(1f, 1f, 127f, 383f, 6f, 6f, paint)
            paint.color = Color.rgb(230, 219, 211)
            repeat(4) { index ->
                val y = 12f + index * 89f
                canvas.drawRoundRect(9f, y, 119f, y + 81f, 3f, 3f, paint)
            }
        }
        return strip
    }
    val bitmap = Bitmap.createBitmap(MEMO_PIXELS, MEMO_PIXELS, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    paint.color = memoColor(design)
    if (design == "pink") {
        val tongue = Path().apply {
            moveTo(16f, 52f)
            quadTo(16f, 12f, 56f, 12f)
            lineTo(328f, 12f)
            quadTo(368f, 12f, 368f, 52f)
            lineTo(368f, 228f)
            cubicTo(368f, 315f, 306f, 376f, 192f, 376f)
            cubicTo(78f, 376f, 16f, 315f, 16f, 228f)
            close()
        }
        canvas.drawPath(tongue, paint)
        paint.color = Color.rgb(224, 104, 146)
        paint.strokeWidth = 8f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(192f, 329f, 192f, 351f, paint)
    } else {
        when (design) {
            "glass" -> {
                paint.shader = android.graphics.LinearGradient(
                    8f, 8f, 376f, 376f,
                    intArrayOf(Color.argb(126, 255, 255, 255), Color.argb(91, 177, 206, 253)),
                    null, android.graphics.Shader.TileMode.CLAMP,
                )
                canvas.drawRoundRect(8f, 8f, 376f, 376f, 40f, 40f, paint)
                paint.shader = null
                paint.color = Color.argb(224, 255, 255, 255)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4f
                canvas.drawRoundRect(10f, 10f, 374f, 374f, 38f, 38f, paint)
                paint.style = Paint.Style.FILL
            }
            "mint" -> {
                val leaf = Path().apply {
                    moveTo(102f, 14f)
                    lineTo(334f, 14f)
                    quadTo(372f, 14f, 372f, 52f)
                    lineTo(372f, 240f)
                    cubicTo(372f, 327f, 323f, 372f, 239f, 372f)
                    lineTo(91f, 372f)
                    quadTo(12f, 372f, 12f, 294f)
                    lineTo(12f, 119f)
                    quadTo(12f, 14f, 102f, 14f)
                    close()
                }
                canvas.drawPath(leaf, paint)
                paint.color = Color.rgb(100, 172, 142)
                paint.strokeWidth = 4f
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(62f, 353f, 125f, 353f, paint)
                canvas.drawLine(94f, 353f, 112f, 343f, paint)
            }
            "blue" -> {
                val ticket = Path().apply {
                    fillType = Path.FillType.EVEN_ODD
                    addRoundRect(RectF(12f, 14f, 372f, 370f), 22f, 22f, Path.Direction.CW)
                    addCircle(12f, 192f, 24f, Path.Direction.CW)
                    addCircle(372f, 192f, 24f, Path.Direction.CW)
                }
                canvas.drawPath(ticket, paint)
                paint.color = Color.rgb(112, 155, 209)
                paint.strokeWidth = 3f
                for (x in 45..327 step 17) canvas.drawLine(x.toFloat(), 357f, x + 8f, 357f, paint)
            }
            "paper" -> {
                val page = Path().apply {
                    moveTo(14f, 14f)
                    lineTo(369f, 14f)
                    lineTo(369f, 315f)
                    lineTo(314f, 370f)
                    lineTo(14f, 370f)
                    close()
                }
                canvas.drawPath(page, paint)
                paint.color = Color.rgb(232, 216, 195)
                val fold = Path().apply {
                    moveTo(314f, 370f)
                    lineTo(314f, 315f)
                    lineTo(369f, 315f)
                    close()
                }
                canvas.drawPath(fold, paint)
                if (!hasPhoto) {
                    paint.color = Color.argb(38, 103, 78, 65)
                    paint.strokeWidth = 2f
                    for (y in 76 until 342 step 42) canvas.drawLine(35f, y.toFloat(), 348f, y.toFloat(), paint)
                }
            }
            else -> canvas.drawRoundRect(8f, 8f, 376f, 376f, 28f, 28f, paint)
        }
    }

    val ink = Color.rgb(54, 37, 38)
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (design == "glass") Color.WHITE else ink
        if (design == "glass") setShadowLayer(3f, 0f, 1f, Color.BLACK)
        textSize = if (hasPhoto) 28f else 35f
        typeface = memoTypeface(font)
    }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, 308)
        .setMaxLines(if (hasPhoto) 2 else if (design == "pink") 5 else 7)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(38f, 32f)
    layout.draw(canvas)
    canvas.restore()

    if (hasPhoto) {
        val frame = RectF(38f, 114f, 346f, when (design) { "pink" -> 293f; "paper" -> 311f; else -> 342f })
        paint.color = Color.argb(155, 255, 255, 255)
        canvas.drawRoundRect(frame, 14f, 14f, paint)
        if (photo != null) {
            val scale = minOf((frame.width() - 12f) / photo.width, (frame.height() - 12f) / photo.height)
            val w = photo.width * scale / 2f
            val h = photo.height * scale / 2f
            val image = RectF(frame.centerX() - w, frame.centerY() - h, frame.centerX() + w, frame.centerY() + h)
            canvas.drawBitmap(photo, null, image, paint.apply { alpha = 255 })
        } else {
            paint.color = ink
            paint.textSize = 26f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("사진 첨부", frame.centerX(), frame.centerY() + 9f, paint)
        }
    }
    return bitmap
}

private fun loadMemoPhoto(address: String, maxDimension: Int = 1600): Bitmap? {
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
            while (maxSize / inSampleSize.coerceAtLeast(1) > maxDimension) {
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
