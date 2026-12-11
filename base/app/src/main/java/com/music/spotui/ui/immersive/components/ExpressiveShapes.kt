package com.music.spotui.ui.immersive.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath

/**
 * Compose [Shape] backed by an animated [androidx.graphics.shapes.Morph] between two
 * Material 3 Expressive [RoundedPolygon] geometries (from `MaterialShapes`).
 */
internal class ExpressiveMorphShape(
    private val morph: Morph,
    private val progress: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = morph.toPath(progress.coerceIn(0f, 1f)).asComposePath()
        val matrix = Matrix().apply { scale(size.width, size.height) }
        path.transform(matrix)
        return Outline.Generic(path)
    }
}

/**
 * Remembers a Material 3 Expressive spring-morphed [Shape] transitioning between [from] and [to]
 * based on [morphed], honoring the user's Reduce Motion preference.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberExpressiveMorphShape(
    from: RoundedPolygon,
    to: RoundedPolygon,
    morphed: Boolean,
    reduceMotion: Boolean,
    label: String = "expressive-morph",
): Shape {
    val morph = remember(from, to) { Morph(from, to) }
    val progress by animateFloatAsState(
        targetValue = if (morphed) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = label,
    )
    return remember(morph, progress) { ExpressiveMorphShape(morph, progress) }
}
