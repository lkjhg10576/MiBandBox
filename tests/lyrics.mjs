// node --test tests/lyrics.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { parseLrc, buildCharTiming, buildPairs } from '../plugin/bandbox-helper/src/lrc.js'
import { timesMessage } from '../plugin/bandbox-helper/src/protocol.js'
import transfer from '../src/utils/lyricsTransfer.js'
import { parseTimingText, normalizeTiming, uniformTiming, buildDisplayLines } from '../src/utils/lyricsTiming.js'
import { lyricMetrics, layoutLyrics, lyricWindow, lyricFrame, followAt, wrapLyric } from '../src/utils/lyricsLayout.js'
import { readerMetrics } from '../src/utils/lyricMetrics.js'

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

test('先用足行宽，保留词界、标点与原始码点下标', () => {
  const rows = wrapLyric('一束光穿过微亮的云层', band.width, band.font)
  assert.deepEqual(rows.map(r => r.text.length), [7, 3])
  assert.deepEqual(wrapLyric('寄给山那边的你，晚安', band.width, band.font).map(r => r.text),
    ['寄给山那边的', '你，晚安'])
  assert.deepEqual(wrapLyric('Where the waves begin', band.width, band.font).map(r => r.text),
    ['Where the', 'waves begin'])
  const text = '  Blue sky   新的旅程😀 moon'
  const parts = wrapLyric(text, 106, 20)
  assert.ok(parts.some(r => r.text.includes('moon')))
  for (const r of parts) assert.equal(r.text, Array.from(text).slice(r.start, r.end).join(''))
  assert.equal(parts.map(r => r.text).join('').replace(/ /g, ''), text.replace(/ /g, ''))
})

test('两款跑道屏竖屏和逐字模式同字号，每行七个汉字，旋转后避开页头和按钮', () => {
  for (const [id, size] of [['band10', 28], ['band9', 26]]) {
    const m = metrics(id)
    const { screen } = JSON.parse(readFileSync(new URL('../profiles/' + id + '.json', import.meta.url)))
    const v = readerMetrics(screen, null, false)
    const h = readerMetrics(screen, null, true)
    assert.equal(m.font, size)
    assert.equal(v.font, size)
    assert.equal(v.width, m.width)
    assert.equal(v.left * 2 + v.width, screen.w)
    assert.ok(size * 7 > screen.w * 0.92)
    assert.ok(h.font > v.font && h.left >= 80 && h.left + h.width < m.controls)
    assert.ok(v.top + v.height < m.controls && h.top + h.height < screen.w)
    for (const n of [7, 8, 14, 15, 100]) {
      const rows = wrapLyric('山'.repeat(n), m.width, m.font)
      assert.equal(rows.length, Math.ceil(n / 7))
      assert.ok(rows.every((r, i) => r.start === i * 7 && r.end === Math.min(i * 7 + 7, n)))
    }
  }
})

test('扫亮沿字时连续跨行，完成的折行保留白色，下一句不继承前缀', () => {
  const ct = Array.from({ length: 9 }, (_, i) => 500 + i * 400)
  const s = prepare(['把夏天写进一封信里', '下一句'], { fmt: 'word', lt: [0, 4200], ct: [ct, []] })
  const at = ms => lyricFrame(s, ms, 40)
  assert.equal(at(499).inkRow, -1)
  assert.equal(at(499).wake, 500)
  assert.equal(at(500).wake, 540)
  assert.ok(at(500).clip < at(700).clip && at(700).clip < band.font)
  const end = at(3100)
  assert.equal(end.inkRow, 0)
  assert.equal(end.brightThrough, -1)
  assert.ok(end.clip > 6 * band.font && end.clip < 7 * band.font)
  const start = at(3300)
  assert.equal(start.inkRow, 1)
  assert.equal(start.brightThrough, 0)
  assert.equal(start.count, 1)
  assert.ok(start.clip > 0 && start.clip < band.font)
  assert.equal(start.target, end.target)
  assert.equal(at(4200).inkRow, -1)
  assert.equal(at(4200).clip, 0)
  assert.equal(at(4200).brightThrough, 2)
})

test('停顿、同刻字、混排、密集字时不空转，折行空白不吃字时', () => {
  const s = prepare(['一二三四五六七 八九', 'A😀B'], {
    fmt: 'word', lt: [0, 4000], ct: [[0, 0, 250, 300, 450, 600, 800, 1400, 1600, 3000], [4000, 4200, 4500]]
  })
  assert.equal(lyricFrame(s, 0, 40).wake, 250)
  assert.equal(lyricFrame(s, 250, 40).wake, 300)
  assert.equal(lyricFrame(s, 1400, 40).inkRow, -1)
  assert.equal(lyricFrame(s, 1600, 40).count, 1)
  assert.equal(lyricFrame(s, 2200, 40).wake, 3000)
  assert.equal(lyricFrame(s, 4200, 40).count, 2)
  assert.equal(lyricFrame(s, 4200, 40).clip, 0)
})

test('没有字时的跨屏长句能读到最后一行，停留时不模拟扫字', () => {
  const s = prepare(['山'.repeat(150), '尾声'], { fmt: 'line', lt: [0, 15000] })
  const last = s.rows[s.starts[0].count - 1]
  let prev = 0
  for (let ms = 0; ms < 15000;) {
    const f = lyricFrame(s, ms, 40)
    assert.ok(f.target >= prev && f.target - prev < s.height)
    assert.equal(f.brightThrough, last.id)
    assert.equal(f.clip, 0)
    assert.ok(f.wake > ms)
    prev = f.target
    ms = f.wake
  }
  assert.ok(last.y + band.pitch <= prev + band.height - 22)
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
