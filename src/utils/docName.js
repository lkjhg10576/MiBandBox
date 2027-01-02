/**
 * 文档文件名/标题归一化：纯函数、无平台依赖、不 import 任何模块。
 *
 * docs.js（笔记本/歌词本落盘）与 lyricsDoc.js（歌词解析判定首行是否标题）
 * 共用这一套规则，避免「判定是不是标题」和「生成文件名」两处规则漂移。
 * 单独成模块是为了让 docs.js 不必为了 safeName 把整个歌词解析器拉进 bundle。
 */

/** 文件名/标题的最大长度（与落盘文件名长度上限一致）。 */
export const MAX_TITLE_LEN = 24

/**
 * 标题归一化：与落盘文件名规则一致。
 * 去非法字符 → 空白折叠 → trim → 截断到 24 字。
 *
 * 注意：用 String(s || '') 而不是 String(s ?? '')，
 * 是为了与旧版 safeName 的行为逐字一致（旧版对 0 / false 会得到空串）。
 */
export function normalizeTitle(s) {
  let out = String(s || '')
    .replace(/[\\/:*?"<>|]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, MAX_TITLE_LEN)
  if (out.length) {
    const last = out.charCodeAt(out.length - 1)
    if (last >= 0xd800 && last <= 0xdbff) out = out.slice(0, -1)
  }
  return out
}
