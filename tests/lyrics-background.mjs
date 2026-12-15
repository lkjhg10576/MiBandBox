import { test } from 'node:test'
import assert from 'node:assert/strict'
import { normalizeTitle } from '../src/utils/lyricsDoc.js'
import transfer from '../src/utils/lyricsTransfer.js'
import { moveBackground, readBackground } from '../src/utils/lyricsBackground.js'

function fixture() {
  const titles = Array.from({ length: 21 }, (_, i) => '歌 #' + i)
  const saved = new Map()
  const docs = {
    safeName: normalizeTitle,
    list(dir, cb) { assert.equal(dir, 'lyrics'); cb(titles.map(name => ({ name, uri: 'private' }))) },
    exists(dir, name, cb) { cb(dir === 'lyrics' && titles.includes(name)) },
    save(dir, name, text, cb) { assert.equal(dir, 'lyricsbg'); saved.set(name, text); cb(true) },
    read(dir, name, cb) { cb(saved.get(name)) },
    remove(dir, name, cb) { cb(saved.delete(name)) }
  }
  function send(payload) {
    let result
    transfer.handleBackground({ id: 'tx', ...payload }, docs, reply => { result = reply })
    return result
  }
  return { titles, saved, docs, send }
}

test('回传歌词名分页，不含路径和正文', () => {
  const { titles, docs, send } = fixture()
  assert.deepEqual(send({ type: 'list', offset: 0 }), transfer.message('list_result', {
    id: 'tx', names: titles.slice(0, 20), more: true
  }))
  assert.deepEqual(send({ type: 'list', offset: 20 }).names, [titles[20]])
  assert.equal(send({ type: 'list', offset: 20 }).more, false)
  assert.equal(send({ type: 'list', offset: -1 }).type, 'err')
  docs.list = (_, done) => done([], 300)
  assert.equal(send({ type: 'list', offset: 0 }).reason, 'list-failed')
})

test('仅已存在的歌词可以应用有效颜色，回读成功才确认，改名跟随', () => {
  const { titles, docs, send, saved } = fixture()
  const name = titles[2]
  const request = { type: 'set_bg', name, color: '#443344' }
  for (const bad of [{ name: '../a' }, { name: 'a' }, { color: '#FFFF' }, { color: 'red' }]) {
    assert.equal(send({ ...request, ...bad }).type, 'err')
  }
  assert.equal(saved.size, 0)
  assert.deepEqual(send(request), transfer.ack('tx', name))
  readBackground(docs, titles[0], color => assert.equal(color, ''))
  moveBackground(docs, name, '新歌', () => {})
  assert.deepEqual([...saved], [['新歌', request.color]])
  docs.save = (_, __, ___, done) => done(false)
  assert.equal(send(request).reason, 'write-failed')
})

test('渐变取色三点原样保存，非法数组不落盘，旧单色仍能读', async () => {
  const { gradientRows } = await import('../src/utils/lyricsBackground.js')
  const { send, titles, saved, docs } = fixture()
  const name = titles[0]
  const colors = ['#702445', '#193743', '#130921']
  for (const bad of [colors.slice(1), [...colors, '#111111'], ['#FFFFFF', 'red', '#000000'], colors.join(',')]) {
    assert.equal(send({ type: 'set_bg', name, colors: bad }).type, 'err')
  }
  assert.equal(saved.size, 0)
  assert.deepEqual(send({ type: 'set_bg', name, colors }), transfer.ack('tx', name))
  readBackground(docs, name, value => assert.equal(value, colors.join(',')))
  for (const h of [490, 520, 480, 514, 466]) {
    for (const low of [false, true]) {
      const rows = gradientRows(saved.get(name), h, low)
      assert.deepEqual([rows[0].color, rows[rows.length >> 1].color, rows.at(-1).color], colors)
      let y = 0
      for (const row of rows) {
        assert.equal(row.y, y)
        assert.match(row.color, /^#[0-9a-f]{6}$/)
        y += row.h
      }
      assert.equal(y, h)
    }
  }
  assert.deepEqual(gradientRows('#101B32', 520), [])
  assert.ok(gradientRows(colors.join(','), 520, false).length <= 21)
  assert.ok(gradientRows(colors.join(','), 520, true).length <= 13)
  saved.set(name, '#101B32')
  readBackground(docs, name, value => assert.equal(value, '#101B32'))
})

test('mistRows 与 fadeRows 用轻量纯色条带铺满舞台且无像素缝', async () => {
  const { mistRows, fadeRows } = await import('../src/utils/lyricsBackground.js')
  const mist = mistRows(100, 310)
  assert.ok(mist.length > 0 && mist.length <= 12)
  let y = 100
  for (const row of mist) {
    assert.equal(row.y, y)
    assert.ok(row.h > 0)
    assert.match(row.color, /^#[0-9a-fA-F]{6}$/)
    y += row.h
  }
  assert.equal(y, 410)
  assert.deepEqual(mistRows(100, 0), [])

  const fade = fadeRows(100, 310, 212)
  assert.equal(fade.length, 6)
  for (const f of fade) {
    assert.equal(f.width, 212)
    assert.ok(f.top >= 100 && f.top + f.height <= 410)
    assert.match(f.color, /^rgba\(16,27,50,0\.[\d]+\)$/)
  }
  assert.deepEqual(fadeRows(100, 30, 212), [])
})
