// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

internal data class CcGroupCircle(
    val x: Float,
    val y: Float,
    val size: Float,
    val compact: Boolean = false,
)

internal data class CcGroupSlotPlacement(
    /** 0..6 for a tile group slot, or -1 for an overflow placeholder circle. */
    val slotIndex: Int,
    val x: Float,
    val y: Float,
    val size: Float,
    val inCluster: Boolean,
    val compact: Boolean,
)

internal data class CcGroupRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

internal data class CcGroupLayout(
    val placements: List<CcGroupSlotPlacement>,
    val cluster: CcGroupRect?,
    val cols: Int,
    val rows: Int,
)

private const val CC_GROUP_MAX_COLUMNS = 5
private const val CC_GROUP_ROW_HEIGHT_RATIO = 2.14f

/**
 * Constant-button-size adaptive collapsed layout shared by SystemUI and app previews.
 *
 * - Keeps the direct button diameter consistent with the canonical `2×2` button size.
 * - Caps columns per row at 5 (`2..5`), with `gridW >= 2` and `gridH in 1..2`.
 * - When `cols * rows < 7`: places `cols * rows - 1` direct buttons (extracting additional slots
 *   beyond the first 3 when room allows) and puts remaining slots in the trailing `2×2` mini cluster
 *   (filling leftover mini spots with placeholder circles).
 * - When `cols * rows >= 7`: extracts all 7 slots as full-size buttons and fills extra cells with
 *   placeholder circles (no mini cluster).
 */
internal fun ccGroupLayout(
    width: Float,
    height: Float,
    gapPercent: Int,
    gridW: Int = 2,
    gridH: Int = 2,
    hideMiniCluster: Boolean = false,
): CcGroupLayout {
    if (width <= 0f || height <= 0f) {
        return CcGroupLayout(emptyList(), null, 2, gridH.coerceIn(1, 2))
    }

    val rows = gridH.coerceIn(1, 2)
    val ref2 = if (rows == 2) height else height * CC_GROUP_ROW_HEIGHT_RATIO
    val insetY = ref2 * .095f
    val gap = ref2 * gapPercent / 100f
    val baseSize = ((ref2 - 2f * insetY - gap) / 2f).coerceAtLeast(0f)
    val targetSize = if (rows == 2) baseSize else minOf(baseSize, height * .84f)
    val insetX = when {
        gridW <= 1 -> ((width - targetSize) / 2f).coerceAtLeast(width * .095f)
        rows == 2 -> insetY
        else -> ((height - targetSize) / 2f).coerceAtLeast(height * .095f)
    }
    val availW = (width - 2f * insetX).coerceAtLeast(0f)
    val availH = (height - 2f * (if (rows == 2) insetY else (height - targetSize) / 2f)).coerceAtLeast(0f)

    val minCols = if (rows == 1) 2 else 1
    val cols = when {
        gridW >= 4 -> CC_GROUP_MAX_COLUMNS
        else -> gridW.coerceIn(minCols, CC_GROUP_MAX_COLUMNS)
    }
    val colGap = if (cols >= CC_GROUP_MAX_COLUMNS) {
        minOf(gap, availW * (gapPercent / 100f) * .42f)
    } else {
        gap
    }

    val size = minOf(
        targetSize,
        ((availW - (cols - 1) * colGap) / cols).coerceAtLeast(0f),
        ((availH - (rows - 1) * gap) / rows).coerceAtLeast(0f),
    ).coerceAtLeast(0f)
    val stepX = size + colGap
    val stepY = size + gap
    val left = (width - (cols * size + (cols - 1) * colGap)) / 2f
    val top = (height - (rows * size + (rows - 1) * gap)) / 2f

    val totalCells = cols * rows
    val placements = mutableListOf<CcGroupSlotPlacement>()

    if (hideMiniCluster || totalCells >= CC_TILE_GROUP_SLOT_COUNT) {
        for (cellIndex in 0 until totalCells) {
            val c = cellIndex % cols
            val r = cellIndex / cols
            val slotIndex = if (cellIndex < CC_TILE_GROUP_SLOT_COUNT) cellIndex else -1
            placements.add(
                CcGroupSlotPlacement(
                    slotIndex = slotIndex,
                    x = left + c * stepX,
                    y = top + r * stepY,
                    size = size,
                    inCluster = false,
                    compact = false,
                ),
            )
        }
        return CcGroupLayout(placements, cluster = null, cols = cols, rows = rows)
    }

    val directCount = totalCells - 1
    for (cellIndex in 0 until directCount) {
        val c = cellIndex % cols
        val r = cellIndex / cols
        placements.add(
            CcGroupSlotPlacement(
                slotIndex = cellIndex,
                x = left + c * stepX,
                y = top + r * stepY,
                size = size,
                inCluster = false,
                compact = false,
            ),
        )
    }

    val clusterCol = directCount % cols
    val clusterRow = directCount / cols
    val clusterX = left + clusterCol * stepX
    val clusterY = top + clusterRow * stepY
    val miniGap = size * .12f
    val miniSize = ((size - miniGap) / 2f).coerceAtLeast(0f)

    for (mini in 0 until 4) {
        val slotIdx = directCount + mini
        val resolvedSlot = if (slotIdx < CC_TILE_GROUP_SLOT_COUNT) slotIdx else -1
        placements.add(
            CcGroupSlotPlacement(
                slotIndex = resolvedSlot,
                x = clusterX + (mini % 2) * (miniSize + miniGap),
                y = clusterY + (mini / 2) * (miniSize + miniGap),
                size = miniSize,
                inCluster = true,
                compact = true,
            ),
        )
    }

    return CcGroupLayout(
        placements = placements,
        cluster = CcGroupRect(clusterX, clusterY, size, size),
        cols = cols,
        rows = rows,
    )
}

/** Classic 2×2 slot circle bounds used by square tile-group previews. */
internal fun ccGroupCircles(width: Float, height: Float, gapPercent: Int): List<CcGroupCircle> {
    val layout = ccGroupLayout(width, height, gapPercent, gridW = 2, gridH = 2)
    return layout.placements
        .filter { it.slotIndex in 0 until CC_TILE_GROUP_SLOT_COUNT }
        .sortedBy { it.slotIndex }
        .map { CcGroupCircle(it.x, it.y, it.size, it.compact) }
}
