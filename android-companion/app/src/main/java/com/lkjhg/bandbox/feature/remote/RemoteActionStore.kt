package com.lkjhg.bandbox.feature.remote

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * 手机遥控动作库、快捷控制卡片与五键绑定的唯一真源。
 *
 * - 使用显式 `JsonObject` / `JsonArray` 读写，免疫 R8 全模式字段混淆；
 * - 每次变更严格递增 `configVersion` 并写入私有存储；
 * - 删除被引用动作时移除相关卡片，并将绑定了该动作的按键置为 [KeyBindingMode.DISABLED]
 *   （绝不静默退回默认滑动，防止误触）；
 * - 禁用某个键（A7）不会删除动作库条目或快捷卡片；
 * - 锁屏策略默认拦截全部；可选开启仅放行媒体键/音量与找手机提示音。
 */
class RemoteActionStore(
    private val storage: RemoteKeyValueStorage,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(loadOrSeed())
    val state: StateFlow<RemoteActionConfigState> = _state.asStateFlow()

    val current: RemoteActionConfigState
        get() = _state.value

    val configVersion: Int
        get() = _state.value.configVersion

    fun actionById(actionId: String?): RemoteAction? = _state.value.actionById(actionId)

    fun bindingFor(key: RemoteKey): KeyBinding = _state.value.bindingFor(key)

    /** 列出所有引用该动作的五键与快捷卡片。 */
    fun referencesOf(actionId: String): ActionReferences {
        val snap = _state.value
        val keys = RemoteKey.entries.filter { k ->
            val b = snap.bindingFor(k)
            b.mode == KeyBindingMode.ACTION && b.actionId == actionId
        }
        val cards = snap.cards.filter { it.actionId == actionId }
        return ActionReferences(actionId = actionId, boundKeys = keys, cards = cards)
    }

    /** 列出引用某条 H1 组合手势的动作及其键/卡片引用。 */
    fun findActionsByMacroId(macroId: String): List<RemoteAction> {
        if (macroId.isBlank()) return emptyList()
        return _state.value.actions.filter {
            it.kind == RemoteActionKind.MACRO_REF && it.params.macroId == macroId
        }
    }

    fun referencesOfMacro(macroId: String): List<ActionReferences> =
        findActionsByMacroId(macroId).map { referencesOf(it.id) }

    /** 创建或更新动作；更新短名时同步更新沿用旧默认短名的快捷卡片。 */
    fun upsertAction(action: RemoteAction): RemoteAction {
        return mutate { prev ->
            val id = action.id.ifBlank { newId("act") }
            val normalized = action.copy(
                id = id,
                name = action.name.trim().ifEmpty { action.kind.label },
                shortName = action.shortName.trim()
                    .ifEmpty { action.name.trim().ifEmpty { action.kind.label } }
                    .take(RemoteAction.MAX_SHORT_NAME_CHARS),
                updatedAtMs = clock(),
            )
            val existingIdx = prev.actions.indexOfFirst { it.id == id }
            val nextActions = prev.actions.toMutableList()
            val oldShort: String? = if (existingIdx >= 0) {
                val old = nextActions[existingIdx]
                nextActions[existingIdx] = normalized
                old.shortName
            } else {
                nextActions.add(normalized)
                null
            }
            val nextCards = if (oldShort != null && oldShort != normalized.shortName) {
                prev.cards.map { c ->
                    if (c.actionId == id && (c.shortName.isBlank() || c.shortName == oldShort)) {
                        c.copy(shortName = normalized.shortName)
                    } else {
                        c
                    }
                }
            } else {
                prev.cards
            }
            prev.copy(actions = nextActions, cards = nextCards)
        }.let { _state.value.actionById(action.id) ?: it }
    }

    /** 快捷创建并可选加入快捷控制列表（返回创建的动作）。 */
    fun createAction(
        kind: RemoteActionKind,
        name: String,
        shortName: String = name,
        group: QuickGroup = kind.defaultGroup,
        confirmRequired: Boolean = kind.defaultConfirmRequired,
        params: ActionParams = ActionParams(),
        addCard: Boolean = true,
    ): RemoteAction {
        val actionId = newId("act")
        val action = RemoteAction(
            id = actionId,
            kind = kind,
            name = name.trim().ifEmpty { kind.label },
            shortName = shortName.trim().ifEmpty { name.trim().ifEmpty { kind.label } }
                .take(RemoteAction.MAX_SHORT_NAME_CHARS),
            group = group,
            confirmRequired = confirmRequired,
            params = params,
            updatedAtMs = clock(),
        )
        mutate { prev ->
            val nextActions = prev.actions + action
            val nextCards = if (addCard) {
                prev.cards + QuickCard(
                    id = newId("card"),
                    actionId = action.id,
                    group = group,
                    shortName = action.shortName,
                )
            } else {
                prev.cards
            }
            prev.copy(actions = nextActions, cards = nextCards)
        }
        return _state.value.actionById(actionId) ?: action
    }

    /**
     * 安全删除动作：移除所有引用该动作的快捷卡片，并将所有绑定该动作的按键置为
     * [KeyBindingMode.DISABLED]（绝不退回默认滑动）。返回删除前的引用快照。
     */
    fun deleteAction(actionId: String): ActionReferences {
        lateinit var refs: ActionReferences
        mutate { prev ->
            val keys = RemoteKey.entries.filter { k ->
                val b = prev.bindingFor(k)
                b.mode == KeyBindingMode.ACTION && b.actionId == actionId
            }
            val cards = prev.cards.filter { it.actionId == actionId }
            refs = ActionReferences(actionId = actionId, boundKeys = keys, cards = cards)
            if (prev.actionById(actionId) == null && keys.isEmpty() && cards.isEmpty()) {
                return@mutate null
            }
            val nextBindings = prev.bindings.toMutableMap()
            for (k in keys) {
                nextBindings[k] = KeyBinding(
                    key = k,
                    mode = KeyBindingMode.DISABLED,
                    actionId = null,
                    confirmRequiredOverride = null,
                )
            }
            prev.copy(
                actions = prev.actions.filterNot { it.id == actionId },
                cards = prev.cards.filterNot { it.actionId == actionId },
                bindings = nextBindings,
            )
        }
        return refs
    }

    /** 删除某 H1 组合手势关联的全部引用动作（并将相关按键置为 DISABLED）。 */
    fun deleteActionsByMacroId(macroId: String): List<ActionReferences> {
        val ids = findActionsByMacroId(macroId).map { it.id }
        return ids.map { deleteAction(it) }
    }

    /** 更新 H1 组合手势重命名后的动作名称缓存。 */
    fun syncMacroName(macroId: String, newName: String) {
        if (macroId.isBlank()) return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        mutate { prev ->
            var changed = false
            val nextActions = prev.actions.map { act ->
                if (act.kind == RemoteActionKind.MACRO_REF && act.params.macroId == macroId) {
                    changed = true
                    act.copy(
                        name = trimmed,
                        shortName = trimmed.take(RemoteAction.MAX_SHORT_NAME_CHARS),
                        params = act.params.copy(macroName = trimmed),
                        updatedAtMs = clock(),
                    )
                } else {
                    act
                }
            }
            if (!changed) return@mutate null
            val renamedById = nextActions.associateBy { it.id }
            val nextCards = prev.cards.map { c ->
                val updated = renamedById[c.actionId]
                val old = prev.actionById(c.actionId)
                if (updated != null && old != null && updated.shortName != old.shortName &&
                    (c.shortName.isBlank() || c.shortName == old.shortName)
                ) {
                    c.copy(shortName = updated.shortName)
                } else {
                    c
                }
            }
            prev.copy(actions = nextActions, cards = nextCards)
        }
    }

    // ---- 快捷控制卡片 CRUD 与排序 ----

    fun addCard(actionId: String, group: QuickGroup? = null, shortName: String = ""): QuickCard? {
        var created: QuickCard? = null
        mutate { prev ->
            val action = prev.actionById(actionId) ?: return@mutate null
            val card = QuickCard(
                id = newId("card"),
                actionId = actionId,
                group = group ?: action.group,
                shortName = shortName.trim().ifEmpty { action.shortName }
                    .take(RemoteAction.MAX_SHORT_NAME_CHARS),
            )
            created = card
            prev.copy(cards = prev.cards + card)
        }
        return created
    }

    fun removeCard(cardId: String): Boolean {
        var removed = false
        mutate { prev ->
            val nextCards = prev.cards.filterNot { it.id == cardId }
            if (nextCards.size == prev.cards.size) return@mutate null
            removed = true
            prev.copy(cards = nextCards)
        }
        return removed
    }

    fun renameCard(cardId: String, shortName: String): Boolean {
        val trimmed = shortName.trim().take(RemoteAction.MAX_SHORT_NAME_CHARS)
        if (trimmed.isEmpty()) return false
        var updated = false
        mutate { prev ->
            val idx = prev.cards.indexOfFirst { it.id == cardId }
            if (idx < 0) return@mutate null
            val nextCards = prev.cards.toMutableList()
            nextCards[idx] = nextCards[idx].copy(shortName = trimmed)
            updated = true
            prev.copy(cards = nextCards)
        }
        return updated
    }

    /** 在同一分组内上移（delta < 0）或下移（delta > 0）一张卡片。 */
    fun moveCardInGroup(cardId: String, delta: Int): Boolean {
        if (delta == 0) return false
        var moved = false
        mutate { prev ->
            val target = prev.cards.firstOrNull { it.id == cardId } ?: return@mutate null
            val groupIndices = prev.cards.mapIndexedNotNull { idx, c ->
                if (c.group == target.group) idx else null
            }
            val posInGroup = groupIndices.indexOfFirst { prev.cards[it].id == cardId }
            val newPosInGroup = (posInGroup + delta).coerceIn(0, groupIndices.lastIndex)
            if (posInGroup < 0 || newPosInGroup == posInGroup) return@mutate null
            val nextCards = prev.cards.toMutableList()
            val fromIdx = groupIndices[posInGroup]
            val toIdx = groupIndices[newPosInGroup]
            val tmp = nextCards[fromIdx]
            nextCards[fromIdx] = nextCards[toIdx]
            nextCards[toIdx] = tmp
            moved = true
            prev.copy(cards = nextCards)
        }
        return moved
    }

    fun quickCardsForGroup(group: QuickGroup): List<ResolvedQuickCard> {
        val snap = _state.value
        val byId = snap.actions.associateBy { it.id }
        return snap.cards.mapNotNull { card ->
            if (card.group != group) return@mapNotNull null
            val action = byId[card.actionId] ?: return@mapNotNull null
            val effective = card.shortName.trim()
                .ifEmpty { action.watchShortName() }
                .take(RemoteAction.MAX_SHORT_NAME_CHARS)
            ResolvedQuickCard(card, action, effective)
        }
    }

    fun allResolvedQuickCards(): List<ResolvedQuickCard> {
        val snap = _state.value
        val byId = snap.actions.associateBy { it.id }
        return snap.cards.mapNotNull { card ->
            val action = byId[card.actionId] ?: return@mapNotNull null
            val effective = card.shortName.trim()
                .ifEmpty { action.watchShortName() }
                .take(RemoteAction.MAX_SHORT_NAME_CHARS)
            ResolvedQuickCard(card, action, effective)
        }
    }

    // ---- 五键绑定 ----

    fun bindKeyToAction(
        key: RemoteKey,
        actionId: String,
        confirmRequiredOverride: Boolean? = null,
    ): Boolean {
        var ok = false
        mutate { prev ->
            if (prev.actionById(actionId) == null) return@mutate null
            val nextBindings = prev.bindings.toMutableMap()
            nextBindings[key] = KeyBinding(
                key = key,
                mode = KeyBindingMode.ACTION,
                actionId = actionId,
                confirmRequiredOverride = confirmRequiredOverride,
            )
            ok = true
            prev.copy(bindings = nextBindings)
        }
        return ok
    }

    fun setKeyConfirmOverride(key: RemoteKey, confirmRequiredOverride: Boolean?): Boolean {
        var ok = false
        mutate { prev ->
            val existing = prev.bindingFor(key)
            if (existing.mode != KeyBindingMode.ACTION) return@mutate null
            val nextBindings = prev.bindings.toMutableMap()
            nextBindings[key] = existing.copy(confirmRequiredOverride = confirmRequiredOverride)
            ok = true
            prev.copy(bindings = nextBindings)
        }
        return ok
    }

    /** A7：禁用该键（点按与体感同时停用），不删除任何动作或快捷卡片。 */
    fun disableKey(key: RemoteKey) {
        mutate { prev ->
            val existing = prev.bindingFor(key)
            if (existing.mode == KeyBindingMode.DISABLED) return@mutate null
            val nextBindings = prev.bindings.toMutableMap()
            nextBindings[key] = KeyBinding(key = key, mode = KeyBindingMode.DISABLED)
            prev.copy(bindings = nextBindings)
        }
    }

    fun resetKeyToDefault(key: RemoteKey) {
        mutate { prev ->
            val existing = prev.bindingFor(key)
            if (existing.mode == KeyBindingMode.DEFAULT) return@mutate null
            val nextBindings = prev.bindings.toMutableMap()
            nextBindings[key] = KeyBinding(key = key, mode = KeyBindingMode.DEFAULT)
            prev.copy(bindings = nextBindings)
        }
    }

    /** 全部恢复默认五键映射（不动幅度 / 时长等 [RemotePrefs] 参数）。 */
    fun resetAllKeysToDefault() {
        mutate { prev ->
            val defaults = RemoteKey.entries.associateWith { KeyBinding(it, KeyBindingMode.DEFAULT) }
            if (prev.bindings == defaults) return@mutate null
            prev.copy(bindings = defaults)
        }
    }

    // ---- 锁屏策略 ----

    fun setAllowMediaAndRingOnLockScreen(allow: Boolean) {
        mutate { prev ->
            if (prev.allowMediaAndRingOnLockScreen == allow) return@mutate null
            prev.copy(allowMediaAndRingOnLockScreen = allow)
        }
    }

    // ---- 内部持久化 ----

    private fun mutate(transform: (RemoteActionConfigState) -> RemoteActionConfigState?): RemoteAction {
        synchronized(lock) {
            val prev = _state.value
            val candidate = transform(prev) ?: return prev.actions.firstOrNull()
                ?: RemoteAction("noop", RemoteActionKind.SCREENSHOT, "空", "空")
            val next = candidate.copy(configVersion = prev.configVersion + 1)
            storage.save(encode(next))
            _state.value = next
            return next.actions.lastOrNull()
                ?: RemoteAction("noop", RemoteActionKind.SCREENSHOT, "空", "空")
        }
    }

    private fun loadOrSeed(): RemoteActionConfigState {
        val raw = runCatching { storage.load() }.getOrNull()
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { decode(raw) }.getOrNull()
            if (parsed != null) return parsed
        }
        val seeded = defaultSeed(clock())
        runCatching { storage.save(encode(seeded)) }
        return seeded
    }

    companion object {
        private const val PREFS_NAME = "bandbox_remote_actions"
        private const val KEY_JSON = "config_json"
        private const val SCHEMA_VERSION = 1

        private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

        fun create(context: Context): RemoteActionStore {
            val prefs: SharedPreferences =
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return RemoteActionStore(
                storage = object : RemoteKeyValueStorage {
                    override fun load(): String? = prefs.getString(KEY_JSON, null)
                    override fun save(json: String) {
                        prefs.edit().putString(KEY_JSON, json).apply()
                    }
                },
            )
        }

        fun newId(prefix: String): String =
            "$prefix-${UUID.randomUUID().toString().replace("-", "").take(10)}"

        /** 首次安装默认预设（按方案 §2 分组）。 */
        fun defaultSeed(nowMs: Long = 0L): RemoteActionConfigState {
            val actions = listOf(
                RemoteAction("act_screenshot", RemoteActionKind.SCREENSHOT, "系统截屏", "截屏", QuickGroup.TOOLS, false, updatedAtMs = nowMs),
                RemoteAction("act_lock_screen", RemoteActionKind.LOCK_SCREEN, "立即锁屏", "锁屏", QuickGroup.TOOLS, true, updatedAtMs = nowMs),
                RemoteAction("act_torch", RemoteActionKind.TORCH_TOGGLE, "手电筒", "手电筒", QuickGroup.TOOLS, false, updatedAtMs = nowMs),
                RemoteAction("act_ringtone", RemoteActionKind.RINGTONE_TOGGLE, "找手机提示音", "找手机", QuickGroup.TOOLS, false, ActionParams(autoStopSeconds = 30), nowMs),
                RemoteAction("act_vibrate", RemoteActionKind.VIBRATE, "手机振动", "振动", QuickGroup.TOOLS, false, ActionParams(durationMs = ActionParams.DEFAULT_VIBRATE_MS), nowMs),
                RemoteAction("act_media_prev", RemoteActionKind.MEDIA_PREV, "上一曲", "上一曲", QuickGroup.MEDIA, false, updatedAtMs = nowMs),
                RemoteAction("act_media_toggle", RemoteActionKind.MEDIA_PLAY_PAUSE, "播放/暂停", "播放暂停", QuickGroup.MEDIA, false, updatedAtMs = nowMs),
                RemoteAction("act_media_next", RemoteActionKind.MEDIA_NEXT, "下一曲", "下一曲", QuickGroup.MEDIA, false, updatedAtMs = nowMs),
                RemoteAction("act_vol_down", RemoteActionKind.VOLUME_DOWN, "音量减", "音量减", QuickGroup.MEDIA, false, updatedAtMs = nowMs),
                RemoteAction("act_vol_up", RemoteActionKind.VOLUME_UP, "音量加", "音量加", QuickGroup.MEDIA, false, updatedAtMs = nowMs),
                RemoteAction("act_camera", RemoteActionKind.OPEN_CAMERA, "打开相机", "打开相机", QuickGroup.APPS, false, updatedAtMs = nowMs),
                RemoteAction("act_video", RemoteActionKind.OPEN_VIDEO, "打开录像", "打开录像", QuickGroup.APPS, false, updatedAtMs = nowMs),
            )
            val cards = listOf(
                // 常用
                QuickCard("card_c_ss", "act_screenshot", QuickGroup.COMMON, "截屏"),
                QuickCard("card_c_pp", "act_media_toggle", QuickGroup.COMMON, "播放暂停"),
                QuickCard("card_c_torch", "act_torch", QuickGroup.COMMON, "手电筒"),
                QuickCard("card_c_cam", "act_camera", QuickGroup.COMMON, "打开相机"),
                // 媒体
                QuickCard("card_m_prev", "act_media_prev", QuickGroup.MEDIA, "上一曲"),
                QuickCard("card_m_pp", "act_media_toggle", QuickGroup.MEDIA, "播放暂停"),
                QuickCard("card_m_next", "act_media_next", QuickGroup.MEDIA, "下一曲"),
                QuickCard("card_m_vdn", "act_vol_down", QuickGroup.MEDIA, "音量减"),
                QuickCard("card_m_vup", "act_vol_up", QuickGroup.MEDIA, "音量加"),
                // 手机工具
                QuickCard("card_t_ss", "act_screenshot", QuickGroup.TOOLS, "截屏"),
                QuickCard("card_t_lock", "act_lock_screen", QuickGroup.TOOLS, "锁屏"),
                QuickCard("card_t_torch", "act_torch", QuickGroup.TOOLS, "手电筒"),
                QuickCard("card_t_ring", "act_ringtone", QuickGroup.TOOLS, "找手机"),
                QuickCard("card_t_vib", "act_vibrate", QuickGroup.TOOLS, "振动"),
                // 应用和组合
                QuickCard("card_a_cam", "act_camera", QuickGroup.APPS, "打开相机"),
                QuickCard("card_a_vid", "act_video", QuickGroup.APPS, "打开录像"),
            )
            return RemoteActionConfigState(
                configVersion = 1,
                actions = actions,
                cards = cards,
                bindings = RemoteKey.entries.associateWith { KeyBinding(it, KeyBindingMode.DEFAULT) },
                allowMediaAndRingOnLockScreen = false,
            )
        }

        internal fun encode(state: RemoteActionConfigState): String {
            val root = JsonObject()
            root.addProperty("schema", SCHEMA_VERSION)
            root.addProperty("configVersion", state.configVersion)
            root.addProperty("allowLockMediaRing", state.allowMediaAndRingOnLockScreen)

            val actionsArr = JsonArray()
            for (act in state.actions) {
                val obj = JsonObject()
                obj.addProperty("id", act.id)
                obj.addProperty("kind", act.kind.code)
                obj.addProperty("name", act.name)
                obj.addProperty("shortName", act.shortName)
                obj.addProperty("group", act.group.wire)
                obj.addProperty("confirm", act.confirmRequired)
                obj.addProperty("updatedAtMs", act.updatedAtMs)
                obj.add("params", encodeParams(act.params))
                actionsArr.add(obj)
            }
            root.add("actions", actionsArr)

            val cardsArr = JsonArray()
            for (card in state.cards) {
                val obj = JsonObject()
                obj.addProperty("id", card.id)
                obj.addProperty("actionId", card.actionId)
                obj.addProperty("group", card.group.wire)
                obj.addProperty("shortName", card.shortName)
                cardsArr.add(obj)
            }
            root.add("cards", cardsArr)

            val bindingsObj = JsonObject()
            for (key in RemoteKey.entries) {
                val b = state.bindingFor(key)
                val obj = JsonObject()
                obj.addProperty("mode", b.mode.code)
                if (b.actionId != null) obj.addProperty("actionId", b.actionId)
                if (b.confirmRequiredOverride != null) obj.addProperty("confirm", b.confirmRequiredOverride)
                bindingsObj.add(key.wire, obj)
            }
            root.add("bindings", bindingsObj)
            return gson.toJson(root)
        }

        internal fun decode(raw: String): RemoteActionConfigState? {
            val el = JsonParser.parseString(raw)
            if (!el.isJsonObject) return null
            val root = el.asJsonObject
            val configVersion = root.intOr("configVersion", 1).coerceAtLeast(1)
            val allowLock = root.boolOr("allowLockMediaRing", false)

            val actions = ArrayList<RemoteAction>()
            val actionsArr = root.getAsJsonArray("actions")
            if (actionsArr != null) {
                for (item in actionsArr) {
                    if (!item.isJsonObject) continue
                    val obj = item.asJsonObject
                    val id = obj.strOrNull("id")?.takeIf { it.isNotBlank() } ?: continue
                    val kind = RemoteActionKind.fromCode(obj.strOrNull("kind")) ?: continue
                    val name = obj.strOrNull("name").orEmpty().ifBlank { kind.label }
                    val shortName = obj.strOrNull("shortName").orEmpty().ifBlank { name }
                    val group = QuickGroup.fromWire(obj.strOrNull("group")) ?: kind.defaultGroup
                    val confirm = obj.boolOr("confirm", kind.defaultConfirmRequired)
                    val updatedAt = obj.longOr("updatedAtMs", 0L)
                    val params = obj.getAsJsonObject("params")?.let(::decodeParams) ?: ActionParams()
                    actions.add(RemoteAction(id, kind, name, shortName, group, confirm, params, updatedAt))
                }
            }
            val validActionIds = actions.map { it.id }.toSet()

            val cards = ArrayList<QuickCard>()
            val cardsArr = root.getAsJsonArray("cards")
            if (cardsArr != null) {
                for (item in cardsArr) {
                    if (!item.isJsonObject) continue
                    val obj = item.asJsonObject
                    val id = obj.strOrNull("id")?.takeIf { it.isNotBlank() } ?: continue
                    val actionId = obj.strOrNull("actionId")?.takeIf { it in validActionIds } ?: continue
                    val group = QuickGroup.fromWire(obj.strOrNull("group")) ?: QuickGroup.COMMON
                    val shortName = obj.strOrNull("shortName").orEmpty()
                    cards.add(QuickCard(id, actionId, group, shortName))
                }
            }

            val bindings = LinkedHashMap<RemoteKey, KeyBinding>()
            val bindingsObj = root.getAsJsonObject("bindings")
            for (key in RemoteKey.entries) {
                val obj = bindingsObj?.getAsJsonObject(key.wire)
                if (obj == null) {
                    bindings[key] = KeyBinding(key, KeyBindingMode.DEFAULT)
                    continue
                }
                val mode = KeyBindingMode.fromCode(obj.strOrNull("mode")) ?: KeyBindingMode.DEFAULT
                val actionId = obj.strOrNull("actionId")
                val confirmOverride = obj.boolOrNull("confirm")
                // 若引用的动作已不存在，安全降级为 DISABLED（绝不退回默认滑动）。
                bindings[key] = if (mode == KeyBindingMode.ACTION && (actionId == null || actionId !in validActionIds)) {
                    KeyBinding(key, KeyBindingMode.DISABLED)
                } else {
                    KeyBinding(key, mode, if (mode == KeyBindingMode.ACTION) actionId else null, confirmOverride)
                }
            }
            return RemoteActionConfigState(
                configVersion = configVersion,
                actions = actions,
                cards = cards,
                bindings = bindings,
                allowMediaAndRingOnLockScreen = allowLock,
            )
        }

        private fun encodeParams(p: ActionParams): JsonObject {
            val obj = JsonObject()
            obj.addProperty("nx", p.nx)
            obj.addProperty("ny", p.ny)
            if (p.durationMs != null) obj.addProperty("durationMs", p.durationMs)
            if (p.gapMs != null) obj.addProperty("gapMs", p.gapMs)
            if (p.holdMs != null) obj.addProperty("holdMs", p.holdMs)
            obj.addProperty("drag", p.drag)
            if (p.points.isNotEmpty()) {
                val arr = JsonArray()
                for (pt in p.points) {
                    val po = JsonObject()
                    po.addProperty("nx", pt.nx)
                    po.addProperty("ny", pt.ny)
                    po.addProperty("t", pt.tOffsetMs)
                    arr.add(po)
                }
                obj.add("points", arr)
            }
            obj.addProperty("zoomIn", p.zoomIn)
            obj.addProperty("scale", p.scale)
            if (p.packageName.isNotEmpty()) obj.addProperty("packageName", p.packageName)
            if (p.appLabel.isNotEmpty()) obj.addProperty("appLabel", p.appLabel)
            obj.addProperty("autoStopSeconds", p.autoStopSeconds)
            if (p.macroId.isNotEmpty()) obj.addProperty("macroId", p.macroId)
            if (p.macroName.isNotEmpty()) obj.addProperty("macroName", p.macroName)
            return obj
        }

        private fun decodeParams(obj: JsonObject): ActionParams {
            val points = ArrayList<GestureEngine.NormalizedPoint>()
            val arr = obj.getAsJsonArray("points")
            if (arr != null) {
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val po = el.asJsonObject
                    val nx = po.floatOr("nx", Float.NaN)
                    val ny = po.floatOr("ny", Float.NaN)
                    if (nx.isFinite() && ny.isFinite()) {
                        points.add(GestureEngine.NormalizedPoint(nx, ny, po.longOr("t", 0L)))
                    }
                }
            }
            return ActionParams(
                nx = obj.floatOr("nx", 0.5f),
                ny = obj.floatOr("ny", 0.5f),
                durationMs = obj.longOrNull("durationMs"),
                gapMs = obj.longOrNull("gapMs"),
                holdMs = obj.longOrNull("holdMs"),
                drag = obj.boolOr("drag", false),
                points = points,
                zoomIn = obj.boolOr("zoomIn", true),
                scale = obj.floatOr("scale", GestureEngine.DEFAULT_PINCH_SCALE),
                packageName = obj.strOrNull("packageName").orEmpty(),
                appLabel = obj.strOrNull("appLabel").orEmpty(),
                autoStopSeconds = obj.intOr("autoStopSeconds", ActionParams.DEFAULT_RINGTONE_AUTO_STOP_SEC)
                    .coerceIn(ActionParams.MIN_RINGTONE_AUTO_STOP_SEC, ActionParams.MAX_RINGTONE_AUTO_STOP_SEC),
                macroId = obj.strOrNull("macroId").orEmpty(),
                macroName = obj.strOrNull("macroName").orEmpty(),
            )
        }

        private fun JsonObject.strOrNull(k: String): String? =
            get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

        private fun JsonObject.boolOr(k: String, default: Boolean): Boolean =
            boolOrNull(k) ?: default

        private fun JsonObject.boolOrNull(k: String): Boolean? =
            get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

        private fun JsonObject.intOr(k: String, default: Int): Int =
            get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: default

        private fun JsonObject.longOr(k: String, default: Long): Long =
            longOrNull(k) ?: default

        private fun JsonObject.longOrNull(k: String): Long? =
            get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong

        private fun JsonObject.floatOr(k: String, default: Float): Float =
            get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat ?: default
    }
}
