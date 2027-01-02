package com.lkjhg.bandbox.feature.remote

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** 手电筒状态（未知 / 开启 / 关闭 / 不可用）。 */
enum class TorchState(val wire: String) {
    UNKNOWN("unknown"),
    ON("on"),
    OFF("off"),
    UNAVAILABLE("unavailable"),
}

/** 可启动应用摘要（仅手机本地使用，绝不发往手环 `qpage`）。 */
data class LaunchableAppInfo(
    val packageName: String,
    val label: String,
)

/** 系统能力与运行时状态快照。 */
data class SystemCapabilitiesSnapshot(
    val sdkInt: Int,
    val supportsGlobalScreenshotAndLock: Boolean,
    val hasFlashlight: Boolean,
    val torchState: TorchState,
    val hasVibrator: Boolean,
    val hasVibratePermission: Boolean,
    val ringtonePlaying: Boolean,
)

/** 动作当前可用性评估结果。 */
data class ActionAvailability(
    val available: Boolean,
    val status: String,
    val reason: String = "",
)

/** 系统动作执行结果（区分已完成 / 仅已发出 / 失败原因）。 */
sealed class SystemActionOutcome {
    data class Completed(val detail: String = "") : SystemActionOutcome()
    data class Sent(val detail: String = "") : SystemActionOutcome()
    data class Failed(val reason: String, val detail: String = "") : SystemActionOutcome()
}

/**
 * 手机端系统动作执行器：
 * - B4 截屏 / B5 锁屏（Android 9+，经由 [RemoteAccessibilityService.performGlobalActionCompat]）
 * - D1/D2/D4 标准媒体键与媒体流音量（无需通知使用权；播放器未确认时返回 [SystemActionOutcome.Sent]）
 * - E1/E3 启动指定应用 / 相机 / 录像（捕获 BAL/SecurityException 与未安装异常）
 * - F1 手电筒开关与 `TorchCallback` 状态跟踪
 * - F4 找手机提示音（尊重音量与勿扰，带自动停止超时）与手机振动
 */
class RemoteSystemActions(
    context: Context,
    private val isAppInForeground: () -> Boolean = { false },
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val cameraManager: CameraManager? =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private val torchCameraId: String? = findTorchCameraId()

    private val _torchState = MutableStateFlow(
        if (torchCameraId != null) TorchState.UNKNOWN else TorchState.UNAVAILABLE,
    )
    val torchState: StateFlow<TorchState> = _torchState.asStateFlow()

    private val _ringtonePlaying = MutableStateFlow(false)
    val ringtonePlaying: StateFlow<Boolean> = _ringtonePlaying.asStateFlow()

    private var activeRingtone: Ringtone? = null
    private var ringtoneAutoStopRunnable: Runnable? = null
    private var torchCallbackRegistered = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) {
                _torchState.value = if (enabled) TorchState.ON else TorchState.OFF
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                _torchState.value = TorchState.UNAVAILABLE
            }
        }
    }

    init {
        registerTorchCallback()
    }

    private fun registerTorchCallback() {
        if (torchCallbackRegistered || torchCameraId == null) return
        val cm = cameraManager ?: return
        runCatching {
            cm.registerTorchCallback(torchCallback, mainHandler)
            torchCallbackRegistered = true
        }
    }

    fun release() {
        stopRingtone()
        if (torchCallbackRegistered) {
            runCatching { cameraManager?.unregisterTorchCallback(torchCallback) }
            torchCallbackRegistered = false
        }
    }

    fun snapshot(): SystemCapabilitiesSnapshot {
        val vibrator = resolveVibrator()
        return SystemCapabilitiesSnapshot(
            sdkInt = sdkInt,
            supportsGlobalScreenshotAndLock = sdkInt >= Build.VERSION_CODES.P,
            hasFlashlight = torchCameraId != null,
            torchState = _torchState.value,
            hasVibrator = vibrator?.hasVibrator() == true,
            hasVibratePermission = hasVibratePermission(),
            ringtonePlaying = _ringtonePlaying.value,
        )
    }

    /** 列出设备上所有拥有 `MAIN + LAUNCHER` 入口的可启动应用（按标签排序）。 */
    fun listLaunchableApps(): List<LaunchableAppInfo> {
        val pm = appContext.packageManager ?: return emptyList()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())

        val dedup = LinkedHashMap<String, LaunchableAppInfo>()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (dedup.containsKey(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
            dedup[pkg] = LaunchableAppInfo(packageName = pkg, label = label)
        }
        return dedup.values.sortedBy { it.label.lowercase() }
    }

    /** 评估单个动作的当前可用性（供手机 UI 与手环 `qpage` 状态使用）。 */
    fun availabilityOf(action: RemoteAction, a11yEnabled: Boolean): ActionAvailability {
        return when (action.kind) {
            RemoteActionKind.SCREENSHOT, RemoteActionKind.LOCK_SCREEN -> {
                if (sdkInt < Build.VERSION_CODES.P) {
                    ActionAvailability(false, "unavailable", "api-unsupported")
                } else if (!a11yEnabled) {
                    ActionAvailability(false, "unavailable", "a11y-disabled")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.TAP_PRESET,
            RemoteActionKind.DOUBLE_TAP_PRESET,
            RemoteActionKind.LONG_PRESS_PRESET,
            RemoteActionKind.SWIPE_PRESET,
            RemoteActionKind.PINCH_PRESET,
            RemoteActionKind.MACRO_REF,
            -> {
                if (!a11yEnabled) {
                    ActionAvailability(false, "unavailable", "a11y-disabled")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.TORCH_TOGGLE -> {
                when (_torchState.value) {
                    TorchState.UNAVAILABLE -> ActionAvailability(false, "unavailable", "torch-unavailable")
                    TorchState.ON -> ActionAvailability(true, "on")
                    TorchState.OFF -> ActionAvailability(true, "off")
                    TorchState.UNKNOWN -> ActionAvailability(true, "unknown")
                }
            }
            RemoteActionKind.RINGTONE_TOGGLE -> {
                if (_ringtonePlaying.value) ActionAvailability(true, "on")
                else ActionAvailability(true, "off")
            }
            RemoteActionKind.VIBRATE -> {
                val vib = resolveVibrator()
                when {
                    vib == null || !vib.hasVibrator() ->
                        ActionAvailability(false, "unavailable", "api-unsupported")
                    !hasVibratePermission() ->
                        ActionAvailability(false, "unavailable", "permission-missing")
                    else -> ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.LAUNCH_APP -> {
                val pkg = action.params.packageName
                if (pkg.isBlank() || appContext.packageManager.getLaunchIntentForPackage(pkg) == null) {
                    ActionAvailability(false, "unavailable", "app-unavailable")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.OPEN_CAMERA -> {
                val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                if (intent.resolveActivity(appContext.packageManager) == null) {
                    ActionAvailability(false, "unavailable", "app-unavailable")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.OPEN_VIDEO -> {
                val intent = Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA)
                if (intent.resolveActivity(appContext.packageManager) == null) {
                    ActionAvailability(false, "unavailable", "app-unavailable")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
            RemoteActionKind.MEDIA_PLAY,
            RemoteActionKind.MEDIA_PAUSE,
            RemoteActionKind.MEDIA_PLAY_PAUSE,
            RemoteActionKind.MEDIA_STOP,
            RemoteActionKind.MEDIA_PREV,
            RemoteActionKind.MEDIA_NEXT,
            RemoteActionKind.VOLUME_UP,
            RemoteActionKind.VOLUME_DOWN,
            RemoteActionKind.VOLUME_MUTE_TOGGLE,
            -> {
                if (audioManager == null) {
                    ActionAvailability(false, "unavailable", "no-player")
                } else {
                    ActionAvailability(true, "ready")
                }
            }
        }
    }

    /** 执行非手势类系统动作。手势预设与 H1 组合由路由器统一串行派发。 */
    fun execute(action: RemoteAction): SystemActionOutcome {
        return when (action.kind) {
            RemoteActionKind.SCREENSHOT -> takeScreenshot()
            RemoteActionKind.LOCK_SCREEN -> lockScreen()
            RemoteActionKind.MEDIA_PLAY -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY, "播放")
            RemoteActionKind.MEDIA_PAUSE -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "暂停")
            RemoteActionKind.MEDIA_PLAY_PAUSE -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "播放/暂停")
            RemoteActionKind.MEDIA_STOP -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP, "停止")
            RemoteActionKind.MEDIA_PREV -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "上一曲")
            RemoteActionKind.MEDIA_NEXT -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "下一曲")
            RemoteActionKind.VOLUME_UP -> adjustVolume(AudioManager.ADJUST_RAISE, "音量加")
            RemoteActionKind.VOLUME_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER, "音量减")
            RemoteActionKind.VOLUME_MUTE_TOGGLE -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, "静音切换")
            RemoteActionKind.LAUNCH_APP -> launchApp(action.params.packageName)
            RemoteActionKind.OPEN_CAMERA -> launchIntent(
                Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
                label = "相机",
            )
            RemoteActionKind.OPEN_VIDEO -> launchIntent(
                Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA),
                label = "录像",
            )
            RemoteActionKind.TORCH_TOGGLE -> toggleTorch()
            RemoteActionKind.RINGTONE_TOGGLE -> toggleRingtone(action.params.autoStopSeconds)
            RemoteActionKind.VIBRATE -> vibrate(action.params.durationMs ?: ActionParams.DEFAULT_VIBRATE_MS)
            else -> SystemActionOutcome.Failed("api-unsupported", "该动作需通过手势引擎执行")
        }
    }

    /** B4：系统截屏（Android 9+）。受保护界面可能拒绝截屏。 */
    fun takeScreenshot(): SystemActionOutcome {
        if (sdkInt < Build.VERSION_CODES.P) {
            return SystemActionOutcome.Failed("api-unsupported", "系统截屏需要 Android 9 及以上")
        }
        val service = RemoteAccessibilityService.current()
            ?: return SystemActionOutcome.Failed("a11y-disabled", "请在手机开启无障碍服务")
        val ok = service.performGlobalActionCompat(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
        return if (ok) {
            SystemActionOutcome.Completed("已触发系统截屏")
        } else {
            SystemActionOutcome.Failed("gesture-failed", "系统拒绝截屏或当前页面受保护")
        }
    }

    /** B5：立即锁屏（Android 9+）。 */
    fun lockScreen(): SystemActionOutcome {
        if (sdkInt < Build.VERSION_CODES.P) {
            return SystemActionOutcome.Failed("api-unsupported", "立即锁屏需要 Android 9 及以上")
        }
        val service = RemoteAccessibilityService.current()
            ?: return SystemActionOutcome.Failed("a11y-disabled", "请在手机开启无障碍服务")
        val ok = service.performGlobalActionCompat(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        return if (ok) {
            SystemActionOutcome.Completed("已锁屏")
        } else {
            SystemActionOutcome.Failed("gesture-failed", "系统拒绝锁屏")
        }
    }

    /**
     * D1/D2：发送标准媒体键（无需通知使用权）。
     * 播放器响应无法被无通知权限的伴侣确认，因此诚实返回 [SystemActionOutcome.Sent]。
     */
    fun dispatchMediaKey(keyCode: Int, label: String): SystemActionOutcome {
        val am = audioManager ?: return SystemActionOutcome.Failed("no-player", "音频服务不可用")
        return try {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now + 10L, KeyEvent.ACTION_UP, keyCode, 0))
            SystemActionOutcome.Sent("已发出「$label」媒体键")
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("permission-missing", "系统拒绝派发媒体键")
        } catch (_: Exception) {
            SystemActionOutcome.Failed("no-player", "媒体键派发失败")
        }
    }

    /** D4：仅调整媒体流 `STREAM_MUSIC` 音量或静音。 */
    fun adjustVolume(direction: Int, label: String): SystemActionOutcome {
        val am = audioManager ?: return SystemActionOutcome.Failed("api-unsupported", "音频服务不可用")
        return try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            SystemActionOutcome.Completed("已执行$label")
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("permission-missing", "受勿扰或权限限制，无法调整音量")
        } catch (_: Exception) {
            SystemActionOutcome.Failed("gesture-failed", "音量调整失败")
        }
    }

    /** E1：启动指定包名的可启动应用（捕获 BAL 与未安装异常）。 */
    fun launchApp(packageName: String): SystemActionOutcome {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            return SystemActionOutcome.Failed("app-unavailable", "未选择目标应用")
        }
        val intent = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(pkg)
        }.getOrNull() ?: return SystemActionOutcome.Failed("app-unavailable", "应用未安装或无可启动界面")
        return launchIntent(intent, label = pkg)
    }

    private fun launchIntent(intent: Intent, label: String): SystemActionOutcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(appContext.packageManager) == null) {
            return SystemActionOutcome.Failed("app-unavailable", "找不到可打开的$label")
        }
        return try {
            appContext.startActivity(intent)
            // Android 10+ 后台启动可能被静默拦截；若伴侣不在前台，诚实回报 Sent。
            if (isAppInForeground()) {
                SystemActionOutcome.Completed("已打开$label")
            } else {
                SystemActionOutcome.Sent("已尝试打开$label，如未弹出请在手机确认")
            }
        } catch (_: ActivityNotFoundException) {
            SystemActionOutcome.Failed("app-unavailable", "找不到可打开的$label")
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("bal-blocked", "后台启动受限，请在手机确认打开$label")
        } catch (_: Exception) {
            SystemActionOutcome.Failed("bal-blocked", "无法从后台打开$label")
        }
    }

    /** F1：切换手电筒开关。 */
    fun toggleTorch(): SystemActionOutcome {
        val cm = cameraManager ?: return SystemActionOutcome.Failed("torch-unavailable", "设备无手电筒服务")
        val id = torchCameraId ?: return SystemActionOutcome.Failed("torch-unavailable", "设备无闪光灯硬件")
        val nextEnabled = _torchState.value != TorchState.ON
        return setTorch(nextEnabled)
    }

    fun setTorch(enabled: Boolean): SystemActionOutcome {
        val cm = cameraManager ?: return SystemActionOutcome.Failed("torch-unavailable", "设备无手电筒服务")
        val id = torchCameraId ?: return SystemActionOutcome.Failed("torch-unavailable", "设备无闪光灯硬件")
        return try {
            cm.setTorchMode(id, enabled)
            _torchState.value = if (enabled) TorchState.ON else TorchState.OFF
            SystemActionOutcome.Completed(if (enabled) "手电筒已开启" else "手电筒已关闭")
        } catch (e: CameraAccessException) {
            val detail = when (e.reason) {
                CameraAccessException.CAMERA_IN_USE,
                CameraAccessException.MAX_CAMERAS_IN_USE,
                -> "相机正在被占用，无法切换手电筒"
                CameraAccessException.CAMERA_DISABLED -> "相机策略已禁用手电筒"
                else -> "手电筒当前不可用"
            }
            _torchState.value = TorchState.UNAVAILABLE
            SystemActionOutcome.Failed("torch-unavailable", detail)
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("permission-missing", "缺少手电筒访问权限")
        } catch (_: IllegalArgumentException) {
            _torchState.value = TorchState.UNAVAILABLE
            SystemActionOutcome.Failed("torch-unavailable", "设备闪光灯不可用")
        }
    }

    /** F4：找手机提示音开关（尊重媒体/铃声音量与勿扰模式，带自动停止定时器）。 */
    fun toggleRingtone(autoStopSeconds: Int = ActionParams.DEFAULT_RINGTONE_AUTO_STOP_SEC): SystemActionOutcome {
        return if (_ringtonePlaying.value) {
            stopRingtone()
            SystemActionOutcome.Completed("已停止提示音")
        } else {
            startRingtone(autoStopSeconds)
        }
    }

    fun startRingtone(autoStopSeconds: Int = ActionParams.DEFAULT_RINGTONE_AUTO_STOP_SEC): SystemActionOutcome {
        stopRingtone()
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: return SystemActionOutcome.Failed("api-unsupported", "未找到可用提示音")
        val ringtone = runCatching { RingtoneManager.getRingtone(appContext, uri) }.getOrNull()
            ?: return SystemActionOutcome.Failed("api-unsupported", "无法加载提示音")
        return try {
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone.isLooping = true
            }
            ringtone.play()
            activeRingtone = ringtone
            _ringtonePlaying.value = true

            val timeoutSec = autoStopSeconds.coerceIn(
                ActionParams.MIN_RINGTONE_AUTO_STOP_SEC,
                ActionParams.MAX_RINGTONE_AUTO_STOP_SEC,
            )
            val stopTask = Runnable { stopRingtone() }
            ringtoneAutoStopRunnable = stopTask
            mainHandler.postDelayed(stopTask, timeoutSec * 1000L)
            SystemActionOutcome.Completed("提示音播放中（${timeoutSec}秒自动停止）")
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("permission-missing", "受勿扰或权限限制，无法播放提示音")
        } catch (_: Exception) {
            stopRingtone()
            SystemActionOutcome.Failed("gesture-failed", "提示音播放失败")
        }
    }

    fun stopRingtone(): Boolean {
        ringtoneAutoStopRunnable?.let { mainHandler.removeCallbacks(it) }
        ringtoneAutoStopRunnable = null
        val r = activeRingtone
        activeRingtone = null
        val wasPlaying = _ringtonePlaying.getAndUpdate { false }
        if (r != null) {
            runCatching { r.stop() }
        }
        return wasPlaying || r != null
    }

    /** F4：手机振动。 */
    fun vibrate(durationMs: Long = ActionParams.DEFAULT_VIBRATE_MS): SystemActionOutcome {
        val vib = resolveVibrator()
        if (vib == null || !vib.hasVibrator()) {
            return SystemActionOutcome.Failed("api-unsupported", "设备不支持振动")
        }
        if (!hasVibratePermission()) {
            return SystemActionOutcome.Failed("permission-missing", "缺少 VIBRATE 振动权限")
        }
        val dur = durationMs.coerceIn(50L, 2_000L)
        return try {
            vib.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
            SystemActionOutcome.Completed("已振动")
        } catch (_: SecurityException) {
            SystemActionOutcome.Failed("permission-missing", "系统拒绝振动请求")
        } catch (_: Exception) {
            SystemActionOutcome.Failed("gesture-failed", "振动失败")
        }
    }

    private fun findTorchCameraId(): String? {
        val cm = cameraManager ?: return null
        val ids = runCatching { cm.cameraIdList }.getOrNull() ?: return null
        var fallback: String? = null
        for (id in ids) {
            val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
            if (fallback == null) fallback = id
        }
        return fallback
    }

    private fun resolveVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun hasVibratePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.VIBRATE,
        ) == PackageManager.PERMISSION_GRANTED
    }
}
