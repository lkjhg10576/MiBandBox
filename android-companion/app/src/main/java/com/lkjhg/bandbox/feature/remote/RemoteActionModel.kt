package com.lkjhg.bandbox.feature.remote

/**
 * 手机遥控动作、快捷控制卡片与五键绑定数据模型（纯 Kotlin，无 `android.*` 依赖）。
 *
 * 覆盖方案选定的全部 16 项能力：
 * - A2/A3/A4：定点单击 / 双击 / 长按预设
 * - A5/A6：自定滑动或拖动 / 双指缩放预设
 * - A7：禁用按键（[KeyBindingMode.DISABLED]，同时停用点按与体感，不删除快捷动作）
 * - B4/B5：系统截屏 / 立即锁屏（锁屏默认二次确认）
 * - D1/D2/D4：标准媒体键与媒体音量控制
 * - E1/E3：启动指定应用 / 打开相机或录像界面
 * - F1/F4：手电筒开关 / 找手机提示音 / 手机振动
 * - H1：组合手势引用（默认二次确认）
 */
enum class RemoteKey(val wire: String, val label: String) {
    UP("up", "上键"),
    DOWN("down", "下键"),
    LEFT("left", "左键"),
    RIGHT("right", "右键"),
    TAP("tap", "中键");

    companion object {
        fun fromWire(raw: String?): RemoteKey? = entries.firstOrNull { it.wire == raw }
    }
}

/** 快捷控制分组（与手环 `quickctl` 标签及协议 `group` 对齐）。 */
enum class QuickGroup(val wire: String, val label: String) {
    COMMON("common", "常用"),
    MEDIA("media", "媒体"),
    TOOLS("tools", "手机工具"),
    APPS("apps", "应用和组合");

    companion object {
        fun fromWire(raw: String?): QuickGroup? = when (raw) {
            "common" -> COMMON
            "media" -> MEDIA
            "tools", "tool" -> TOOLS
            "apps", "app", "macro", "apps_macros" -> APPS
            else -> null
        }
    }
}

enum class RemoteActionKind(
    val code: String,
    val label: String,
    val defaultGroup: QuickGroup,
    val defaultConfirmRequired: Boolean = false,
    val requiresAccessibility: Boolean = false,
    /** 是否属于「锁屏放行开关」开启时允许在锁屏态执行的动作（仅媒体键/音量与找手机提示音）。 */
    val allowedWhenLockPolicyEnabled: Boolean = false,
    val permissionHint: String = "无需额外权限",
) {
    TAP_PRESET("tap_preset", "定点单击", QuickGroup.COMMON, requiresAccessibility = true, permissionHint = "需要无障碍服务"),
    DOUBLE_TAP_PRESET("double_tap_preset", "定点双击", QuickGroup.COMMON, requiresAccessibility = true, permissionHint = "需要无障碍服务"),
    LONG_PRESS_PRESET("long_press_preset", "定点长按", QuickGroup.COMMON, requiresAccessibility = true, permissionHint = "需要无障碍服务"),
    SWIPE_PRESET("swipe_preset", "自定滑动/拖动", QuickGroup.COMMON, requiresAccessibility = true, permissionHint = "需要无障碍服务"),
    PINCH_PRESET("pinch_preset", "双指缩放", QuickGroup.COMMON, requiresAccessibility = true, permissionHint = "需要无障碍服务"),

    SCREENSHOT("screenshot", "系统截屏", QuickGroup.TOOLS, requiresAccessibility = true, permissionHint = "需要无障碍服务（Android 9+）"),
    LOCK_SCREEN("lock_screen", "立即锁屏", QuickGroup.TOOLS, defaultConfirmRequired = true, requiresAccessibility = true, permissionHint = "需要无障碍服务（Android 9+）"),

    MEDIA_PLAY("media_play", "播放", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    MEDIA_PAUSE("media_pause", "暂停", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    MEDIA_PLAY_PAUSE("media_play_pause", "播放/暂停", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    MEDIA_STOP("media_stop", "停止播放", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    MEDIA_PREV("media_prev", "上一曲", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    MEDIA_NEXT("media_next", "下一曲", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "无需通知使用权"),
    VOLUME_UP("volume_up", "音量加", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "仅调整媒体音量"),
    VOLUME_DOWN("volume_down", "音量减", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "仅调整媒体音量"),
    VOLUME_MUTE_TOGGLE("volume_mute_toggle", "静音切换", QuickGroup.MEDIA, allowedWhenLockPolicyEnabled = true, permissionHint = "仅调整媒体静音"),

    LAUNCH_APP("launch_app", "启动应用", QuickGroup.APPS, permissionHint = "受后台启动限制，必要时需在手机确认"),
    OPEN_CAMERA("open_camera", "打开相机", QuickGroup.APPS, permissionHint = "仅打开相机界面，受后台启动限制"),
    OPEN_VIDEO("open_video", "打开录像", QuickGroup.APPS, permissionHint = "仅打开录像界面，受后台启动限制"),

    TORCH_TOGGLE("torch_toggle", "手电筒", QuickGroup.TOOLS, permissionHint = "需要闪光灯硬件且相机未被占用"),
    RINGTONE_TOGGLE("ringtone_toggle", "找手机提示音", QuickGroup.TOOLS, allowedWhenLockPolicyEnabled = true, permissionHint = "尊重媒体音量与勿扰模式"),
    VIBRATE("vibrate", "手机振动", QuickGroup.TOOLS, permissionHint = "需要振动硬件与 VIBRATE 权限"),

    MACRO_REF("macro_ref", "组合手势", QuickGroup.APPS, defaultConfirmRequired = true, requiresAccessibility = true, permissionHint = "需要无障碍服务，执行前核对目标");

    val isTouchGesture: Boolean
        get() = this == TAP_PRESET ||
            this == DOUBLE_TAP_PRESET ||
            this == LONG_PRESS_PRESET ||
            this == SWIPE_PRESET ||
            this == PINCH_PRESET ||
            this == MACRO_REF

    val isMediaControl: Boolean
        get() = this == MEDIA_PLAY ||
            this == MEDIA_PAUSE ||
            this == MEDIA_PLAY_PAUSE ||
            this == MEDIA_STOP ||
            this == MEDIA_PREV ||
            this == MEDIA_NEXT ||
            this == VOLUME_UP ||
            this == VOLUME_DOWN ||
            this == VOLUME_MUTE_TOGGLE

    companion object {
        fun fromCode(raw: String?): RemoteActionKind? = entries.firstOrNull { it.code == raw }
    }
}

/** 动作扩展参数（平铺不可变结构，显式 JSON 读写以免疫 R8 混淆）。 */
data class ActionParams(
    val nx: Float = 0.5f,
    val ny: Float = 0.5f,
    /** 单击/滑动/缩放/振动时长（ms）；null 使用引擎默认值。 */
    val durationMs: Long? = null,
    /** 双击间隔（ms）；null 使用引擎默认值。 */
    val gapMs: Long? = null,
    /** 长按持续时间或拖动起点停留时间（ms）；null 使用引擎默认值。 */
    val holdMs: Long? = null,
    /** A5：true = 拖动（起点停留），false = 滑动。 */
    val drag: Boolean = false,
    /** A5：归一化折线点列表（0..1）。 */
    val points: List<GestureEngine.NormalizedPoint> = emptyList(),
    /** A6：true = 双指张开（放大），false = 双指捏合（缩小）。 */
    val zoomIn: Boolean = true,
    /** A6：缩放倍率系数（1.1..3.0）。 */
    val scale: Float = GestureEngine.DEFAULT_PINCH_SCALE,
    /** E1：启动应用包名（仅保存在手机，绝不发往手环 `qpage`）。 */
    val packageName: String = "",
    /** E1：应用显示名。 */
    val appLabel: String = "",
    /** F4：找手机提示音自动停止秒数（默认 30 秒，范围 5..180）。 */
    val autoStopSeconds: Int = DEFAULT_RINGTONE_AUTO_STOP_SEC,
    /** H1：引用的组合手势 ID（轨迹仅保存在手机私有目录）。 */
    val macroId: String = "",
    /** H1：组合手势名称缓存。 */
    val macroName: String = "",
) {
    companion object {
        const val DEFAULT_RINGTONE_AUTO_STOP_SEC = 30
        const val MIN_RINGTONE_AUTO_STOP_SEC = 5
        const val MAX_RINGTONE_AUTO_STOP_SEC = 180
        const val DEFAULT_VIBRATE_MS = 300L
    }
}

/** 动作库条目（单一真源：快捷卡片与五键可同时引用同一 `id`）。 */
data class RemoteAction(
    val id: String,
    val kind: RemoteActionKind,
    val name: String,
    val shortName: String,
    val group: QuickGroup = kind.defaultGroup,
    val confirmRequired: Boolean = kind.defaultConfirmRequired,
    val params: ActionParams = ActionParams(),
    val updatedAtMs: Long = 0L,
) {
    /** 给手环展示的短名称（最多 10 个字符，避免截断或超出帧预算）。 */
    fun watchShortName(): String {
        val base = shortName.trim().ifEmpty { name.trim().ifEmpty { kind.label } }
        return if (base.length > MAX_SHORT_NAME_CHARS) base.substring(0, MAX_SHORT_NAME_CHARS) else base
    }

    /** 面向手机 UI 的简短目标/参数摘要（不包含敏感信息）。 */
    fun targetSummary(): String = when (kind) {
        RemoteActionKind.TAP_PRESET -> "位置 (${pct(params.nx)}, ${pct(params.ny)})"
        RemoteActionKind.DOUBLE_TAP_PRESET -> "双击 (${pct(params.nx)}, ${pct(params.ny)})"
        RemoteActionKind.LONG_PRESS_PRESET ->
            "长按 (${pct(params.nx)}, ${pct(params.ny)}) · ${params.holdMs ?: GestureEngine.DEFAULT_LONG_PRESS_MS}ms"
        RemoteActionKind.SWIPE_PRESET ->
            if (params.drag) "拖动 ${params.points.size} 点" else "滑动 ${params.points.size} 点"
        RemoteActionKind.PINCH_PRESET ->
            if (params.zoomIn) "双指放大 · ${pct(params.nx)}, ${pct(params.ny)}"
            else "双指缩小 · ${pct(params.nx)}, ${pct(params.ny)}"
        RemoteActionKind.LAUNCH_APP -> params.appLabel.ifBlank { params.packageName.ifBlank { "未选择应用" } }
        RemoteActionKind.RINGTONE_TOGGLE -> "自动停止 ${params.autoStopSeconds} 秒"
        RemoteActionKind.VIBRATE -> "时长 ${params.durationMs ?: ActionParams.DEFAULT_VIBRATE_MS}ms"
        RemoteActionKind.MACRO_REF -> params.macroName.ifBlank { "未绑定组合" }
        else -> kind.label
    }

    private fun pct(v: Float): String = "${(v.coerceIn(0f, 1f) * 100f).toInt()}%"

    companion object {
        const val MAX_SHORT_NAME_CHARS = 12
    }
}

/** 快捷控制有序卡片（可跨分组引用同一 [actionId]）。 */
data class QuickCard(
    val id: String,
    val actionId: String,
    val group: QuickGroup,
    val shortName: String = "",
)

/** 解析后的快捷卡片视图。 */
data class ResolvedQuickCard(
    val card: QuickCard,
    val action: RemoteAction,
    val effectiveShortName: String,
)

enum class KeyBindingMode(val code: String, val label: String) {
    /** 保留原默认五键滑动/点击（仅此模式应用旧上下/左右反转）。 */
    DEFAULT("default", "默认"),
    /** 绑定到 [RemoteAction.id]（绝不应用旧上下/左右反转）。 */
    ACTION("action", "自定义动作"),
    /** A7：禁用该键（点按与体感同时停用，不删除快捷动作）。 */
    DISABLED("disabled", "已禁用");

    companion object {
        fun fromCode(raw: String?): KeyBindingMode? = entries.firstOrNull { it.code == raw }
    }
}

data class KeyBinding(
    val key: RemoteKey,
    val mode: KeyBindingMode = KeyBindingMode.DEFAULT,
    val actionId: String? = null,
    /** null 继承动作自身的 `confirmRequired`；非 null 时按该键显式覆盖。 */
    val confirmRequiredOverride: Boolean? = null,
)

/** 删除动作前的引用清单。 */
data class ActionReferences(
    val actionId: String,
    val boundKeys: List<RemoteKey>,
    val cards: List<QuickCard>,
) {
    val isReferenced: Boolean
        get() = boundKeys.isNotEmpty() || cards.isNotEmpty()
}

/** 动作配置全量快照。 */
data class RemoteActionConfigState(
    val configVersion: Int = 1,
    val actions: List<RemoteAction> = emptyList(),
    val cards: List<QuickCard> = emptyList(),
    val bindings: Map<RemoteKey, KeyBinding> = RemoteKey.entries.associateWith { KeyBinding(it) },
    /** 默认 false = 锁屏/息屏拦截全部遥控操作；开启后仅放行媒体键/音量与找手机提示音。 */
    val allowMediaAndRingOnLockScreen: Boolean = false,
) {
    fun actionById(id: String?): RemoteAction? =
        if (id.isNullOrBlank()) null else actions.firstOrNull { it.id == id }

    fun bindingFor(key: RemoteKey): KeyBinding = bindings[key] ?: KeyBinding(key)

    fun effectiveConfirmRequired(binding: KeyBinding, action: RemoteAction): Boolean =
        binding.confirmRequiredOverride ?: action.confirmRequired
}

/** 持久化抽象，便于 JVM 单测使用内存实现。 */
interface RemoteKeyValueStorage {
    fun load(): String?
    fun save(json: String)
}
