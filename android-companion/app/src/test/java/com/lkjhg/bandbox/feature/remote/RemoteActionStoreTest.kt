package com.lkjhg.bandbox.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RemoteActionStore] 纯 JVM 单测：
 * 默认预设、configVersion 递增、禁用键不删快捷卡片、引用安全删除置 DISABLED（不退回默认滑动）、
 * 卡片排序与短名同步、持久化往返、锁屏策略默认全拦、风险动作默认二次确认。
 */
class RemoteActionStoreTest {

    private class MemoryStorage : RemoteKeyValueStorage {
        var json: String? = null
        override fun load(): String? = json
        override fun save(json: String) {
            this.json = json
        }
    }

    @Test
    fun `seed covers default groups lock policy and risky confirm defaults`() {
        val store = RemoteActionStore(MemoryStorage()) { 100L }
        val state = store.current

        assertEquals(1, state.configVersion)
        assertFalse("锁屏放行开关默认必须关闭", state.allowMediaAndRingOnLockScreen)
        assertTrue(store.quickCardsForGroup(QuickGroup.COMMON).isNotEmpty())
        assertTrue(store.quickCardsForGroup(QuickGroup.MEDIA).isNotEmpty())
        assertTrue(store.quickCardsForGroup(QuickGroup.TOOLS).isNotEmpty())
        assertTrue(store.quickCardsForGroup(QuickGroup.APPS).isNotEmpty())

        // 锁屏动作默认二次确认。
        val lockAction = store.actionById("act_lock_screen")
        assertNotNull(lockAction)
        assertTrue(lockAction!!.confirmRequired)

        // 全部五键默认保留 DEFAULT。
        for (key in RemoteKey.entries) {
            assertEquals(KeyBindingMode.DEFAULT, store.bindingFor(key).mode)
        }
    }

    @Test
    fun `disable key does not delete quick action and increments version`() {
        val store = RemoteActionStore(MemoryStorage()) { 100L }
        val v0 = store.configVersion
        assertTrue(store.bindKeyToAction(RemoteKey.UP, "act_torch"))
        assertEquals(v0 + 1, store.configVersion)

        store.disableKey(RemoteKey.UP)
        assertEquals(v0 + 2, store.configVersion)
        assertEquals(KeyBindingMode.DISABLED, store.bindingFor(RemoteKey.UP).mode)
        assertNotNull("禁用按键不得删除快捷动作", store.actionById("act_torch"))
        assertTrue(store.current.cards.any { it.actionId == "act_torch" })
    }

    @Test
    fun `deleting referenced action removes cards and sets keys to DISABLED never DEFAULT`() {
        val store = RemoteActionStore(MemoryStorage()) { 100L }
        val custom = store.createAction(
            kind = RemoteActionKind.MACRO_REF,
            name = "演示组合",
            shortName = "演示",
            group = QuickGroup.APPS,
            params = ActionParams(macroId = "macro-1", macroName = "演示组合"),
        )
        assertTrue("组合手势默认应二次确认", custom.confirmRequired)
        assertTrue(store.bindKeyToAction(RemoteKey.RIGHT, custom.id))
        assertTrue(store.bindKeyToAction(RemoteKey.LEFT, custom.id))

        val refsBefore = store.referencesOf(custom.id)
        assertEquals(setOf(RemoteKey.RIGHT, RemoteKey.LEFT), refsBefore.boundKeys.toSet())
        assertEquals(1, refsBefore.cards.size)

        val deletedRefs = store.deleteAction(custom.id)
        assertEquals(refsBefore.boundKeys, deletedRefs.boundKeys)
        assertNull(store.actionById(custom.id))
        assertTrue(store.current.cards.none { it.actionId == custom.id })
        // 关键安全要求：引用键置 DISABLED，绝不静默退回默认滑动。
        assertEquals(KeyBindingMode.DISABLED, store.bindingFor(RemoteKey.RIGHT).mode)
        assertEquals(KeyBindingMode.DISABLED, store.bindingFor(RemoteKey.LEFT).mode)
    }

    @Test
    fun `updating action short name syncs cards and persists across reload`() {
        val storage = MemoryStorage()
        val store = RemoteActionStore(storage) { 100L }
        val created = store.createAction(
            kind = RemoteActionKind.TAP_PRESET,
            name = "点赞按钮",
            shortName = "点赞",
            group = QuickGroup.COMMON,
            params = ActionParams(nx = 0.8f, ny = 0.7f),
        )
        store.upsertAction(created.copy(shortName = "赞一下"))
        val card = store.quickCardsForGroup(QuickGroup.COMMON).first { it.action.id == created.id }
        assertEquals("赞一下", card.effectiveShortName)

        // 重建实例验证持久化往返。
        store.setAllowMediaAndRingOnLockScreen(true)
        store.bindKeyToAction(RemoteKey.TAP, created.id)
        val reloaded = RemoteActionStore(storage) { 200L }
        assertEquals(store.configVersion, reloaded.configVersion)
        assertTrue(reloaded.current.allowMediaAndRingOnLockScreen)
        assertEquals(created.id, reloaded.bindingFor(RemoteKey.TAP).actionId)
        val reloadedCard = reloaded.quickCardsForGroup(QuickGroup.COMMON).first { it.action.id == created.id }
        assertEquals("赞一下", reloadedCard.effectiveShortName)
        assertEquals(0.8f, reloadedCard.action.params.nx, 0.001f)
    }

    @Test
    fun `corrupt dangling key binding degrades safely to DISABLED on decode`() {
        val raw = """
            {
              "schema": 1,
              "configVersion": 7,
              "allowLockMediaRing": false,
              "actions": [],
              "cards": [],
              "bindings": {
                "up": { "mode": "action", "actionId": "missing-id" }
              }
            }
        """.trimIndent()
        val decoded = RemoteActionStore.decode(raw)
        assertNotNull(decoded)
        assertEquals(7, decoded!!.configVersion)
        assertEquals(KeyBindingMode.DISABLED, decoded.bindingFor(RemoteKey.UP).mode)
        assertEquals(KeyBindingMode.DEFAULT, decoded.bindingFor(RemoteKey.DOWN).mode)
    }

    @Test
    fun `card reorder and reset all keys keep version strictly increasing`() {
        val store = RemoteActionStore(MemoryStorage()) { 100L }
        val mediaBefore = store.quickCardsForGroup(QuickGroup.MEDIA)
        assertTrue(mediaBefore.size >= 2)
        val firstId = mediaBefore[0].card.id
        val secondId = mediaBefore[1].card.id
        assertTrue(store.moveCardInGroup(firstId, +1))
        val mediaAfter = store.quickCardsForGroup(QuickGroup.MEDIA)
        assertEquals(secondId, mediaAfter[0].card.id)
        assertEquals(firstId, mediaAfter[1].card.id)

        store.bindKeyToAction(RemoteKey.UP, "act_torch")
        val vBeforeReset = store.configVersion
        store.resetAllKeysToDefault()
        assertEquals(vBeforeReset + 1, store.configVersion)
        assertEquals(KeyBindingMode.DEFAULT, store.bindingFor(RemoteKey.UP).mode)
    }
}
