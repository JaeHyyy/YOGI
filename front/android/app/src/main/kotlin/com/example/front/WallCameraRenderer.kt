package com.example.front

import android.graphics.Bitmap
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import com.google.ar.core.Anchor
import com.google.ar.core.Coordinates2d
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.GeospatialPose
import com.google.ar.core.HitResult
import com.google.ar.core.HostCloudAnchorFuture
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.StreetscapeGeometry
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sqrt

internal class WallCameraRenderer(
    private val rotation: () -> Int,
    private val memos: List<Pair<String, WallMemo>>,
    private val draft: Bitmap?,
    private val buildingMode: Boolean,
    private val draftGlass: Boolean,
    private val draftSizeCm: Int,
    private val mineOnly: Boolean,
    private val focused: Boolean,
    private val updateOverlay: (List<ProjectedMemo>) -> Unit,
    private val lookupGroundAltitude: (Double, Double, (Double?) -> Unit) -> Unit,
    private val updateTarget: (Boolean) -> Unit,
    private val updateSaveButton: (Boolean, String) -> Unit,
    private val updateScanPoints: (List<Pair<Float, Float>>) -> Unit,
    private val updateStatus: (String) -> Unit,
    private val onHosted: (String) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var session: Session? = null
    private val latestTap = AtomicReference<Pair<Float, Float>?>(null)
    private val hostRequested = AtomicBoolean(false)
    private val completed = ConcurrentLinkedQueue<() -> Unit>()
    private val resolved = mutableListOf<Pair<Anchor, WallMemo>>()
    private val terrainAnchors = mutableSetOf<Anchor>()
    private val approximateTerrainAnchors = mutableSetOf<Anchor>()
    private data class EstimatedBuilding(val coordinates: List<Double>, val memo: WallMemo)
    private val pendingEstimates = mutableListOf<EstimatedBuilding>()
    private var awaitingElevation = 0
    private val buildingAnchors = mutableSetOf<Anchor>()
    private var pending: Anchor? = null
    private var buildingId: String? = null
    private var buildingSaveEnabled = false
    private val pendingBuildings = memos.filter { (id, _) -> id.startsWith("geo1:") }.toMutableList()
    private val focusedBuilding = focused && memos.singleOrNull()?.first?.startsWith("geo1:") == true
    private var buildingResolveFailure: String? = null

    private var hosting = false
    private var hostFuture: HostCloudAnchorFuture? = null
    private var hostDeadline = 0L
    private var saved = false
    private var scanPoints = emptyList<FloatArray>()
    private var saveRequestedAt: Long? = null
    private var saveFeedbackUntil = 0L
    private var saveButton: Pair<Boolean, String>? = null
    private var resolveStarted = false
    private var resolvesRemaining = memos.size
    private var resolveStartedAt = 0L
    private val rendererCreatedAt = SystemClock.elapsedRealtime()
    private var authorizationFailed = false
    private var width = 0
    private var height = 0
    private var texture = 0
    private var program = 0
    private var textureBound = false
    private var positionAttribute = 0
    private var uvAttribute = 0
    private var sampler = 0
    private var blurUniform = 0
    private var panelAttribute = 0
    private val panel = bufferOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private val glassVertices = bufferOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    private val vertices = bufferOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val uv = bufferOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    private val sampleVertices = bufferOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
    @Volatile var zoom = 1f
    private var frameZoom = 1f
    private var glassBackdropEnabled = true
    @Volatile private var placementInProgress = false
    val canChangeLens: Boolean get() = !placementInProgress && latestTap.get() == null
    private val view = FloatArray(16)
    private val projection = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private var previousStatus: String? = null
    private var nextTargetCheck = 0L
    private var showTapErrorUntil = 0L
    private var placementScan: PlacementScan? = null
    private var nextQualityCheck = 0L
    private var quality: Session.FeatureMapQuality? = null

    private class PlacementScan(val origin: FloatArray, val ray: FloatArray, val deadline: Long) {
        var candidate: Pose? = null
        var consistentFrames = 0
        var nextSample = 0L
    }

    fun tap(x: Float, y: Float) { latestTap.set(x to y) }
    fun requestHost() { hostRequested.set(true) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val names = IntArray(1)
        glGenTextures(1, names, 0)
        texture = names[0]
        textureBound = false
        glassBackdropEnabled = true
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)

        program = glCreateProgram()
        val vertex = shader(GL_VERTEX_SHADER, """
            attribute vec2 position;
            attribute vec2 texCoord;
            attribute vec2 panelCoord;
            varying vec2 cameraUv;
            varying vec2 panelUv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                cameraUv = texCoord;
                panelUv = panelCoord;
            }
        """.trimIndent())
        val fragment = shader(GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES cameraTexture;
            varying vec2 cameraUv;
            varying vec2 panelUv;
            uniform int blurPanel;
            void main() {
                vec4 center = texture2D(cameraTexture, cameraUv);
                if (blurPanel == 0) { gl_FragColor = center; return; }
                vec2 border = max(abs(panelUv - 0.5) - 0.37, 0.0);
                if (length(border) > 0.10) discard;
                vec4 sum = center * 4.0;
                for (int i = -1; i <= 1; ++i) {
                    for (int j = -1; j <= 1; ++j) {
                        if (i != 0 || j != 0) {
                            vec2 sampleUv = clamp(cameraUv + vec2(float(i), float(j)) * .012, 0.0, 1.0);
                            sum += texture2D(cameraTexture, sampleUv);
                        }
                    }
                }
                gl_FragColor = mix(sum / 12.0, vec4(.10, .15, .25, 1.0), .34);
            }
        """.trimIndent())
        glAttachShader(program, vertex)
        glAttachShader(program, fragment)
        glLinkProgram(program)
        glDeleteShader(vertex)
        glDeleteShader(fragment)
        positionAttribute = glGetAttribLocation(program, "position")
        uvAttribute = glGetAttribLocation(program, "texCoord")
        sampler = glGetUniformLocation(program, "cameraTexture")
        blurUniform = glGetUniformLocation(program, "blurPanel")
        panelAttribute = glGetAttribLocation(program, "panelCoord")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
        glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        glClear(GL_COLOR_BUFFER_BIT)
        val active = session ?: return
        if (width == 0 || height == 0) return
        try {
            if (!textureBound) {
                active.setCameraTextureName(texture)
                textureBound = true
            }
            active.setDisplayGeometry(rotation(), width, height)
            val frame = active.update()
            frameZoom = zoom
            if (frame.timestamp != 0L) drawCamera(frame)
            while (true) (completed.poll() ?: break).invoke()

            val camera = frame.camera
            if (draft == null) resolveBuildings(active, camera.trackingState == TrackingState.TRACKING)
            if (camera.trackingState != TrackingState.TRACKING) {
                updateOverlay(emptyList())
                updateTarget(false)
                latestTap.set(null)
                updateScanPoints(emptyList())
                quality = null
                nextQualityCheck = 0L
                if (draft != null && !buildingMode && !hosting && !saved) {
                    if (pending == null) setSaveButton(false, "위치 찾는 중")
                    else updatePendingSave(SystemClock.elapsedRealtime())
                }
                if (handleSaveTimeout(SystemClock.elapsedRealtime())) return
                if (focusedBuilding) {
                    publishStatus(buildingResolveFailure ?: when (camera.trackingFailureReason) {
                        TrackingFailureReason.INSUFFICIENT_LIGHT -> "폰 위치 확인 중 · 주변이 너무 어두워요"
                        TrackingFailureReason.EXCESSIVE_MOTION -> "폰 위치 확인 중 · 폰을 조금 더 천천히 움직여주세요"
                        TrackingFailureReason.INSUFFICIENT_FEATURES -> "폰 위치 확인 중 · 가까운 창틀이나 벽 모서리를 잠깐 비춰주세요"
                        else -> "폰 위치 확인 중 · 저장된 건물 메모를 아직 표시할 수 없어요"
                    })
                } else if (!hosting && !saved && SystemClock.elapsedRealtime() >= saveFeedbackUntil) publishStatus(when (camera.trackingFailureReason) {
                    TrackingFailureReason.INSUFFICIENT_LIGHT -> "벽이 어두워요. 불을 켜거나 밝은 쪽을 비추세요"
                    TrackingFailureReason.EXCESSIVE_MOTION -> "폰을 너무 빨리 움직이고 있어요. 천천히 옆으로 움직이세요"
                    TrackingFailureReason.INSUFFICIENT_FEATURES -> "벽의 모서리, 무늬, 액자처럼 특징이 있는 곳을 비추세요"
                    else -> "카메라가 위치를 잡는 중이에요. 폰을 천천히 움직이세요"
                })
                return
            }
            if (draft == null && !focusedBuilding && resolveStarted && resolvesRemaining > 0 && resolved.isEmpty()) {
                publishStatus("메모를 붙인 벽을 천천히 비춰보세요")
            }

            camera.getViewMatrix(view, 0)
            camera.getProjectionMatrix(projection, 0, 0.05f, 1000f)
            for (column in 0..3) {
                projection[column * 4] *= frameZoom
                projection[column * 4 + 1] *= frameZoom
            }
            Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
            if (draft == null) {
                startResolves(active)
            } else if (buildingMode) {
                updateBuildingPlacement(active, frame)
            } else updatePlacement(active, frame)
            placementInProgress = pending != null || placementScan != null || hosting || saved
            val eye = camera.pose.translation
            val devicePose = if (terrainAnchors.isEmpty() && !focusedBuilding) null
                else active.earth?.takeIf { it.trackingState == TrackingState.TRACKING }?.cameraGeospatialPose
            val visible = resolved.mapNotNull { (anchor, memo) ->
                if (anchor in buildingAnchors && !isInBuildingRange(anchor, memo, eye)) return@mapNotNull null
                val provisional = anchor in terrainAnchors && !hasPreciseLocation(devicePose, memo)
                if (provisional && !canPreviewBuilding(devicePose, memo)) return@mapNotNull null
                project(anchor, memo.photoPreview ?: memo.preview, eye, memo, provisional)
            }.toMutableList()
            if (focusedBuilding) updateFocusedBuildingStatus(devicePose, eye, visible.singleOrNull())
            pending?.let { anchor -> draft?.let { project(anchor, it, eye) } }?.let(visible::add)
            if (frame.timestamp != 0L && glassBackdropEnabled) {
                try {
                    for (note in visible) {
                        if (!note.provisional && (note.memo?.design == "glass" || (note.memo == null && draftGlass))) {
                            drawGlassBackdrop(frame, note)
                        }
                    }
                } catch (error: Exception) {
                    glassBackdropEnabled = false
                    Log.w("YogiWallAR", "Glass backdrop disabled for this camera session", error)
                }
            }
            updateOverlay(visible.sortedByDescending { it.distance })
            updateScanPoints(scanPoints.mapNotNull(::screenPoint))
        } catch (error: Exception) {
            val message = "AR 카메라를 사용할 수 없어요 (" + error.javaClass.simpleName + ")"
            if (previousStatus != message) Log.e("YogiWallAR", "AR frame failed", error)
            publishStatus(message)
            updateOverlay(emptyList())
        }
    }

    private fun updatePlacement(active: Session, frame: Frame) {
        val now = SystemClock.elapsedRealtime()
        if (hosting || saved) {
            latestTap.set(null)
            hostRequested.set(false)
            handleSaveTimeout(now)
            return
        }
        if (handleSaveTimeout(now)) return
        if (pending == null && placementScan == null && now >= nextTargetCheck) {
            nextTargetCheck = now + 150
            val ready = hitWall(frame, width / 2f, height / 2f) != null
            updateTarget(ready)
            if (now >= showTapErrorUntil) {
                publishStatus(if (ready) "벽을 찾았어요. 원하는 자리를 탭하세요"
                    else "벽을 찾는 중이에요. 큰 벽은 모서리와 붙일 위치가 함께 보이게 비춰보세요")
            }
        }

        var initialHit: HitResult? = null
        latestTap.getAndSet(null)?.takeIf { saveRequestedAt == null }?.let { (x, y) ->
            val inverse = FloatArray(16)
            if (!Matrix.invertM(inverse, 0, viewProjection, 0)) return@let
            val clip = floatArrayOf(2f * x / width - 1f, 1f - 2f * y / height, -1f, 1f)
            val world = FloatArray(4)
            Matrix.multiplyMV(world, 0, inverse, 0, clip, 0)
            if (abs(world[3]) < 0.0001f) return@let
            val origin = frame.camera.pose.translation
            val direction = FloatArray(3) { i -> world[i] / world[3] - origin[i] }
            placementScan = PlacementScan(origin, direction, now + 4000)
            pending?.detach()
            pending = null
            setSaveButton(false, "위치 찾는 중")
            quality = null
            saveFeedbackUntil = 0L
            scanPoints = emptyList()
            hostRequested.set(false)
            initialHit = hitWall(frame, x, y)
            publishStatus("선택한 위치를 잡는 중이에요. 붙일 곳을 보면서 폰을 조금 옆으로 움직이세요")
        }
        placementScan?.let { scan ->
            if (now >= scan.deadline) {
                placementScan = null
                showTapErrorUntil = now + 2500
                publishStatus("선택한 자리의 벽을 찾지 못했어요. 문틀이나 모서리와 함께 비춘 뒤 다시 탭하세요")
            } else if (now >= scan.nextSample) {
                scan.nextSample = now + 95
                val hit = initialHit ?: selectWallHit(frame.hitTest(scan.origin, 0, scan.ray, 0))
                if (hit == null) {
                    scan.candidate = null
                    scan.consistentFrames = 0
                } else {
                    val previous = scan.candidate
                    val pose = hit.hitPose
                    scan.consistentFrames = if (previous != null && posesAgree(previous, pose)) {
                        scan.consistentFrames + 1
                    } else 1
                    if (scan.consistentFrames == 1) scan.candidate = pose
                    if (scan.consistentFrames >= 3) {
                        pending = hit.createAnchor()
                        placementScan = null
                        nextQualityCheck = 0L
                    }
                }
            }
        }
        val anchor = pending ?: return
        val wantsSave = updatePendingSave(now)
        if (anchor.trackingState != TrackingState.TRACKING) {
            quality = null
            nextQualityCheck = 0L
            scanPoints = emptyList()
            if (now >= saveFeedbackUntil) publishStatus("포스트잇이 있는 쪽을 다시 비춰주세요")
            return
        }
        // Keep mapping the neighboring wall while the phone pans across its features.
        val cameraPose = frame.camera.pose
        val direction = cameraPose.inverse().transformPoint(anchor.pose.translation)
        val nearSelectedWall = direction[2] < -0.10f && abs(direction[0]) <= -direction[2] * 3f
        if (!nearSelectedWall) {
            quality = null
            nextQualityCheck = 0L
            scanPoints = emptyList()
            if (now >= saveFeedbackUntil) publishStatus("포스트잇이 있는 벽 쪽을 다시 비춰주세요")
            return
        }
        if (now >= nextQualityCheck) {
            nextQualityCheck = now + 250L
            val sampled = runCatching { active.estimateFeatureMapQualityForHosting(cameraPose) }.getOrNull()
            if (sampled != quality) Log.d("YogiWallAR", "Wall feature map quality: " + sampled?.name)
            quality = sampled
            scanPoints = runCatching { collectWallPoints(frame, anchor.pose) }.getOrDefault(emptyList())
        }
        val ready = quality == Session.FeatureMapQuality.GOOD || quality == Session.FeatureMapQuality.SUFFICIENT
        val scanWaitElapsed = saveRequestedAt?.let { now - it >= 1800L } == true
        if (!wantsSave || (!ready && !scanWaitElapsed)) {
            if (now >= saveFeedbackUntil) publishStatus(if (wantsSave) {
                "벽을 스캔하고 있어요"
            } else {
                "여기에 붙이기를 누르면 벽 위치를 저장해요"
            })
            return
        }

        Log.i("YogiWallAR", "Starting wall host, quality=" + (quality?.name ?: "UNKNOWN"))
        scanPoints = emptyList()
        saveRequestedAt = null
        hosting = true
        hostDeadline = now + 20000L
        setSaveButton(false, "위치 저장 중")
        publishStatus("벽 위치를 저장하는 중이에요. 잠시만 기다려주세요")
        try {
            hostFuture = active.hostCloudAnchorAsync(anchor, 365) { id, state ->
                completed.add {
                    hosting = false
                    hostFuture = null
                    Log.i("YogiWallAR", "Cloud anchor hosting result: " + state.name)
                    when {
                        state == Anchor.CloudAnchorState.SUCCESS && !id.isNullOrEmpty() -> {
                            saved = true
                            onHosted(id)
                        }
                        state == Anchor.CloudAnchorState.ERROR_HOSTING_DATASET_PROCESSING_FAILED ->
                            allowSaveRetry("Google AR이 벽 위치를 저장하지 못했어요. 문틀 쪽에서 다시 시도해주세요")
                        state == Anchor.CloudAnchorState.ERROR_NOT_AUTHORIZED ->
                            allowSaveRetry("Google AR 서버가 저장 권한을 거부했어요")
                        state == Anchor.CloudAnchorState.ERROR_HOSTING_SERVICE_UNAVAILABLE ->
                            allowSaveRetry("공유 서버에 연결하지 못했어요. 네트워크를 확인하고 다시 눌러주세요")
                        else -> allowSaveRetry("위치를 저장하지 못했어요. 다시 눌러주세요 (" + state.name + ")")
                    }
                }
            }
        } catch (error: Exception) {
            hosting = false
            Log.w("YogiWallAR", "Could not start cloud anchor hosting: " + error.javaClass.simpleName)
            allowSaveRetry("위치를 저장하지 못했어요. 다시 눌러주세요")
        }
    }

    private fun updatePendingSave(now: Long): Boolean {
        if (hostRequested.getAndSet(false) && saveRequestedAt == null && pending != null) {
            saveRequestedAt = now
            saveFeedbackUntil = 0L
        }
        val started = saveRequestedAt
        if (started == null) {
            setSaveButton(true, if (now < saveFeedbackUntil) "다시 시도" else "여기에 붙이기")
            return false
        }
        if (now - started >= 7000L) {
            allowSaveRetry("벽 위치 추적이 끊겼어요. 포스트잇이 있는 쪽을 다시 비춰주세요")
            setSaveButton(true, "다시 시도")
            return false
        }
        setSaveButton(false, "벽 스캔 중")
        return true
    }

    private fun handleSaveTimeout(now: Long): Boolean {
        if (hosting && now >= hostDeadline && hostFuture?.cancel() == true) {
            hostFuture = null
            hosting = false
            allowSaveRetry("위치 저장이 지연됐어요. 네트워크를 확인하고 다시 눌러주세요")
            return true
        }
        return false
    }

    private fun allowSaveRetry(message: String) {
        saveRequestedAt = null
        scanPoints = emptyList()
        saveFeedbackUntil = SystemClock.elapsedRealtime() + 4000L
        publishStatus(message)
    }

    private fun setSaveButton(enabled: Boolean, label: String) {
        val state = enabled to label
        if (saveButton == state) return
        saveButton = state
        updateSaveButton(enabled, label)
    }

    private fun collectWallPoints(frame: Frame, wall: Pose): List<FloatArray> {
        val points = frame.acquirePointCloud()
        try {
            val values = points.points
            val normal = wall.yAxis
            val result = mutableListOf<FloatArray>()
            var i = 0
            while (i + 3 < values.limit() && result.size < 80) {
                val x = values.get(i) - wall.tx()
                val y = values.get(i + 1) - wall.ty()
                val z = values.get(i + 2) - wall.tz()
                if (values.get(i + 3) >= 0.55f && x * x + y * y + z * z < 0.85f &&
                    abs(normal[0] * x + normal[1] * y + normal[2] * z) < 0.12f
                ) result.add(floatArrayOf(values.get(i), values.get(i + 1), values.get(i + 2)))
                i += 4
            }
            return result
        } finally {
            points.release()
        }
    }

    private fun screenPoint(world: FloatArray): Pair<Float, Float>? {
        val clip = FloatArray(4)
        Matrix.multiplyMV(clip, 0, viewProjection, 0, floatArrayOf(world[0], world[1], world[2], 1f), 0)
        if (clip[3] < 0.05f) return null
        val x = clip[0] / clip[3]
        val y = clip[1] / clip[3]
        if (abs(x) > 1f || abs(y) > 1f) return null
        return (x + 1f) * width / 2f to (1f - y) * height / 2f
    }

    private fun posesAgree(first: Pose, second: Pose): Boolean {
        val a = first.translation
        val b = second.translation
        val n = first.yAxis
        val m = second.yAxis
        val distanceSquared = a.indices.sumOf { i ->
            val delta = (a[i] - b[i]).toDouble()
            delta * delta
        }
        return distanceSquared <= 0.045 * 0.045 &&
            n[0] * m[0] + n[1] * m[1] + n[2] * m[2] >= 0.94f
    }

    private fun hitWall(frame: Frame, x: Float, y: Float): HitResult? =
        selectWallHit(hitAtScreenPoint(frame, x, y))

    private fun hitAtScreenPoint(frame: Frame, x: Float, y: Float): List<HitResult> {
        val centerX = width / 2f
        val centerY = height / 2f
        return frame.hitTest(centerX + (x - centerX) / frameZoom, centerY + (y - centerY) / frameZoom)
    }

    private fun selectWallHit(hits: List<HitResult>): HitResult? {
        val wall = hits.firstOrNull { hit ->
            val plane = hit.trackable as? Plane
            plane?.type == Plane.Type.VERTICAL && plane.isPoseInPolygon(hit.hitPose)
        }
        val depth = hits.firstOrNull { hit ->
            hit.trackable is DepthPoint && abs(hit.hitPose.yAxis[1]) <= 0.35f
        }
        if (depth != null && (wall == null || depth.distance + 0.10f < wall.distance)) return depth
        return wall ?: hits.firstOrNull { hit ->
            val point = hit.trackable as? Point
            point?.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL &&
                abs(hit.hitPose.yAxis[1]) <= 0.35f
        }
    }

    private fun updateBuildingPlacement(active: Session, frame: Frame) {
        if (saved) return
        val earth = active.earth
        if (earth == null || earth.earthState != com.google.ar.core.Earth.EarthState.ENABLED) {
            buildingResolveFailure = "건물 위치를 사용할 수 없어요. 정확한 위치 권한과 Google AR 연결을 확인해주세요"
            updateTarget(false)
            publishStatus("이 기기에서 건물 위치를 사용할 수 없어요. 가까운 벽 모드를 사용해주세요")
            return
        }
        if (earth.trackingState != TrackingState.TRACKING ||
            earth.cameraGeospatialPose.horizontalAccuracy > 8.0 ||
            earth.cameraGeospatialPose.orientationYawAccuracy > 10.0) {
            latestTap.set(null)
            updateTarget(false)
            if (buildingSaveEnabled) {
                buildingSaveEnabled = false
                updateSaveButton(false, "여기에 붙이기")
            }
            publishStatus("건물 위치를 찾는 중이에요. 야외에서 건물과 주변 거리를 비춰주세요")
            return
        }
        fun buildingHit(x: Float, y: Float): HitResult? = hitAtScreenPoint(frame, x, y).firstOrNull {
            val geometry = it.trackable as? StreetscapeGeometry
            geometry?.type == StreetscapeGeometry.Type.BUILDING &&
                geometry.trackingState == TrackingState.TRACKING && abs(it.hitPose.yAxis[1]) < 0.5f
        }
        val now = SystemClock.elapsedRealtime()
        latestTap.getAndSet(null)?.let { (x, y) ->
            val hit = buildingHit(x, y)
            if (hit == null) {
                showTapErrorUntil = now + 2500
                publishStatus("여기서는 외벽 정보를 찾지 못했어요. 야외에서 인식되는 외벽을 탭해주세요")
            } else {
                val anchor = hit.trackable.createAnchor(hit.hitPose)
                val location = earth.getGeospatialPose(hit.hitPose)
                pending?.detach()
                pending = anchor
                buildingId = (listOf("geo1", location.latitude, location.longitude, location.altitude) +
                    location.eastUpSouthQuaternion.toList()).joinToString(":")
            }
        }
        val id = buildingId
        val readyToSave = id != null && pending?.trackingState == TrackingState.TRACKING
        if (buildingSaveEnabled != readyToSave) {
            buildingSaveEnabled = readyToSave
            updateSaveButton(readyToSave, "여기에 붙이기")
        }
        if (now >= nextTargetCheck) {
            nextTargetCheck = now + 350L
            val target = buildingHit(width / 2f, height / 2f) != null
            updateTarget(target)
            if (now >= showTapErrorUntil) publishStatus(when {
                readyToSave -> "외벽 위치를 잡았어요. 여기에 붙이기를 눌러주세요"
                target -> "건물 외벽을 찾았어요. 붙일 자리를 탭하세요"
                active.getAllTrackables(StreetscapeGeometry::class.java).none {
                    it.type == StreetscapeGeometry.Type.BUILDING && it.trackingState == TrackingState.TRACKING
                } -> "주변 외벽 데이터를 찾지 못했어요. 작성 화면에서 지도로 위치를 지정할 수 있어요"
                else -> "건물을 찾았어요. 외벽을 화면 가운데에 맞춰주세요"
            })
        }
        if (hostRequested.getAndSet(false) && readyToSave && id != null) {
            saved = true
            onHosted(id)
        }
    }

    private fun resolveBuildings(active: Session, cameraTracking: Boolean) {
        if (pendingBuildings.isEmpty() && pendingEstimates.isEmpty()) return
        val earth = active.earth
        if (earth == null && !cameraTracking) return
        if (earth == null || earth.earthState != com.google.ar.core.Earth.EarthState.ENABLED) {
            repeat(pendingBuildings.size + pendingEstimates.size) { finishResolve() }
            pendingBuildings.clear()
            pendingEstimates.clear()
            return
        }
        if (earth.trackingState != TrackingState.TRACKING) return
        for ((coordinates, memo) in pendingEstimates) {
            try {
                val anchor = earth.createAnchor(
                    coordinates[0], coordinates[1], coordinates[2],
                    coordinates[3].toFloat(), coordinates[4].toFloat(),
                    coordinates[5].toFloat(), coordinates[6].toFloat(),
                )
                terrainAnchors.add(anchor)
                approximateTerrainAnchors.add(anchor)
                buildingAnchors.add(anchor)
                resolved.add(anchor to memo)
            } catch (error: Exception) {
                Log.w("YogiWallAR", "Could not create estimated building anchor", error)
                buildingResolveFailure = "추정 높이를 찾았지만 메모 위치를 잡지 못했어요"
            }
            finishResolve()
        }
        pendingEstimates.clear()
        val devicePose = earth.cameraGeospatialPose
        val iterator = pendingBuildings.iterator()
        while (iterator.hasNext()) {
            val (id, memo) = iterator.next()
            val parts = id.split(':')
            val terrain = parts.size == 9 && parts.last() == "terrain"
            if (!terrain && (devicePose.horizontalAccuracy > 8.0 || devicePose.orientationYawAccuracy > 10.0)) continue
            iterator.remove()
            val numbers = parts.drop(1).take(7).mapNotNull(String::toDoubleOrNull)
            if ((!terrain && parts.size != 8) || numbers.size != 7 || !numbers.all(Double::isFinite)) {
                finishResolve()
                continue
            }
            try {
                val x = numbers[3].toFloat()
                val y = numbers[4].toFloat()
                val z = numbers[5].toFloat()
                val w = numbers[6].toFloat()
                if (terrain) {
                    earth.resolveAnchorOnTerrainAsync(numbers[0], numbers[1], numbers[2], x, y, z, w) { anchor, state ->
                        completed.add {
                            Log.d("YogiWallAR", "Terrain anchor resolve: ${state.name}")
                            if (state == Anchor.TerrainAnchorState.ERROR_UNSUPPORTED_LOCATION) {
                                resolveEstimatedBuilding(numbers, memo)
                                return@add
                            }
                            if (state == Anchor.TerrainAnchorState.SUCCESS && anchor != null) {
                                terrainAnchors.add(anchor)
                                buildingAnchors.add(anchor)
                                resolved.add(anchor to memo)
                            }
                            if (state == Anchor.TerrainAnchorState.ERROR_NOT_AUTHORIZED) authorizationFailed = true
                            if (state != Anchor.TerrainAnchorState.SUCCESS) {
                                buildingResolveFailure = if (authorizationFailed) "Google AR이 지도 메모 조회 권한을 거부했어요"
                                    else "Google에서 지도 메모의 높이를 불러오지 못했어요 (${state.name})"
                            }
                            finishResolve()
                        }
                    }
                } else {
                    val anchor = earth.createAnchor(numbers[0], numbers[1], numbers[2], x, y, z, w)
                    buildingAnchors.add(anchor)
                    resolved.add(anchor to memo)
                    finishResolve()
                }
            } catch (error: Exception) {
                Log.w("YogiWallAR", "Could not resolve building anchor: " + error.javaClass.simpleName)
                finishResolve()
            }
        }
    }

    private fun resolveEstimatedBuilding(relativeCoordinates: List<Double>, memo: WallMemo) {
        awaitingElevation++
        lookupGroundAltitude(relativeCoordinates[0], relativeCoordinates[1]) { altitude ->
            completed.add {
                awaitingElevation--
                if (altitude != null) {
                    val coordinates = relativeCoordinates.toMutableList()
                    coordinates[2] += altitude
                    pendingEstimates.add(EstimatedBuilding(coordinates, memo))
                } else {
                    buildingResolveFailure = "이 지도 위치의 지면 높이를 확인할 수 없어요"
                    finishResolve()
                }
            }
        }
    }

    private fun hasPreciseLocation(pose: GeospatialPose?, memo: WallMemo): Boolean {
        if (pose == null) return false
        val large = buildingWidthMeters(memo) >= 20f
        return pose.horizontalAccuracy <= (if (large) 12.0 else 8.0) &&
            pose.orientationYawAccuracy <= (if (large) 15.0 else 10.0)
    }

    private fun canPreviewBuilding(pose: GeospatialPose?, memo: WallMemo): Boolean =
        pose != null && buildingWidthMeters(memo) >= 20f &&
            pose.horizontalAccuracy <= 50.0 && pose.orientationYawAccuracy <= 45.0

    private fun buildingWidthMeters(memo: WallMemo): Float =
        memo.sizeCm / if (memo.design == "strip") 300f else 100f

    private fun buildingRangeMeters(memo: WallMemo): Float {
        val widthMeters = buildingWidthMeters(memo)
        return when {
            widthMeters <= 1f -> 30f
            widthMeters <= 5f -> 30f + (widthMeters - 1f) * 17.5f
            widthMeters <= 20f -> 100f + (widthMeters - 5f) * (200f / 15f)
            else -> (300f + (widthMeters - 20f) * 5f).coerceAtMost(500f)
        }
    }

    private fun buildingDistanceSquared(pose: Pose, eye: FloatArray): Float {
        val x = pose.tx() - eye[0]
        val z = pose.tz() - eye[2]
        return x * x + z * z
    }

    private fun isInBuildingRange(anchor: Anchor, memo: WallMemo, eye: FloatArray): Boolean {
        if (anchor.trackingState != TrackingState.TRACKING) return false
        val range = buildingRangeMeters(memo)
        return buildingDistanceSquared(anchor.pose, eye) <= range * range
    }

    private fun startResolves(active: Session) {
        if (resolveStarted) return
        resolveStarted = true
        if (memos.isEmpty()) {
            publishStatus(if (mineOnly) "근처에 내가 붙인 메모가 없어요" else "근처에 벽에 붙인 메모가 없어요")
            return
        }
        resolveStartedAt = SystemClock.elapsedRealtime()
        Log.d("YogiWallAR", "Camera tracking ready in ${resolveStartedAt - rendererCreatedAt}ms, ${memos.size} memos")
        if (resolved.isEmpty()) publishStatus("메모를 붙인 벽을 천천히 비춰보세요")
        for ((id, memo) in memos) {
            if (id.startsWith("geo1:")) continue
            try {
                active.resolveCloudAnchorAsync(id) { anchor, state ->
                    completed.add {
                        Log.d("YogiWallAR", "Cloud anchor resolve: ${state.name} after ${SystemClock.elapsedRealtime() - resolveStartedAt}ms")
                        if (state == Anchor.CloudAnchorState.SUCCESS && anchor != null) {
                            resolved.add(anchor to memo)
                        }
                        if (state == Anchor.CloudAnchorState.ERROR_NOT_AUTHORIZED) authorizationFailed = true
                        finishResolve()
                    }
                }
            } catch (_: Exception) {
                finishResolve()
            }
        }
    }

    private fun finishResolve() {
        resolvesRemaining--
        if (focusedBuilding) return
        if (resolved.isNotEmpty()) publishStatus(
            if (focused) "위치를 찾았어요. 붙인 벽을 화면 가운데에 맞춰주세요"
            else if (approximateTerrainAnchors.isNotEmpty()) "일부 메모는 추정 높이로 표시돼요 · Mapzen / USGS"
            else "벽의 포스트잇을 탭하면 글과 사진을 볼 수 있어요",
        )
        else if (resolvesRemaining == 0) publishStatus(
            if (authorizationFailed) "공유 AR을 쓰려면 Google Cloud에서 YOGI 앱을 등록해야 해요"
            else buildingResolveFailure ?: "메모 위치를 찾지 못했어요. 벽을 비춘 뒤 화면을 다시 열어주세요",
        )
    }

    private fun updateFocusedBuildingStatus(devicePose: GeospatialPose?, eye: FloatArray, projected: ProjectedMemo?) {
        buildingResolveFailure?.let { publishStatus(it); return }
        val result = resolved.singleOrNull()
        if (result == null) {
            publishStatus(when {
                devicePose == null -> "내 위치와 방향을 잡는 중이에요"
                resolvesRemaining == 0 -> "저장한 건물 위치를 불러오지 못했어요"
                awaitingElevation > 0 -> "이 좌표의 지면 높이를 공개 지형 데이터에서 찾고 있어요"
                else -> "저장한 건물 위치를 불러오는 중이에요"
            })
            return
        }
        val (anchor, memo) = result
        val waitingForLocation = anchor in terrainAnchors && !hasPreciseLocation(devicePose, memo)
        if (anchor.trackingState != TrackingState.TRACKING) {
            publishStatus("건물 위치를 찾았어요. 카메라가 그 위치를 추적하는 중이에요")
            return
        }
        val distance = sqrt(buildingDistanceSquared(anchor.pose, eye)).toInt()
        val range = buildingRangeMeters(memo).toInt()
        if (!isInBuildingRange(anchor, memo, eye)) {
            publishStatus("메모 표시 거리 밖이에요. 현재 약 ${distance}m · 최대 ${range}m")
            return
        }
        if (!waitingForLocation && !isFacingViewer(anchor.pose, eye)) {
            publishStatus("메모 뒷면 쪽에 있어요. 지도에서 고른 보는 자리 쪽으로 이동해주세요")
            return
        }
        val c = projected?.corners
        val inView = c != null && (0..3).minOf { c[it * 2] } <= width && (0..3).maxOf { c[it * 2] } >= 0f &&
            (0..3).minOf { c[it * 2 + 1] } <= height && (0..3).maxOf { c[it * 2 + 1] } >= 0f
        publishStatus(when {
            inView && projected?.provisional == true -> if (anchor in approximateTerrainAnchors)
                "미리보기 · 위치 맞추는 중 · 추정 높이 Mapzen / USGS"
            else "미리보기 · 위치 맞추는 중"
            waitingForLocation && devicePose != null ->
                "위치 맞추는 중 · 폰 위치 오차 약 ${devicePose.horizontalAccuracy.toInt()}m · 방향 오차 약 ${devicePose.orientationYawAccuracy.toInt()}°"
            waitingForLocation -> "건물 좌표는 찾았어요. 폰 위치와 방향을 잡는 중이에요"
            !inView -> "메모 위치를 찾았지만 화면 밖이에요. 건물 전체를 비춰주세요 (약 ${distance}m)"
            anchor in approximateTerrainAnchors -> "추정 높이로 표시 중 · Mapzen / USGS. 메모를 눌러 열어보세요"
            else -> "메모를 찾았어요. 눌러서 열어보세요"
        })
    }

    private fun isFacingViewer(pose: Pose, eye: FloatArray): Boolean {
        val normal = pose.yAxis
        return normal[0] * (eye[0] - pose.tx()) + normal[1] * (eye[1] - pose.ty()) +
            normal[2] * (eye[2] - pose.tz()) > 0f
    }

    private fun project(
        anchor: Anchor, bitmap: Bitmap, eye: FloatArray, memo: WallMemo? = null, provisional: Boolean = false,
    ): ProjectedMemo? {
        if (anchor.trackingState != TrackingState.TRACKING) return null
        val pose: Pose = anchor.pose
        val n = pose.yAxis
        val deltaX = eye[0] - pose.tx()
        val deltaY = eye[1] - pose.ty()
        val deltaZ = eye[2] - pose.tz()
        if (!isFacingViewer(pose, eye)) return null

        val rightLength = sqrt(n[0] * n[0] + n[2] * n[2])
        if (rightLength < 0.1f) return null
        val rx = n[2] / rightLength
        val rz = -n[0] / rightLength
        val ux = n[1] * rz
        val uy = n[2] * rx - n[0] * rz
        val uz = -n[1] * rx
        val clip = FloatArray(4)
        val corners = FloatArray(8)
        val half = (memo?.sizeCm ?: draftSizeCm) / 200f
        val halfWidth = half * bitmap.width / bitmap.height
        val offsets = floatArrayOf(-halfWidth, half, halfWidth, half, halfWidth, -half, -halfWidth, -half)
        val world = floatArrayOf(0f, 0f, 0f, 1f)
        for (i in 0..3) {
            val side = offsets[i * 2]
            val up = offsets[i * 2 + 1]
            world[0] = pose.tx() + rx * side + ux * up
            world[1] = pose.ty() + uy * up
            world[2] = pose.tz() + rz * side + uz * up
            Matrix.multiplyMV(clip, 0, viewProjection, 0, world, 0)
            if (clip[3] < 0.05f) return null
            corners[i * 2] = (clip[0] / clip[3] + 1f) * width / 2f
            corners[i * 2 + 1] = (1f - clip[1] / clip[3]) * height / 2f
        }
        return ProjectedMemo(bitmap, corners, deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ, memo, provisional)
    }

    private fun publishStatus(message: String) {
        if (previousStatus == message) return
        previousStatus = message
        Log.d("YogiWallAr", message)
        updateStatus(message)
    }

    private fun drawCamera(frame: Frame) = drawCameraQuad(frame, vertices, false)

    private fun drawGlassBackdrop(frame: Frame, note: ProjectedMemo) {
        val c = note.corners
        if (c.any { !it.isFinite() }) return
        val w = (0..3).maxOf { c[it * 2] } - (0..3).minOf { c[it * 2] }
        val h = (0..3).maxOf { c[it * 2 + 1] } - (0..3).minOf { c[it * 2 + 1] }
        if (w < 36f || h < 36f) return
        glassVertices.position(0)
        for (i in intArrayOf(0, 1, 3, 2)) {
            glassVertices.put(2f * c[i * 2] / width - 1f)
            glassVertices.put(1f - 2f * c[i * 2 + 1] / height)
        }
        drawCameraQuad(frame, glassVertices, true)
    }

    private fun drawCameraQuad(frame: Frame, positions: java.nio.FloatBuffer, blur: Boolean) {
        positions.position(0)
        sampleVertices.position(0)
        for (i in 0 until 8) sampleVertices.put(positions.get(i) / frameZoom)
        sampleVertices.position(0)
        uv.position(0)
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, sampleVertices,
            Coordinates2d.TEXTURE_NORMALIZED, uv,
        )
        positions.position(0)
        uv.position(0)
        panel.position(0)
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
        glUniform1i(sampler, 0)
        glUniform1i(blurUniform, if (blur) 1 else 0)
        glEnableVertexAttribArray(positionAttribute)
        glEnableVertexAttribArray(uvAttribute)
        glEnableVertexAttribArray(panelAttribute)
        glVertexAttribPointer(positionAttribute, 2, GL_FLOAT, false, 0, positions)
        glVertexAttribPointer(uvAttribute, 2, GL_FLOAT, false, 0, uv)
        glVertexAttribPointer(panelAttribute, 2, GL_FLOAT, false, 0, panel)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(positionAttribute)
        glDisableVertexAttribArray(uvAttribute)
        glDisableVertexAttribArray(panelAttribute)
    }

    private fun shader(type: Int, code: String): Int = glCreateShader(type).also {
        glShaderSource(it, code)
        glCompileShader(it)
    }
}

private fun bufferOf(vararg values: Float) =
    ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(values); position(0) }
