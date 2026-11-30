package com.aliceincradle.launcher.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.brand.BrandAssets
import com.aliceincradle.launcher.brand.CreditsRepository
import com.aliceincradle.launcher.capability.AppCapabilities

/** AUTO follows the active Material theme (dark surface -> black bg, light surface -> white bg). */
enum class BrandLogoBackground { AUTO, BLACK, WHITE }

/** Brand image resolved through [com.aliceincradle.launcher.brand.BrandAssetProvider] (override > pack > safe vector). */
@Composable
fun BrandLogoImage(
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    usePlaceholder: Boolean = false,
    background: BrandLogoBackground = BrandLogoBackground.AUTO
) {
    val context = LocalContext.current
    val provider = BrandAssets.provider
    val activeId by provider.activePackId.collectAsState()
    val custom = remember(activeId) { provider.loadCustomLogo()?.asImageBitmap() }
    val resolvedBackground = when (background) {
        BrandLogoBackground.AUTO ->
            if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) BrandLogoBackground.BLACK else BrandLogoBackground.WHITE
        else -> background
    }
    val bgColorRes = when (resolvedBackground) {
        BrandLogoBackground.WHITE -> R.color.brand_surface_white
        else -> R.color.brand_surface_black
    }
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(dimensionResource(R.dimen.brand_logo_corner_radius)),
        color = colorResource(bgColorRes)
    ) {
        if (custom != null) {
            Image(bitmap = custom, contentDescription = contentDescription, contentScale = ContentScale.Fit)
        } else {
            val res = remember(activeId, usePlaceholder, resolvedBackground) {
                if (usePlaceholder) provider.resolvePlaceholderRes(context.resources)
                else provider.resolveLogoRes(context.resources, light = resolvedBackground == BrandLogoBackground.WHITE)
            }
            Image(painter = painterResource(res), contentDescription = contentDescription, contentScale = ContentScale.Fit)
        }
    }
}

/** Top-of-settings brand card: logo, app name, version + edition, and data-driven credits. */
@Composable
fun BrandHeaderCard(versionName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val edition by AppCapabilities.editionName.collectAsState()
    val credits = remember(context) { CreditsRepository.load(context) }
    ElevatedCard(modifier = modifier.fillMaxWidth().testTag("settings_card_brand")) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandLogoImage(
                    size = dimensionResource(R.dimen.brand_logo_card_size),
                    modifier = Modifier.testTag("brand_logo"),
                    contentDescription = stringResource(R.string.app_name)
                )
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            append("版本 ").append(versionName)
                            if (edition.isNotBlank()) append(" · ").append(edition)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("brand_version_line")
                    )
                }
            }
            credits.forEach { section ->
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = section.entries.joinToString("  ") { "@" + it.name },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
