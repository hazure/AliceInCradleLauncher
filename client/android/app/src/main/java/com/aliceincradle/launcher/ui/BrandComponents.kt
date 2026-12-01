package com.aliceincradle.launcher.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.brand.BrandAssets

/** AUTO follows the active Material theme (dark surface -> black bg, light surface -> white bg). */
enum class BrandLogoBackground { AUTO, BLACK, WHITE }

/** Brand image resolved through [com.aliceincradle.launcher.brand.BrandAssetProvider] (override > pack > safe vector). */
@Composable
fun BrandLogoImage(
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = "AICL",
    usePlaceholder: Boolean = false,
    background: BrandLogoBackground = BrandLogoBackground.AUTO,
    cornerRadius: Dp? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val provider = BrandAssets.provider
    val activeId by provider.activePackId.collectAsState()
    val custom = remember(activeId) { provider.loadCustomLogo()?.asImageBitmap() }
    val resolvedBackground = when (background) {
        BrandLogoBackground.AUTO ->
            if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) BrandLogoBackground.BLACK else BrandLogoBackground.WHITE
        else -> background
    }
    val surfaceColor = remember(context, resolvedBackground) {
        val colorRes = if (resolvedBackground == BrandLogoBackground.WHITE) {
            R.color.brand_surface_white
        } else {
            R.color.brand_surface_black
        }
        runCatching { Color(context.resources.getColor(colorRes, context.theme)) }
            .getOrElse { if (resolvedBackground == BrandLogoBackground.WHITE) Color.White else Color.Black }
    }
    val resolvedCorner = cornerRadius ?: remember(context, density) {
        runCatching {
            with(density) { context.resources.getDimension(R.dimen.brand_logo_corner_radius).toDp() }
        }.getOrDefault(10.dp)
    }
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(resolvedCorner),
        color = surfaceColor
    ) {
        if (custom != null) {
            Image(
                bitmap = custom,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(10.dp)
            )
        } else {
            val res = remember(activeId, usePlaceholder, resolvedBackground) {
                if (usePlaceholder) provider.resolvePlaceholderRes(context.resources)
                else provider.resolveLogoRes(context.resources, light = resolvedBackground == BrandLogoBackground.WHITE)
            }
            val canPaint = remember(res, context) { provider.hasValidResource(context.resources, res) }
            if (canPaint) {
                Image(
                    painter = painterResource(res),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(8.dp)
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "AICL",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (resolvedBackground == BrandLogoBackground.WHITE) Color.Black else Color.White
                    )
                }
            }
        }
    }
}
