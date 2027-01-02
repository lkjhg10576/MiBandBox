#!/usr/bin/env node
/**
 * 包体体积门禁（docs/tall-shore-ibis.md P4）。
 *
 *   node tools/package-size.mjs <产物目录>             只读 report：逐产物字节 + 分类 payload + 汇总
 *   node tools/package-size.mjs <目录A> <目录B>        compare：逐产物差值（A 相对 B）
 *   node tools/package-size.mjs <产物目录> --check     预算门禁：超预算 exit 1
 *
 * 统计对象：目录内全部 *.rpk 与 *.abp。预算表在下方 BUDGETS —— 调整预算必须是
 * 有意识的产品/功能决策（新增功能页会增包体，需同步上调并记录原因），不许为了
 * 过门禁而放宽。预算按「2026-11-28 体积轮落定值 + 20KB 余量」设定：
 *
 *   release: band10 1,108,771 / pro336 1,105,063 / band9 1,105,301 / rw432 1,104,947
 *   debug  : band10 1,143,209（其余机型按 band10 + 4KB 计）
 *   abp    : 1,120,842（plugin wasm --minify 后）
 *
 * 优化红线：签名后的 rpk/abp 一律不许二次改写；本工具只读 zip 中央目录，不碰产物。
 */
import fs from 'node:fs'
import path from 'node:path'

// 预算按 rpk 文件名的 tag 段（.pro. / .band9. / .rw. / .S3_4_4S. 等 / 无段 = band10）与模式段
// （.release. / .debug.）分组。abp 按 manifest 名匹配（BandBox辅助.abp）。
// 2026-12-13 记账：独立账本页、数字键盘金额预览、钱包图标。band10 开发包实测
// 1,436,183 → 1,455,207 B，按新增功能给各 rpk 计 21,000 B，插件预算不变。
const BUDGETS = {
  release: {
    // 0.2.0 圆屏轮：InputMethod 的 circle 键面 + circleGeo 进每个用到键盘/伴侣的 bundle，
    // 实测每包 +6~9KB（development 模式）。预算按「支持一台新设备族」这个产品决策上调，
    // 不是给随手加功能留空间：再涨要重新逐项确认。
    // 2026-12-02 图标/毛玻璃轮：56 个 duotone 图标（52×52 RGBA）+82KB，首页氛围光 PNG +90KB；
    // debug band10 实测 1,340,410 B（上一轮 1,166,877 B）。这是用户明确要求的视觉升级，
    // 预算按实测 + 余量上调，不是为过门禁而放宽。
    // 2026-12-12 阶段 2 手机联动：新增 remote / clipboard(+show) / backup 四个页面 bundle、
    // app.jsc（restoreBoot 冷启动恢复）与 3 枚图标。debug 实测（.shots/kbq/packages 的
    // QA 包，含全部新页面）：band10 1,435,949 B，pro336/band9/rw432 约 1,432 KB
    // （18:42 构建的 app.jsc 尚含未瘦身恢复协议，按最新源码再减 ~7.3KB）。预算统一上调
    // 85,000 B（实测增量 ~71K + 余量），圆屏三档沿用既有 +10K 档差。
    // 2026-12-13 0.2.1 发行版实测（release 预算此前在 debug 块注明「暂不动，等发行版实测再定」）：
    // 圆屏三包 production 实测 S3_4_4S 1,583,128 / S4_5-41 1,583,110 / S5 1,583,871 B，
    // 比非圆屏 release 包大 ~160KB —— 来自 70+ 页的 SHAPE==='circle' 运行期几何分支、
    // 逐盒替换表与圆屏素材（debug 预算块有逐轮实测记录）。按实测 + ~20KB 余量定档 1,605,000；
    // 非圆屏四包实测 1,420,xxx，沿用 1,446,000 / 1,450,000 不动。
    // 2026-12-27 0.2.4 发行版实测（0.2.3 暂时下线的热搜榜 / RSS 阅读恢复上线并重做：
    // 新增 pages/feedsrc 来源选择页、连续滚动 RSS 阅读页、股票今日盈亏，叠加首页翻页原地复用
    // 与图标 36 源图等 0.2.4 改动）：band10 1,445,679 / pro336 1,445,307 /
    // band9 1,451,563 / rw432 1,451,242 B。这是「恢复信息流两项工具」的功能增量，
    // 不是为过门禁放宽；按实测 + ~8KB 余量统一上调到 1,460,000（四档同价）。
    // 2026-12-28 优化轮（全面瘦身与运行时性能）：P1–P3 公共模块去重/主题按需拆分/重依赖拆分/
    // 无损 PNG 重编码/QA 探测移除后，production 同模式实测 band10 1,330,733 / pro336 1,330,770 /
    // band9 1,336,751 / rw432 1,339,505 B（较基线 -111~115KB，-7.7~7.95%），圆屏三包
    // S3_4_4S 1,504,155 / S4_5-41 1,503,992 / S5 1,504,732 B（-7.05~7.06%）。
    // 预算按实测 + ~8KB 余量收紧（不回退到旧档，防止新增功能悄悄吃掉瘦身收益）。
    // 2027-01-02 0.2.5 发行版实测（0.2.4 之后新增高级计算器全面增强：统一 AST / 表达式编辑器 /
    // 四机型专用键盘；触屏器 v2 触控板整屏手势直通识别与进入前提醒；新增快捷控制工具；
    // 首页自定义排序与布局同步协议；RSS 进度修复与性能优化轮）：band10 1,428,000 /
    // pro336 1,428,006 / band9 1,434,036 / rw432 1,436,352 B。按实测 + ~8KB 余量统一上调
    // release 四档到 1,445,000；圆屏三档由 circle 分支按 0.2.5 实测另定。
    '': 1445000,
    pro: 1445000,
    band9: 1445000,
    rw: 1445000,
    'S3_4_4S': 1514000,
    'S4_5-41': 1514000,
    'S5': 1514000
  },
  debug: {
    // 2026-12-20 信息流扩容轮：新增热搜榜（pages/hot）与 RSS 阅读（pages/rss/list|read）
    // 三个页面 bundle、feedBase/feedFs/feedText/feedTransport 传输层、hot/rss 协议栈与
    // 两枚图标。Beta 0.2.3-428 实测：band10 1,496,267 / pro336 1,496,023 /
    // band9 1,488,186 / rw432 1,498,026 B，按实测 + ~5KB 余量定档。
    // 圆屏三档未在本轮出包，沿用旧值，圆屏分支出包时按实测重新定档。
    // 2026-12-20 0.2.3 卡死专项轮：首页翻页合并/单次提交、生命周期身份与导航回滚、
    // 冷启动存储超时与回调卫生、84 页时钟退订守卫与 haptic 定时器分类。Beta 0.2.3-430
    // 实测：band10 1,513,283 / pro336 1,512,940 / band9 1,505,187 / rw432 1,514,985 B，
    // 按实测 + ~5KB 余量定档。
    '': 1519000,
    pro: 1518000,
    // 2026-12-22 手环 9 旋转画布不能可靠拉伸数字，番茄钟专用 10 张 RGBA 遮罩
    // 共 10,512 B，加条目和签名开销共计约 14 KB。Beta 433 实测 1,519,245 B。
    // 2026-12-23 桌面伴侣充电预计时间（chargeEstimate/boltGreen）与首页左右滑动翻页：
    // Beta 0.2.4-434 实测 band10 1,518,316 / pro336 1,517,999 / band9 1,524,251 /
    // rw432 1,520,039 B，按实测 + ~5KB 余量定档（rw 原档 1,520,000 仅超 39 B）。
    // 2026-12-25 图标重绘轮：hot.png / rss.png 由占位图换成正式图标（+2,954 / +2,982 B，
    // 压缩后进 rpk 约 +3KB/包）。Beta 0.2.4-438 实测 band10 1,526,907 / pro336 1,526,590 /
    // band9 1,532,988 / rw432 1,528,663 B，按实测 + ~5KB 余量定档。
    // 2026-12-26 RSS 连续滚动阅读升级：read.ux 改为连续滚动段落拼接、实测高度修正、
    // 字号重排锚点恢复、离线缺口补齐与异常恢复（未压缩开发态 read.jsc 约 +4.8KB，叠加
    // textMetrics 代理对宽度修正与当前工作区股票详情增量）。Beta 0.2.4-444 实测：
    // band10 1,536,472 / pro336 1,536,150 / band9 1,542,491 / rw432 1,538,180 B，
    // 按实测 + ~5KB 余量定档。
    // 2026-12-27 信息流源选择轮：新增 pages/feedsrc 页面 bundle 与 feedSourceSession.js、
    // hot/rss 列表改版。Beta 0.2.4-448 实测 band10 1,543,474 B（上轮 +7,002 B），
    // 按实测 + ~5KB 余量定档，非圆屏各档平移同一增量；圆屏三档本轮未出包沿用旧值。
    // 2026-12-28 优化轮：development 同模式实测 band10 1,376,395 / pro336 1,376,293 /
    // band9 1,382,403 / rw432 1,385,130 B（-7.7~7.9%）；圆屏 S3_4_4S 1,554,821 /
    // S4_5-41 1,554,888 / S5 1,555,502 B（-7.02%）。按实测 + ~8KB 余量收紧。
    // 2027-01-01 高级计算器全面增强轮（Beta 0.2.4-459）：仅 pages/calculator/calculator.jsc
    // 增 +26.2KB（AST 统一解析/二次根式/分式与根式方程/自动验根/表达式编辑器/四机型专用键盘
    // 与结果详情·验根详情·帮助覆盖层），其余页面与 app.jsc 零增量。
    // 实测（调整前首次构建）：band10 1,407,885 / pro336 1,407,767 / band9 1,413,920 /
    // rw432 1,416,686 B。按实测 + ~6KB 余量上调非圆屏四档 debug 预算。
    // 2027-01-01 首页自定义排序与双向同步轮（Beta 0.2.5-462）：新增 homeProtocol/homeBridge
    // （经 homeBridgeApi 垫片避免 transfer.jsc 重复打包，transfer 仅 +367B）、kv.flush(cb)
    // 与 Band 9 双存储确认回调（app.jsc 仅 +689B）、homeOrder 排序数据层（home.jsc +6,119B，
    // 其余引用 homeTools 的 5 页各 +~470B）。实测：band10 1,417,511 / pro336 1,417,400 /
    // band9 1,423,557 / rw432 1,426,310 B（较 460 净增 +9.5KB）。按实测 + ~5.5KB 余量上调。
    // 2027-01-02 远程控制增强轮（Beta 0.2.5-463）：手势宏/录制、快捷操作、触控校准与
    // 首页布局双向同步等新增功能，实测 band10 1,469,465 / pro336 1,469,347 /
    // band9 1,475,498 / rw432 1,477,778 B（较 462 净增 ~45KB）。按实测 + ~5KB 余量上调。
    // 2027-01-02 触控板提醒与双击退出（Beta 0.2.5-465）：remote.ux 新增 padConfirm 提醒卡片与
    // 顶部时间双击退出命中区，实测 band10 1,474,587 / pro336 1,474,506 /
    // band9 1,480,663 / rw432 1,482,939 B（较 464 净增 ~2.1KB）。按实测 + ~5KB 余量上调。
    '': 1479000,
    pro: 1479000,
    band9: 1485000,
    rw: 1487000,
    // 2027-01-01 circle 合并 main 0.2.5（高级计算器 + 节假日同步 + 圆屏日历/高级计算器/荧光棒）：
    // Beta 0.2.5-461 实测 S3_4_4S 1,592,544 / S4_5-41 1,592,635 / S5 1,593,231 B
    // （较优化轮 1,554,821~1,555,502 B 增 +37.7KB：含高级计算器引擎/圆屏弦宽版式与节假日同步）。
    // 2027-01-02 circle 合并 main 0.2.5 完整改动（Beta 0.2.5-469）：新增快捷控制 pages/quickctl、
    // 触屏器 v2（remoteGesture/remotePad/remoteClient/提醒卡/双击退出）、首页布局双向同步
    // （homeBridge/homeProtocol/homeOrder）与笔记修复，实测 S3_4_4S 1,659,760 /
    // S4_5-41 1,659,821 / S5 1,660,446 B（较 461 增 +67.2KB，与 main 非圆屏增量 +65KB 同量级）。
    // 按实测 + ~7.5KB 余量上调圆屏三档 debug 预算。
    'S3_4_4S': 1668000,
    'S4_5-41': 1668000,
    'S5': 1668000
  },
  abp: 1142000
}

function listArtifacts(dir) {
  const out = []
  for (const name of fs.readdirSync(dir).sort()) {
    if (name.endsWith('.rpk')) out.push({ file: path.join(dir, name), kind: 'rpk', name })
    if (name.endsWith('.abp')) out.push({ file: path.join(dir, name), kind: 'abp', name })
  }
  return out
}

// 只读解析 zip 中央目录：逐 entry 压缩/未压缩大小 + 按扩展名分类
function readZip(buf) {
  let eocd = -1
  for (let i = buf.length - 22; i >= 0 && i >= buf.length - 65557; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break }
  }
  if (eocd < 0) throw new Error('不是 zip（EOCD 缺失）')
  const count = buf.readUInt16LE(eocd + 10)
  let p = buf.readUInt32LE(eocd + 16)
  const byExt = {}
  let jscComp = 0, jscCount = 0, jscMax = 0, jscMaxName = ''
  let payload = 0, entries = 0
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(p) !== 0x02014b50) break
    const comp = buf.readUInt32LE(p + 20)
    const nameLen = buf.readUInt16LE(p + 28)
    const extraLen = buf.readUInt16LE(p + 30)
    const commLen = buf.readUInt16LE(p + 32)
    const name = buf.toString('utf8', p + 46, p + 46 + nameLen)
    const ext = (name.match(/\.([a-z0-9]+)$/i) || [, 'none'])[1].toLowerCase()
    if (name.endsWith('/')) {
      p += 46 + nameLen + extraLen + commLen
      continue
    }
    entries++
    payload += comp
    byExt[ext] = byExt[ext] || { n: 0, comp: 0 }
    byExt[ext].n++
    byExt[ext].comp += comp
    if (ext === 'jsc') {
      jscCount++
      jscComp += comp
    }
    p += 46 + nameLen + extraLen + commLen
  }
  return { entries, payload, byExt, jsc: { count: jscCount, comp: jscComp } }
}

function measure(file) {
  const buf = fs.readFileSync(file)
  const z = readZip(buf)
  return {
    file,
    bytes: buf.length,
    entries: z.entries,
    payload: z.payload,
    overhead: buf.length - z.payload,
    byExt: z.byExt,
    jsc: z.jsc
  }
}

// 包名真源 src/manifest.json：rpk 文件名以包名开头，剥掉后再解析 tag/mode 段
// （包名本身含点，直接正则会把包名段误当 tag）
const PKG = (() => {
  try {
    return JSON.parse(fs.readFileSync('src/manifest.json', 'utf8')).package
  } catch (e) {
    return 'com.lkjhg.bandbox'
  }
})()

function tagOf(name) {
  // <pkg>.<tag>.<mode>.<ver>.rpk / <pkg>.<mode>.<ver>.rpk（band10 无 tag）
  const base = name.startsWith(PKG + '.') ? name.slice(PKG.length + 1) : name
  const parts = base.split('.')
  const modeIdx = parts.findIndex((p) => p === 'release' || p === 'debug')
  const mode = modeIdx >= 0 ? parts[modeIdx] : ''
  const tag = modeIdx === 1 ? parts[0] : ''
  return { tag, mode }
}

function report(dir) {
  const arts = listArtifacts(dir).map((a) => ({ ...a, m: measure(a.file) }))
  if (!arts.length) {
    console.log(`目录里没有 rpk/abp 产物：${dir}`)
    return arts
  }
  let rpkSum = 0, abpSum = 0, abp = null
  console.log(`== ${dir} ==`)
  for (const a of arts) {
    const t = a.kind === 'rpk' ? tagOf(a.name) : null
    const label = a.kind === 'rpk' ? `rpk ${t.mode}/tag"${t.tag || 'band10'}"` : 'abp'
    console.log(
      `${a.name}  ${label}  ${a.m.bytes} B  (payload ${a.m.payload}, 固定开销 ${a.m.overhead}, ` +
        `entries ${a.m.entries}, jsc ${a.m.jsc.count}个/${a.m.jsc.comp}B)`
    )
    const exts = Object.entries(a.m.byExt).sort((x, y) => y[1].comp - x[1].comp)
      .map(([k, v]) => `.${k}:${v.comp}`).join(' ')
    console.log(`    分类: ${exts}`)
    if (a.kind === 'rpk') rpkSum += a.m.bytes
    else abp = a.m.bytes
  }
  if (abp !== null) {
    const maxRpk = Math.max(...arts.filter((a) => a.kind === 'rpk').map((a) => a.m.bytes))
    console.log(`单用户下载（最大 rpk + abp）: ${maxRpk + abp} B`)
    console.log(`全量发布（全部 rpk + abp）  : ${rpkSum + abp} B`)
  }
  return arts
}

function compare(dirA, dirB) {
  const A = listArtifacts(dirA)
  const B = listArtifacts(dirB)
  const mapB = {}
  for (const b of B) mapB[b.kind + ':' + b.name.replace(/\.\d+(\.\d+)*\.(?=[^0-9]*$)/, '.<ver>.').replace(/\.debug\.|\.release\./, '.<mode>.')] = b
  // 简化配对：按 tag+kind 匹配（版本号与模式段允许不同）
  const keyOf = (a) => {
    if (a.kind === 'abp') return 'abp'
    const t = tagOf(a.name)
    return 'rpk:' + (t.tag || 'band10')
  }
  const mapB2 = {}
  for (const b of B) mapB2[keyOf(b)] = b
  for (const a of A) {
    const b = mapB2[keyOf(a)]
    if (!b) {
      console.log(`${keyOf(a)}: B 目录无对应产物`)
      continue
    }
    const ma = measure(a.file)
    const mb = measure(b.file)
    const d = ma.bytes - mb.bytes
    console.log(
      `${keyOf(a)}: ${ma.bytes} vs ${mb.bytes} = ${d >= 0 ? '+' : ''}${d} B ` +
        `(payload ${ma.payload - mb.payload >= 0 ? '+' : ''}${ma.payload - mb.payload})`
    )
  }
}

function check(dir) {
  const arts = listArtifacts(dir)
  let failed = 0
  for (const a of arts) {
    const m = measure(a.file)
    let budget = null
    let label = a.name
    if (a.kind === 'abp') {
      budget = BUDGETS.abp
    } else {
      const t = tagOf(a.name)
      budget = (BUDGETS[t.mode] || {})[t.tag || '']
      if (budget === undefined) budget = (BUDGETS[t.mode] || {}).pro
      label += ` (${t.mode}/tag ${t.tag || 'band10'})`
    }
    if (budget === undefined || budget === null) {
      console.log(`  ? ${label}: 无预算项，跳过`)
      continue
    }
    const ok = m.bytes <= budget
    if (!ok) failed++
    console.log(`  ${ok ? '✓' : '✗'} ${label}: ${m.bytes} / 预算 ${budget} ${ok ? '' : '—— 超 ' + (m.bytes - budget) + ' B'}`)
  }
  if (!arts.length) {
    console.log('  ? 目录里没有 rpk/abp 产物')
    return 0
  }
  if (failed) {
    console.log(`预算门禁不通过：${failed} 项超预算。包体变化需要有意识的决策（同步上调 BUDGETS 并记录原因）。`)
    return 1
  }
  console.log('预算门禁通过')
  return 0
}

function main() {
  const args = process.argv.slice(2).filter((a) => a !== '--check')
  const isCheck = process.argv.includes('--check')
  if (args.length === 0) {
    console.error('用法: node tools/package-size.mjs <产物目录> [--check] | <目录A> <目录B>')
    process.exit(2)
  }
  if (args.length === 2 && !isCheck) {
    compare(args[0], args[1])
    return
  }
  if (isCheck) {
    process.exit(check(args[0]))
  }
  report(args[0])
}

main()
