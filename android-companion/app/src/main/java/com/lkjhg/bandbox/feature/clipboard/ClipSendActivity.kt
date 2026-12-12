package com.lkjhg.bandbox.feature.clipboard

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 磁贴拉起的一次性透明页（无布局、无 UI）。
 *
 * 合规要点：Android 10+ 只允许获焦应用读剪贴板，所以这里**不主动读**，
 * 等 [onWindowFocusChanged] 拿到窗口焦点后才读一次并立即发送；
 * 空剪贴板直接 Toast + finish。全程数秒内结束。
 *
 * manifest 登记要求见提交说明：半透明主题、exported=false、无 intent-filter。
 */
class ClipSendActivity : ComponentActivity() {

    private var handled = false
    private var vm: ClipboardViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 配置变更重建时不要重复读取 / 重复发送。
        if (savedInstanceState != null) {
            finish()
            return
        }
        vm = ClipboardViewModel(
            client = AppContainer.client,
            clipboard = ClipboardViewModel.systemClipboard(this),
            scopeOverride = lifecycleScope,
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        val vm = vm ?: run {
            finish()
            return
        }
        vm.loadClipboard()
        if (vm.text.isBlank()) {
            toast("剪贴板内容为空")
            finish()
            return
        }
        vm.send { result ->
            toast(result.text)
            finish()
        }
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
