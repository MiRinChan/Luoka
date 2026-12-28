@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.libreluoka.naruru.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape

/** A consistent silhouette for each family of actions. */
object LuokaShapes {
    val running: Shape @Composable get() = MaterialShapes.Cookie12Sided.toShape()
    val stopped: Shape @Composable get() = MaterialShapes.SoftBurst.toShape()
    val wireless: Shape @Composable get() = MaterialShapes.Clover4Leaf.toShape()
    val root: Shape @Composable get() = MaterialShapes.Gem.toShape()
    val computer: Shape @Composable get() = MaterialShapes.Arch.toShape()
    val terminal: Shape @Composable get() = MaterialShapes.Slanted.toShape()
    val settings: Shape @Composable get() = MaterialShapes.Cookie7Sided.toShape()
    val script: Shape @Composable get() = MaterialShapes.Flower.toShape()
    val permission: Shape @Composable get() = MaterialShapes.PuffyDiamond.toShape()
}
