/**
 * 高级计算器四机型专用键盘布局（band9 / band10: 4×6，pro336: 6×6，rw432: 8×6）。
 * 大屏在左侧增加高频功能区，右侧完整保留 4×6 数字与主运算键相对位置。
 * 配色类（单类选择器，适配 Vela）：
 *   num / fn / op / eq / clear / keyVar / keyRel / keyConst / keyTrig / keySm / keyDanger
 */

function k(t, v, cls) {
  return { t, v, cls }
}

function sci4(degOn) {
  return [
    k('sin', 'sin(', 'keyTrig'), k('cos', 'cos(', 'keyTrig'), k('tan', 'tan(', 'keyTrig'), k('函数', 'PANEL_FUNC', 'fn'),
    k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k('Ans', 'Ans', 'keyConst'), k('0', '0', 'num'), k('.', '.', 'num'), k('计算', 'EQ', 'eq')
  ]
}

function sci6() {
  return [
    k('√', 'sqrt(', 'fn'), k('x²', '^2', 'fn'), k('sin', 'sin(', 'keyTrig'), k('cos', 'cos(', 'keyTrig'), k('tan', 'tan(', 'keyTrig'), k('函数', 'PANEL_FUNC', 'fn'),
    k('x^', '^', 'fn'), k('π', 'π', 'keyConst'), k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('ln', 'ln(', 'fn'), k('e', 'e', 'keyConst'), k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('log', 'log(', 'fn'), k('|x|', '|', 'fn'), k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('n√', 'root(', 'fn'), k('logb', 'logb(', 'keySm'), k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k('±', 'SIGN', 'fn'), k('C', 'C', 'clear'), k('Ans', 'Ans', 'keyConst'), k('0', '0', 'num'), k('.', '.', 'num'), k('计算', 'EQ', 'eq')
  ]
}

function sci8(degOn) {
  return [
    k('√', 'sqrt(', 'fn'), k('n√', 'root(', 'fn'), k('x²', '^2', 'fn'), k('x³', '^3', 'fn'), k('sin', 'sin(', 'keyTrig'), k('cos', 'cos(', 'keyTrig'), k('tan', 'tan(', 'keyTrig'), k('函数', 'PANEL_FUNC', 'fn'),
    k('x^', '^', 'fn'), k('10^', 'POW10', 'fn'), k('π', 'π', 'keyConst'), k('e', 'e', 'keyConst'), k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('ln', 'ln(', 'fn'), k('log', 'log(', 'fn'), k('logb', 'logb(', 'keySm'), k('asin', 'asin(', 'keySm'), k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('1/x', 'inv(', 'fn'), k('|x|', '|', 'fn'), k('n!', '!', 'fn'), k('acos', 'acos(', 'keySm'), k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('°', '°', 'keyTrig'), k('%', '%', 'fn'), k('±', 'SIGN', 'fn'), k('atan', 'atan(', 'keySm'), k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k(degOn ? 'DEG' : 'RAD', 'DEG', 'keySm'), k('EE', 'EE', 'fn'), k('C', 'C', 'clear'), k(',', ',', 'fn'), k('Ans', 'Ans', 'keyConst'), k('0', '0', 'num'), k('.', '.', 'num'), k('计算', 'EQ', 'eq')
  ]
}

function eq4() {
  return [
    k('x', 'x', 'keyVar'), k('y', 'y', 'keyVar'), k('=', '=', 'keyRel'), k('符号', 'PANEL_SYM', 'fn'),
    k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k('换行', 'ENTER', 'fn'), k('0', '0', 'num'), k('.', '.', 'num'), k('求解', 'SOLVE', 'eq')
  ]
}

function eq6() {
  return [
    k('√', 'sqrt(', 'fn'), k('x²', '^2', 'fn'), k('x', 'x', 'keyVar'), k('y', 'y', 'keyVar'), k('=', '=', 'keyRel'), k('符号', 'PANEL_SYM', 'fn'),
    k('z', 'z', 'keyVar'), k('x^', '^', 'fn'), k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('<', '<', 'keyRel'), k('>', '>', 'keyRel'), k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('≤', '<=', 'keyRel'), k('≥', '>=', 'keyRel'), k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('|x|', '|', 'fn'), k('±', 'SIGN', 'fn'), k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k('C', 'C', 'clear'), k('ln', 'ln(', 'fn'), k('换行', 'ENTER', 'fn'), k('0', '0', 'num'), k('.', '.', 'num'), k('求解', 'SOLVE', 'eq')
  ]
}

function eq8(degOn) {
  return [
    k('√', 'sqrt(', 'fn'), k('x²', '^2', 'fn'), k('x³', '^3', 'fn'), k('x^', '^', 'fn'), k('x', 'x', 'keyVar'), k('y', 'y', 'keyVar'), k('=', '=', 'keyRel'), k('符号', 'PANEL_SYM', 'fn'),
    k('z', 'z', 'keyVar'), k('<', '<', 'keyRel'), k('>', '>', 'keyRel'), k('≤', '<=', 'keyRel'), k('(', '(', 'fn'), k(')', ')', 'fn'), k('退格', 'DEL', 'keyDanger'), k('÷', '/', 'op'),
    k('≥', '>=', 'keyRel'), k('|x|', '|', 'fn'), k('ln', 'ln(', 'fn'), k('log', 'log(', 'fn'), k('7', '7', 'num'), k('8', '8', 'num'), k('9', '9', 'num'), k('×', '*', 'op'),
    k('logb', 'logb(', 'keySm'), k('π', 'π', 'keyConst'), k('e', 'e', 'keyConst'), k('1/x', 'inv(', 'fn'), k('4', '4', 'num'), k('5', '5', 'num'), k('6', '6', 'num'), k('−', '-', 'op'),
    k('±', 'SIGN', 'fn'), k('%', '%', 'fn'), k('撤销', 'UNDO', 'fn'), k('C', 'C', 'clear'), k('1', '1', 'num'), k('2', '2', 'num'), k('3', '3', 'num'), k('+', '+', 'op'),
    k(',', ',', 'fn'), k('n√', 'root(', 'fn'), k(degOn ? 'DEG' : 'RAD', 'DEG', 'keySm'), k('Ans', 'Ans', 'keyConst'), k('换行', 'ENTER', 'fn'), k('0', '0', 'num'), k('.', '.', 'num'), k('求解', 'SOLVE', 'eq')
  ]
}

function funcPanel(degOn) {
  return [
    k('asin', 'asin(', 'keySm'), k('acos', 'acos(', 'keySm'), k('atan', 'atan(', 'keySm'), k(degOn ? 'DEG' : 'RAD', 'DEG', 'keySm'),
    k('√', 'sqrt(', 'fn'), k('n√', 'root(', 'fn'), k('x²', '^2', 'fn'), k('x³', '^3', 'fn'),
    k('x^', '^', 'fn'), k('10^', 'POW10', 'fn'), k('ln', 'ln(', 'fn'), k('log', 'log(', 'fn'),
    k('logb', 'logb(', 'keySm'), k('1/x', 'inv(', 'fn'), k('|x|', '|', 'fn'), k('n!', '!', 'fn'),
    k('π', 'π', 'keyConst'), k('e', 'e', 'keyConst'), k('°', '°', 'keyTrig'), k('%', '%', 'fn'),
    k('±', 'SIGN', 'fn'), k('EE', 'EE', 'fn'), k('C', 'C', 'clear'), k('返回', 'BACK', 'eq')
  ]
}

function symPanel() {
  return [
    k('x', 'x', 'keyVar'), k('y', 'y', 'keyVar'), k('z', 'z', 'keyVar'), k('=', '=', 'keyRel'),
    k('<', '<', 'keyRel'), k('>', '>', 'keyRel'), k('≤', '<=', 'keyRel'), k('≥', '>=', 'keyRel'),
    k('√', 'sqrt(', 'fn'), k('x²', '^2', 'fn'), k('x³', '^3', 'fn'), k('x^', '^', 'fn'),
    k('|x|', '|', 'fn'), k('ln', 'ln(', 'fn'), k('log', 'log(', 'fn'), k('logb', 'logb(', 'keySm'),
    k('1/x', 'inv(', 'fn'), k('π', 'π', 'keyConst'), k('e', 'e', 'keyConst'), k('%', '%', 'fn'),
    k('±', 'SIGN', 'fn'), k('Ans', 'Ans', 'keyConst'), k('C', 'C', 'clear'), k('返回', 'BACK', 'eq')
  ]
}

function editPanel(degOn) {
  return [
    k('←', 'LEFT', 'fn'), k('→', 'RIGHT', 'fn'), k('行首', 'HOME', 'fn'), k('行尾', 'END', 'fn'),
    k('上行', 'UP', 'fn'), k('下行', 'DOWN', 'fn'), k('退格', 'DEL', 'keyDanger'), k('撤销', 'UNDO', 'fn'),
    k('±', 'SIGN', 'fn'), k(',', ',', 'fn'), k('换行', 'ENTER', 'fn'), k('清空', 'C', 'clear'),
    k('下项', 'NEXT_ARG', 'keyTrig'), k('Ans', 'Ans', 'keyConst'), k(degOn ? 'DEG' : 'RAD', 'DEG', 'keySm'), k('返回', 'BACK', 'eq')
  ]
}

function colsFor(profile) {
  if (profile === 'rw432') return 8
  if (profile === 'pro336') return 6
  return 4
}

function maxCharsFor(profile) {
  if (profile === 'rw432') return 26
  if (profile === 'pro336') return 20
  if (profile === 'band9') return 12
  return 14
}

function getMainKeys(profile, mode, degOn) {
  const cols = colsFor(profile)
  if (mode === 'eq') {
    if (cols === 8) return eq8(degOn)
    if (cols === 6) return eq6()
    return eq4()
  }
  if (cols === 8) return sci8(degOn)
  if (cols === 6) return sci6()
  return sci4(degOn)
}

function getPanelKeys(panel, degOn) {
  if (panel === 'func') return funcPanel(degOn)
  if (panel === 'sym') return symPanel()
  if (panel === 'edit') return editPanel(degOn)
  return []
}

export default {
  colsFor,
  maxCharsFor,
  getMainKeys,
  getPanelKeys
}
