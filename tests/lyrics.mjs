// node --test tests/lyrics.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { parseLrc, buildCharTiming, buildPairs } from '../plugin/bandbox-helper/src/lrc.js'
import { timesMessage } from '../plugin/bandbox-helper/src/protocol.js'
import transfer from '../src/utils/lyricsTransfer.js'
import { parseTimingText, normalizeTiming, uniformTiming, buildDisplayLines, codePoints } from '../src/utils/lyricsTiming.js'
import { lyricMetrics, lyricFeather, layoutLyrics, lyricWindow, coversLyrics, syncLyricRows, lyricFrame, followAt, wrapLyric } from '../src/utils/lyricsLayout.js'
import { gradientRows, mistRows, fadeRows } from '../src/utils/lyricsBackground.js'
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

test('各屏幕高亮边缘在半字内由灰过渡到白，低性能模式减少图层并保留过渡', () => {
  for (const id of ['band10', 'band9', 'pro336', 'rw432', 'watch466', 'watch466_41', 'watch480']) {
    const m = metrics(id)
    const full = lyricFeather(m.featherRadius, false)
    const low = lyricFeather(m.featherRadius, true)
    assert.ok(low.length >= 2 && low.length < full.length && full.length <= 4)
    for (const layers of [full, low]) {
      assert.equal(layers[0].inset, 0)
      assert.ok(Math.abs(layers.at(-1).inset - m.font / 2) <= 1)
      let prev = -1
      let light = 0
      for (const layer of layers) {
        assert.ok(layer.inset > prev)
        prev = layer.inset
        const alpha = layer.color === '#FFFFFF'
          ? 1
          : Number(layer.color.match(/^rgba\(255,255,255,([\d.]+)\)$/)[1])
        const increase = (1 - light) * alpha
        assert.ok(increase > 0 && increase < 0.65)
        light += increase
      }
      assert.equal(light, 1)
    }
  }
})

test('长音在单字内部持续推进，字时交界处连续，末字收白后下一句不带残影', () => {
  const s = prepare(['星光照亮', '下一句'], {
    fmt: 'word', lt: [0, 2500], ct: [[0, 350, 700, 1500], []]
  })
  const at = ms => lyricFrame(s, ms, 32)
  let prev = 0
  for (let ms = 0; ms < 2500; ms += 16) {
    const f = at(ms)
    assert.ok(f.clip >= prev && f.clip <= prev + 2, '跳帧 @' + ms)
    assert.ok(f.wake > ms && f.wake <= ms + 32)
    assert.equal(f.inkRow, 0)
    prev = f.clip
  }
  assert.equal(at(700).clip, 2 * band.font)
  assert.equal(at(1100).clip, 2.5 * band.font)
  assert.ok(at(2200).clip > at(2100).clip)
  assert.ok(at(2499).clip > 4 * band.font)
  assert.equal(at(2500).inkRow, -1)
  assert.equal(at(2500).clip, 0)
})

test('中英混排按字符宽度推进，窄字和宽字使用各自的时间段', () => {
  const s = prepare(['风Wi雨'], { fmt: 'word', lt: [0], ct: [[0, 300, 600, 900]] })
  const x = ms => lyricFrame(s, ms, 32).clip
  assert.equal(x(300), band.font)
  assert.ok(x(600) - x(300) > 2 * (x(900) - x(600)))
  assert.ok(x(600) < x(750) && x(750) < x(900))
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
  assert.equal(lyricFrame(s, 3000, 40).clip, band.font + band.featherRadius)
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

test('连续扫亮缓存按折行失效，快进、倒退和重播与无缓存逐帧一致', () => {
  const lines = ['细雨Wi wide and narrow 字'.repeat(4), 'Le café', '灯光😀', 'さくらの道を歩いていく']
  const lt = lines.map((_, i) => i * 17000)
  const ct = lines.map((line, i) => Array.from(line, (_, j) => lt[i] + j * 151))
  const s = prepare(lines, { fmt: 'word', lt, ct })
  const cursor = {}
  const times = [1200, 170, 60, 153, 410, 328, 250, 52450, 0]
  for (let ms = 0; ms < s.duration; ms += 32) times.push(ms)
  for (const ms of times.concat(times.slice().reverse())) {
    assert.deepEqual(lyricFrame(s, ms, 32, cursor), lyricFrame(s, ms, 32), 'ms=' + ms)
  }
})

test('七种屏幕复用固定数量的文字节点，平滑滚动沿途有正文，跳转后没有旧颜色', () => {
  const lines = Array.from({ length: 120 }, (_, i) => ({
    text: (i % 2 ? '第' + i + '句 ' : 'Walk down the road ').repeat(1 + i % 4),
    t: 1500 * i, ct: [], tr: i % 3 ? '' : '译文'.repeat(12)
  }))
  for (const id of ['band10', 'band9', 'pro336', 'rw432', 'watch466', 'watch466_41', 'watch480']) {
    const m = metrics(id)
    const s = layoutLyrics(lines, m)
    let win = lyricWindow(s, 0)
    const slots = []
    syncLyricRows(slots, win, lyricFrame(s, 0))
    const nodes = slots.slice()
    assert.ok(slots.length < 32)
    let top = 0
    for (const i of [...lines.keys(), 11, 76, 0]) {
      const f = lyricFrame(s, s.times[i])
      if (Math.abs(top - f.target) < s.height) {
        if (!coversLyrics(s, win, f.target)) win = lyricWindow(s, (top + f.target) / 2)
        assert.ok(coversLyrics(s, win, top) && coversLyrics(s, win, f.target))
      }
      top = f.target
      win = lyricWindow(s, top, win)
      syncLyricRows(slots, win, f)
      assert.equal(slots.length, nodes.length)
      for (const r of win.rows) {
        const k = r.id % slots.length
        const slot = slots[k]
        assert.equal(slot, nodes[k])
        assert.equal(slot.line, r.line)
        assert.equal(slot.text, r.text)
        assert.equal(slot.y, r.y)
        assert.equal(slot.tr, r.tr)
        assert.equal(slot.color, r.line === i ? (r.tr ? '#DCE6F7' : '#FFFFFF')
          : !r.tr && Math.abs(r.line - i) === 1 ? '#8998B0' : '#76859F')
      }
    }
  }
})

test('逐字菜单布局在七套屏幕上四项不压页头也不压取消键', () => {
  for (const id of ['band10', 'band9', 'pro336', 'rw432', 'watch466', 'watch466_41', 'watch480']) {
    const p = JSON.parse(readFileSync(new URL('../profiles/' + id + '.json', import.meta.url)))
    const safe = p.layout.safe || { cardW: p.screen.w - 6, contentTop: 92, contentBottom: 466 }
    const m = lyricMetrics(p.screen, safe)
    assert.ok(m.menuTop >= 92)
    assert.ok(m.menuRowH >= 56 && m.menuStep > m.menuRowH)
    const lastBottom = m.menuTop + m.menuStep * 3 + m.menuRowH
    if (m.menuTipTop > 0) {
      assert.ok(lastBottom + 6 <= m.menuTipTop)
      assert.ok(m.menuTipTop + 20 < m.controls)
    } else {
      assert.ok(lastBottom + 8 <= m.controls)
    }
  }
})

test('真实播放页在长句滚动中不重建列表，密集外文只更新一层，暂停浏览和重播能复位', () => {
  const source = readFileSync(new URL('../src/pages/lyrics/word/word.ux', import.meta.url), 'utf8')
    .split('<script>')[1].split('</script>')[0].replace(/^import .*$/gm, '').replace('export default', 'return')
  const deps = {
    SCREEN: { w: 212, h: 520, shape: 'pill-shaped' }, SAFE: { cardW: 206 }, life: p => p,
    lyricMetrics, lyricFeather, lyricFrame, lyricWindow, syncLyricRows, coversLyrics, followAt, codePoints,
    gradientRows, mistRows, fadeRows
  }
  const page = new Function(...Object.keys(deps), source)(...Object.values(deps))
  const moves = []
  Object.assign(page, page.private, { playing: true, $element: () => ({ scrollTo: m => moves.push(m) }) })
  page.onInit()
  const p = page._player
  p.visible = true
  p.stepMs = 32
  const text = 'One morning I walked beyond the hill and saw the first stars quietly rising over the valley again'
  const lines = [text, '山间的风', 'Café 😀', ...Array(30).fill('尾声')]
  p.sheet = prepare(lines, {
    fmt: 'word', lt: [0, 5400, ...lines.slice(2).map((_, i) => 7400 + 2000 * i)],
    ct: [Array.from(text, (_, j) => Math.floor(j * 5400 / text.length)), [5400, 5800, 6200, 6600],
      [7400, 7500, 7600, 7700, 7800, 7900], ...lines.slice(3).map(() => [])]
  })
  page.renderAt(0, true)
  const slots = page.rows
  for (let t = 32; t < 5400; t += 32) {
    page.renderAt(t, false)
    assert.equal(page.ink, '')
    assert.equal(page.inkW, 0)
    if (p.frame.inkRow >= 0) assert.ok(page.prefix)
    assert.equal(slots, page.rows)
    page.onScroll({ scrollY: -p.target })
  }
  const from = p.target
  const to = p.sheet.starts[1].target
  assert.ok(to - from > band.height / 2 && to - from < band.height)
  page.renderAt(5400, false)
  assert.equal(page.prefix, '')
  assert.equal(page.ink, lines[1])
  assert.equal(p.target, from)
  assert.ok(coversLyrics(p.sheet, p.window, to))
  const win = p.window
  page.renderAt(5520, false)
  assert.deepEqual(moves.at(-1), { top: to, behavior: 'smooth' })
  for (let y = from; y < to; y += 8) {
    page.onScroll({ scrollY: -y })
    assert.equal(p.window, win)
  }
  page.onScroll({ scrollY: -to })
  page.renderAt(7700, false)
  assert.equal(page.inkW, 0)
  assert.equal(page.prefix, 'Café')
  page.playing = false
  page.onScroll({ scrollY: band.height - p.sheet.contentH })
  assert.equal(p.window.end, p.sheet.rows.length)
  page.renderAt(0, true)
  assert.equal(slots, page.rows)
  assert.equal(p.window.first, 0)
  assert.equal(page.prefix, 'O')
  assert.deepEqual(moves.at(-1), { top: 0, behavior: 'instant' })
})

test('逐字模式暂停翻看后点击指定句跳到该句开头并从该位置继续播放，菜单支持二次确认删除', () => {
  const source = readFileSync(new URL('../src/pages/lyrics/word/word.ux', import.meta.url), 'utf8')
    .split('<script>')[1].split('</script>')[0].replace(/^import .*$/gm, '').replace('export default', 'return')
  const removed = []
  const routes = []
  const toasts = []
  let haptics = 0
  let removeFail = false
  const gMock = {
    haptic: { short: () => { haptics++ }, long: () => { haptics++ } },
    router: {
      back: () => routes.push(['back']),
      replace: (uri, params) => routes.push(['replace', uri, params])
    }
  }
  const docsMock = {
    remove: (dir, name, cb) => {
      if (dir === 'lyrics' && removeFail) { cb(false); return }
      removed.push([dir, name])
      cb(true)
    }
  }
  const promptMock = { showToast: (o) => toasts.push(o.message) }
  const deps = {
    SCREEN: { w: 212, h: 520, shape: 'pill-shaped' }, SAFE: { cardW: 206 }, life: p => p,
    lyricMetrics, lyricFeather, lyricFrame, lyricWindow, syncLyricRows, coversLyrics, followAt, codePoints,
    gradientRows, mistRows, fadeRows,
    g: gMock, docs: docsMock, BACKGROUND_DIR: 'lyricsbg', prompt: promptMock
  }
  const page = new Function(...Object.keys(deps), source)(...Object.values(deps))
  const moves = []
  Object.assign(page, page.private, page.protected, {
    name: '晴天', docTitle: '晴天', title: '晴天', $valid: true,
    $element: () => ({ scrollTo: m => moves.push(m) })
  })
  page.onInit()
  const p = page._player
  p.visible = true
  p.stepMs = 32
  const lines = Array.from({ length: 24 }, (_, i) => i === 0 ? '前奏后第一句' : i === 5 ? '整行点亮第五句' : '第' + i + '句歌词内容很长要折行')
  const lt = lines.map((_, i) => 4000 + i * 3000)
  const ct = lines.map((line, i) => i === 5 ? [] : Array.from(line, (_, j) => lt[i] + j * 150))
  p.sheet = prepare(lines, { fmt: 'word', lt, ct })
  page.startPlay(4300)
  assert.equal(page.playing, true)
  assert.equal(page.inkShow, true)

  // 播放中点击歌词不跳转
  const targetSlot = page.rows.find((r) => r.line === 2)
  assert.ok(targetSlot)
  page.pickLine(targetSlot)
  assert.equal(p.frame.idx, 0)

  // 暂停并向下翻看第 18 句，点击后立即跳转到第 18 句开头
  page.playing = false
  page.renderAt(4300, true)
  const scrollTo18 = p.sheet.starts[18].target
  page.onScroll({ scrollY: -scrollTo18 })
  const slot18 = page.rows.find((r) => r.line === 18)
  assert.ok(slot18)
  page.pickLine(slot18)
  assert.equal(p.elapsed, lt[18])
  assert.equal(p.frame.idx, 18)
  assert.equal(page.ended, false)
  assert.equal(p.top, scrollTo18)
  assert.equal(page.timeText.startsWith('00:58 /'), true)
  assert.equal(page.rows.find((r) => r.line === 18).color, '#8E9DB6')
  assert.equal(page.inkShow, true)

  // 点击遮罩中的当前句（inkClip）可跳回该句开头
  page.renderAt(lt[18] + 600, true)
  assert.equal(page.inkShow, true)
  page.pickInk()
  assert.equal(p.elapsed, lt[18])
  assert.equal(p.frame.idx, 18)

  // 点击整行点亮句（无字时）高亮为纯白且关闭遮罩不挡后续点击
  page.onScroll({ scrollY: -p.sheet.starts[5].target })
  page.pickLine(page.rows.find((r) => r.line === 5))
  assert.equal(p.elapsed, lt[5])
  assert.equal(p.frame.idx, 5)
  assert.equal(page.inkShow, false)
  assert.equal(page.rows.find((r) => r.line === 5).color, '#FFFFFF')

  // 点击继续从跳转后的位置恢复播放
  let startedAt = null
  const origStart = page.startPlay
  page.startPlay = function (ms) { startedAt = ms; return origStart.call(this, ms) }
  page.togglePlay()
  assert.equal(startedAt, lt[5])
  assert.equal(page.playing, true)

  // 播完后（ended=true）翻看并点击第 3 句，按钮切回继续并可从第 3 句恢复
  page.playing = false
  page.ended = true
  page.renderAt(p.sheet.duration, true)
  assert.equal(page.inkShow, false)
  page.onScroll({ scrollY: -p.sheet.starts[3].target })
  const slot3 = page.rows.find((r) => r.line === 3)
  page.pickLine(slot3)
  assert.equal(page.ended, false)
  assert.equal(p.elapsed, lt[3])
  page.togglePlay()
  assert.equal(startedAt, lt[3])
  page.cancelTick()

  // 菜单：开启重置 delStep，第一次点击确认态，关闭/返回重置，失败恢复，成功删三库并退出
  page.toggleMenu()
  assert.equal(page.showMenu, true)
  assert.equal(page.playing, false)
  assert.equal(page.delStep, 0)
  page.del()
  assert.equal(page.delStep, 1)
  assert.equal(removed.length, 0)
  assert.equal(page.beforeBack(), true)
  assert.equal(page.showMenu, false)
  assert.equal(page.delStep, 0)

  page.toggleMenu()
  page.del()
  assert.equal(page.delStep, 1)
  removeFail = true
  page.del()
  assert.equal(page.delStep, 0)
  assert.equal(toasts.at(-1), '删除失败')

  removeFail = false
  globalThis.__bbNav = { previous: () => ({ route: '/pages/lylist' }) }
  try {
    page.del()
    page.del()
    assert.deepEqual(removed, [['lyrics', '晴天'], ['lyricsbg', '晴天'], ['lyricst', '晴天']])
    assert.equal(toasts.at(-1), '删除成功')
    assert.deepEqual(routes.at(-1), ['back'])

    removed.length = 0
    globalThis.__bbNav = { previous: () => ({ route: '/pages/home' }) }
    page.delStep = 1
    page.del()
    assert.deepEqual(routes.at(-1), ['replace', '/pages/lylist', undefined])
  } finally {
    delete globalThis.__bbNav
  }
  assert.ok(haptics >= 6)
})

test('逐字模式性能优化：单对象样式、followAt 不提前换窗、1px 扫亮合并、滚动去抖与跳转去重', () => {
  const s = prepare(['第一句要长到换行再长一点', '第二句歌词内容', '第三句', ...Array(40).fill('填充行')], {
    fmt: 'word',
    lt: [0, 4000, 8000, ...Array(40).fill(0).map((_, i) => 12000 + i * 2000)],
    ct: [Array.from('第一句要长到换行再长一点', (_, j) => j * 300), [4000, 4600, 5200, 5800, 6400, 7000, 7600], [], ...Array(40).fill([])]
  })
  assert.equal(s.hasSweep, true)
  const slots = []
  let win = lyricWindow(s, 0)
  syncLyricRows(slots, win, lyricFrame(s, 0), s)
  const st0 = slots[0].st
  assert.equal(st0.left, s.sidePx)
  assert.equal(st0.width, s.widthPx)
  assert.equal(st0.height, s.pitchPx)
  assert.equal(st0.lineHeight, s.pitchPx)
  assert.equal(st0.fontSize, s.fontPx)
  // 同一帧再次 sync 不得重建未变化槽的 st 引用
  syncLyricRows(slots, win, lyricFrame(s, 0), s)
  assert.equal(slots[0].st, st0)

  const source = readFileSync(new URL('../src/pages/lyrics/word/word.ux', import.meta.url), 'utf8')
    .split('<script>')[1].split('</script>')[0].replace(/^import .*$/gm, '').replace('export default', 'return')
  let syncCalls = 0
  let winCalls = 0
  const trackedSync = (...args) => { syncCalls++; return syncLyricRows(...args) }
  const trackedWin = (...args) => { winCalls++; return lyricWindow(...args) }
  const deps = {
    SCREEN: { w: 212, h: 520, shape: 'pill-shaped' }, SAFE: { cardW: 206 }, life: p => p,
    lyricMetrics, lyricFeather, lyricFrame, lyricWindow: trackedWin, syncLyricRows: trackedSync, coversLyrics, followAt, codePoints,
    gradientRows, mistRows, fadeRows, g: { haptic: { short: () => {} } }
  }
  const page = new Function(...Object.keys(deps), source)(...Object.values(deps))
  const moves = []
  Object.assign(page, page.private, {
    $valid: true, playing: true, $element: () => ({ scrollTo: m => moves.push(m) })
  })
  page.onInit()
  const p = page._player
  p.visible = true
  p.stepMs = 50
  p.sheet = s

  // 初始 snap 只 sync 一次
  page.renderAt(0, true)
  assert.equal(syncCalls, 1)
  assert.equal(moves.length, 1)

  // 1px 微步跳过 inkW 重写，>=2px 时才提交
  const w0 = page.inkW
  const f1 = lyricFrame(s, 10, 50, {})
  const f2 = lyricFrame(s, 150, 50, {})
  if (f1.clip && f1.clip + band.featherRadius - w0 < 2) {
    page.renderAt(10, false)
    assert.equal(page.inkW, w0)
  }
  assert.ok(f2.clip + band.featherRadius - w0 >= 2)
  page.renderAt(150, false)
  assert.equal(page.inkW, f2.clip + band.featherRadius)

  // followAt 等待期不提前触发 updateWindow(..., true)
  winCalls = 0
  syncCalls = 0
  p.window = { first: 0, end: 1, top: 0, bottom: 10, rows: s.rows.slice(0, 1) } // 人造不覆盖目标窗
  page.renderAt(4000, false)
  assert.equal(winCalls, 0)
  assert.equal(syncCalls, 1)

  // 暂停后亚像素滚动去重 & 已居中点击跳过多余 scrollTo
  page.playing = false
  winCalls = 0
  p.window = lyricWindow(s, 0)
  page.onScroll({ scrollY: -(p.top + 0.4) })
  assert.equal(winCalls, 0)

  const movesBefore = moves.length
  const target1 = s.starts[1].target
  page.onScroll({ scrollY: -target1 })
  page.jumpToLine(1)
  assert.equal(moves.length, movesBefore)

  // 菜单关闭后 restorePosition 强制 scrollTo 恢复滚动条
  page.toggleMenu()
  assert.equal(p.didScroll, false)
  page.showMenu = false
  page.moveTo(target1, false, true)
  assert.equal(moves.length, movesBefore + 1)

  // 纯逐行歌词不启用 sweep 节点
  const plainSheet = prepare(['纯文本第一行', '纯文本第二行'], null)
  assert.equal(plainSheet.hasSweep, false)
  p.sheet = plainSheet
  p.window = null
  p.frame = null
  p.target = null
  page.renderAt(0, true)
  assert.equal(page.hasSweep, false)
  assert.equal(page.inkShow, false)
  assert.equal(page.inkW, 0)

  // tick() 渲染耗时超过 10ms 时按 spent+16 让步，避免 16ms 死循环拉满 CPU
  p.sheet = s
  p.window = null
  p.frame = null
  p.target = null
  page.playing = true
  const delays = []
  const origSetTimeout = globalThis.setTimeout
  const origClearTimeout = globalThis.clearTimeout
  const origNow = Date.now
  let now = 10000
  Date.now = () => now
  globalThis.setTimeout = (fn, ms) => { delays.push(ms); return delays.length }
  globalThis.clearTimeout = () => {}
  const origRender = page.renderAt
  page.renderAt = (ms, snap) => {
    origRender.call(page, ms, snap)
    now += 28
  }
  try {
    p.origin = 10000
    page.tick(true)
    assert.equal(delays.at(-1), 44) // 28ms 耗时 + 16ms = 44ms，不落回 16ms 自旋
  } finally {
    Date.now = origNow
    globalThis.setTimeout = origSetTimeout
    globalThis.clearTimeout = origClearTimeout
    page.renderAt = origRender
    page.playing = false
  }
})
