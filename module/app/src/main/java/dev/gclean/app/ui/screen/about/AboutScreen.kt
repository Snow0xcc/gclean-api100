package dev.gclean.app.ui.screen.about

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import dev.gclean.app.R
import dev.gclean.app.ui.theme.Shapes
import dev.gclean.app.ui.theme.Typography
import dev.gclean.app.ui.theme.animateAsState
import dev.gclean.app.ui.theme.rememberAppColorScheme
import dev.gclean.app.ui.util.BuiltinAppIcon
import dev.gclean.app.ui.util.BuiltinAppIcons
import dev.gclean.app.ui.util.CustomTextKey
import dev.gclean.app.ui.util.customText

// Miuix 默认强调色：Miuix 皮肤下没有 Material 主题时给 About 页用
private val MiuixDefaultSeed = Color(0xFF36D167)

/**
 * 净果关于页：沿用 上游关于页 的布局（英雄卡 + 信息段 + 链接段 + 贡献墙位），
 * 内容全部替换为净果。无导航器依赖，由宿主以全屏层方式呈现。
 */
@Composable
fun GcleanAboutScreen(
    versionName: String,
    onBack: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val state = AboutUiState(
        title = customText(CustomTextKey.PAGE_ABOUT),
        appName = stringResource(R.string.app_name),
        versionName = versionName,
        icon = BuiltinAppIcon(BuiltinAppIcons.DEFAULT_ID),
        links = listOf(
            LinkInfo(
                "源码仓库 · github.com/Snow0xcc/gclean-api100",
                "https://github.com/Snow0xcc/gclean-api100",
            ),
            LinkInfo(
                "问题反馈 · GitHub Issues",
                "https://github.com/Snow0xcc/gclean-api100/issues",
            ),
            LinkInfo(
                "界面壳子 · SukiSU Nova（GPL-3.0，保留署名与许可）",
                "https://github.com/SukiSU-Ultra/SukiSU-Ultra",
            ),
        ),
    )
    val actions = AboutScreenActions(
        onBack = onBack,
        onOpenLink = onOpenLink,
    )

    BackHandler(onBack = onBack)
    MiuixSkinMaterialTheme { AboutScreenMaterial(state, actions) }
}

/** Miuix 皮肤下补一层 Material 主题（原版同款做法）。二级页共用此包装。 */
@Composable
fun MiuixSkinMaterialTheme(content: @Composable () -> Unit) {
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = rememberAppColorScheme(
        seedColor = MiuixDefaultSeed,
        isDark = darkTheme,
        isAmoled = false,
        paletteStyle = PaletteStyle.TonalSpot,
        colorSpec = ColorSpec.SpecVersion.SPEC_2025,
    )

    MaterialExpressiveTheme(
        colorScheme = colorScheme.animateAsState(),
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes,
        typography = Typography,
        content = content,
    )
}
