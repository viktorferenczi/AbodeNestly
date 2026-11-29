package com.abodenestly.pantry

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The row stepper's minus. material-icons-extended (`Icons.Filled.Remove`) is not a dependency, so the glyph is drawn from
 * the Material "remove" path data (Apache 2.0) on a 24 x 24 grid, filled black; callers tint it.
 */
internal val MinusIcon: ImageVector by lazy {
    ImageVector.Builder(name = "Minus", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes("M19,13H5v-2h14v2z"), fill = SolidColor(Color.Black))
        .build()
}
