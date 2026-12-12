package com.lkjhg.bandbox.feature.clipboard

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.lkjhg.bandbox.core.di.AppContainer

/**
 * 系统分享入口（ACTION_SEND text/plain）的一次性透明页。
 *
 * 从 EXTRA_TEXT 取文本后静默推送：不发前台 UI，结束后 Toast 提示结果并 finish。
 * 无文本（空 / 非 SEND）直接 finish。manifest 需导出并带 SEND text/plain intent-filter。
 */
class ClipShareActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 配置变更重建时不要重复发送同一条分享。
        if (savedInstanceState != null) {
            finish()
            return
        }
        val shared = ClipboardIntents.fromIntent(intent)
        if (shared.isNullOrBlank()) {
            finish()
            return
        }
        val vm = ClipboardViewModel(
            client = AppContainer.client,
            clipboard = ClipboardSource { shared },
            scopeOverride = lifecycleScope,
        )
        // 走与前台页一致的校验 / 归一 / 超限拦截流程。
        vm.loadClipboard()
        if (vm.text.isBlank()) {
            finish()
            return
        }
        vm.send { result ->
            Toast.makeText(applicationContext, result.text, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
