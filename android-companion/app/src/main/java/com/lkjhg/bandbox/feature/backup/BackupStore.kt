package com.lkjhg.bandbox.feature.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一条历史备份索引记录。
 *
 * 只保存展示用元数据，绝不保存快照正文；[BackupStore] 的界面 / 日志一律不打印
 * TOTP secret 或备份正文。
 *
 * @param id 索引内唯一 id（删除 / 导出 / 恢复都用它定位）。
 * @param fileName 私有目录下的快照文件名（`bandbox_backup_<yyyyMMdd_HHmmss>.json`）。
 * @param exportedAt 快照时间戳（毫秒，来自快照 `exportedAt`）。
 * @param deviceProfile 来源机型 profile id（如 `band10`），快照字段。
 * @param deviceName 接收备份时小米穿戴 SDK 上报的设备名（如「小米手环 10」）；
 *   导入的文件没有运行期设备名，留空由 profile id 回退展示。
 * @param appVersion 手环端快应用版本名。
 * @param totalBytes 快照 JSON 的 UTF-8 字节数。
 * @param notesCount / lyricsCount 笔记本 / 歌词本条目数。
 * @param otpCount TOTP 账户数（取自 `kv.otp.accounts`）。
 */
data class BackupEntry(
    val id: String = "",
    val fileName: String = "",
    val exportedAt: Long = 0L,
    val deviceProfile: String = "",
    val deviceName: String = "",
    val appVersion: String = "",
    val totalBytes: Long = 0L,
    val notesCount: Int = 0,
    val lyricsCount: Int = 0,
    val otpCount: Int = 0,
)

/**
 * 备份文件读写抽象。
 *
 * 路径操作（私有目录内的快照与索引）与 SAF Uri 操作分开，方便纯 JVM 单测：
 * 测试用 [FileBackupStorage] + 临时目录，或注入内存实现。
 */
interface BackupStoreIO {

    fun mkdirs(dir: String): Boolean

    fun exists(path: String): Boolean

    fun read(path: String): ByteArray?

    fun write(path: String, bytes: ByteArray): Boolean

    fun delete(path: String): Boolean

    fun list(dir: String): List<String>

    /** 读取 SAF Uri（导入）；不支持的实现返回 null。 */
    fun readUri(uri: String): ByteArray?

    /** 写入 SAF Uri（导出）；不支持的实现返回 false。 */
    fun writeUri(uri: String, bytes: ByteArray): Boolean

    /** SAF 展示名（仅用于命名参考，不参与存储）。 */
    fun displayName(uri: String): String?
}

/**
 * 基于 `java.io.File` 的实现，路径相对 [root]。
 *
 * 只处理私有目录内的路径操作，SAF Uri 直接不支持 —— 生产环境用
 * [SafBackupStorage]（路径仍走这里，Uri 走 ContentResolver）。
 */
class FileBackupStorage(private val root: File) : BackupStoreIO {

    private fun resolve(path: String): File = File(root, path)

    override fun mkdirs(dir: String): Boolean {
        val f = resolve(dir)
        return f.mkdirs() || f.isDirectory
    }

    override fun exists(path: String): Boolean = resolve(path).isFile

    override fun read(path: String): ByteArray? =
        runCatching { resolve(path).readBytes() }.getOrNull()

    override fun write(path: String, bytes: ByteArray): Boolean = runCatching {
        val f = resolve(path)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        true
    }.getOrDefault(false)

    override fun delete(path: String): Boolean =
        runCatching { resolve(path).delete() }.getOrDefault(false)

    override fun list(dir: String): List<String> =
        resolve(dir).listFiles()?.map { it.name }?.sorted() ?: emptyList()

    override fun readUri(uri: String): ByteArray? = null

    override fun writeUri(uri: String, bytes: ByteArray): Boolean = false

    override fun displayName(uri: String): String? = null
}

/**
 * 生产实现：路径走 [FileBackupStorage]，SAF Uri 走 `ContentResolver`。
 *
 * 只在 App 私有目录落盘；导出 / 导入由用户在 SAF 选择器里指定目标。
 */
class SafBackupStorage(
    private val context: Context,
    root: File,
) : BackupStoreIO {

    private val files = FileBackupStorage(root)

    override fun mkdirs(dir: String): Boolean = files.mkdirs(dir)

    override fun exists(path: String): Boolean = files.exists(path)

    override fun read(path: String): ByteArray? = files.read(path)

    override fun write(path: String, bytes: ByteArray): Boolean = files.write(path, bytes)

    override fun delete(path: String): Boolean = files.delete(path)

    override fun list(dir: String): List<String> = files.list(dir)

    override fun readUri(uri: String): ByteArray? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
    }.getOrNull()

    override fun writeUri(uri: String, bytes: ByteArray): Boolean = runCatching {
        val out = context.contentResolver.openOutputStream(Uri.parse(uri)) ?: return false
        out.use {
            it.write(bytes)
            it.flush()
        }
        true
    }.getOrDefault(false)

    override fun displayName(uri: String): String? = runCatching {
        context.contentResolver.query(Uri.parse(uri), null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()
}

/**
 * 备份仓库：私有 `filesDir/backups/` 下每份快照一个 JSON 文件 + `index.json` 索引。
 *
 * - 不引入 Room / DataStore，索引就是一个 Gson 序列化的小 JSON 文件；
 * - 只落 App 私有目录，不写公共目录；
 * - 所有方法同步串行（[@Synchronized]），调用方在 IO 线程执行即可。
 */
class BackupStore(
    private val io: BackupStoreIO,
    private val dirName: String = DEFAULT_DIR,
    private val indexFileName: String = INDEX_FILE_NAME,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val gson: Gson = defaultGson(),
) {

    private val idCounter = AtomicInteger(0)

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /** 全部快照，按 [BackupEntry.exportedAt] 倒序；索引里文件已丢失的条目顺手清理。 */
    @Synchronized
    fun list(): List<BackupEntry> {
        val entries = readIndex()
        val alive = entries.filter { io.exists(pathOf(it.fileName)) }
        if (alive.size != entries.size) writeIndex(alive)
        return alive.sortedWith(compareByDescending<BackupEntry> { it.exportedAt }.thenBy { it.fileName })
    }

    /** 读取某份快照的原始字节；不存在返回 null。 */
    @Synchronized
    fun read(id: String): ByteArray? {
        val entry = readIndex().firstOrNull { it.id == id } ?: return null
        return io.read(pathOf(entry.fileName))
    }

    /** 单份快照元数据（不含正文）。 */
    @Synchronized
    fun entry(id: String): BackupEntry? = readIndex().firstOrNull { it.id == id }

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    /**
     * 保存一份已校验的快照 JSON，返回索引条目。
     *
     * [sourceDeviceName] 是接收备份时小米穿戴上报的设备名（可为空），只进索引展示，
     * 不改快照字节。校验失败（坏 schema / 坏结构）不会落盘；写盘失败返回 [Result.failure]。
     */
    @Synchronized
    fun saveSnapshot(json: String, sourceDeviceName: String = ""): Result<BackupEntry> {
        val parsed = parseObject(json)
            ?: return Result.failure(IllegalArgumentException(BackupProtocol.ERRORS.BAD_SNAPSHOT))
        when (val v = BackupProtocol.validateSnapshot(parsed)) {
            is BackupProtocol.Validation.Fail ->
                return Result.failure(IllegalArgumentException(v.reason))
            is BackupProtocol.Validation.Ok -> Unit
        }
        val fileName = newFileName()
        val bytes = json.toByteArray(Charsets.UTF_8)
        if (!io.write(pathOf(fileName), bytes)) {
            return Result.failure(IllegalStateException(BackupProtocol.ERRORS.WRITE_FAILED))
        }
        val entry = entryOf(parsed, fileName, bytes.size.toLong(), clock(), sourceDeviceName)
        appendIndex(entry)
        return Result.success(entry)
    }

    /** 从 SAF Uri 导入：读取 → 校验 → 复制进私有目录并登记索引。 */
    @Synchronized
    fun importFrom(uri: String, sourceDeviceName: String = ""): Result<BackupEntry> {
        val bytes = io.readUri(uri)
            ?: return Result.failure(IllegalStateException("读取所选备份失败"))
        val json = String(bytes, Charsets.UTF_8)
        val parsed = parseObject(json)
            ?: return Result.failure(IllegalArgumentException(BackupProtocol.ERRORS.BAD_SNAPSHOT))
        when (val v = BackupProtocol.validateSnapshot(parsed)) {
            is BackupProtocol.Validation.Fail ->
                return Result.failure(IllegalArgumentException(v.reason))
            is BackupProtocol.Validation.Ok -> Unit
        }
        val fileName = newFileName()
        if (!io.write(pathOf(fileName), bytes)) {
            return Result.failure(IllegalStateException(BackupProtocol.ERRORS.WRITE_FAILED))
        }
        val entry = entryOf(parsed, fileName, bytes.size.toLong(), clock(), sourceDeviceName)
        appendIndex(entry)
        return Result.success(entry)
    }

    /** 导出某份快照到 SAF Uri（原样字节拷贝）。 */
    @Synchronized
    fun exportTo(uri: String, id: String): Result<Unit> {
        val entry = readIndex().firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("找不到该快照"))
        val bytes = io.read(pathOf(entry.fileName))
            ?: return Result.failure(IllegalStateException(BackupProtocol.ERRORS.WRITE_FAILED))
        return if (io.writeUri(uri, bytes)) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException(BackupProtocol.ERRORS.WRITE_FAILED))
        }
    }

    /** 删除某份快照（文件 + 索引）。 */
    @Synchronized
    fun delete(id: String): Boolean {
        val entries = readIndex()
        val target = entries.firstOrNull { it.id == id } ?: return false
        io.delete(pathOf(target.fileName))
        writeIndex(entries.filterNot { it.id == id })
        return true
    }

    // ------------------------------------------------------------------
    // 索引与文件名
    // ------------------------------------------------------------------

    private fun pathOf(fileName: String): String = "$dirName/$fileName"

    private fun indexPath(): String = pathOf(indexFileName)

    private fun readIndex(): List<BackupEntry> {
        val bytes = io.read(indexPath()) ?: return emptyList()
        val text = String(bytes, Charsets.UTF_8)
        if (text.isEmpty()) return emptyList()
        return runCatching {
            val parsed = gson.fromJson(text, BackupIndexFile::class.java)
            parsed?.entries ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(entries: List<BackupEntry>) {
        io.mkdirs(dirName)
        val text = gson.toJson(BackupIndexFile(entries))
        io.write(indexPath(), text.toByteArray(Charsets.UTF_8))
    }

    private fun appendIndex(entry: BackupEntry) {
        val entries = readIndex().toMutableList()
        entries.removeAll { it.id == entry.id }
        entries.add(entry)
        writeIndex(entries)
    }

    /** `bandbox_backup_<yyyyMMdd_HHmmss>.json`；同秒撞名时追加 `_2` / `_3`。 */
    private fun newFileName(): String {
        val stamp = SimpleDateFormat(FILE_NAME_PATTERN, Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(clock()))
        val base = "$FILE_PREFIX$stamp$FILE_SUFFIX"
        if (!io.exists(pathOf(base))) return base
        var n = 2
        while (io.exists(pathOf("${FILE_PREFIX}${stamp}_$n$FILE_SUFFIX"))) n++
        return "${FILE_PREFIX}${stamp}_$n$FILE_SUFFIX"
    }

    private fun newId(): String =
        "bk-" + clock().toString(36) + "-" + idCounter.incrementAndGet()

    // ------------------------------------------------------------------
    // 快照 → 索引条目
    // ------------------------------------------------------------------

    private fun entryOf(
        snapshot: JsonObject,
        fileName: String,
        totalBytes: Long,
        fallbackNow: Long,
        sourceDeviceName: String,
    ): BackupEntry {
        val exportedAt = snapshot.get("exportedAt")?.takeIf { it.isJsonPrimitive }?.asLong ?: fallbackNow
        val appVersion = snapshot.get("appVersion")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        val deviceProfile = snapshot.get("deviceProfile")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        return BackupEntry(
            id = newId(),
            fileName = fileName,
            exportedAt = exportedAt,
            deviceProfile = deviceProfile,
            deviceName = sourceDeviceName.trim(),
            appVersion = appVersion,
            totalBytes = totalBytes,
            notesCount = arraySize(snapshot, "notes"),
            lyricsCount = arraySize(snapshot, "lyrics"),
            otpCount = otpCount(snapshot),
        )
    }

    private fun arraySize(obj: JsonObject, name: String): Int {
        val el = obj.get(name) ?: return 0
        return if (el.isJsonArray) el.asJsonArray.size() else 0
    }

    /** TOTP 账户数：`kv.otp.accounts` 数组长度（与 `src/utils/otpStore.js` 的 `KEY_ACCOUNTS` 一致）。 */
    private fun otpCount(obj: JsonObject): Int {
        val kv = obj.get("kv") ?: return 0
        if (!kv.isJsonObject) return 0
        val accounts = kv.asJsonObject.get(OTP_ACCOUNTS_KEY) ?: return 0
        return if (accounts.isJsonArray) accounts.asJsonArray.size() else 0
    }

    private fun parseObject(json: String): JsonObject? = try {
        val el = JsonParser.parseString(json)
        if (el.isJsonObject) el.asJsonObject else null
    } catch (_: Exception) {
        null
    }

    private data class BackupIndexFile(val entries: List<BackupEntry> = emptyList())

    companion object {
        const val DEFAULT_DIR = "backups"
        const val INDEX_FILE_NAME = "index.json"
        const val FILE_PREFIX = "bandbox_backup_"
        const val FILE_SUFFIX = ".json"
        const val FILE_NAME_PATTERN = "yyyyMMdd_HHmmss"

        /** 与手环端 `src/utils/otpStore.js` 的 `KEY_ACCOUNTS` 一致。 */
        private const val OTP_ACCOUNTS_KEY = "otp.accounts"

        /** 与协议同口径：禁用 HTML 转义，保持和 JS `JSON.stringify` 一致的转义行为。 */
        fun defaultGson(): Gson = GsonBuilder().disableHtmlEscaping().create()
    }
}
