package com.minetallest.openmi.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Official Openmi barred-ring brand emblem as a Compose ImageVector. */
val OpenmiLogoVector: ImageVector by lazy {
    ImageVector.Builder(
        name = "OpenmiLogo",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
        .addPath(
            pathData = addPathNodes(
                "M13.04,2.78 A8.96,9.22 0 1,1 13.04,21.22 A8.96,9.22 0 1,1 13.04,2.78 Z " +
                    "M13.04,5.68 A5.54,6.32 0 1,0 13.04,18.32 A5.54,6.32 0 1,0 13.04,5.68 Z",
            ),
            fill = SolidColor(Color.Black),
        )
        .addPath(
            pathData = addPathNodes("M2.0,8.73 L20.2,8.73 L20.2,12.0 L2.0,12.0 Z"),
            fill = SolidColor(Color.Black),
        )
        .build()
}
