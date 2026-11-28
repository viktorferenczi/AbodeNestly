package com.abodenestly.pantry

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Small glyphs for a location's kind. material-icons-extended is not a dependency, so each shape is drawn here from path
 * data on a 24 x 24 grid, filled black; callers tint them. Twins: iOS SF Symbols `refrigerator`, `snowflake`, `cabinet`, `shippingbox`.
 */
object KindIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
            .build()

    /** A tall door with a handle on a split door line (a fridge). */
    val Fridge: ImageVector by lazy {
        icon("Fridge", "M7,2h10c1.1,0 2,0.9 2,2v16c0,1.1 -0.9,2 -2,2H7c-1.1,0 -2,-0.9 -2,-2V4c0,-1.1 0.9,-2 2,-2zM7,4v5h10V4H7zM7,11v9h10v-9H7zM8.5,5.5h1.5v2H8.5zM8.5,12.5h1.5v3H8.5z")
    }

    /** A six-armed snowflake (a freezer). */
    val Freezer: ImageVector by lazy {
        icon(
            "Freezer",
            "M11,2h2v6.1l3.5,-2.1l1,1.7L13,10.1v3.8l4.5,2.6l-1,1.7L13,16v6h-2v-6l-3.5,2.1l-1,-1.7L11,13.9v-3.8L6.5,7.5l1,-1.7L11,7.9z",
        )
    }

    /** A cupboard with two doors (a pantry). */
    val Pantry: ImageVector by lazy {
        icon("Pantry", "M5,3h14c1.1,0 2,0.9 2,2v14c0,1.1 -0.9,2 -2,2H5c-1.1,0 -2,-0.9 -2,-2V5c0,-1.1 0.9,-2 2,-2zM5,5v14h6V5H5zM13,5v14h6V5h-6zM9,11h1v2H9zM14,11h1v2h-1z")
    }

    /** A box (any other place). */
    val Other: ImageVector by lazy {
        icon("Other", "M12,2L3,6.5v11L12,22l9,-4.5v-11L12,2zM12,4.2l5.9,2.9L12,10 6.1,7.1 12,4.2zM5,8.7l6,3v7.6l-6,-3V8.7zM13,19.3v-7.6l6,-3v7.6l-6,3z")
    }

    fun of(kind: LocationKind): ImageVector = when (kind) {
        LocationKind.FRIDGE -> Fridge
        LocationKind.FREEZER -> Freezer
        LocationKind.PANTRY -> Pantry
        LocationKind.OTHER -> Other
    }
}
