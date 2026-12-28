// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 TakeKazeX
// Modifications Copyright (C) 2026 zyl6932 (HyperMusicCover, https://github.com/zyl6932/HyperMusicCover)
package com.os4.musiccover

/** Resolve a whole animation's notification keys in one pass, including grouped children. */
internal object MiniPlayerRowIndex {
    fun <T : Any> build(rows: List<T>, keyOf: (T) -> String?, childrenOf: (T) -> List<T>,
                        retained: Map<String, T>): Map<String, T> {
        val result = HashMap<String, T>()
        for (row in rows) {
            keyOf(row)?.let { result.putIfAbsent(it, row) }
            for (child in childrenOf(row)) keyOf(child)?.let { result.putIfAbsent(it, row) }
        }
        // A transient row held by a morph takes priority, as findRow(key) does.
        result.putAll(retained)
        return result
    }
}
