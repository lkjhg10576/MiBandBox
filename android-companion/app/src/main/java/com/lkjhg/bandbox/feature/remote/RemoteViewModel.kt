package com.lkjhg.bandbox.feature.remote

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import com.lkjhg.bandbox.core.di.AppContainer
import com.lkjhg.bandbox.core.transport.CompanionClient
import com.lkjhg.bandbox.core.transport.ConnectedDevice
import com.lkjhg.bandbox.core.transport.ConnectionState
import com.lkjhg.bandbox.core.transport.HeartbeatSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 手机遥控页面状态与操作协调器。
 *
 * 统一连接 [RemotePrefs]、[RemoteActionStore]、[RemoteSystemActions]、
 * [GestureMacroStore]、[GestureRecorder]、[RecordingOverlayManager] 与 [RemoteCommandRouter]。
 */
class RemoteViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val prefs: RemotePrefs = AppContainer.remotePrefs
    private val actionStore: RemoteActionStore = AppContainer.remoteActionStore
    private val systemActions: RemoteSystemActions = AppContainer.remoteSystemActions
    private val macroStore: GestureMacroStore = AppContainer.remoteMacroStore
    private val recorder: GestureRecorder = AppContainer.gestureRecorder
    private val overlayManager: RecordingOverlayManager = AppContainer.recordingOverlayManager
    private val router: RemoteCommandRouter = AppContainer.remoteRouter
    private val client: CompanionClient = AppContainer.client

    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val prefsState: StateFlow<RemotePrefsState> = prefs.state
    val configState: StateFlow<RemoteActionConfigState> = actionStore.state
    val macros: StateFlow<List<GestureMacro>> = macroStore.macros
    val recorderSnapshot: StateFlow<GestureRecorder.RecorderSnapshot> = recorder.snapshot
    val torchState: StateFlow<TorchState> = systemActions.torchState
    val ringtonePlaying: StateFlow<Boolean> = systemActions.ringtonePlaying
    val activeRunId: StateFlow<String> = router.activeRunId
    val lastStatusNote: StateFlow<String> = router.lastStatusNote

    val connection: StateFlow<ConnectionState> = client.connection
    val device: StateFlow<ConnectedDevice?> = client.device
    val heartbeat: StateFlow<HeartbeatSnapshot> = client.heartbeat
    val failureReason: StateFlow<String?> = client.failureReason
    val reconnectAttempt: StateFlow<Int> = client.reconnectAttempt
    val reconnectExhausted: StateFlow<Boolean> = client.reconnectExhausted

    private val _a11yEnabled = MutableStateFlow(RemoteAccessibilityService.isRunning())
    val a11yEnabled: StateFlow<Boolean> = _a11yEnabled.asStateFlow()

    private val _screenOn = MutableStateFlow(isScreenOn())
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private val _launchableApps = MutableStateFlow<List<LaunchableAppInfo>>(emptyList())
    val launchableApps: StateFlow<List<LaunchableAppInfo>> = _launchableApps.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    /** 编辑已有组合时的独立草稿（不触发录制器状态变化）。 */
    private val _editingMacroId = MutableStateFlow<String?>(null)
    val editingMacroId: StateFlow<String?> = _editingMacroId.asStateFlow()

    private val _editingDraft = MutableStateFlow<MacroDraft?>(null)
    val editingDraft: StateFlow<MacroDraft?> = _editingDraft.asStateFlow()

    private var pollJob: Job? = null

    init {
        pollJob = scope.launch {
            while (isActive) {
                _a11yEnabled.value = RemoteAccessibilityService.isRunning()
                _screenOn.value = isScreenOn()
                delay(POLL_INTERVAL_MS)
            }
        }
        refreshLaunchableApps()
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    fun systemCapabilities(): SystemCapabilitiesSnapshot = systemActions.snapshot()

    fun overlayAvailability(): RecordingOverlayManager.OverlayAvailability =
        overlayManager.availability()

    fun availabilityOf(action: RemoteAction): ActionAvailability =
        systemActions.availabilityOf(action, _a11yEnabled.value)

    // ---- 手势参数与锁屏策略 ----

    fun setAmplitudePercent(value: Int) = prefs.setAmplitudePercent(value)

    /** null 恢复默认时长。 */
    fun setDurationMs(value: Int?) = prefs.setDurationMs(value)

    fun setInvertVertical(value: Boolean) = prefs.setInvertVertical(value)

    fun setInvertHorizontal(value: Boolean) = prefs.setInvertHorizontal(value)

    fun setAllowMediaAndRingOnLockScreen(allow: Boolean) {
        actionStore.setAllowMediaAndRingOnLockScreen(allow)
        pushStatusAsync()
        _feedbackMessage.value = if (allow) {
            "已允许媒体键、音量与找手机提示音在锁屏时执行"
        } else {
            "已恢复默认：锁屏/息屏拦截全部遥控操作"
        }
    }

    // ---- 停止与本地试运行 ----

    fun stopActiveRun() {
        val stoppedRun = router.abortActiveRun(RemoteProtocol.REASONS.CANCELLED, stopRing = true)
        if (stoppedRun.isNotEmpty()) {
            _feedbackMessage.value = "已停止当前任务"
        } else {
            _feedbackMessage.value = "已发送停止并关闭提示音"
        }
        pushStatusAsync()
    }

    fun stopRingtone() {
        val stopped = systemActions.stopRingtone()
        if (stopped) {
            _feedbackMessage.value = "已停止提示音"
            pushStatusAsync()
        }
    }

    fun toggleTorch() {
        when (val res = systemActions.toggleTorch()) {
            is SystemActionOutcome.Completed -> _feedbackMessage.value = res.detail
            is SystemActionOutcome.Sent -> _feedbackMessage.value = res.detail
            is SystemActionOutcome.Failed -> _feedbackMessage.value = res.detail
        }
        pushStatusAsync()
    }

    fun executeAction(actionId: String, confirmed: Boolean = true) {
        scope.launch {
            val reason = router.executeLocalAction(actionId, confirmed = confirmed)
            _feedbackMessage.value = formatExecutionFeedback(reason)
        }
    }

    fun playMacro(macroId: String) {
        scope.launch {
            val reason = router.executeLocalMacro(macroId)
            _feedbackMessage.value = formatExecutionFeedback(reason)
        }
    }

    // ---- 五键绑定 ----

    fun bindKeyToAction(
        key: RemoteKey,
        actionId: String,
        confirmRequiredOverride: Boolean? = null,
    ) {
        val ok = actionStore.bindKeyToAction(key, actionId, confirmRequiredOverride)
        if (ok) {
            pushStatusAsync()
            val act = actionStore.actionById(actionId)
            _feedbackMessage.value = "已将${key.label}绑定到「${act?.shortName ?: "自定义动作"}」"
        }
    }

    fun setKeyConfirmOverride(key: RemoteKey, override: Boolean?) {
        actionStore.setKeyConfirmOverride(key, override)
        pushStatusAsync()
    }

    fun disableKey(key: RemoteKey) {
        actionStore.disableKey(key)
        pushStatusAsync()
        _feedbackMessage.value = "已禁用${key.label}（点按与体感同时停用，快捷卡片保留）"
    }

    fun resetKeyToDefault(key: RemoteKey) {
        actionStore.resetKeyToDefault(key)
        pushStatusAsync()
        _feedbackMessage.value = "已恢复${key.label}默认映射（保留滑动幅度与时长）"
    }

    fun resetAllKeysToDefault() {
        actionStore.resetAllKeysToDefault()
        pushStatusAsync()
        _feedbackMessage.value = "已恢复五键默认映射（保留原滑动幅度与时长）"
    }

    // ---- 快捷控制 CRUD 与排序 ----

    fun refreshLaunchableApps() {
        scope.launch {
            val apps = withContext(Dispatchers.IO) {
                systemActions.listLaunchableApps()
            }
            _launchableApps.value = apps
        }
    }

    fun createAction(
        kind: RemoteActionKind,
        name: String,
        shortName: String,
        group: QuickGroup,
        confirmRequired: Boolean,
        params: ActionParams,
        addCard: Boolean = true,
    ): RemoteAction {
        val created = actionStore.createAction(
            kind = kind,
            name = name,
            shortName = shortName,
            group = group,
            confirmRequired = confirmRequired,
            params = params,
            addCard = addCard,
        )
        pushStatusAsync()
        _feedbackMessage.value = "已创建「${created.shortName}」"
        return created
    }

    fun updateAction(action: RemoteAction) {
        actionStore.upsertAction(action)
        pushStatusAsync()
        _feedbackMessage.value = "已保存「${action.shortName}」"
    }

    fun referencesOf(actionId: String): ActionReferences = actionStore.referencesOf(actionId)

    /** 删除动作：同时移除关联快捷卡片，并将引用按键置为 DISABLED（绝不退回默认滑动）。 */
    fun deleteAction(actionId: String): ActionReferences {
        val refs = actionStore.deleteAction(actionId)
        pushStatusAsync()
        val keyPart = if (refs.boundKeys.isNotEmpty()) {
            "，已将 ${refs.boundKeys.joinToString("、") { it.label }} 设为禁用"
        } else {
            ""
        }
        _feedbackMessage.value = "已删除动作并移除 ${refs.cards.size} 张卡片$keyPart"
        return refs
    }

    fun moveCard(cardId: String, delta: Int) {
        if (actionStore.moveCardInGroup(cardId, delta)) {
            pushStatusAsync()
        }
    }

    fun renameCard(cardId: String, shortName: String) {
        if (actionStore.renameCard(cardId, shortName)) {
            pushStatusAsync()
            _feedbackMessage.value = "已更新卡片短名称"
        }
    }

    fun removeCard(cardId: String) {
        if (actionStore.removeCard(cardId)) {
            pushStatusAsync()
            _feedbackMessage.value = "已从快捷控制移出（动作定义保留）"
        }
    }

    fun addCard(actionId: String, group: QuickGroup) {
        val card = actionStore.addCard(actionId, group = group)
        if (card != null) {
            pushStatusAsync()
            _feedbackMessage.value = "已添加到「${group.label}」"
        }
    }

    // ---- H1 组合手势管理与编辑 ----

    fun startEditExistingMacro(macro: GestureMacro) {
        _editingMacroId.value = macro.id
        _editingDraft.value = GestureMacroTimeline.toDraft(macro)
    }

    fun updateEditingDraft(draft: MacroDraft) {
        if (_editingMacroId.value != null) {
            _editingDraft.value = draft
        } else {
            recorder.updateDraft { draft }
        }
    }

    fun dismissDraftEditor() {
        if (_editingMacroId.value != null) {
            _editingMacroId.value = null
            _editingDraft.value = null
        } else if (recorder.snapshot.value.state == GestureRecorder.RecorderState.REVIEWING) {
            recorder.finishReview()
        }
    }

    fun saveDraft(name: String): Boolean {
        val existingId = _editingMacroId.value
        val result: GestureMacroStore.SaveResult = if (existingId != null) {
            val draft = _editingDraft.value ?: return false
            val existing = macroStore.get(existingId) ?: return false
            val updated = draft.toMacro(
                id = existing.id,
                name = name,
                nowMs = System.currentTimeMillis(),
            ) ?: run {
                _feedbackMessage.value = "组合名称或步骤无效"
                return false
            }
            macroStore.save(updated).also {
                if (it is GestureMacroStore.SaveResult.Ok) {
                    actionStore.syncMacroName(existing.id, it.macro.name)
                }
            }
        } else {
            val macro = recorder.buildMacroFromDraft(name, nowMs = System.currentTimeMillis()) ?: run {
                _feedbackMessage.value = "组合名称或步骤无效"
                return false
            }
            macroStore.save(macro)
        }

        return when (result) {
            is GestureMacroStore.SaveResult.Ok -> {
                if (existingId != null) {
                    _editingMacroId.value = null
                    _editingDraft.value = null
                } else {
                    recorder.finishReview()
                }
                pushStatusAsync()
                _feedbackMessage.value = "已保存组合「${result.macro.name}」（未自动回放）"
                true
            }
            is GestureMacroStore.SaveResult.Error -> {
                _feedbackMessage.value = result.message
                false
            }
        }
    }

    fun renameMacro(id: String, newName: String) {
        when (val res = macroStore.rename(id, newName)) {
            is GestureMacroStore.SaveResult.Ok -> {
                actionStore.syncMacroName(id, res.macro.name)
                pushStatusAsync()
                _feedbackMessage.value = "已重命名为「${res.macro.name}」"
            }
            is GestureMacroStore.SaveResult.Error -> {
                _feedbackMessage.value = res.message
            }
        }
    }

    fun referencesOfMacro(macroId: String): ActionReferences {
        val list = actionStore.referencesOfMacro(macroId)
        val keys = list.flatMap { it.boundKeys }.distinct()
        val cards = list.flatMap { it.cards }.distinctBy { it.id }
        return ActionReferences(actionId = macroId, boundKeys = keys, cards = cards)
    }

    fun deleteMacro(macroId: String) {
        actionStore.deleteActionsByMacroId(macroId)
        val ok = macroStore.delete(macroId)
        pushStatusAsync()
        _feedbackMessage.value = if (ok) {
            "已删除组合手势，关联按键已设为禁用"
        } else {
            "组合手势删除失败"
        }
    }

    fun addMacroToQuick(macro: GestureMacro) {
        val existing = actionStore.findActionsByMacroId(macro.id).firstOrNull()
        val actionId = existing?.id ?: actionStore.createAction(
            kind = RemoteActionKind.MACRO_REF,
            name = macro.name,
            shortName = macro.name.take(RemoteAction.MAX_SHORT_NAME_CHARS),
            group = QuickGroup.APPS,
            confirmRequired = true,
            params = ActionParams(macroId = macro.id, macroName = macro.name),
            addCard = false,
        ).id
        actionStore.addCard(actionId, group = QuickGroup.APPS)
        pushStatusAsync()
        _feedbackMessage.value = "已将「${macro.name}」加入应用和组合（默认需二次确认）"
    }

    fun resetRecorderAbort() {
        recorder.resetToIdle()
    }

    /** 跳转系统无障碍设置页。 */
    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    /** 跳转系统「显示在其他应用上层」设置页。 */
    fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun pushStatusAsync() {
        scope.launch { router.pushStatusSnapshot() }
    }

    private fun formatExecutionFeedback(reason: String): String = when (reason) {
        RemoteProtocol.REASONS.OK -> "已执行"
        else -> RemoteProtocol.ERROR_TEXT[reason] ?: reason
    }

    private fun isScreenOn(): Boolean = RemoteCommandRouter.canInject(appContext)

    override fun onCleared() {
        pollJob?.cancel()
        scope.cancel()
        super.onCleared()
    }

    private companion object {
        const val POLL_INTERVAL_MS = 500L
    }
}
