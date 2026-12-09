package com.ljyh.mei.ui.component.utils

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/**
 * Widens a row through [inset] on both sides.
 *
 * Inside a padded list the row's slot is narrowed by the page's content padding, and a lazy row measured
 * in that slot clips its cards at the inset. This measures the row [inset] wider per side and places it
 * back over the inset, so it reaches the screen's edges while the slot keeps its own bounds.
 */
internal fun Modifier.horizontalBleed(inset: Dp): Modifier = layout { measurable, constraints ->
    val perSide = inset.roundToPx()
    if (perSide <= 0) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    fun plus(value: Int): Int =
        if (value > Int.MAX_VALUE - perSide * 2) Int.MAX_VALUE else value + perSide * 2
    val expanded = constraints.copy(
        minWidth = plus(constraints.minWidth),
        maxWidth = if (constraints.hasBoundedWidth) plus(constraints.maxWidth) else Constraints.Infinity,
    )
    val placeable = measurable.measure(expanded)
    val width = (placeable.width - perSide * 2).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(width, placeable.height) { placeable.place(-perSide, 0) }
}
