/**
 * HexKeypad 几何契约 —— 纯函数、无状态（与 circleGeo.js 同一套路）。
 *
 * 为什么单独成模块：HexKeypad.ux 的键面几何全部在运行期由本文件算出，
 * 七个 profile 都不需要新的构建期替换对（InputMethod.ux 也不在圆屏替换表里，
 * 圆屏键面同样走运行期分支，见 tools/gen-watch-profile.mjs 的 AUDIT_SKIP）。
 * 单测 tools/test-keypad-geo.mjs 直接 import 本文件，对全部 profile 核对几何。
 *
 * 数值来源（与 profiles/*.json 的 InputMethod 替换对逐一对齐，保证可见结果一致）：
 *   - 根容器：keyboardRootGeometry(IME, SCREEN)（完成栏 32 + 键盘体，底贴画布底，只绑 top）
 *   - 胶囊屏（band10/band9）：192 宽键面居中，60×60 圆键（band10 偏移 10 / band9 偏移 0）
 *   - pro336（rect 336）：键面通栏（偏移 0），键仍 60×60；控制条/删除键位置取 pro336 替换对值
 *   - rw432（rect 432）：键面通栏，38×50 小键（rw432 替换对 .calbtn66）；装饰弧线移出屏幕（top 999）
 *   - 圆屏（watch466 / watch466_41 / watch480）：IME 令牌经 circleGeo 逐行裁安全盒
 *     （与 InputMethod.ux 圆屏分支同一公式；hex/rgb 键面无空格行）
 */
import { CIRCLE, keyboardRows, keyboardRootGeometry, fitBox } from "../../utils/circleGeo.js";

/** hex 键面（进制转换页）：数字行 + A-F 行 */
export const HEX_KEYS = [
  ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
  ["A", "B", "C", "D", "E", "F"],
];

/** rgb 键面（色卡/精美样式颜色页）：数字行 + 逗号行（逗号放行首，无需横滚即可达） */
export const RGB_KEYS = [
  ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
  [","],
];

export function keypadFace(type) {
  return type === "rgb" ? RGB_KEYS : HEX_KEYS;
}

/**
 * 计算键面几何。入参与 layout.js 同构（screen = SCREEN、ime = IME、shape = SHAPE）。
 * 返回对象字段即 HexKeypad.ux 的 data 字段（onInit 一次性写入，键面进页即固定）。
 */
export function keypadGeometry(screen, ime, shape, type) {
  const face = keypadFace(type);
  const root = keyboardRootGeometry(ime, screen);
  const isCircle = shape === CIRCLE || (ime && ime.mode === "circle");
  const base = {
    isCircle,
    rootH: root.rootH,
    rootTop: root.top,
    // 完成栏文字宽：基线 178；rw432 替换对把它拉到通栏（width:178px → width:432px）
    doneTextW: 178,
  };
  if (isCircle) return circleFace(base, screen, ime, face);
  return rectFace(base, screen, ime, shape, face);
}

/** 非圆屏（pill/rect）：胶囊 192 宽居中键面 / rect 通栏键面 */
function rectFace(base, screen, ime, shape, face) {
  const w = screen.w;
  const isRect = shape === "rect";
  // rw432 族（432 通栏小键）与 pro336 族（336 通栏、键沿用基线 60×60）的分界：
  // 非圆屏 IME.kbW 只有 192 / 336 / 432 三档，与 profiles 一一对应。
  const isRw = isRect && w >= 432;
  const kbW = ime.kbW || 192;
  // 键面内容宽居中偏移：band10 (212-192)/2=10、band9 0；rect kbW==屏宽 → 0
  const offset = Math.round((w - kbW) / 2);

  let geo;
  if (isRw) {
    // rw432：38×50 小键、行高 52、第二行 margin-top 4（rw432 替换对）
    geo = {
      keyW: 38, keyH: 50, keyR: 16, keyFont: 24,
      rowH: 52, row2Mt: 4,
      faceLeft: 0, scrollPad: 6,
      searchL: 12, searchW: 408, delL: 352, delW: 56,
      arcTop: 999, arcMl: 0, // 装饰弧线移出屏幕（rw432 替换对 top:82px → top:999px）
      scrollDiv: 1,
      doneTextW: w,
    };
  } else if (isRect) {
    // pro336：键面通栏、键沿用基线 60×60；控制条/删除键/弧线位置取 pro336 替换对值
    geo = {
      keyW: 60, keyH: 60, keyR: 30, keyFont: 32,
      rowH: 60, row2Mt: -5,
      faceLeft: 3, scrollPad: 0,
      searchL: 12, searchW: 312, delL: 276, delW: 48,
      arcTop: 82, arcMl: 74,
      scrollDiv: 291,
    };
  } else {
    // 胶囊屏（band10/band9）：192 宽键面居中、60×60 圆键，全部基线字面量
    geo = {
      keyW: 60, keyH: 60, keyR: 30, keyFont: 32,
      rowH: 60, row2Mt: -5,
      faceLeft: 3, scrollPad: offset,
      searchL: 3, searchW: 186, delL: 135, delW: 48,
      arcTop: 82, arcMl: offset,
      scrollDiv: 633,
    };
  }
  geo.delH = 42;
  geo.kbW = kbW;
  geo.offset = offset;
  // 第二行左缩进：hex 面基线 32（rw432 10）；rgb 面逗号放行首（0）
  const row2Ml = face === RGB_KEYS ? 0 : (isRw ? 10 : 32);
  geo.faceRows = [
    { keys: face[0], ml: 0, mt: 0, h: geo.rowH },
    { keys: face[1], ml: row2Ml, mt: geo.row2Mt, h: geo.rowH },
  ];
  // 控制条（search 底图 + 删除键的容器）：胶囊居中 192 宽 / rect 通栏
  geo.ctlLeft = offset;
  geo.ctlW = kbW;
  return Object.assign(base, geo);
}

/**
 * 圆屏键面：IME 令牌（rootH/top/ctlH/keyH/keyW/gap/rowGap/inset/keyFont/btnW/controlW）
 * 经 circleGeo 裁安全盒，换算成 root 相对坐标。与 InputMethod.ux syncKb 同一公式，
 * 但 hex/rgb 键面没有候选行 / 语言键 / 空格行，控制行只剩删除键。
 */
function circleFace(base, screen, ime, face) {
  const root = keyboardRootGeometry(ime, screen);
  const rootTop = root.top;
  // 与 InputMethod.ux syncKb 一致：圆屏键面用理想圆（不带 mask），形状常量 CIRCLE
  const scr = { w: screen.w, h: screen.h, shape: CIRCLE, cap: screen.cap };
  const inset = ime.inset || 6;
  const doneH = 32;
  const ctlH = ime.ctlH || 44;
  const ctlTop = rootTop + doneH + 6;
  const ctl = fitBox(CIRCLE, scr, { y: ctlTop, h: ctlH, w: ime.controlW || 420 }, { inset });
  const btnW = ime.btnW || 50;
  const ctlData = { x: ctl.x, y: ctl.y - rootTop, w: ctl.w, h: ctlH, b3: (btnW + 4) * 2, btnW };
  const keyH = ime.keyH || 56;
  const rowGap = ime.rowGap != null ? ime.rowGap : 6;
  const rowsTop = ctlTop + ctlH + 6;
  const counts = face.map((r) => r.length);
  const laid = keyboardRows(CIRCLE, scr, {
    rows: counts,
    top: rowsTop,
    keyH: keyH,
    rowGap: rowGap,
    gap: ime.gap != null ? ime.gap : 4,
    maxKeyW: ime.keyW || 44,
    minKeyW: ime.minKeyW || 28,
    inset: inset,
  });
  const keyFont = ime.keyFont || 26;
  const kbRows = laid.map((r, i) => ({
    x: r.x,
    y: r.y - rootTop,
    w: r.w,
    h: r.h,
    keys: face[i].map((k, j) => ({
      t: k, w: r.keyW, h: r.h, fs: keyFont,
      mr: j === face[i].length - 1 ? 0 : r.gap,
    })),
  }));
  return Object.assign(base, { ctl: ctlData, kbRows });
}