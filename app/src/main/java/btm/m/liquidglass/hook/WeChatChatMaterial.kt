package btm.m.liquidglass.hook

import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import btm.m.liquidglass.AppColorMode
import btm.m.liquidglass.NavigationMaterialSettings
import btm.m.liquidglass.NavigationStyle
import btm.m.liquidglass.ScopedSettings
import btm.m.os4.systemuihook.translucentHyperGlass
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

internal class WeChatChatMaterial(prefs: SharedPreferences) {
    private val pkg = WeChatNavigation.PACKAGE
    private val style = NavigationStyle.fromPreference(
        ScopedSettings.getString(prefs, pkg, NavigationStyle.PREFERENCE_KEY, NavigationStyle.DEFAULT_VALUE)
    )
    private val radius = ScopedSettings.getBlurRadius(prefs, pkg, style.preferenceValue, 18).coerceIn(0, 40)
    private val recipe = NavigationMaterialSettings.effective(prefs, style, pkg)
    private val advanced = ScopedSettings.getBoolean(prefs, pkg, ScopedSettings.KEY_ADVANCED_MATERIAL, true)
    private val colorMode = AppColorMode.fromPreference(
        ScopedSettings.getString(prefs, pkg, ScopedSettings.KEY_COLOR_MODE, AppColorMode.DEFAULT_VALUE)
    )

    @Composable
    fun Surface(source: View, refresh: IntState) {
        val dark = when (colorMode) {
            AppColorMode.SYSTEM -> LocalConfiguration.current.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            AppColorMode.LIGHT -> false
            AppColorMode.DARK -> true
        }
        val theme = remember(dark) { ThemeController(if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light) }
        val capsule = remember { Capsule() }
        val fallbackColor = if (dark) Color(0xE0242424) else Color(0xD1F5F5F5)
        val fallback = Modifier.clip(capsule).background(fallbackColor)
        MiuixTheme(controller = theme) {
            val material = when {
                !advanced || !isRuntimeShaderSupported() -> fallback
                style == NavigationStyle.HYPER_OS -> {
                    val backdrop = remember(source, refresh) {
                        NativeViewMiuixBackdrop(source, keepSampleInsideSource = true) {
                            @Suppress("UNUSED_EXPRESSION")
                            refresh.intValue
                        }
                    }
                    val shape = remember { GlassShape(CornerSize(50), CornerSize(50), CornerSize(50), CornerSize(50)) }
                    Modifier.glassPanel(
                        backdrop = backdrop,
                        shape = shape,
                        material = GlassNavigationBarDefaults.material().translucentHyperGlass(),
                        stroke = GlassNavigationBarDefaults.stroke(),
                        shadow = GlassShadows.Float,
                        shading = false,
                        fallback = fallback,
                    )
                }
                else -> {
                    val backdrop = rememberNativeViewBackdrop(source, {}, useRecordedChildren = true,
                        keepSampleInsideSource = true, refresh = refresh)
                    val liquid = style == NavigationStyle.LIQUID_GLASS
                    val harmony = style == NavigationStyle.HARMONY_OS_FLOATING
                    val tint = if (dark) Color.Black else Color(0xFFF5F5F5)
                    val opacity = if (dark) (if (harmony) .36f else .30f) else (if (harmony) .48f else .42f)
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { capsule },
                        effects = {
                            vibrancy()
                            blur((radius * recipe.blur / 100f * when {
                                liquid -> 1f
                                harmony -> .29f
                                else -> .24f
                            }).dp.toPx())
                            val thickness = if (liquid) 24 else 16
                            val refraction = if (liquid) 24 else 32
                            lens(
                                refractionHeight = thickness.dp.toPx() * recipe.thickness / 100f,
                                refractionAmount = refraction.dp.toPx() * recipe.refraction / 100f,
                                chromaticAberration = recipe.dispersion ?: false,
                            )
                        },
                        highlight = { Highlight.Default.copy(alpha = recipe.light(if (dark) .78f else .96f)) },
                        onDrawSurface = { drawRect(tint.copy(alpha = recipe.alpha(opacity))) },
                    )
                }
            }
            Box(Modifier.fillMaxSize().then(material))
        }
    }
}
