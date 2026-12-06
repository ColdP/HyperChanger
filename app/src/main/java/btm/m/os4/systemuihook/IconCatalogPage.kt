// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun IconCatalogPage(back: () -> Unit) {
    val context = LocalContext.current
    val entries = remember(context) { builtInIcons(context) }
    var query by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf<IconCatalogSource?>(null) }
    val sourceNames = IconCatalogSource.entries.associateWith { source ->
        when (source) {
            IconCatalogSource.SVG -> tr("SVG", "SVG")
            IconCatalogSource.Vector -> tr("iconCatalogVector", "矢量图标")
            IconCatalogSource.MIUIX -> tr("MIUIX", "MIUIX")
            IconCatalogSource.Material -> tr("Material", "Material")
        }
    }
    val tokens = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    val results = entries.filter { entry ->
        (source == null || entry.source == source) && tokens.all { token ->
            tr(entry.name, entry.name).contains(token, ignoreCase = true) ||
                entry.name.contains(token, ignoreCase = true) ||
                entry.source.name.contains(token, ignoreCase = true) ||
                sourceNames.getValue(entry.source).contains(token, ignoreCase = true)
        }
    }

    AppPage(
        title = tr("iconCatalog", "图标"),
        onBack = back,
        floatingToolbar = {
            NavigationAppSearchField(
                query = query,
                onQueryChange = { query = it },
                hint = tr("iconCatalogSearch", "搜索图标名称"),
            )
        },
    ) { padding, scroll ->
        val colors = MiuixTheme.colorScheme
        val cardColor = colors.surfaceContainer
        val tint = remember(colors.primary, colors.onSurface, cardColor, colors.surface) {
            catalogIconTint(colors.primary, colors.onSurface, cardColor.compositeOver(colors.surface))
        }
        val bottomInset = maxOf(
            padding.calculateBottomPadding(),
            WindowInsets.ime.asPaddingValues().calculateBottomPadding(),
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = ((maxWidth - 32.dp + 8.dp) / (104.dp + 8.dp)).toInt().coerceAtLeast(1)
            val rows = remember(results, columns) { results.chunked(columns) }
            LazyColumn(
                modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = bottomInset + 112.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item("source") {
                    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 22.5.dp) {
                        OverlayDropdownPreference(
                            title = tr("iconCatalogSource", "图标来源"),
                            items = listOf(tr("iconCatalogAll", "全部")) + sourceNames.values,
                            selectedIndex = source?.let { it.ordinal + 1 } ?: 0,
                            onSelectedIndexChange = { source = IconCatalogSource.entries.getOrNull(it - 1) },
                        )
                    }
                }
                if (rows.isEmpty()) item("empty") {
                    Text(tr("iconCatalogEmpty", "没有匹配的图标"), modifier = Modifier.padding(16.dp))
                }
                items(rows, key = { row -> row.first().let { it.source.name + ":" + it.name } }) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { entry ->
                            Column(
                                modifier = Modifier.weight(1f).fillMaxHeight()
                                    .background(cardColor, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CatalogIcon(entry, tint)
                                Text(
                                    text = tr(entry.name, entry.name),
                                    style = MiuixTheme.textStyles.body2,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogIcon(entry: CatalogIconEntry, tint: Color) {
    val modifier = Modifier.size(32.dp)
    when (entry) {
        is CatalogIconEntry.Symbol -> Icon(rememberSymbolPainter(entry.symbol), null, modifier, tint)
        is CatalogIconEntry.Vector -> Icon(entry.vector, null, modifier, tint)
        is CatalogIconEntry.Resource -> AndroidView(
            factory = { ImageView(it) },
            modifier = modifier,
            update = {
                it.setImageResource(entry.id)
                it.setColorFilter(tint.toArgb())
            },
        )
        is CatalogIconEntry.Svg -> {
            val context = LocalContext.current
            val drawable = remember(context, entry.name) {
                context.assets.open(entry.name).use { LogoDrawableLoader.loadBytes(context, it.readBytes()) }?.mutate()
            }
            AndroidView(
                factory = { ImageView(it) },
                modifier = modifier,
                update = {
                    it.setImageDrawable(drawable)
                    it.setColorFilter(tint.toArgb())
                },
            )
        }
    }
}

private fun catalogIconTint(primary: Color, onSurface: Color, background: Color): Color {
    val backgroundArgb = background.copy(alpha = 1f).toArgb()
    val accent = primary.copy(alpha = 1f)
    val foreground = onSurface.copy(alpha = 1f)
    for (step in 0..4) {
        val candidate = lerp(accent, foreground, step / 4f)
        if (ColorUtils.calculateContrast(candidate.toArgb(), backgroundArgb) >= 3.0) return candidate
    }
    return if (ColorUtils.calculateContrast(Color.Black.toArgb(), backgroundArgb) >= 3.0) Color.Black else Color.White
}
