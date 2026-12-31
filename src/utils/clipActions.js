/**
 * 剪贴板一键转存：存入笔记本 / 加到每日打卡。
 *
 * 从 clipBridge.js 拆出来，是为了让剪贴板列表页（pages/clipboard）的 bundle
 * 不拉进 docs.js（@system.file）、noteProtocol 与 habitStore——列表页只需要
 * clipBridge 的接收/列表/删除。转存动作只出现在详情页（pages/clipboard/show），
 * 由本页引入。
 *
 * 历史读写一律经 clipBridge（get / updateEntry），不直接碰 'clipHistory'：
 * 转存成功后由 updateEntry 回写 savedNote / savedHabit 标记并落盘、通知订阅者。
 */
import docs from './docs'
import noteProtocol from './noteProtocol'
import habitStore from './habitStore'
import clipBridge from './clipBridge'

/**
 * 重名顺延：照 noteBridge.resolveUniqueTitle 的口径，
 * docs.exists('notes', name) 命中就追加 (2)..(99)，截断保持 ≤24 字。
 */
function resolveUniqueTitle(baseTitle, cb) {
  const clean = docs.safeName(baseTitle) || '剪贴板便签'
  docs.exists('notes', clean, (exists) => {
    if (!exists) {
      cb(clean)
      return
    }
    pickNext(2)
  })

  function pickNext(n) {
    if (n > 99) {
      const tail = '-' + Date.now().toString(36).slice(-4)
      const headMax = Math.max(1, noteProtocol.MAX_TITLE_LEN - tail.length)
      const head = docs.safeName(clean.slice(0, headMax)) || '剪贴板便签'
      cb(head + tail)
      return
    }
    const suffix = ' (' + n + ')'
    const headMax = Math.max(1, noteProtocol.MAX_TITLE_LEN - suffix.length)
    const head = docs.safeName(clean.slice(0, headMax)) || '剪贴板便签'
    const cand = head + suffix
    docs.exists('notes', cand, (taken) => {
      if (!taken) cb(cand)
      else pickNext(n + 1)
    })
  }
}

/** 一键存入笔记本：标题 = deriveTitle('', text) → safeName；落盘 `标题\n正文`。 */
function saveToNote(id, cb) {
  clipBridge.get(id, (entry) => {
    if (!entry) {
      if (cb) cb({ ok: false, reason: 'not-found' })
      return
    }
    const base = docs.safeName(noteProtocol.deriveTitle('', entry.text)) || '剪贴板便签'
    resolveUniqueTitle(base, (finalName) => {
      docs.save('notes', finalName, finalName + '\n' + entry.text, (ok) => {
        if (!ok) {
          if (cb) cb({ ok: false, reason: 'write-failed' })
          return
        }
        clipBridge.updateEntry(id, { savedNote: finalName }, () => {
          if (cb) cb({ ok: true, name: finalName })
        })
      })
    })
  })
}

/** 一键加到每日打卡：首行清洗；空名 / 同名 / 12 上限分别给 reason。 */
function saveToHabit(id, cb) {
  clipBridge.get(id, (entry) => {
    if (!entry) {
      if (cb) cb({ ok: false, reason: 'not-found' })
      return
    }
    const firstLine = String(entry.text).split('\n')[0]
    const name = habitStore.cleanName(firstLine)
    if (!name) {
      if (cb) cb({ ok: false, reason: 'empty' })
      return
    }
    habitStore.load((habitList) => {
      for (let i = 0; i < habitList.length; i++) {
        if (habitList[i].name === name) {
          if (cb) cb({ ok: false, reason: 'duplicate' })
          return
        }
      }
      habitStore.upsert({ name, target: 1 }, (res) => {
        if (!res.ok) {
          if (cb) cb({ ok: false, reason: res.reason === 'max' ? 'max' : 'failed' })
          return
        }
        clipBridge.updateEntry(id, { savedHabit: true }, () => {
          if (cb) cb({ ok: true, name })
        })
      })
    })
  })
}

export default { saveToNote, saveToHabit }
