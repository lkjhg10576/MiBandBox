package com.lkjhg.bandbox.feature.otp

/**
 * OTP 三态同步模型（对齐插件侧 `plugin/bandbox-helper/src/otpSync.js`，手环端无此文件）。
 *
 *   baseline    上次与手环达成一致的全量账户（最近一次 commitSuccess 或全量拉取）
 *   local       用户在手机上编辑后的期望状态
 *   deletedIds  本次会话被删掉的 id（防「删了又同 id 重建」的合并歧义）
 *
 * 纯内存态；账户不落盘、不写日志。
 */
object OtpSync {

    data class State(
        var baseline: List<Account> = emptyList(),
        var local: List<Account> = emptyList(),
        var deletedIds: MutableList<String> = mutableListOf(),
        var loaded: Boolean = false,
    )

    data class Delta(
        val upsert: List<Account>,
        val remove: List<String>,
    )

    fun createOtpSync(): State = State()

    /** 全量拉取后重建三态（拉取即达成一致）。 */
    fun replaceAll(sync: State, accounts: List<Account>) {
        val list = accounts.filterNotNull().map { it.deepCopy() }
        sync.baseline = list
        sync.local = list.map { it.deepCopy() }
        sync.deletedIds.clear()
        sync.loaded = true
    }

    /** 手机端新增 / 编辑一批账户（写 local，不动 baseline）。同凭据复用已有 id。 */
    fun applyLocalUpsert(sync: State, accounts: List<Account>): Int {
        var count = 0
        for (raw in accounts) {
            var item = raw
            val idx = sync.local.indexOfFirst { sameCore(it, item) }
            if (idx >= 0) item = item.copy(id = sync.local[idx].id)
            sync.local = upsertList(sync.local, item)
            count++
        }
        return count
    }

    /** 手机端删除一个账户（写 local + deletedIds，不动 baseline）。 */
    fun applyLocalRemove(sync: State, id: String?) {
        val key = id ?: ""
        sync.local = sync.local.filter { it.id != key }
        if (!sync.deletedIds.contains(key)) sync.deletedIds.add(key)
    }

    /** 计算 delta：local 相对 baseline 的变更。 */
    fun getSyncDelta(sync: State): Delta {
        val upsert = mutableListOf<Account>()
        for (l in sync.local) {
            val b = sync.baseline.firstOrNull { it.id == l.id }
            val changed = b == null || b.stableJson() != l.stableJson()
            if (changed) upsert.add(l)
        }
        val remove = mutableListOf<String>()
        for (b in sync.baseline) {
            var gone = sync.deletedIds.contains(b.id)
            if (!gone) gone = sync.local.none { it.id == b.id }
            if (gone) remove.add(b.id)
        }
        // 已删除的 id 不应同时出现在 upsert
        val dedup = upsert.filter { it.id !in sync.deletedIds }
        return Delta(dedup, remove)
    }

    /** 是否还有未保存的修改。 */
    fun hasPending(sync: State): Boolean {
        val d = getSyncDelta(sync)
        return d.upsert.isNotEmpty() || d.remove.isNotEmpty()
    }

    /** 下发成功后把 baseline 推进到 local。 */
    fun commitSuccess(sync: State) {
        sync.baseline = sync.local.map { it.deepCopy() }
        sync.deletedIds.clear()
    }

    /** 放弃本地修改（local 回滚到 baseline）。 */
    fun discardLocal(sync: State) {
        sync.local = sync.baseline.map { it.deepCopy() }
        sync.deletedIds.clear()
    }

    private fun sameCore(a: Account, b: Account): Boolean =
        a.secret == b.secret && a.issuer == b.issuer && a.name == b.name && a.type == b.type

    private fun upsertList(list: List<Account>, account: Account): List<Account> {
        val idx = list.indexOfFirst { it.id == account.id }
        if (idx < 0) return list + account
        return list.toMutableList().also { it[idx] = account }
    }
}
