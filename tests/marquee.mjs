// node --test tests/marquee.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import M from '../src/utils/marqueeState.js'

test('播放字号按配置字号等比放大：三档必须区分开', () => {
  // 旧公式 max(56, size+22) / max(88, size+50) 把 24/30/38 压成同一值，字号调节失效
  assert.deepEqual([24, 30, 38].map((s) => M.displayFontSize(s, true)), [45, 56, 71])
  assert.deepEqual([24, 30, 38].map((s) => M.displayFontSize(s, false)), [70, 88, 111])
  assert.equal(M.displayFontSize(30, true), 56, '中档竖屏保持 56px')
  assert.equal(M.displayFontSize(30, false), 88, '中档横屏保持 88px')
  assert.equal(M.displayFontSize(0, true), 56, '缺省字号按中档 30px')
})

test('放大后 copyWidth 仍装得下正文宽度', () => {
  const samples = ['BandBox', 'BandBox · 手腕上的百宝箱', 'Hello World 123']
  for (const text of samples) {
    for (const fs of [45, 56, 70, 71, 88, 111]) {
      assert.ok(M.copyWidth(text, fs) >= M.estimateTextWidth(text, fs), `${text} @${fs}`)
    }
  }
})
