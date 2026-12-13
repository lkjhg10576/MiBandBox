// node --test tests/lyrics.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { parseLrc, buildCharTiming, buildPairs } from '../plugin/bandbox-helper/src/lrc.js'
import { timesMessage } from '../plugin/bandbox-helper/src/protocol.js'
import transfer from '../src/utils/lyricsTransfer.js'
import { parseTimingText, normalizeTiming, uniformTiming, buildDisplayLines } from '../src/utils/lyricsTiming.js'
import { lyricMetrics, layoutLyrics, lyricWindow, lyricFrame, followAt, wrapLyric } from '../src/utils/lyricsLayout.js'

function metrics(id) {
  const profile = JSON.parse(readFileSync(new URL('../profiles/' + id + '.json', import.meta.url)))
  return lyricMetrics(profile.screen, profile.layout.safe)
}
const band = metrics('band10')

function prepare(lines, raw) {
  const timing = normalizeTiming(lines, parseTimingText(raw)) || uniformTiming(lines)
  return layoutLyrics(buildDisplayLines(lines, timing), band)
}

function receive(lrc) {
  const { lines, timing, format } = parseLrc(lrc)
  const lt = timing.map(item => item.t)
  const frame = timesMessage('test', 'Demo', format, lt, buildCharTiming(lines, timing), buildPairs(lines, lt))
  const payload = transfer.toTimesPayload(JSON.parse(frame))
  assert.ok(payload.ok)
  return prepare(lines, payload.text)
}

test('插件到手环混合传输，逐行句跨折行一起亮起，逐字句尊重不等间隔和停顿', () => {
  const s = receive('[00:01]窗外的风轻轻吹过了山谷\n[00:04]<00:04.250>星<00:04.400>光<00:05.9>落\n[00:08]尾声')
  assert.deepEqual(s.charTimes, [[], [4250, 4400, 5900], []])
  assert.equal(lyricFrame(s, 999).idx, -1)
  const first = lyricFrame(s, 1000)
  assert.equal(first.brightThrough, 1)
  assert.equal(first.inkRow, -1)
  assert.equal(first.wake, 2000)
  assert.equal(lyricFrame(s, 3999).brightThrough, 1)
  const next = lyricFrame(s, 4000)
  assert.equal(followAt(s, next, first.target, 4000), 4120)
  assert.equal(next.inkRow, -1)
  assert.equal(next.wake, 4250)
  assert.equal(lyricFrame(s, 4250).count, 1)
  assert.equal(lyricFrame(s, 5899).count, 2)
  assert.equal(lyricFrame(s, 5900).brightThrough, 2)
  assert.equal(lyricFrame(s, 8000).brightThrough, 3)
})

test('逐行、纯文本、字时超出传输预算均保留整行点亮', () => {
  const lrc = receive('[00:02]整行\n[00:04]亮起')
  assert.deepEqual(lrc.times, [2000, 4000])
  assert.deepEqual(lrc.charTimes, [[], []])
  const dropped = receive('[03:00]<03:00>' + '风'.repeat(950) + '<03:05>' + '云'.repeat(950))
  assert.deepEqual(dropped.times, [180000])
  assert.deepEqual(dropped.charTimes, [[]])
  const plain = prepare(['整行', '无标签'], null)
  assert.equal(lyricFrame(plain, 0).brightThrough, 0)
  assert.deepEqual(plain.charTimes, [[], []])
  assert.deepEqual(prepare(['整行'], { fmt: 'line', lt: [100], ct: [[100, 250]] }).charTimes, [[]])
})

test('双语、错序和失效字时相互独立，保留 Unicode 码点和同刻点亮', () => {
  const s = prepare(['末句', 'A😀B', '翻译', '错误', '过期'], {
    fmt: 'word', lt: [8000, 1000, 1000, 4000, 5000],
    ct: [[], [1000, 1000, 1320], [], [4200, 4000], [5000]], pair: [[1, 2]]
  })
  assert.deepEqual(s.times, [1000, 4000, 5000, 8000])
  assert.deepEqual(s.charTimes, [[1000, 1000, 1320], [], [], []])
  assert.equal(s.rows[1].tr, true)
  assert.equal(s.rows[1].line, 0)
  assert.equal(lyricFrame(s, 1050).count, 2)
  assert.equal(lyricFrame(s, 1050).wake, 1320)
  assert.equal(lyricFrame(s, 4800).idx, 1)
})

test('折行保留词界和码点下标，短中文句避免单字孤行', () => {
  const rows = wrapLyric('一束光穿过微亮的云层', band.width, band.font)
  assert.deepEqual(rows.map(r => r.text.length), [5, 5])
  const text = '  Blue sky   新的旅程😀 moon'
  const parts = wrapLyric(text, 106, 20)
  assert.ok(parts.some(r => r.text.includes('moon')))
  for (const r of parts) assert.equal(r.text, Array.from(text).slice(r.start, r.end).join(''))
  assert.equal(parts.map(r => r.text).join('').replace(/ /g, ''), text.replace(/ /g, ''))
})

test('七套屏幕几何，千句手动浏览仅渲染视口附近，回到原进度不丢焦点', () => {
  const lines = Array.from({ length: 1000 }, (_, i) => ({
    t: 1000 * i, text: '第' + i + '句', ct: [], tr: i % 3 ? '' : '翻译'
  }))
  for (const id of ['band10', 'band9', 'pro336', 'rw432', 'watch466', 'watch466_41', 'watch480']) {
    const m = metrics(id)
    const s = layoutLyrics(lines, m)
    assert.ok(m.top >= 92 && m.height + m.top < m.controls)
    assert.equal(s.starts[0].target, 0)
    const paused = lyricFrame(s, 45678)
    let win = lyricWindow(s, paused.target)
    assert.equal(lyricWindow(s, paused.target + 3, win), win)
    for (const i of [46, 49, 518, 999, 501, 100, 0, 45]) {
      const f = lyricFrame(s, i * 1000)
      win = lyricWindow(s, f.target, win)
      assert.ok(win.rows.length < 50)
      assert.ok(win.rows.some(r => r.line === i))
      assert.ok(f.target + m.height <= s.contentH)
    }
    assert.deepEqual(lyricFrame(s, 45678), paused)
  }
})

test('快速换句不等待，密集字时按当前时间直接追帧，超长句跟随折行', () => {
  const ct = Array.from({ length: 200 }, (_, i) => i * 35 + 400)
  const s = prepare(['一', '二', '字'.repeat(ct.length)], {
    fmt: 'word', lt: [0, 200, 400], ct: [[], [], ct]
  })
  assert.equal(followAt(s, lyricFrame(s, 200), 0, 200), 200)
  let win = lyricWindow(s, 0)
  let changes = 0
  for (let ms = 400; ms < 7400; ms += 35) {
    const f = lyricFrame(s, ms)
    const next = lyricWindow(s, f.target, win)
    if (next !== win) changes++
    win = next
    assert.ok(f.wake > ms)
    if (f.inkRow >= 0) {
      const row = s.rows[f.inkRow]
      assert.ok(row.y - f.target < s.height && row.y >= f.target)
      assert.equal(row.start + f.count, (ms - 400) / 35 + 1)
    }
  }
  assert.ok(changes < 6)
  assert.equal(lyricFrame(s, 7400).brightThrough, s.rows.length - 1)
})
