package com.lkjhg.bandbox.feature.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [BackupStore] 纯 JVM 单测：索引读写、文件名唯一、坏快照拒绝、删除、导入导出往返。
 *
 * 用 [FakeStorage]（路径走临时目录、Uri 走内存表）覆盖 SAF 抽象，不依赖 Android。
 */
class BackupStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 路径走临时目录，Uri 走内存表；用于验证导入 / 导出字节级往返。 */
    private class FakeStorage(root: File) : BackupStoreIO {
        private val files = FileBackupStorage(root)
        val uris = mutableMapOf<String, ByteArray>()

        override fun mkdirs(dir: String): Boolean = files.mkdirs(dir)
        override fun exists(path: String): Boolean = files.exists(path)
        override fun read(path: String): ByteArray? = files.read(path)
        override fun write(path: String, bytes: ByteArray): Boolean = files.write(path, bytes)
        override fun delete(path: String): Boolean = files.delete(path)
        override fun list(dir: String): List<String> = files.list(dir)
        override fun readUri(uri: String): ByteArray? = uris[uri]
        override fun writeUri(uri: String, bytes: ByteArray): Boolean {
            uris[uri] = bytes
            return true
        }

        override fun displayName(uri: String): String? = null
    }

    private fun newStore(clock: () -> Long = { 1_700_000_000_000L }): Pair<BackupStore, FakeStorage> {
        val storage = FakeStorage(tmp.root)
        return BackupStore(storage, clock = clock) to storage
    }

    private fun snapshot(
        appVersion: String = "0.3.0",
        deviceProfile: String = "band10",
        exportedAt: Long = 1_700_000_000_000L,
        kv: Map<String, Any?> = mapOf("home" to "grid"),
        notes: List<Map<String, String>> = listOf(mapOf("name" to "工作备忘", "text" to "正文")),
        lyrics: List<Map<String, String>> = listOf(mapOf("name" to "晴天", "text" to "歌词")),
    ): String = BackupProtocol.snapshotJson(
        appVersion = appVersion,
        deviceProfile = deviceProfile,
        kv = kv,
        notes = notes,
        lyrics = lyrics,
        exportedAt = exportedAt,
    )

    @Test
    fun `保存写入文件与索引并回填展示字段`() {
        val (store, storage) = newStore()
        val entry = store.saveSnapshot(snapshot()).getOrThrow()

        assertTrue("文件名应带 bandbox_backup_ 前缀", entry.fileName.startsWith("bandbox_backup_"))
        assertTrue("文件名应为 .json", entry.fileName.endsWith(".json"))
        assertTrue("快照文件应落盘", File(tmp.root, "backups/${entry.fileName}").isFile)
        assertTrue("索引应落盘", File(tmp.root, "backups/index.json").isFile)
        assertEquals(1_700_000_000_000L, entry.exportedAt)
        assertEquals("band10", entry.deviceProfile)
        assertEquals("0.3.0", entry.appVersion)
        assertEquals(BackupProtocol.byteLength(snapshot()).toLong(), entry.totalBytes)
        assertEquals(1, entry.notesCount)
        assertEquals(1, entry.lyricsCount)

        val listed = store.list()
        assertEquals(1, listed.size)
        assertEquals(entry.id, listed[0].id)
        assertNotNull(store.read(entry.id))
        assertTrue(storage.uris.isEmpty())
    }

    @Test
    fun `接收备份记录已连接设备名并持久化`() {
        val (store, _) = newStore()
        val entry = store.saveSnapshot(snapshot(), sourceDeviceName = " 小米手环 10 ").getOrThrow()

        assertEquals("band10", entry.deviceProfile)
        assertEquals("小米手环 10", entry.deviceName)
        val listed = store.list().single()
        assertEquals("小米手环 10", listed.deviceName)
    }

    @Test
    fun `索引按时间倒序且同秒文件名不撞名`() {
        val (store, _) = newStore()
        val older = store.saveSnapshot(snapshot(exportedAt = 1_000L)).getOrThrow()
        val newer = store.saveSnapshot(snapshot(exportedAt = 2_000L)).getOrThrow()

        val list = store.list()
        assertEquals(2, list.size)
        assertTrue("应按 exportedAt 倒序", list[0].exportedAt >= list[1].exportedAt)
        assertFalse("同秒保存文件名不能相同", older.fileName == newer.fileName)
        assertTrue(older.fileName.matches(Regex("bandbox_backup_\\d{8}_\\d{6}(_\\d+)?\\.json")))
    }

    @Test
    fun `OTP 账户数取自 kv otp accounts`() {
        val (store, _) = newStore()
        val json = snapshot(
            kv = mapOf(
                "home" to "grid",
                "otp.accounts" to listOf(
                    mapOf("id" to "a", "secret" to "JBSWY3DPEHPK3PXP"),
                    mapOf("id" to "b", "secret" to "KRSXG5CTMVRXEZLU"),
                ),
            ),
        )
        val entry = store.saveSnapshot(json).getOrThrow()
        assertEquals(2, entry.otpCount)
    }

    @Test
    fun `坏快照被拒绝且不落盘`() {
        val (store, storage) = newStore()
        assertTrue(store.saveSnapshot("{\"schema\":\"nope\"}").isFailure)
        assertTrue(store.saveSnapshot("not json").isFailure)
        assertTrue(store.list().isEmpty())
        assertTrue(storage.list("backups").none { it != "index.json" })
    }

    @Test
    fun `删除快照同时移除文件与索引`() {
        val (store, storage) = newStore()
        val entry = store.saveSnapshot(snapshot()).getOrThrow()
        assertTrue(store.delete(entry.id))
        assertFalse(File(tmp.root, "backups/${entry.fileName}").exists())
        assertTrue(store.list().isEmpty())
        assertFalse(store.delete(entry.id))
    }

    @Test
    fun `导入导出字节级往返`() {
        val (store, storage) = newStore()
        val json = snapshot(
            deviceProfile = "watch480",
            kv = mapOf("otp.accounts" to listOf(mapOf("id" to "a"))),
            notes = listOf(mapOf("name" to "n", "text" to "t")),
            lyrics = listOf(mapOf("name" to "l", "text" to "x")),
        )
        val bytes = json.toByteArray(Charsets.UTF_8)
        storage.uris["content://test/import.json"] = bytes

        val entry = store.importFrom("content://test/import.json").getOrThrow()
        assertEquals("watch480", entry.deviceProfile)
        assertEquals("", entry.deviceName)
        assertEquals(1, entry.notesCount)
        assertEquals(1, entry.lyricsCount)
        assertEquals(1, entry.otpCount)
        assertEquals(bytes.size.toLong(), entry.totalBytes)

        assertTrue(store.exportTo("content://test/export.json", entry.id).isSuccess)
        assertArrayEquals(bytes, storage.uris["content://test/export.json"])

        assertTrue(store.importFrom("content://test/missing.json").isFailure)
    }

    @Test
    fun `旧索引缺 deviceName 字段仍可读取`() {
        val (store, storage) = newStore()
        val old = """
            {"entries":[{"id":"bk-old","fileName":"bandbox_backup_20240101_000000.json",
            "exportedAt":1,"deviceProfile":"band10","appVersion":"0.1.0",
            "totalBytes":10,"notesCount":0,"lyricsCount":0,"otpCount":0}]}
        """.trimIndent()
        storage.write("backups/index.json", old.toByteArray(Charsets.UTF_8))
        storage.write("backups/bandbox_backup_20240101_000000.json", "{}".toByteArray(Charsets.UTF_8))

        val entry = store.list().single()
        assertEquals("", entry.deviceName)
        assertEquals("band10", entry.deviceProfile)
    }

    @Test
    fun `索引损坏时回退为空列表`() {
        val (store, storage) = newStore()
        store.saveSnapshot(snapshot()).getOrThrow()
        java.io.File(tmp.root, "backups/index.json").writeText("not json")
        assertTrue(store.list().isEmpty())
    }
}
