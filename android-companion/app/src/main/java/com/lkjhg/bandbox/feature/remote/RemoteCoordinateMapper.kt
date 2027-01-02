package com.lkjhg.bandbox.feature.remote

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 触屏器坐标映射与安全触控板几何计算（纯 Kotlin，无 `android.*` 依赖，可 JVM 单测）。
 *
 * 真源：`src/utils/remotePad.js`（两端公式、舍入与越界语义 1:1 对齐）。
 *
 * 核心约定（docs/remote-controls-plan.md §1 & §6）：
 * - 手机上报当前显示宽高 (screenW, screenH) 与当前显示旋转 rot (0/1/2/3)。
 *   `touch` 协议帧的归一化坐标 (nx, ny) ∈ [0,1]² 始终处于「手机当前显示坐标系」，
 *   手机端派发前严禁再按 rot 二次旋转！
 * - 换算公式：`floor(local / (boardSize - 1) * (targetSize - 1) + 0.5)`（非负半值向正无穷，对齐 JS Math.round）。
 * - 越界一律返回 null，严禁强行夹紧或吸附到边缘。
 */
object RemoteCoordinateMapper {

    object SHAPES {
        const val RECT = "rect"
        const val CIRCLE = "circle"
        const val CAPSULE = "capsule"
    }

    object TOP_DIRS {
        const val TOP = "top"
        const val RIGHT = "right"
        const val BOTTOM = "bottom"
        const val LEFT = "left"
    }

    /** 与 `GestureEngine.Rotation` / `android.view.Surface.ROTATION_*` 一致。 */
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    const val GRID_DIV = 3
    const val THIN_LANDSCAPE_HEIGHT_RATIO = 0.55
    const val THIN_LANDSCAPE_GAIN_RATIO = 1.15
    const val DEFAULT_MAX_PATH_POINTS = 16

    data class SafeBox(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
    )

    data class SafeBoxOptions(
        val padX: Double = 0.0,
        val padY: Double = 0.0,
        val topY: Double? = null,
        val bottomY: Double? = null,
        val inset: Double = 0.0,
        val edgeInsetX: Double = 0.0,
        val capInsetTop: Double = 0.0,
        val capInsetBottom: Double = 0.0,
    )

    data class BoardRect(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val screenW: Int,
        val screenH: Int,
        val boardRotateDeg: Int,
        val topDir: String,
    )

    data class NormRect(
        val x0: Double,
        val y0: Double,
        val x1: Double,
        val y1: Double,
    )

    data class NormCoord(
        val x: Double,
        val y: Double,
    )

    data class BoardNormCoord(
        val bu: Double,
        val bv: Double,
    )

    data class PixelPoint(
        val x: Int,
        val y: Int,
    )

    data class FloatPoint(
        val x: Double,
        val y: Double,
    )

    data class GridLines(
        val v1: Int,
        val v2: Int,
        val h1: Int,
        val h2: Int,
    )

    private fun roundHalfUp(v: Double): Int = floor(v + 0.5).toInt()

    fun roundNorm(v: Double): Double = floor(v * 100000.0 + 0.5) / 100000.0

    fun normalizeBoardDeg(deg: Int): Int {
        val m = ((deg % 360) + 360) % 360
        return when (m) {
            90, 180, 270 -> m
            else -> 0
        }
    }

    fun topDirection(boardRotateDeg: Int): String = when (normalizeBoardDeg(boardRotateDeg)) {
        90 -> TOP_DIRS.RIGHT
        180 -> TOP_DIRS.BOTTOM
        270 -> TOP_DIRS.LEFT
        else -> TOP_DIRS.TOP
    }

    fun computeSafeBox(
        shape: String,
        containerW: Double,
        containerH: Double,
        opts: SafeBoxOptions = SafeBoxOptions(),
    ): SafeBox? {
        if (!containerW.isFinite() || !containerH.isFinite() || containerW < 2.0 || containerH < 2.0) {
            return null
        }
        val left: Int
        val top: Int
        val width: Int
        val height: Int

        when (shape) {
            SHAPES.CIRCLE -> {
                val inset = if (opts.inset.isFinite() && opts.inset > 0.0) opts.inset else 0.0
                val cx = containerW / 2.0
                val cy = containerH / 2.0
                val r = min(containerW, containerH) / 2.0 - inset
                if (r < 1.0) return null
                if (opts.topY != null || opts.bottomY != null) {
                    val t = opts.topY ?: 0.0
                    val b = opts.bottomY ?: containerH
                    val dy = max(abs(t - cy), abs(b - cy))
                    if (!t.isFinite() || !b.isFinite() || dy >= r || b <= t) return null
                    val halfW = floor(sqrt(r * r - dy * dy)).toInt()
                    left = floor(cx - halfW).toInt()
                    width = halfW * 2
                    top = ceil(t).toInt()
                    height = floor(b).toInt() - top
                } else {
                    val side = floor(r * sqrt(2.0)).toInt()
                    left = floor(cx - side / 2.0).toInt()
                    top = floor(cy - side / 2.0).toInt()
                    width = side
                    height = side
                }
            }
            SHAPES.CAPSULE -> {
                val edgeX = if (opts.edgeInsetX.isFinite() && opts.edgeInsetX >= 0.0) opts.edgeInsetX else 0.0
                val capT = if (opts.capInsetTop.isFinite() && opts.capInsetTop >= 0.0) opts.capInsetTop else 0.0
                val capB = if (opts.capInsetBottom.isFinite() && opts.capInsetBottom >= 0.0) opts.capInsetBottom else 0.0
                left = roundHalfUp(edgeX)
                top = roundHalfUp(capT)
                width = floor(containerW - edgeX * 2.0).toInt()
                height = floor(containerH - capT - capB).toInt()
            }
            else -> {
                val padX = if (opts.padX.isFinite() && opts.padX >= 0.0) opts.padX else 0.0
                val padY = if (opts.padY.isFinite() && opts.padY >= 0.0) opts.padY else 0.0
                left = roundHalfUp(padX)
                top = roundHalfUp(padY)
                width = floor(containerW - padX * 2.0).toInt()
                height = floor(containerH - padY * 2.0).toInt()
            }
        }
        if (width < 2 || height < 2) return null
        return SafeBox(left, top, width, height)
    }

    fun computeBoardRect(
        safeBox: SafeBox?,
        screenW: Int,
        screenH: Int,
        boardRotateDeg: Int = 0,
    ): BoardRect? {
        if (safeBox == null || safeBox.width < 2 || safeBox.height < 2) return null
        if (screenW < 2 || screenH < 2) return null
        val deg = normalizeBoardDeg(boardRotateDeg)
        val swap = deg == 90 || deg == 270
        val effW = if (swap) screenH.toDouble() else screenW.toDouble()
        val effH = if (swap) screenW.toDouble() else screenH.toDouble()
        val scale = min(safeBox.width.toDouble() / effW, safeBox.height.toDouble() / effH)
        val width = floor(effW * scale).toInt()
        val height = floor(effH * scale).toInt()
        if (width < 2 || height < 2) return null
        val left = safeBox.left + (safeBox.width - width) / 2
        val top = safeBox.top + (safeBox.height - height) / 2
        return BoardRect(left, top, width, height, screenW, screenH, deg, topDirection(deg))
    }

    fun shouldSuggestRotate(safeBox: SafeBox?, screenW: Int, screenH: Int): Boolean {
        if (safeBox == null || screenW <= screenH) return false
        val normal = computeBoardRect(safeBox, screenW, screenH, 0) ?: return false
        val rotated = computeBoardRect(safeBox, screenW, screenH, 90) ?: return false
        val normalArea = normal.width.toDouble() * normal.height.toDouble()
        val rotArea = rotated.width.toDouble() * rotated.height.toDouble()
        return normal.height < safeBox.height * THIN_LANDSCAPE_HEIGHT_RATIO &&
            rotArea > normalArea * THIN_LANDSCAPE_GAIN_RATIO
    }

    fun forwardBoardNorm(u: Double, v: Double, boardRotateDeg: Int): BoardNormCoord? {
        if (!u.isFinite() || !v.isFinite() || u !in 0.0..1.0 || v !in 0.0..1.0) return null
        return when (normalizeBoardDeg(boardRotateDeg)) {
            90 -> BoardNormCoord(1.0 - v, u)
            180 -> BoardNormCoord(1.0 - u, 1.0 - v)
            270 -> BoardNormCoord(v, 1.0 - u)
            else -> BoardNormCoord(u, v)
        }
    }

    fun inverseBoardNorm(bu: Double, bv: Double, boardRotateDeg: Int): NormCoord? {
        if (!bu.isFinite() || !bv.isFinite() || bu !in 0.0..1.0 || bv !in 0.0..1.0) return null
        return when (normalizeBoardDeg(boardRotateDeg)) {
            90 -> NormCoord(bv, 1.0 - bu)
            180 -> NormCoord(1.0 - bu, 1.0 - bv)
            270 -> NormCoord(1.0 - bv, bu)
            else -> NormCoord(bu, bv)
        }
    }

    fun fullNormRect(): NormRect = NormRect(0.0, 0.0, 1.0, 1.0)

    private fun isValidSubRect(r: NormRect): Boolean =
        r.x0.isFinite() && r.y0.isFinite() && r.x1.isFinite() && r.y1.isFinite() &&
            r.x0 >= 0.0 && r.y0 >= 0.0 && r.x1 <= 1.0 && r.y1 <= 1.0 &&
            r.x1 > r.x0 && r.y1 > r.y0

    fun zoneNormRect(zone: Int, boardRotateDeg: Int = 0): NormRect? {
        if (zone !in 0 until GRID_DIV * GRID_DIV) return null
        val col = zone % GRID_DIV
        val row = zone / GRID_DIV
        val bu0 = col.toDouble() / GRID_DIV
        val bv0 = row.toDouble() / GRID_DIV
        val bu1 = (col + 1).toDouble() / GRID_DIV
        val bv1 = (row + 1).toDouble() / GRID_DIV
        val a = inverseBoardNorm(bu0, bv0, boardRotateDeg) ?: return null
        val b = inverseBoardNorm(bu1, bv1, boardRotateDeg) ?: return null
        return NormRect(
            x0 = min(a.x, b.x),
            y0 = min(a.y, b.y),
            x1 = max(a.x, b.x),
            y1 = max(a.y, b.y),
        )
    }

    fun isInsideBoard(touchX: Double, touchY: Double, board: BoardRect?): Boolean {
        if (board == null || !touchX.isFinite() || !touchY.isFinite()) return false
        if (board.width < 2 || board.height < 2) return false
        val lx = touchX - board.left
        val ly = touchY - board.top
        return lx >= 0.0 && lx <= (board.width - 1).toDouble() &&
            ly >= 0.0 && ly <= (board.height - 1).toDouble()
    }

    fun zoneAtPoint(touchX: Double, touchY: Double, board: BoardRect?): Int {
        if (!isInsideBoard(touchX, touchY, board)) return -1
        val b = board!!
        val maxX = (b.width - 1).toDouble()
        val maxY = (b.height - 1).toDouble()
        val lx = touchX - b.left
        val ly = touchY - b.top
        val col = if (lx == maxX) GRID_DIV - 1 else floor((lx / maxX) * GRID_DIV).toInt()
        val row = if (ly == maxY) GRID_DIV - 1 else floor((ly / maxY) * GRID_DIV).toInt()
        return row * GRID_DIV + col
    }

    fun mapLocalToNorm(
        touchX: Double,
        touchY: Double,
        board: BoardRect?,
        subRect: NormRect? = null,
    ): NormCoord? {
        if (!isInsideBoard(touchX, touchY, board)) return null
        if (subRect != null && !isValidSubRect(subRect)) return null
        val b = board!!
        val maxX = (b.width - 1).toDouble()
        val maxY = (b.height - 1).toDouble()
        val bu = (touchX - b.left) / maxX
        val bv = (touchY - b.top) / maxY
        val unrot = inverseBoardNorm(bu, bv, b.boardRotateDeg) ?: return null
        if (subRect == null) return unrot
        return NormCoord(
            x = subRect.x0 + unrot.x * (subRect.x1 - subRect.x0),
            y = subRect.y0 + unrot.y * (subRect.y1 - subRect.y0),
        )
    }

    /**
     * 归一化坐标 (nx, ny) ∈ [0,1]² → 手机目标像素坐标 `[0..targetSize-1]`。
     * 越界返回 null，严禁吸附到边缘。
     */
    fun mapNormToTarget(nx: Double, ny: Double, targetW: Int, targetH: Int): PixelPoint? {
        if (!nx.isFinite() || !ny.isFinite() || nx !in 0.0..1.0 || ny !in 0.0..1.0) return null
        if (targetW < 2 || targetH < 2) return null
        return PixelPoint(
            x = roundHalfUp(nx * (targetW - 1).toDouble()),
            y = roundHalfUp(ny * (targetH - 1).toDouble()),
        )
    }

    /** §6 精确比例公式：round(local / (boardSize - 1) * (targetSize - 1))。越界返回 null。 */
    fun mapDisplayRatio(
        localX: Double,
        localY: Double,
        boardW: Int,
        boardH: Int,
        targetW: Int,
        targetH: Int,
    ): PixelPoint? {
        if (!localX.isFinite() || !localY.isFinite()) return null
        if (boardW < 2 || boardH < 2 || targetW < 2 || targetH < 2) return null
        val maxBX = (boardW - 1).toDouble()
        val maxBY = (boardH - 1).toDouble()
        if (localX < 0.0 || localX > maxBX || localY < 0.0 || localY > maxBY) return null
        return PixelPoint(
            x = roundHalfUp((localX / maxBX) * (targetW - 1).toDouble()),
            y = roundHalfUp((localY / maxBY) * (targetH - 1).toDouble()),
        )
    }

    fun mapLocalToTarget(
        touchX: Double,
        touchY: Double,
        board: BoardRect?,
        targetW: Int,
        targetH: Int,
        subRect: NormRect? = null,
    ): PixelPoint? {
        if (!isInsideBoard(touchX, touchY, board)) return null
        val b = board!!
        if (subRect == null && normalizeBoardDeg(b.boardRotateDeg) == 0) {
            return mapDisplayRatio(
                touchX - b.left,
                touchY - b.top,
                b.width,
                b.height,
                targetW,
                targetH,
            )
        }
        val norm = mapLocalToNorm(touchX, touchY, b, subRect) ?: return null
        return mapNormToTarget(norm.x, norm.y, targetW, targetH)
    }

    fun mapTargetToLocal(
        phoneX: Double,
        phoneY: Double,
        board: BoardRect?,
        targetW: Int,
        targetH: Int,
        subRect: NormRect? = null,
    ): FloatPoint? {
        if (board == null || !phoneX.isFinite() || !phoneY.isFinite()) return null
        if (targetW < 2 || targetH < 2 || board.width < 2 || board.height < 2) return null
        if (phoneX < 0.0 || phoneX > (targetW - 1).toDouble() ||
            phoneY < 0.0 || phoneY > (targetH - 1).toDouble()
        ) {
            return null
        }
        val nx = phoneX / (targetW - 1).toDouble()
        val ny = phoneY / (targetH - 1).toDouble()
        val cx: Double
        val cy: Double
        if (subRect != null) {
            if (!isValidSubRect(subRect)) return null
            if (nx !in subRect.x0..subRect.x1 || ny !in subRect.y0..subRect.y1) return null
            cx = (nx - subRect.x0) / (subRect.x1 - subRect.x0)
            cy = (ny - subRect.y0) / (subRect.y1 - subRect.y0)
        } else {
            cx = nx
            cy = ny
        }
        val fwd = forwardBoardNorm(cx, cy, board.boardRotateDeg) ?: return null
        return FloatPoint(
            x = board.left + fwd.bu * (board.width - 1).toDouble(),
            y = board.top + fwd.bv * (board.height - 1).toDouble(),
        )
    }

    /**
     * 自然竖屏归一化坐标 → 当前显示旋转方向归一化坐标（对齐 `GestureEngine.rotateToDisplay`）。
     * 注意：`touch` 协议帧中的 x/y 已是当前显示坐标系，严禁对其再次旋转！
     */
    fun rotateNaturalToDisplay(nx: Double, ny: Double, rotation: Int): NormCoord? {
        if (!nx.isFinite() || !ny.isFinite() || nx !in 0.0..1.0 || ny !in 0.0..1.0) return null
        return when (rotation) {
            ROTATION_90 -> NormCoord(1.0 - ny, nx)
            ROTATION_180 -> NormCoord(1.0 - nx, 1.0 - ny)
            ROTATION_270 -> NormCoord(ny, 1.0 - nx)
            else -> NormCoord(nx, ny)
        }
    }

    fun unrotateDisplayToNatural(dx: Double, dy: Double, rotation: Int): NormCoord? {
        if (!dx.isFinite() || !dy.isFinite() || dx !in 0.0..1.0 || dy !in 0.0..1.0) return null
        return when (rotation) {
            ROTATION_90 -> NormCoord(dy, 1.0 - dx)
            ROTATION_180 -> NormCoord(1.0 - dx, 1.0 - dy)
            ROTATION_270 -> NormCoord(1.0 - dy, dx)
            else -> NormCoord(dx, dy)
        }
    }

    fun samplePath(
        points: List<RemoteProtocol.NormPoint>?,
        maxPoints: Int = DEFAULT_MAX_PATH_POINTS,
    ): List<RemoteProtocol.NormPoint>? {
        if (points == null || points.size < 2 || maxPoints < 2) return null
        val clean = ArrayList<RemoteProtocol.NormPoint>(points.size)
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite() || p.x !in 0.0..1.0 || p.y !in 0.0..1.0) {
                return null
            }
            clean.add(RemoteProtocol.NormPoint(roundNorm(p.x), roundNorm(p.y)))
        }
        if (clean.size <= maxPoints) return clean
        val out = ArrayList<RemoteProtocol.NormPoint>(maxPoints)
        val last = clean.size - 1
        for (i in 0 until maxPoints) {
            val idx = if (i == maxPoints - 1) last else roundHalfUp((i.toDouble() / (maxPoints - 1)) * last)
            out.add(clean[idx])
        }
        return out
    }

    fun gridLines(board: BoardRect?): GridLines? {
        if (board == null || board.width < 2 || board.height < 2) return null
        return GridLines(
            v1 = roundHalfUp(board.width / 3.0),
            v2 = roundHalfUp((board.width * 2.0) / 3.0),
            h1 = roundHalfUp(board.height / 3.0),
            h2 = roundHalfUp((board.height * 2.0) / 3.0),
        )
    }
}
