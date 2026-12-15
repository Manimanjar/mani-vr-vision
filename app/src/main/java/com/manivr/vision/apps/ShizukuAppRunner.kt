package com.manivr.vision.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import com.manivr.vision.IShellService
import com.manivr.vision.engine.SpatialPanel
import com.manivr.vision.engine.SpatialRenderer
import com.manivr.vision.engine.SpatialSnapper
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

data class LaunchableAppInfo(
    val label: String,
    val packageName: String,
    val activityName: String,
    val icon: Drawable
)

class ShizukuAppRunner(
    private val context: Context,
    private val renderer: SpatialRenderer
) {
    private val displayManager =
        context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val shellExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ShizukuShell-Thread")
    }

    val appPanel = SpatialPanel(
        id = PANEL_ID,
        yawDeg = 36f,
        pitchDeg = 0f,
        distanceM = 2.45f,
        widthM = 2.15f,
        heightM = 1.21f,
        curvatureDeg = 20f,
        visible = false
    )

    private var virtualDisplay: VirtualDisplay? = null
    private var attachedSurface: Surface? = null
    private var shellService: IShellService? = null
    private var isBound: Boolean = false

    private var dragStartX = -1
    private var dragStartY = -1
    private var shownDrmNotice = false

    var onStatusChanged: ((String) -> Unit)? = null
    var onDrmNotice: ((String) -> Unit)? = null

    private val serviceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShellUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(false)
        .version(1)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IShellService.Stub.asInterface(service)
            isBound = shellService != null
            notifyStatus(if (isBound) "Shizuku: Connected" else "Shizuku: Bind failed")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            isBound = false
            notifyStatus("Shizuku: Disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        checkAndBind()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        isBound = false
        notifyStatus("Shizuku: Not Running")
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQ_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    bindServiceIfReady()
                } else {
                    notifyStatus("Shizuku: Permission denied")
                }
            }
        }

    init {
        renderer.addSecondaryPanel(appPanel)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
    }

    fun isConnected(): Boolean = shellService != null && Shizuku.pingBinder()

    fun getStatusText(): String {
        if (!Shizuku.pingBinder()) return "Not Running (Enable Wireless Debugging + Shizuku)"
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return "Running (Permission Needed)"
        }
        return if (isConnected()) "Connected (UID 2000 Ready)" else "Connecting..."
    }

    fun checkAndBind() {
        if (!Shizuku.pingBinder()) {
            notifyStatus("Not Running (Enable Wireless Debugging + Shizuku)")
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_REQ_CODE)
            return
        }
        bindServiceIfReady()
    }

    private fun bindServiceIfReady() {
        if (!isBound && Shizuku.pingBinder()) {
            try {
                Shizuku.bindUserService(serviceArgs, serviceConnection)
            } catch (_: Exception) {
                notifyStatus("Shizuku: Bind failed")
            }
        }
    }

    fun attachVirtualDisplayIfReady(): Int? {
        val surface = appPanel.surface ?: return null
        if (attachedSurface === surface && virtualDisplay != null) {
            return virtualDisplay?.display?.displayId
        }
        virtualDisplay?.release()
        appPanel.surfaceTexture?.setDefaultBufferSize(VIRTUAL_W, VIRTUAL_H)
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        val vd = displayManager.createVirtualDisplay(
            "ManiVR_AppDisplay",
            VIRTUAL_W,
            VIRTUAL_H,
            VIRTUAL_DPI,
            surface,
            flags
        )
        virtualDisplay = vd
        attachedSurface = surface
        return vd.display.displayId
    }

    fun queryLaunchableApps(): List<LaunchableAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = pm.queryIntentActivities(intent, 0)
        return resolveInfos
            .filter { it.activityInfo.packageName != context.packageName }
            .map { ri ->
                LaunchableAppInfo(
                    label = ri.loadLabel(pm).toString(),
                    packageName = ri.activityInfo.packageName,
                    activityName = ri.activityInfo.name,
                    icon = ri.loadIcon(pm)
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    fun launchApp(app: LaunchableAppInfo, sideBySide: Boolean = true) {
        if (!isConnected()) {
            checkAndBind()
            return
        }
        val displayId = attachVirtualDisplayIfReady() ?: return
        appPanel.visible = true
        if (sideBySide) {
            renderer.getPrimaryPanel()?.let {
                SpatialSnapper.snapSecondaryPanel(it, appPanel, SpatialSnapper.SnapSide.RIGHT, gapDeg = 4f)
            }
        } else {
            appPanel.yawDeg = 0f
            appPanel.pitchDeg = 0f
        }

        if (!shownDrmNotice && DRM_PACKAGES.contains(app.packageName)) {
            shownDrmNotice = true
            onDrmNotice?.invoke(
                "${app.label} uses DRM (FLAG_SECURE). If the window turns black, open it in Spatial Browser instead."
            )
        }

        val component = "${app.packageName}/${app.activityName}"
        shellExecutor.execute {
            shellService?.exec("am start --display $displayId -n $component")
        }
    }

    fun handlePanelTouchUV(u: Float, v: Float, action: Int) {
        val displayId = virtualDisplay?.display?.displayId ?: return
        val service = shellService ?: return
        val px = (u.coerceIn(0f, 1f) * VIRTUAL_W).toInt()
        val py = ((1f - v.coerceIn(0f, 1f)) * VIRTUAL_H).toInt()

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = px
                dragStartY = py
            }
            MotionEvent.ACTION_UP -> {
                val sx = dragStartX
                val sy = dragStartY
                dragStartX = -1
                dragStartY = -1
                if (sx < 0 || sy < 0) return
                val distSq = (px - sx) * (px - sx) + (py - sy) * (py - sy)
                shellExecutor.execute {
                    if (distSq < 400) {
                        service.exec("input -d $displayId tap $px $py")
                    } else {
                        service.exec("input -d $displayId swipe $sx $sy $px $py 150")
                    }
                }
            }
        }
    }

    fun sendBackKey() {
        val displayId = virtualDisplay?.display?.displayId ?: return
        val service = shellService ?: return
        shellExecutor.execute {
            service.exec("input -d $displayId keyevent 4")
        }
    }

    private fun notifyStatus(msg: String) {
        mainHandler.post { onStatusChanged?.invoke(msg) }
    }

    fun release() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        if (isBound) {
            try {
                Shizuku.unbindUserService(serviceArgs, serviceConnection, true)
            } catch (_: Exception) {
            }
            isBound = false
        }
        virtualDisplay?.release()
        virtualDisplay = null
        attachedSurface = null
        shellExecutor.shutdown()
    }

    companion object {
        const val PANEL_ID = "android_app_panel"
        private const val SHIZUKU_REQ_CODE = 4201
        private const val VIRTUAL_W = 1280
        private const val VIRTUAL_H = 720
        private const val VIRTUAL_DPI = 240

        private val DRM_PACKAGES = hashSetOf(
            "com.netflix.mediaclient",
            "com.amazon.avod.thirdpartyclient",
            "in.startv.hotstar",
            "com.disney.disneyplus",
            "com.jio.media.ondemand"
        )
    }
}
