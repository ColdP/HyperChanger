// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

internal const val LOCKSCREEN_WIDGET_COLUMNS = 4
internal const val LOCKSCREEN_WIDGET_ROWS = 2
internal const val LOCKSCREEN_WIDGET_CELL_DP = 64
internal const val LOCKSCREEN_WIDGET_GRID_GAP_DP = 8

internal data class LockscreenWidgetPlacement(
    val id: String,
    val column: Int,
    val row: Int,
    val columns: Int,
    val rows: Int,
)

internal data class LockscreenWidgetGrid(val placements: List<LockscreenWidgetPlacement>) {
    val columns = placements.maxOfOrNull { it.column + it.columns } ?: 0
    val rows = placements.maxOfOrNull { it.row + it.rows } ?: 0
    val heightDp = rows * LOCKSCREEN_WIDGET_CELL_DP + (rows - 1).coerceAtLeast(0) * LOCKSCREEN_WIDGET_GRID_GAP_DP
}

internal fun packLockscreenWidgets(ids: List<String>, rowLimit: Int = LOCKSCREEN_WIDGET_ROWS): LockscreenWidgetGrid? {
    if (ids.sumOf(LockscreenWidgetIds::slotCost) > LOCKSCREEN_WIDGET_COLUMNS * rowLimit) return null
    // Find a one-row arrangement first. On two rows, retry placements when a span would
    // otherwise strand cells, so reordering a valid selection never drops a widget.
    for (rows in 1..rowLimit) {
        val placements = ArrayList<LockscreenWidgetPlacement>(ids.size)
        fun place(index: Int, occupied: Int): Boolean {
            if (index == ids.size) return true
            val id = ids[index]
            val columns = if (LockscreenWidgetIds.isWide(id)) 2 else 1
            val height = if (LockscreenTallWidget.find(id) != null) 2 else 1
            val rowMask = (1 shl columns) - 1
            val mask = if (height == 2) rowMask or (rowMask shl LOCKSCREEN_WIDGET_COLUMNS) else rowMask
            for (row in 0..rows - height) {
                for (column in 0..LOCKSCREEN_WIDGET_COLUMNS - columns) {
                    val cells = mask shl (row * LOCKSCREEN_WIDGET_COLUMNS + column)
                    if (occupied and cells != 0) continue
                    placements.add(LockscreenWidgetPlacement(id, column, row, columns, height))
                    if (place(index + 1, occupied or cells)) return true
                    placements.removeAt(placements.lastIndex)
                }
            }
            return false
        }
        if (place(0, 0)) return LockscreenWidgetGrid(placements)
    }
    return null
}
