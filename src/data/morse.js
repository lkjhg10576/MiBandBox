/**
 * 摩斯电码表（ITU 基本字母、数字与常用符号）与双向编解码。
 */
const table = {
  A: '.-', B: '-...', C: '-.-.', D: '-..', E: '.', F: '..-.', G: '--.',
  H: '....', I: '..', J: '.---', K: '-.-', L: '.-..', M: '--', N: '-.',
  O: '---', P: '.--.', Q: '--.-', R: '.-.', S: '...', T: '-', U: '..-',
  V: '...-', W: '.--', X: '-..-', Y: '-.--', Z: '--..',
  '0': '-----', '1': '.----', '2': '..---', '3': '...--', '4': '....-',
  '5': '.....', '6': '-....', '7': '--...', '8': '---..', '9': '----.',
  '.': '.-.-.-', ',': '--..--', '?': '..--..', "'": '.----.', '!': '-.-.--',
  '/': '-..-.', '(': '-.--.', ')': '-.--.-', '&': '.-...', ':': '---...',
  ';': '-.-.-.', '=': '-...-', '+': '.-.-.', '-': '-....-', '_': '..--.-',
  '"': '.-..-.', '$': '...-..-', '@': '.--.-.'
}

/** 码串 → 字符 的反向表（码表本身无重复键） */
const reverse = {}
Object.keys(table).forEach((ch) => {
  reverse[table[ch]] = ch
})

function encode(text) {
  const out = []
  String(text || '')
    .toUpperCase()
    .split('')
    .forEach((ch) => {
      if (ch === ' ') out.push('/')
      else if (table[ch]) out.push(table[ch])
      else if (ch !== '\n') out.push('?')
    })
  return out.join(' ')
}

/** 把点划串归一为约定的 . / -（界面用的 · 与长横 − 也认） */
function normalizeCode(code) {
  return String(code == null ? '' : code)
    .replace(/·/g, '.')
    .replace(/[−–—]/g, '-')
    .replace(/\s+/g, '')
    .replace(/[^.-]/g, '')
}

/**
 * 单个字符解码：'.--' / '·−−' → 'W'；没有对应码表项返回 ''。
 */
function decodeLetter(code) {
  const key = normalizeCode(code)
  return key ? (reverse[key] || '') : ''
}

/**
 * 整串解码：字母之间用空白分隔、单词之间用 '/'（或连续空白）分隔。
 * 未收录的码组输出 '?'，便于输入校验。
 */
function decode(code) {
  const text = String(code == null ? '' : code).trim()
  if (!text) return ''
  return text
    .split('/')
    .map((word) => {
      const parts = word.trim().split(/\s+/)
      let out = ''
      parts.forEach((part) => {
        if (!part) return
        out += decodeLetter(part) || '?'
      })
      return out
    })
    .join(' ')
    .trim()
}

export default { table, encode, decode, decodeLetter }
