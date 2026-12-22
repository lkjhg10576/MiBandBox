# 小米手环 9 番茄钟数字

手环 9 真机横屏时，窄遮罩可能只覆盖彩色底的左半边。两行数字共用这里的反相遮罩，按原尺寸显示，保留动态取色。单行精美时钟仍使用通用遮罩。

本地工具 `tools/apply-profile.mjs` 物化 band9 时将这里的十张 PNG 复制到 `src/common/images/pomo9/`，还原基线时移除这些副本。门禁 R9 核对副本与原文件。不要把本说明放进包里。

调整几何后先用 `node --test tests/companion.mjs` 核对 `pomodoroFor` 要求的宽高。当前字高 70，数字 1 宽 25，其余宽 43。从仓库根目录可用 ImageMagick 重新生成。

```bash
for d in {0..9}; do
  w=43
  if [ "$d" = 1 ]; then w=25; fi
  convert "src/common/images/fdm_$d.png" -channel A -filter Lanczos \
    -resize "${w}x70!" +channel -strip "PNG32:assets/pomo9/fdm_$d.png"
done
```
