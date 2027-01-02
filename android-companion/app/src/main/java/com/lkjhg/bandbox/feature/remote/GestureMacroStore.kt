package com.lkjhg.bandbox.feature.remote

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * H1 组合手势私有仓库（`filesDir/remote_macros/`）。
 *
 * 安全与隐私约定：
 * - 仅保存用户明确确认后的 [GestureMacro]，绝不把录制中的临时轨迹落盘；
 * - 初始化时自动清理任何异常退出遗留的 `.tmp` / `.draft` / `.part` / `.recording` 临时文件；
 * - 全程使用 Gson 树 API 手写序列化，避免 R8 full mode 反射剥离泛型字段，也不往日志输出任何轨迹坐标；
 * - 通过临时文件 + `fsync` + 原子重命名落盘，避免半截文件损坏。
 */
class GestureMacroStore(
    private val macrosDir: File,
) {
    sealed class SaveResult {
        data class Ok(val macro: GestureMacro) : SaveResult()
        data class Error(val message: String) : SaveResult()
    }

    private val lock = Any()
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    private val _macros = MutableStateFlow<List<GestureMacro>>(emptyList())
    val macros: StateFlow<List<GestureMacro>> = _macros.asStateFlow()

    init {
        synchronized(lock) {
            macrosDir.mkdirs()
            clearAllTempFilesLocked()
            _macros.value = loadAllLocked()
        }
    }

    /** 清理异常退出遗留的临时轨迹文件。返回删除数量。 */
    fun clearAllTempFiles(): Int = synchronized(lock) {
        clearAllTempFilesLocked()
    }

    /** 从私有目录重新加载所有合法组合手势，跳过损坏文件。 */
    fun loadAll(): List<GestureMacro> = synchronized(lock) {
        val loaded = loadAllLocked()
        _macros.value = loaded
        loaded
    }

    /** 读取指定 id 的组合手势；非法 id 或不存在时返回 null。 */
    fun get(id: String): GestureMacro? {
        if (!GestureMacroTimeline.isValidId(id)) return null
        return synchronized(lock) {
            _macros.value.firstOrNull { it.id == id }
        }
    }

    /** 仅返回展示/列表摘要（不含坐标点与包名）。 */
    fun summaries(): List<MacroSummary> = _macros.value.map { it.toSummary() }

    /** 校验并原子保存用户确认后的组合手势。 */
    fun save(macro: GestureMacro): SaveResult {
        val sanitized = macro.copy(
            name = GestureMacroTimeline.sanitizeName(macro.name, GestureMacroTimeline.MAX_MACRO_NAME_LEN),
            target = macro.target.copy(
                displayName = GestureMacroTimeline.sanitizeName(
                    macro.target.displayName,
                    GestureMacroTimeline.MAX_TARGET_TEXT_LEN,
                ),
            ),
            steps = macro.steps.map { step ->
                step.copy(
                    label = GestureMacroTimeline.sanitizeName(
                        step.label,
                        GestureMacroTimeline.MAX_STEP_LABEL_LEN,
                    ),
                )
            },
        )
        val validation = GestureMacroTimeline.validateMacro(sanitized)
        if (!validation.ok) {
            return SaveResult.Error(validation.reason ?: "组合手势校验失败")
        }
        return synchronized(lock) {
            if (!macrosDir.exists() && !macrosDir.mkdirs()) {
                return@synchronized SaveResult.Error("无法创建组合手势私有目录")
            }
            val targetFile = fileForId(sanitized.id)
                ?: return@synchronized SaveResult.Error("组合标识非法")
            val json = gson.toJson(toJsonObject(sanitized))
            val ok = writeAtomically(targetFile, json.toByteArray(Charsets.UTF_8))
            if (!ok) {
                return@synchronized SaveResult.Error("写入组合手势失败")
            }
            _macros.value = loadAllLocked()
            SaveResult.Ok(sanitized)
        }
    }

    /** 重命名已保存组合并原子写回。 */
    fun rename(id: String, newName: String, nowMs: Long = System.currentTimeMillis()): SaveResult {
        val existing = get(id) ?: return SaveResult.Error("组合手势不存在")
        val updated = GestureMacroTimeline.rename(existing, newName, nowMs)
            ?: return SaveResult.Error("组合名称不能为空")
        return save(updated)
    }

    /** 删除指定组合手势。 */
    fun delete(id: String): Boolean {
        if (!GestureMacroTimeline.isValidId(id)) return false
        return synchronized(lock) {
            val file = fileForId(id) ?: return@synchronized false
            val deleted = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
            _macros.value = loadAllLocked()
            deleted
        }
    }

    private fun clearAllTempFilesLocked(): Int {
        val files = macrosDir.listFiles() ?: return 0
        var removed = 0
        for (f in files) {
            if (!f.isFile) continue
            if (isTempFile(f.name)) {
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    removed += 1
                }
            }
        }
        return removed
    }

    private fun loadAllLocked(): List<GestureMacro> {
        val files = macrosDir.listFiles() ?: return emptyList()
        val result = ArrayList<GestureMacro>()
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(JSON_SUFFIX)) continue
            if (isTempFile(f.name)) continue
            val macro = runCatching {
                val text = f.readText(Charsets.UTF_8)
                fromJsonObject(JsonParser.parseString(text).asJsonObject)
            }.getOrNull() ?: continue
            val expectedName = "${macro.id}$JSON_SUFFIX"
            if (f.name != expectedName) continue
            if (GestureMacroTimeline.validateMacro(macro).ok) {
                result.add(macro)
            }
        }
        result.sortWith(compareByDescending<GestureMacro> { it.updatedAtMs }.thenBy { it.name })
        return result
    }

    private fun fileForId(id: String): File? {
        if (!GestureMacroTimeline.isValidId(id)) return null
        val file = File(macrosDir, "$id$JSON_SUFFIX")
        return if (file.parentFile?.canonicalPath == macrosDir.canonicalPath) file else null
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val temp = File(target.parentFile, "${target.name}.tmp")
        return try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            true
        } catch (_: Exception) {
            runCatching { temp.delete() }
            false
        }
    }

    private fun isTempFile(name: String): Boolean =
        TEMP_SUFFIXES.any { name.endsWith(it) } || name.startsWith(DRAFT_PREFIX)

    private fun toJsonObject(macro: GestureMacro): JsonObject {
        val targetObj = JsonObject().apply {
            addProperty("targetId", macro.target.targetId)
            addProperty("displayName", macro.target.displayName)
            if (macro.target.packageName != null) {
                addProperty("packageName", macro.target.packageName)
            }
            addProperty("rotation", macro.target.rotation)
            addProperty("widthPx", macro.target.widthPx)
            addProperty("heightPx", macro.target.heightPx)
            addProperty("scope", macro.target.scope.name)
        }
        val stepsArr = JsonArray()
        for (step in macro.steps) {
            val strokesArr = JsonArray()
            for (stroke in step.strokes) {
                val pointsArr = JsonArray()
                for (p in stroke.points) {
                    pointsArr.add(
                        JsonObject().apply {
                            addProperty("nx", p.nx)
                            addProperty("ny", p.ny)
                            addProperty("t", p.tOffsetMs)
                        },
                    )
                }
                strokesArr.add(
                    JsonObject().apply {
                        addProperty("pid", stroke.pointerId)
                        addProperty("startOffsetMs", stroke.startOffsetMs)
                        addProperty("durationMs", stroke.durationMs)
                        add("points", pointsArr)
                    },
                )
            }
            stepsArr.add(
                JsonObject().apply {
                    addProperty("stepId", step.stepId)
                    addProperty("waitBeforeMs", step.waitBeforeMs)
                    if (step.label.isNotEmpty()) {
                        addProperty("label", step.label)
                    }
                    add("strokes", strokesArr)
                },
            )
        }
        return JsonObject().apply {
            addProperty("schemaVersion", macro.schemaVersion)
            addProperty("id", macro.id)
            addProperty("name", macro.name)
            add("target", targetObj)
            add("steps", stepsArr)
            addProperty("createdAtMs", macro.createdAtMs)
            addProperty("updatedAtMs", macro.updatedAtMs)
        }
    }

    private fun fromJsonObject(obj: JsonObject): GestureMacro? {
        val schemaVersion = obj.optInt("schemaVersion") ?: return null
        val id = obj.optString("id") ?: return null
        val name = obj.optString("name") ?: return null
        val createdAtMs = obj.optLong("createdAtMs") ?: return null
        val updatedAtMs = obj.optLong("updatedAtMs") ?: createdAtMs
        val targetObj = obj.optObject("target") ?: return null
        val targetId = targetObj.optString("targetId") ?: return null
        val displayName = targetObj.optString("displayName") ?: return null
        val scopeRaw = targetObj.optString("scope") ?: CaptureScope.IN_APP_PASS_THROUGH.name
        val scope = CaptureScope.entries.firstOrNull { it.name == scopeRaw } ?: return null
        val target = MacroTarget(
            targetId = targetId,
            displayName = displayName,
            packageName = targetObj.optString("packageName"),
            rotation = targetObj.optInt("rotation") ?: GestureEngine.Rotation.ROTATION_0,
            widthPx = targetObj.optInt("widthPx") ?: 0,
            heightPx = targetObj.optInt("heightPx") ?: 0,
            scope = scope,
        )
        val stepsArr = obj.optArray("steps") ?: return null
        val steps = ArrayList<MacroStep>(stepsArr.size())
        for (stepEl in stepsArr) {
            if (!stepEl.isJsonObject) return null
            val stepObj = stepEl.asJsonObject
            val stepId = stepObj.optString("stepId") ?: return null
            val waitBeforeMs = stepObj.optLong("waitBeforeMs") ?: return null
            val label = stepObj.optString("label") ?: ""
            val strokesArr = stepObj.optArray("strokes") ?: return null
            val strokes = ArrayList<MacroStroke>(strokesArr.size())
            for (strokeEl in strokesArr) {
                if (!strokeEl.isJsonObject) return null
                val strokeObj = strokeEl.asJsonObject
                val pid = strokeObj.optInt("pid") ?: return null
                val startOffsetMs = strokeObj.optLong("startOffsetMs") ?: 0L
                val pointsArr = strokeObj.optArray("points") ?: return null
                val points = ArrayList<TouchPoint>(pointsArr.size())
                for (pEl in pointsArr) {
                    if (!pEl.isJsonObject) return null
                    val pObj = pEl.asJsonObject
                    val nx = pObj.optFloat("nx") ?: return null
                    val ny = pObj.optFloat("ny") ?: return null
                    val t = pObj.optLong("t") ?: return null
                    points.add(TouchPoint(nx = nx, ny = ny, tOffsetMs = t))
                }
                val durationMs = strokeObj.optLong("durationMs") ?: MacroStroke.computeDuration(points)
                strokes.add(
                    MacroStroke(
                        pointerId = pid,
                        startOffsetMs = startOffsetMs,
                        points = points,
                        durationMs = durationMs,
                    ),
                )
            }
            steps.add(MacroStep(stepId = stepId, waitBeforeMs = waitBeforeMs, strokes = strokes, label = label))
        }
        return GestureMacro(
            schemaVersion = schemaVersion,
            id = id,
            name = name,
            target = target,
            steps = steps,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
        )
    }

    private fun JsonObject.optObject(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.optArray(key: String): JsonArray? {
        val el = get(key) ?: return null
        return if (el.isJsonArray) el.asJsonArray else null
    }

    private fun JsonObject.optString(key: String): String? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isString) return null
        return el.asString
    }

    private fun JsonObject.optInt(key: String): Int? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
        return runCatching { el.asInt }.getOrNull()
    }

    private fun JsonObject.optLong(key: String): Long? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
        return runCatching { el.asLong }.getOrNull()
    }

    private fun JsonObject.optFloat(key: String): Float? {
        val el = get(key) ?: return null
        if (!el.isJsonPrimitive || !el.asJsonPrimitive.isNumber) return null
        return runCatching { el.asFloat }.getOrNull()
    }

    companion object {
        /** 私有存储子目录名（同步在 backup_rules.xml / data_extraction_rules.xml 排除）。 */
        const val DIR_NAME = "remote_macros"
        private const val JSON_SUFFIX = ".json"
        private const val DRAFT_PREFIX = ".draft"
        private val TEMP_SUFFIXES = listOf(".tmp", ".draft", ".part", ".recording")

        fun fromContext(context: Context): GestureMacroStore =
            GestureMacroStore(File(context.applicationContext.filesDir, DIR_NAME))
    }
}
