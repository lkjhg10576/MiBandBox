package com.lkjhg.bandbox.feature.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.accessibility.AccessibilityEvent

/**
 * 五键翻页器无障碍服务。
 *
 * 权限最小化：只声明 `canPerformGestures=true` 与 `typeWindowStateChanged` 事件，
 * `canRetrieveWindowContent=false` —— 不读取任何窗口内容，只执行注入手势。
 * 运行实例静态记录，供路由判断「服务是否已开启」并取当前屏幕尺寸 / 旋转。
 */
class RemoteAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** 只监听窗口状态变化，不读取事件内容。 */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    /**
     * 派发一次手势。
     *
     * @param plan 起止点与时长（当前显示像素 / 毫秒）
     * @param onResult 系统回调：true = 完成，false = 被取消
     * @return true 表示已成功排队（不代表一定完成）
     */
    fun dispatch(plan: GestureEngine.GesturePlan, onResult: (Boolean) -> Unit): Boolean {
        val path = Path().apply {
            moveTo(plan.startX, plan.startY)
            // 中心单点不画线段（退化路径在某些 ROM 上会被判非法）。
            if (plan.startX != plan.endX || plan.startY != plan.endY) {
                lineTo(plan.endX, plan.endY)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, plan.durationMs)
        val description = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(
            description,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult(false)
                }
            },
            null,
        )
    }

    /** 当前显示尺寸与旋转方向，供引擎换算坐标。 */
    fun displayInfo(): GestureEngine.DisplayInfo {
        val metrics = resources.displayMetrics
        val rotation = try {
            val manager = getSystemService(DisplayManager::class.java)
            manager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
                ?: GestureEngine.Rotation.ROTATION_0
        } catch (_: Exception) {
            GestureEngine.Rotation.ROTATION_0
        }
        return GestureEngine.DisplayInfo(
            widthPx = metrics.widthPixels,
            heightPx = metrics.heightPixels,
            rotation = rotation,
        )
    }

    companion object {
        @Volatile
        private var instance: RemoteAccessibilityService? = null

        /** 服务是否已开启（已连接）。 */
        fun isRunning(): Boolean = instance != null

        fun current(): RemoteAccessibilityService? = instance
    }
}
