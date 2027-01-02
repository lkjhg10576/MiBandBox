#!/usr/bin/env node
/**
 * 笔记本重启问题回归单测：
 *   - docName.normalizeTitle 不截断 UTF-16 代理对（避免 encodeURIComponent 抛 URIError）
 *   - docs.save/read/remove/exists/rename 跳过 >96B 旧全编码文件名，不向原生 fs 投递超长路径
 *   - docs.save 在未指定标题、正文首行超 20/24 字或含 emoji 时稳定落盘并回调成功
 *   - notebook/{edit,rename,show}.ux 使用 backTo('/pages/notebook/list') 且具备防重入守卫
 *
 * 运行：node tests/notebook-fixes.mjs
 */
import { register } from 'node:module'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

register(new URL('./fixtures/vela-loader.mjs', import.meta.url))

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here, '..')

const memFiles = new Map()
const removedUris = []
const readUris = []
const existsUris = []

globalThis.__bb = {
  fs: {
    ensureDir: (_uri, cb) => cb && cb(true, null),
    list: (dirUri, cb) => {
      const out = []
      for (const [k, v] of memFiles.entries()) {
        if (k.startsWith(dirUri) && k.endsWith('.txt')) {
          out.push({ uri: k, length: v.length, lastModifiedTime: 1730000000000 })
        }
      }
      cb && cb(out, null)
    },
    readText: (uri, cb) => {
      readUris.push(uri)
      if (!memFiles.has(uri)) { cb && cb(null, 300); return }
      cb && cb(memFiles.get(uri), null)
    },
    writeText: (uri, text, cb) => {
      memFiles.set(uri, String(text || ''))
      cb && cb(true, null)
    },
    exists: (uri, cb) => {
      existsUris.push(uri)
      cb && cb(memFiles.has(uri))
    },
    remove: (uri, cb) => {
      removedUris.push(uri)
      const had = memFiles.delete(uri)
      cb && cb(had, had ? null : 300)
    },
    rename: (src, dst, cb) => {
      if (!memFiles.has(src)) { cb && cb(false, 300); return }
      memFiles.set(dst, memFiles.get(src))
      memFiles.delete(src)
      cb && cb(true, null)
    }
  }
}

const { normalizeTitle, MAX_TITLE_LEN } = await import('../src/utils/docName.js')
const docs = (await import('../src/utils/docs.js')).default

function resetFs() {
  memFiles.clear()
  removedUris.length = 0
  readUris.length = 0
  existsUris.length = 0
}

test('normalizeTitle 在 MAX_TITLE_LEN 处不截断代理对', () => {
  const input = 'a'.repeat(MAX_TITLE_LEN - 1) + '😀' + 'tail'
  const out = normalizeTitle(input)
  assert.equal(out.length, MAX_TITLE_LEN - 1)
  assert.doesNotThrow(() => encodeURIComponent(out))
})

test('docs.save 对 24 字纯中文标题跳过超 96B legacy 删除', () => {
  resetFs()
  const title = '一二三四五六七八九十一二三四五六七八九十一二三四'
  let saved = null
  docs.save('notes', title, title + '\n正文', (ok, code, clean) => {
    saved = { ok, code, clean }
  })
  assert.deepEqual(saved, { ok: true, code: null, clean: title })
  assert.equal(removedUris.length, 0, '不应向原生 file.delete 投递 216B+ 旧全编码路径')
  let readBack = null
  docs.read('notes', title, (t) => { readBack = t })
  assert.equal(readBack, title + '\n正文')
})

test('docs 传入含孤立代理项的名称不抛 URIError', () => {
  resetFs()
  const bad = 'abc\ud83d'
  assert.doesNotThrow(() => {
    docs.read('notes', bad, () => {})
    docs.exists('notes', bad, () => {})
    docs.remove('notes', bad, () => {})
    docs.rename('notes', bad, 'ok', () => {})
  })
})

test('docs.read / exists / remove 对超长中文旧路径跳过回退', () => {
  resetFs()
  const title = '测试超长中文标题一二三四五六七八九十甲乙'
  let text = 'unset'
  docs.read('notes', title, (t) => { text = t })
  assert.equal(text, null)
  assert.equal(readUris.length, 1, '只读主路径，不回退超长 legacy')

  let ex = null
  docs.exists('notes', title, (yes) => { ex = yes })
  assert.equal(ex, false)
  assert.equal(existsUris.length, 1)

  let okRm = null
  docs.remove('notes', title, (ok) => { okRm = ok })
  assert.equal(okRm, false)
  assert.equal(removedUris.length, 1)
})

test('docs.save 短中文旧路径仍保留清理兼容（≤96B）', () => {
  resetFs()
  const title = '买菜'
  docs.save('notes', title, title + '\n番茄', () => {})
  assert.equal(removedUris.length, 1)
  assert.ok(removedUris[0].endsWith(encodeURIComponent(title) + '.txt'))
})

test('notebook 页面退出与防重入契约：使用 backTo，无重复 replace 列表', () => {
  const editSrc = readFileSync(path.join(root, 'src/pages/notebook/edit/edit.ux'), 'utf8')
  const renameSrc = readFileSync(path.join(root, 'src/pages/notebook/rename/rename.ux'), 'utf8')
  const showSrc = readFileSync(path.join(root, 'src/pages/notebook/show/show.ux'), 'utf8')

  for (const [name, src] of [['edit.ux', editSrc], ['rename.ux', renameSrc], ['show.ux', showSrc]]) {
    assert.ok(!src.includes("g.router.replace('/pages/notebook/list')"), `${name} 不得再 replace('/pages/notebook/list') 叠加页面栈`)
    assert.ok(src.includes("g.router.backTo('/pages/notebook/list'"), `${name} 应通过 backTo 折叠回现有列表页`)
  }
  assert.match(editSrc, /if\s*\(\s*this\.saving\s*\)\s*return/, 'edit.ux 保存应防重入')
  assert.match(editSrc, /const\s+MAX_AUTO_TITLE\s*=\s*20/, 'edit.ux 无标题自动标题与输入框 20 字上限一致')
  assert.match(editSrc, /this\._titleEdited/, 'edit.ux 读盘回调不得覆盖输入页刚清空的标题')
  assert.match(renameSrc, /if\s*\(\s*this\.saving\s*\)\s*return/, 'rename.ux 保存应防重入')
  assert.match(showSrc, /if\s*\(\s*this\._deleting\s*\)\s*return/, 'show.ux 删除应防重入')
})
