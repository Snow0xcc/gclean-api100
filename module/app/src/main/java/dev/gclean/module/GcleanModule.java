package dev.gclean.module;

import android.content.pm.ApplicationInfo;
import android.os.Process;

import dev.gclean.module.hooks.AdConfigHook;
import dev.gclean.module.hooks.AdConfigRewriter;
import dev.gclean.module.hooks.AdPositionHook;
import dev.gclean.module.hooks.AntiDetectHooks;
import dev.gclean.module.hooks.BottomTabHook;
import dev.gclean.module.hooks.AntiTamperHook;
import dev.gclean.module.hooks.ExtraPurifyHook;
import dev.gclean.module.hooks.AdaptDialog;
import dev.gclean.module.hooks.PlayQualityHook;
import dev.gclean.module.hooks.PlaySpeedHook;
import dev.gclean.module.hooks.DialogPurifyHook;
import dev.gclean.module.hooks.FloatWindowPurifyHook;
import dev.gclean.module.hooks.ExtraAdHook;
import dev.gclean.module.hooks.FeedAdViewHook;
import dev.gclean.module.hooks.FeedbackDialogHook;
import dev.gclean.module.hooks.FloatCleanHook;
import dev.gclean.module.hooks.NativeSettingsEntry;
import dev.gclean.module.hooks.MemberHooks;
import dev.gclean.module.hooks.RefreshRateHook;
import dev.gclean.module.hooks.SystemHooks;
import dev.gclean.module.hooks.ZenPortHooks;
import dev.gclean.module.hooks.SettingsEntryHook;
import dev.gclean.module.hooks.SplashAdHook;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 净果（Gclean）—— 红果短剧 中插广告拦截模块。
 *
 * <p>只改本地广告配置的判定结果，不伪造会员、不请求服务端、不联网，
 * 也不碰用户主动点击的激励视频与金币入口。
 *
 * @author HarrySuta (GitHub: <a href="https://github.com/HarrySuta">HarrySuta</a>)
 * @version 1.0.0
 */
public class GcleanModule extends XposedModule
        implements dev.gclean.module.compat.XposedInterface {

    private static final String BUILD_TAG = "gclean-1.0.0 by HarrySuta";

    private final AdConfigRewriter mRewriter = new AdConfigRewriter();

    private volatile String mProcessName = "";
    private volatile boolean mInstalled;

    /**
     * API 100 入口：框架用 {@code (XposedInterface, ModuleLoadedParam)} 构造模块实例，
     * 不再有 {@code onModuleLoaded} 回调。
     */
    public GcleanModule(io.github.libxposed.api.XposedInterface base,
                        XposedModuleInterface.ModuleLoadedParam param) {
        super(base, param);
        GcleanLog.attach(this);
        HookPrefs.attach(this);
        mProcessName = param.getProcessName();
        GcleanLog.i("onModuleLoaded: proc=" + mProcessName);
        GcleanLog.i(BUILD_TAG + " loaded in " + mProcessName
                + ", framework=" + getFrameworkName() + " " + getFrameworkVersion()
                + ", api=" + io.github.libxposed.api.XposedInterface.API);
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (!Constants.TARGET_PACKAGES.contains(pkg)) {
            return;
        }
        if (!param.isFirstPackage()) {
            return;
        }
        if (!pkg.equals(mProcessName)) {
            // 只处理主进程，:push / :sandbox 等子进程不装 hook
            GcleanLog.d("跳过非主进程: " + mProcessName);
            return;
        }
        if (mInstalled) {
            return;
        }
        mInstalled = true;

        ClassLoader cl = param.getClassLoader();
        ApplicationInfo ai = param.getApplicationInfo();
        // 告诉配置层「当前是哪个 App」，分应用配置靠它决定读哪一组 key
        HookPrefs.setPackage(pkg);
        GcleanLog.i("开始安装 hooks, pkg=" + pkg + ", apk=" + ai.sourceDir);

        int configHooks = 0;
        try {
            configHooks = AdConfigHook.install(this, cl, mRewriter);
        } catch (Throwable t) {
            GcleanLog.e("配置层安装失败", t);
        }

        int facadeHooks = 0;
        try {
            facadeHooks = AdPositionHook.installFacade(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("位置层门面安装失败", t);
        }

        int refreshHooks = 0;
        try {
            refreshHooks = RefreshRateHook.install(this);
        } catch (Throwable t) {
            GcleanLog.e("高刷安装失败", t);
        }

        int purifyHooks = 0;
        try {
            purifyHooks = FloatCleanHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("界面净化安装失败", t);
        }

        int tabHooks = 0;
        try {
            tabHooks = BottomTabHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("底部导航安装失败", t);
        }

        int splashHooks = 0;
        try {
            // 只装不依赖 dex 反查的部分；反查实现类放到后台（见下面的扫描线程）
            splashHooks = SplashAdHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("开屏广告安装失败", t);
        }

        int extraHooks = 0;
        try {
            extraHooks = ExtraAdHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("补充广告闸门安装失败", t);
        }

        // 首页推荐流「信息流视频广告」：不走 checkAdAvailable（实测零调用），
        // 只能在 RecyclerView 的 attach 必经点上按 view id 隐藏（FanqieHook 同款）
        try {
            FeedAdViewHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("信息流广告安装失败", t);
        }

        try {
            PlayQualityHook.install(this, cl);
            // 默认倍速（0.75x~6x 自定义倍速）走 PlaySpeedHook，同属播放调优
            PlaySpeedHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("播放调优安装失败", t);
        }

        // （NetAdBlockHook 已删：TTNet 自研 DNS 不走 InetAddress，e39 零命中，纯误导层。）

        try {
            ExtraPurifyHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("补充净化安装失败", t);
        }

        try {
            AntiTamperHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("防反制安装失败", t);
        }

        try {
            DialogPurifyHook.install(this, cl);
            FloatWindowPurifyHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("弹窗净化安装失败", t);
        }

        // （RecyclerView 插桩已删：ViewHolder 类型不匹配会崩设置页（a72f31a），

        // 设置页入口：优先做成宿主原生的一行（改 Compose 的数据源），
        // 结构对不上才退回「底部浮层卡片」这个次优方案。
        // 入口按宿主分流：
        //   红果短剧（Compose 设置页）→ 原生行，hongguo 那套
        //   其它 → 浮层兜底
        int entryHooks = 0;
        try {
            entryHooks = NativeSettingsEntry.install(this, cl);
            // 任何置顶路线装不上（含短剧 7.2.5.32 无 KmpSettingsPageKt）都退回浮层兜底，
            // 不允许出现「有功能没入口」（矩阵 F5/F6，硬约束）。
            if (entryHooks == 0) {
                entryHooks = SettingsEntryHook.install(this, cl);
            }
        } catch (Throwable t) {
            GcleanLog.e("入口安装失败", t);
        }
        // 注意：不要再装 InHostPanelPageHook——二级页现在是「数据源直接返回宿主的开关行」，
        // 由宿主自己渲染；再套一层自绘 View 反而会把它盖掉。

        // 每组独立 try/catch：一组失败不能连累其它组（历史缺陷 I1：共用一个 try 时
        // MemberHooks 抛异常会让后面四组全部漏装）。
        int memberHooks = 0;
        try {
            memberHooks = MemberHooks.install(this, cl);
            GcleanLog.i("会员: 安装 " + memberHooks + " 处");
        } catch (Throwable t) {
            GcleanLog.e("会员链安装失败", t);
        }
        int zenComment = 0;
        int zenBadge = 0;
        try {
            zenComment = ZenPortHooks.installCommentDeclare(this, cl);
            zenBadge = ZenPortHooks.installVipBadge(this, cl);
            GcleanLog.i("ZEN移植: 评论声明 " + zenComment + " / VIP 徽标 " + zenBadge);
        } catch (Throwable t) {
            GcleanLog.e("ZEN 移植安装失败", t);
        }
        int sysNoRefresh = 0;
        int sysNoUpdate = 0;
        try {
            sysNoRefresh = SystemHooks.installNoRefresh(this, cl);
            sysNoUpdate = SystemHooks.installNoUpdate(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("系统行为(禁刷新/禁更新)安装失败", t);
        }
        int antiDetect = 0;
        try {
            // 反环境检测（移植 FanqieHook AntiDetectHooks，仅 Java 层）
            antiDetect = AntiDetectHooks.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("反环境检测安装失败", t);
        }
        int feedbackHook = 0;
        try {
            // 评价弹窗：hook Dialog.show + 按「五星好评」文案识别（不依赖混淆类名）
            feedbackHook = FeedbackDialogHook.install(this, cl);
        } catch (Throwable t) {
            GcleanLog.e("评价弹窗安装失败", t);
        }
        GcleanLog.i("系统行为: 禁刷新 " + sysNoRefresh + " 处 / 禁更新 " + sysNoUpdate
                + " 处 / 反检测 " + antiDetect + " 处 / 评价弹窗 " + feedbackHook + " 处（短剧）");

        HookPrefs.readNow();

        // onPackageLoaded 时 Application 常常还没挂上，拿不到 Context 就读不到宿主配置。
        // 修 F2（冷启竞态）：0/50/100/200/400ms 快速重试拿到 Context，拿到后立刻重读
        // 并打一行「配置就绪」真实快照——之前 300ms 单次等待窗口内 isOn 全是默认值。
        tryAttachContext(pkg, ai, cl, 0);
        GcleanLog.i("install summary: config=" + configHooks + " gate=" + facadeHooks
                + " refresh=" + refreshHooks + " purify=" + purifyHooks
                + " tabs=" + tabHooks + " splash=" + splashHooks + " extra=" + extraHooks
                + " entry=" + entryHooks + " | " + HookPrefs.summary());

        // DEX 反查需要读 APK，放后台并降到后台优先级，避免和首屏渲染抢 IO/CPU
        final ClassLoader classLoader = cl;
        final ApplicationInfo appInfo = ai;
        Thread scan = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            try {
                // 首次（或宿主升级后）要扫 APK 里的 dex，实测 12 个文件约 1.9s。
                // 推迟 10s，避开首屏渲染；之后命中缓存，第二个进程起直接 0 开销。
                Thread.sleep(10000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            if (!sDiscoveryRun.compareAndSet(false, true)) {
                return;
            }
            try {
                int n = AdPositionHook.installDiscovered(this, classLoader, appInfo);
                // 全屏广告管理器要按接口反查实现类，同样需要扫 APK，一起放后台
                int m = SplashAdHook.installManagerHooks(this, classLoader, appInfo);
                GcleanLog.i("install summary: gate-discovered=" + n + " splash-manager=" + m
                        + " | " + PerfStats.summary());
                // 反查结束后状态有更新（gate/splash 可能从 skip 变 mounted），再报一次
                publishStatus(pkg, appInfo);
            } catch (Throwable th) {
                GcleanLog.e("位置层反查安装失败", th);
            }
        }, "gclean-dex-scan");
        scan.setDaemon(true);
        scan.start();

        Thread perf = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            for (int i = 0; i < 2; i++) {
                try {
                    Thread.sleep(i == 0 ? 8000L : 12000L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    return;
                }
                GcleanLog.i(PerfStats.summary());
            }
        }, "gclean-perf");
        perf.setDaemon(true);
        perf.start();
    }

    /** dex 反查只跑一次（首启弹窗与后台线程共用）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sDiscoveryRun =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 前台检测跑的那一遍反查（与后台线程同一个实现，靠 sDiscoveryRun 防重复挂） */
    private void runDiscovery(ClassLoader cl, ApplicationInfo ai) {
        if (!sDiscoveryRun.compareAndSet(false, true)) {
            return;
        }
        try {
            int n = AdPositionHook.installDiscovered(this, cl, ai);
            int m = SplashAdHook.installManagerHooks(this, cl, ai);
            GcleanLog.i("适配检测: gate-discovered=" + n + " splash-manager=" + m);
        } catch (Throwable th) {
            GcleanLog.e("适配检测: 反查失败（跳过，不影响宿主）", th);
        }
    }

    // ───────────────────────── 状态上报 ─────────────────────────

    /**
     * F2 修复：快速重试拿 Application Context（0/50/100/200/400ms），
     * 拿到后 attachContext + 重读配置 + 打「配置就绪」真实快照。
     */
    private void tryAttachContext(String pkg, ApplicationInfo ai, ClassLoader cl, int attempt) {
        android.content.Context ctx = null;
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method m = thread.getDeclaredMethod("currentApplication");
            m.setAccessible(true);
            Object app = m.invoke(null);
            if (app instanceof android.content.Context) {
                ctx = (android.content.Context) app;
            }
        } catch (Throwable t) {
            GcleanLog.d("拿 Context 失败: " + t);
        }
        if (ctx == null) {
            // 重试窗口拉长到约 6.4s：Application 挂载晚于 750ms 时，旧窗口会永久放弃，
            // 导致配置不就绪、命令接收器不注册、状态不上报（历史缺陷 I2）。
            long[] delays = {0L, 50L, 100L, 200L, 400L, 800L, 1600L, 3200L};
            if (attempt >= delays.length) {
                GcleanLog.w("配置就绪: 等不到 Application，本轮走默认值（F2 窗口未关闭）");
                return;
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> tryAttachContext(pkg, ai, cl, attempt + 1), delays[attempt]);
            return;
        }
        final android.content.Context appCtx = ctx;
        HookPrefs.attachContext(appCtx);
        GcleanLog.attachContext(appCtx);
        // 命令走 remote prefs 单通道（注入侧只读 + 宿主本地 SP 记 serial），
        // 不再注册广播接收器——双通道是历史 bug 的干扰源。
        HookPrefs.readNow();
        GcleanLog.i("配置就绪: " + HookPrefs.summary());
        // 【必须同步、必须在弹窗判定之前】消费命令。
        // 历史缺陷：命令原来在 runAsync 的 publishStatus 里执行（后台线程），
        // 而 AdaptDialog.maybeShow 是同步先跑 → 第一次启动读不到 force_scan，
        // 要第二次启动才弹检测框（用户实测现象）。
        runPendingCommands(appCtx, ai);

        runAsync(() -> publishStatus(pkg, ai));
        // 首次进宿主（每版本一次）：宿主内弹「正在检测功能」→ 扫描 → 重启宿主
        try {
            int versionCode = (int) appCtx.getPackageManager()
                    .getPackageInfo(pkg, 0).getLongVersionCode();
            if (versionCode > 0 && !AdaptDialog.isDone(appCtx, versionCode)
                    && appCtx instanceof android.app.Application) {
                AdaptDialog.maybeShow((android.app.Application) appCtx, versionCode,
                        () -> runDiscovery(cl, ai));
            }
        } catch (Throwable ignored) {
            // 拿不到版本就不弹，避免反复打扰
        }
    }

    /** 起一个一次性后台线程（不要在主线程做 IPC）。 */
    private static void runAsync(Runnable r) {
        Thread t = new Thread(() -> {
            try {
                r.run();
            } catch (Throwable ignored) {
                // 上报失败不影响功能
            }
        }, "gclean-status");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 把 {@link HookRegistry} 的台账 + 宿主版本推给模块 App（扫描诊断的数据源）。
     * 同时拉一次「清适配缓存」命令；有命令就删宿主侧的 dex 缓存并回报 cleared。
     */
    private void publishStatus(String pkg, ApplicationInfo ai) {
        try {
            android.content.Context ctx = HookPrefs.hostContext();
            if (ctx == null) {
                GcleanLog.d("状态上报: 还没有 Context，跳过");
                return;
            }
            StatusStore.Host h = new StatusStore.Host();
            h.pkg = pkg;
            try {
                android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
                h.version = pi.versionName != null ? pi.versionName : "";
                h.code = (int) pi.getLongVersionCode();
            } catch (Throwable ignored) {
                h.version = "";
                h.code = 0;
            }
            h.time = System.currentTimeMillis();
            h.framework = getFrameworkName() + " " + getFrameworkVersion();
            h.api = io.github.libxposed.api.XposedInterface.API;
            h.process = mProcessName;
            int mounted = 0;
            for (java.util.Map.Entry<String, HookRegistry.Entry> e
                    : HookRegistry.snapshot().entrySet()) {
                HookRegistry.Entry v = e.getValue();
                h.keys.put(e.getKey(), new String[]{
                        v.state(), v.reason() == null ? "" : v.reason(),
                        String.valueOf(v.hits())});
                if (HookRegistry.MOUNTED.equals(v.state()) || HookRegistry.HIT.equals(v.state())) {
                    mounted++;
                }
            }
            h.summary = "已挂载 " + mounted + " 项 / 未适配 " + HookRegistry.skippedCount() + " 项";
            // 镜像给模块 App 的 UI（真源在 HostConfig，D4 单一真源）
            h.verbose = GcleanLog.isVerbose();
        // 运行日志尾部随快照上报：模块 App 无需 root 即可查看（注入进程自己读 filesDir）
        h.log = GcleanLog.tail(12000);

            String blob = StatusStore.encode(h);

            // 通道 1：ContentProviderClient.call（DOUX 同款姿势）。
            // 用 acquireUnstableContentProviderClient 而不是 ContentResolver.call——
            // 后者在 Android 11+ 包可见性下会报 Unknown authority，前者实测可通过。
            // 通道 = 显式广播（provider 通道被 Android 11+ 包可见性拦死，已删 D3）。
            // 注意：模块 App 处于 stopped（刚安装未打开）时不收，打开过一次即恢复。
            android.content.Intent it = new android.content.Intent(StatusReceiver.ACTION);
            it.setClassName(Constants.MODULE_PKG, StatusReceiver.class.getName());
            it.putExtra(StatusReceiver.EXTRA_PKG, pkg);
            it.putExtra(StatusReceiver.EXTRA_BLOB, blob);
            it.putExtra(StatusReceiver.EXTRA_TOKEN, StatusReceiver.TOKEN);
            ctx.sendBroadcast(it);
            GcleanLog.d("状态上报: 已发送广播 " + pkg);

            // 命令组（模块 App 经框架写、注入侧只读）：清适配缓存 / 恢复默认配置
            try {
                android.content.SharedPreferences cmdPrefs =
                        getRemotePreferences(StatusStore.REMOTE_COMMANDS);
                if (cmdPrefs != null) {
                    // 详细调试日志的真源在 HostConfig（D4 单一真源），remote prefs 只做命令通道
                    GcleanLog.setVerbose(HostConfig.getBool(ctx, "verbose", true));
                }
                // 命令已改到 runPendingCommands 同步执行（必须先于弹窗判定），这里不再重复。
            } catch (Throwable t) {
                // 命令读取失败不影响状态上报，但要留痕（否则排查无从下手）
                GcleanLog.w("命令读取异常: " + t);
            }
        } catch (Throwable t) {
            GcleanLog.d("状态上报失败(不影响功能): " + t);
        }
    }

    /**
     * 执行命令并按 serial 去重：广播通道与 remote prefs 离线通道可能都投递同一条，
     * 用 serial 记住"已执行过哪一条"，保证只执行一次。
     */
    private static void executeCommand(final android.content.Context ctx,
                                       final android.content.pm.ApplicationInfo ai,
                                       String cmd, String raw) {
        if (cmd == null || cmd.isEmpty()) {
            return;
        }
        // raw 形如 "serial" 或 "serial|value"（value 用于 verbose 这类带参命令）
        String serial = raw == null ? "" : raw;
        String value = "";
        int bar = serial.indexOf('|');
        if (bar >= 0) {
            value = serial.substring(bar + 1);
            serial = serial.substring(0, bar);
        }
        if (serial.isEmpty()) {
            // 没有 serial 的命令无法去重；历史 bug：缺省空值会每次启动被反复执行
            return;
        }
        String k = "cmd_" + cmd;
        if (serial.equals(dev.gclean.module.HostConfig.getMeta(ctx, k))) {
            return;
        }
        dev.gclean.module.HostConfig.putMeta(ctx, k, serial);
        GcleanLog.i("命令: 执行 " + cmd + (serial.isEmpty() ? "" : " #" + serial));
        if ("clear".equals(cmd)) {
            clearHostCaches(ai);
            dev.gclean.module.hooks.AdaptDialog.requestRescan(ctx);
            GcleanLog.i("命令: 已清除宿主适配缓存，下次打开红果会重新检测");
        } else if ("reset".equals(cmd)) {
            dev.gclean.module.HostConfig.clearAll(ctx);
            dev.gclean.module.HookPrefs.forceReload();
            GcleanLog.i("命令: 已恢复默认配置");
        } else if ("verbose".equals(cmd)) {
            // 单一真源：写进 HostConfig，下次读取与状态上报都以它为准
            boolean on = !"0".equals(value);
            dev.gclean.module.HostConfig.put(ctx, "verbose", on ? "1" : "0");
            GcleanLog.setVerbose(on);
            GcleanLog.i("命令: 详细调试日志 -> " + (on ? "开" : "关"));
        }
    }

    /**
     * 同步消费命令队列（remote prefs 单通道）。
     *
     * <p>必须在 {@link AdaptDialog} 的弹窗判定**之前**调用：命令里的
     * {@code clear} 会置 {@code force_scan}，如果排在判定之后，第一次启动就看不到检测框。
     */
    private void runPendingCommands(android.content.Context ctx,
                                    android.content.pm.ApplicationInfo ai) {
        if (ctx == null) {
            return;
        }
        try {
            android.content.SharedPreferences cmd =
                    getRemotePreferences(StatusStore.REMOTE_COMMANDS);
            if (cmd == null) {
                return;
            }
            String verboseRaw = cmd.getString("verbose", null);
            if (verboseRaw != null) {
                GcleanLog.setVerbose(!"0".equals(verboseRaw));
            }
            // 只消费真正写入过的 key；缺省空串会被当成无 serial 的命令 → 每次启动重复执行 clear/reset
            String clearRaw = cmd.getString("clear", null);
            if (clearRaw != null) {
                executeCommand(ctx, ai, "clear", clearRaw);
            }
            String resetRaw = cmd.getString("reset", null);
            if (resetRaw != null) {
                executeCommand(ctx, ai, "reset", resetRaw);
            }
            if (verboseRaw != null) {
                executeCommand(ctx, ai, "verbose", verboseRaw);
            }
        } catch (Throwable t) {
            GcleanLog.w("命令消费失败: " + t);
        }
    }

    private static volatile boolean sCmdRegistered;

    /**
     * 注册命令广播接收器：模块 App 一点按钮就实时执行，不依赖 remote prefs、不需要重启。
     * （remote prefs 读写在框架层存在缓存不一致，只能当兜底。）
     */
    private static void registerCommandReceiver(final android.content.Context ctx,
                                                final android.content.pm.ApplicationInfo ai) {
        if (sCmdRegistered || ctx == null) {
            return;
        }
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Constants.CMD_ACTION);
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context c, android.content.Intent i) {
                    try {
                        if (i == null || !StatusReceiver.TOKEN.equals(i.getStringExtra("token"))) {
                            return;
                        }
                        GcleanLog.i("命令广播: 收到 " + i.getStringExtra("cmd"));
                        String raw = i.getStringExtra("serial");
                        String val = i.getStringExtra("value");
                        executeCommand(ctx, ai, i.getStringExtra("cmd"),
                                raw + "|" + (val == null ? "" : val));
                    } catch (Throwable t) {
                        // 异常绝不能冒泡到宿主 ActivityThread（会带崩宿主）
                        GcleanLog.e("命令广播处理失败", t);
                    }
                }
            };
            ctx.registerReceiver(r, f);
            sCmdRegistered = true;
            GcleanLog.d("命令广播接收器已注册");
        } catch (Throwable t) {
            GcleanLog.w("注册命令广播失败: " + t);
        }
    }

    /** 删宿主侧的 dex 适配缓存（gclean_dex*.cache，含位置层与 DexIndex 两层）。 */
    private static void clearHostCaches(ApplicationInfo ai) {
        try {
            java.io.File dir = new java.io.File(ai.dataDir);
            java.io.File[] fs = dir.listFiles();
            if (fs == null) {
                return;
            }
            for (java.io.File f : fs) {
                if (f.getName().startsWith("gclean_dex")) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
            // 删不掉只是下次重扫
        }
    }

}
