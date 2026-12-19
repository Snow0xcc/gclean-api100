package dev.gclean.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.mutableIntStateOf
import dev.gclean.app.ui.screen.home.HomeActions
import dev.gclean.app.ui.screen.home.HomeUiState
import dev.gclean.app.ui.screen.home.SystemInfo
import dev.gclean.app.ui.screen.settings.SettingsScreenActions
import dev.gclean.app.ui.screen.settings.SettingsUiState
import dev.gclean.app.ui.util.module.LatestVersionInfo
import dev.gclean.module.Constants
import dev.gclean.module.HookRegistry
import dev.gclean.module.StatusStore
import dev.gclean.module.ui.SettingsStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 数据/连接变化计数：框架绑定、快照推送时自增，UI 在组合体里直接读它触发重组。 */
val gcleanDataTick = mutableIntStateOf(0)

/** 注册数据变化监听（配 DisposableEffect 使用，返回句柄供注销）。 */
fun registerDataTickListener(): Runnable {
    val r = Runnable { gcleanDataTick.intValue++ }
    SettingsStore.addOnStateListener(r)
    return r
}

fun unregisterDataTickListener(r: Runnable) {
    SettingsStore.removeOnStateListener(r)
}

/**
 * 数据桥：把净果自己的状态（StatusStore / SettingsStore）灌进 UI 状态模型。
 * 页面本身零改动，只换数据源。
 */
fun buildGcleanHomeState(ctx: Context): HomeUiState {
    val snap = StatusStore.get(ctx, Constants.PKG_HONGGUO)
    val inScope = SettingsStore.scopeContains(Constants.PKG_HONGGUO)
    var hostVersion: String? = null
    try {
        hostVersion = ctx.packageManager.getPackageInfo(Constants.PKG_HONGGUO, 0).versionName ?: ""
    } catch (_: Throwable) {
    }
    // 「工作中」判据 = 框架已连接且作用域含宿主。快照只影响计数展示，
    // 不能当启用判据（宿主没重启时快照为空，但模块确实已启用）。
    val connected = SettingsStore.connected() && inScope == true

    val (live, total) = capCount(Constants.ALL_CAP_KEYS, snap)
    val injectedAt = snap?.time?.takeIf { it > 0 }?.let {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(it))
    } ?: "—"

    val compat = hostVersion != null && StatusStore.inCompat(Constants.PKG_HONGGUO, hostVersion)
    // 版本号本身是 PackageManager 动态读的（不需要模块注入）；
    // 但「已适配」暗示模块已生效，模块未启用时不能这么说（历史缺陷 #10）。
    val hostRow = when {
        hostVersion == null -> "未安装红果短剧"
        !connected -> "红果短剧 $hostVersion（模块未启用）"
        compat -> "红果短剧 $hostVersion（已适配）"
        else -> "红果短剧 $hostVersion（超出适配表）"
    }
    val scopeRow = when (inScope) {
        true -> "已勾选红果短剧"
        false -> "未勾选红果短剧"
        null -> "未知（框架未连接）"
    }

    return HomeUiState(
        // 真实内核版本：设备内核恒为 supported → 未启用时走原版「未启用」分支
        // （「不支持」是给内核太老的场景，不该对未启用的模块显示）
        kernelVersion = dev.gclean.app.getKernelVersion(),
        ksuVersion = if (connected) live else null,
        managerUAPIVersion = 102,
        kernelUAPIVersion = total,
        // 徽标保留（外壳观感）：内容已换净果语境（Xposed / 本地层）
        lkmMode = if (connected) true else null,
        isLkmBundled = false,
        isManager = true,
        isManagerPrBuild = false,
        isKernelPrBuild = false,
        requiresNewKernel = false,
        requiresNewManager = false,
        isRootAvailable = connected,
        isSafeMode = false,
        isLateLoadMode = false,
        checkUpdateEnabled = false,
        showFullStatus = true,
        latestVersionInfo = LatestVersionInfo(),
        currentManagerVersionCode = 10000,
        // 上游原生两卡结构保留；改为净果两大核心支柱启用数（广告拦截 / 界面净化）
        superuserCount = capCount(arrayOf(Constants.CAP_AD_GATE, Constants.CAP_AD_SPLASH), snap).first,
        moduleCount = capCount(Constants.PURIFY_CAP_KEYS, snap).first,
        systemInfo = SystemInfo(
            kernelVersion = hostRow,
            managerVersion = SettingsStore.frameworkInfo(),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            kernelFullVersion = injectedAt,
            fingerprint = gcleanVersionSummary(ctx),
            selinuxStatus = scopeRow,
            seccompStatus = 0,
            zygiskImplementation = "libxposed API 100",
        ),
    )
}

/**
 * 台账计数：已挂载 / 参与统计的总数。
 * 口径与宿主内面板一致（InHostPanel）：跳过「宿主无此功能」的 skip 项，
 * 台账未登记的 capKey 不计入。状态值来自注入侧 HookRegistry（mounted/hit/skip）。
 */
private fun capCount(keys: Array<String>, snap: StatusStore.Host?): Pair<Int, Int> {
    var live = 0
    var total = 0
    if (snap == null) {
        return 0 to 0
    }
    for (k in keys) {
        val v = snap.keys[k] ?: continue
        val st = v.getOrNull(0) ?: ""
        val reason = v.getOrNull(1) ?: ""
        if (st.equals(HookRegistry.SKIP, ignoreCase = true) && reason.startsWith("宿主无此功能")) {
            continue
        }
        total++
        if (st.isNotEmpty() && !st.equals(HookRegistry.SKIP, ignoreCase = true)) {
            live++
        }
    }
    return live to total
}

fun gcleanHomeActions(
    ctx: Context,
    onOpenCategory: (String) -> Unit = {},
): HomeActions = HomeActions(
    // 状态卡点击 → 红果内的净果面板（「去启用」跳转逻辑已删：无管理器可跳，纯属误导）
    onInstallClick = { openHostPanel(ctx) },
    onOpenUrl = { gcleanOpenUrl(ctx, it) },
    onJailbreakClick = {},
    // 两方块点击 → 该分类功能明细二级页（上游 两方块可点进对应页，此处接入我们的分类台账）
    onSuperuserClick = { onOpenCategory("ad") },
    onModuleClick = { onOpenCategory("purify") },
)

/** 模块版本串：v1.1.0 (2)。 */
fun gcleanVersionSummary(ctx: Context): String {
    val pi = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    } catch (_: Throwable) {
        null
    }
    return "v${pi?.versionName ?: "?"} (${pi?.longVersionCode ?: 0})"
}

/** 二级页段落类型：普通信息 / 功能台账（带状态圆点）/ 日志（控制台式）。 */
enum class GcleanSectionKind { INFO, LEDGER, LOG }

/** 二级页的一段：标题 + 若干（主文/副文）行。 */
data class GcleanPageSection(
    val title: String,
    val rows: List<Pair<String, String>>,
    val kind: GcleanSectionKind = GcleanSectionKind.INFO,
)

/** 「兼容性检查」二级页数据。 */
fun gcleanCompatSections(ctx: Context): List<GcleanPageSection> {
    val hostVersion = try {
        ctx.packageManager.getPackageInfo(Constants.PKG_HONGGUO, 0).versionName ?: ""
    } catch (_: Throwable) {
        null
    }
    val known = Constants.COMPAT[Constants.PKG_HONGGUO] ?: emptyArray()
    val compat = hostVersion != null && StatusStore.inCompat(Constants.PKG_HONGGUO, hostVersion)
    return listOf(
        GcleanPageSection(
            "适配表",
            listOf(
                "已实测版本" to known.joinToString(" / ").ifEmpty { "—" },
                "当前宿主" to when {
                    hostVersion == null -> "未安装红果短剧"
                    compat -> "红果短剧 $hostVersion（已适配）"
                    else -> "红果短剧 $hostVersion（超出适配表）"
                },
            ),
        ),
        GcleanPageSection(
            "说明",
            listOf(
                "适配方式" to "靠类/方法存在性探测，无版本门控；此表仅状态展示",
                "未实测版本" to "功能逐项生效，可能有未适配项，以诊断工具箱台账为准",
            ),
        ),
    )
}

/** 「广告拦截 / 界面净化」方块点击 → 该分类下功能明细二级页数据。 */
fun gcleanCategorySections(ctx: Context, title: String, capKeys: Array<String>): List<GcleanPageSection> {
    val snap = StatusStore.get(ctx, Constants.PKG_HONGGUO)
    if (snap == null || snap.keys.isEmpty()) {
        return listOf(
            GcleanPageSection(title, listOf("尚未收到注入侧状态快照" to "强停并重开红果后回到本页查看"))
        )
    }
    val rows = capKeys.mapNotNull { k ->
        val v = snap.keys[k] ?: return@mapNotNull null
        val st = v.getOrNull(0) ?: ""
        val reason = v.getOrNull(1) ?: ""
        val hits = v.getOrNull(2) ?: "0"
        val stateText = when {
            st.equals(HookRegistry.HIT, ignoreCase = true) -> "已命中（$hits 次）"
            st.equals(HookRegistry.MOUNTED, ignoreCase = true) -> "已挂载"
            else -> if (reason.isNotEmpty()) "未适配（$reason）" else "未适配"
        }
        Constants.labelOf(k) to stateText
    }
    return listOf(GcleanPageSection(title, rows, GcleanSectionKind.LEDGER))
}

/** 「诊断工具箱」二级页数据。 */
fun gcleanDiagSections(ctx: Context): List<GcleanPageSection> {
    val snap = StatusStore.get(ctx, Constants.PKG_HONGGUO)
    val injected = snap != null && snap.keys.isNotEmpty()
    val overview = mutableListOf(
        "框架" to SettingsStore.frameworkInfo(),
        "作用域" to when (SettingsStore.scopeContains(Constants.PKG_HONGGUO)) {
            true -> "已勾选红果短剧"
            false -> "未勾选红果短剧（请到框架管理器勾选）"
            null -> "未知（框架未连接）"
        },
    )
    if (injected) {
        overview.add(
            "注入于" to SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(snap.time))
        )
        overview.add("宿主进程" to snap.process.ifEmpty { "—" })
        overview.add("摘要" to snap.summary.ifEmpty { "—" })
    }
    val sections = mutableListOf(GcleanPageSection("概况", overview))
    if (injected) {
        val ledger = Constants.ALL_CAP_KEYS.mapNotNull { k ->
            val v = snap.keys[k] ?: return@mapNotNull null
            val st = v.getOrNull(0) ?: ""
            val reason = v.getOrNull(1) ?: ""
            val hits = v.getOrNull(2) ?: "0"
            val stateText = when {
                st.equals(HookRegistry.HIT, ignoreCase = true) -> "已命中（$hits 次）"
                st.equals(HookRegistry.MOUNTED, ignoreCase = true) -> "已挂载"
                else -> if (reason.isNotEmpty()) "未适配（$reason）" else "未适配"
            }
            Constants.labelOf(k) to stateText
        }
        sections.add(GcleanPageSection("功能台账", ledger, GcleanSectionKind.LEDGER))
        val log = snap.log.trim().split('\n').takeLast(40).filter { it.isNotBlank() }
        if (log.isNotEmpty()) {
            sections.add(GcleanPageSection("日志尾部", log.map { it to "" }, GcleanSectionKind.LOG))
        }
    } else {
        sections.add(
            GcleanPageSection(
                "功能台账",
                listOf("尚未收到注入侧状态快照" to "强停并重开红果后回到本页查看"),
            )
        )
    }
    return sections
}

fun defaultSettingsState(): SettingsUiState = SettingsUiState()

/** 设置页动作：功能行跳宿主面板（开关都在红果里），详细日志走命令通道，其余为空壳回调。 */
fun gcleanSettingsActions(
    ctx: Context,
    onOpenAbout: () -> Unit = {},
): SettingsScreenActions = SettingsScreenActions(
    onSetCheckUpdate = {}, onSetCheckCiUpdate = {}, onSetCheckModuleUpdate = {},
    onSetAutoDeleteModuleZip = {}, onSetAutoDeleteUpdateApk = {},
    onOpenTheme = {}, onSetUiModeIndex = {}, onOpenProfileTemplate = {},
    onSetLanguage = {}, onSetSuCompatMode = {}, onSetKernelUmountEnabled = {},
    onSetSelinuxHideEnabled = {}, onSetAvcSpoofEnabled = {}, onSetMountHideEnabled = {},
    onSetSulogEnabled = {}, onSetAdbRootEnabled = {}, onSetShellSuAdbOnlyEnabled = {},
    onSetDefaultUmountModules = {},
    onSetEnableWebDebugging = { on -> StatusStore.setVerbose(ctx, on) },
    onSetAutoJailbreak = {}, onSetBuiltinZygisk = {}, onDismissBuiltinZygiskFailure = {},
    onSetUseSoftReboot = {}, onOpenAbout = onOpenAbout, onOpenTools = { openHostPanel(ctx) },
    onOpenFeatureConfig = {},
    onOpenExtensions = {}, onOpenBuiltinZygisk = {},
)

/** 设置页数据源（只读展示；开关与调试在宿主面板）。 */
data class GcleanSettingsData(
    val verboseEnabled: Boolean,
    val connected: Boolean,
    val compatSummary: String,
    val diagSummary: String,
)

fun buildGcleanSettingsState(ctx: Context): GcleanSettingsData {
    val snap = StatusStore.get(ctx, Constants.PKG_HONGGUO)
    val injected = snap != null && snap.keys.isNotEmpty()
    val connected = SettingsStore.connected()

    val hostVersion = try {
        ctx.packageManager.getPackageInfo(Constants.PKG_HONGGUO, 0).versionName ?: ""
    } catch (_: Throwable) {
        null
    }
    val known = Constants.COMPAT[Constants.PKG_HONGGUO] ?: emptyArray()
    val compat = hostVersion != null && StatusStore.inCompat(Constants.PKG_HONGGUO, hostVersion)
    val compatSummary = when {
        hostVersion == null -> "未安装红果短剧"
        compat -> "当前 $hostVersion 在适配表内"
        else -> "当前 $hostVersion 超出适配表"
    }
    val diagSummary = when {
        injected -> snap.summary.ifEmpty { "已注入" }
        else -> "尚未注入（强停红果后重开即可上报）"
    }

    return GcleanSettingsData(
        verboseEnabled = StatusStore.verboseEnabled(ctx),
        connected = connected,
        compatSummary = compatSummary,
        diagSummary = diagSummary,
    )
}

/** 详细调试日志当前值（写后读回真实值用）。 */
fun gcleanVerboseEnabled(ctx: Context): Boolean = StatusStore.verboseEnabled(ctx)

/** 清除宿主侧 dex 适配缓存（注入侧下次启动执行）。成功/失败均 Toast。 */
fun gcleanRequestClearCache(ctx: Context) {
    val ok = StatusStore.requestClearCache(ctx)
    Toast.makeText(
        ctx,
        if (ok) "已清除宿主适配缓存，下次打开红果会重新检测" else "请求失败，请确认红果已在运行",
        Toast.LENGTH_SHORT,
    ).show()
}

/** 恢复默认配置：清空宿主侧全部开关（注入侧下次启动执行）。成功/失败均 Toast。 */
fun gcleanRequestResetDefaults(ctx: Context) {
    val ok = StatusStore.requestResetDefaults(ctx)
    Toast.makeText(
        ctx,
        if (ok) "已恢复默认配置（全部开关回到默认）" else "请求失败，请确认红果已在运行",
        Toast.LENGTH_LONG,
    ).show()
}

/** 用浏览器打开链接。 */
fun gcleanOpenUrl(ctx: Context, url: String) {
    try {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    } catch (_: Throwable) {
        Toast.makeText(ctx, "无法打开浏览器", Toast.LENGTH_SHORT).show()
    }
}

/** 打开源码仓库。 */
fun gcleanOpenSource(ctx: Context) {
    gcleanOpenUrl(ctx, "https://github.com/Snow0xcc/gclean-api100")
}



/** 打开宿主内净果设置面板。 */
fun openHostPanel(ctx: Context) {
    // 面板（InHostPanel）只能在宿主进程内弹出；宿主设置页 Activity 未导出
    // （实测 SecurityException: not exported），外部应用无法直接拉起，
    // 所以拉起红果并提示进入路径（我的 → 设置 → 净果设置）。
    val launch = ctx.packageManager.getLaunchIntentForPackage(Constants.PKG_HONGGUO)
    if (launch != null) {
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(launch)
            Toast.makeText(ctx, "开关在红果内操作：我的 → 设置 → 净果设置", Toast.LENGTH_LONG).show()
            return
        } catch (_: Throwable) {
        }
    }
    Toast.makeText(ctx, "请先安装红果短剧", Toast.LENGTH_SHORT).show()
}
