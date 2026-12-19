package dev.gclean.module;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * 注入进程侧的配置读取。
 *
 * <p>开关由模块 App 写进「远程文件」（libxposed API 100 的 Remote File：
 * App 侧 {@code XposedService.openRemoteFile}，注入进程侧 {@code XposedModule.openRemoteFile}，
 * 两边是同一份文件，不需要 ContentProvider）。
 *
 * <h3>细粒度开关</h3>
 * 不再用「中插广告 / 界面净化」这种粗粒度总开关，而是每个广告位、每个挂件一个 key：
 * <pre>
 * ad.short_series_ad=1
 * ad.series_pause_ad=1
 * ad.shortVideoAdEnable=1
 * purify.pendant=1
 * purify.growth.m=1
 * </pre>
 * 好处是能单独关掉某一项而不影响其它，也方便按能力探测结果只显示真支持的项。
 *
 * <h3>配置作用域</h3>
 * 红果短剧（com.phoenix.read）的配置支持两种模式：
 * {@code separate=0}（默认）共用 {@code shared.*}；{@code separate=1} 各读各的 {@code <包名>.*}。
 * 键名格式 {@code <scope>.<key>}，读取顺序：当前 scope → {@code shared} → 无前缀旧键。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class HookPrefs {

    public static final String FILE = "gclean.conf";

    public static final String KEY_TABS_HIDDEN = "tabs_hidden";
    public static final String KEY_REFRESH = "refresh";

    /**
     * 自定义倍速（整数百分比，150 = 1.5x）。
     *
     * <p>参考 GTian5418/gclean（其自定义设置参考 ZEN）移植：宿主 {@code setPlaySpeed(int)}
     * 就是「倍率 ×100」的整数语义，面板选 1.25x 存 125，换算成 float 时再 /100。
     */
    public static final String KEY_SPEED_VALUE = "play.speed.value";

    /** 自定义倍速默认值（375 = 3.75x）。 */
    public static final int SPEED_DEFAULT = 375;
    /** 自定义倍速下限（0.75x）。 */
    public static final int SPEED_MIN = 75;
    /** 自定义倍速上限（6.0x）。 */
    public static final int SPEED_MAX = 600;

    /** 面板可选倍速档位（百分比），范围 0.75x ~ 6.0x。 */
    public static final int[] SPEED_PRESETS = {
            75, 100, 125, 150, 200, 250, 300,
            325, 350, 375, 400, 425, 450, 475, 500, 525, 550, 575, 600,
    };

    /** 共用配置的 scope 名。 */
    public static final String SCOPE_SHARED = "shared";

    /** 全部细粒度开关的 key。缺失时默认开启（保持既有行为）。 */
    public static final String[] SWITCH_KEYS = {
            // 广告位（位置层拦截）——按广告类别，不按技术实现
            "ad.series",     // 短剧：切集 / 横屏 / 暂停 / banner
            "ad.feed",       // 推荐流广告卡
            "ad.splash",     // 开屏
            "ad.comment",    // 评论区
            "ad.content",    // 故事插页 / 创作者 / 进度条
            "ad.audio",      // 听书
            "ad.reader",     // 阅读器（番茄系形态，红果命中与否都无害）
            "ad.unknown",    // 宿主新增、清单里没有的位置
            "sys.nodetect",  // 反环境检测（包枚举过滤 + exec 观测）
            // （孤儿键 ad.shortVideoAdEnable/landscapeInsertAdEnable/enableMultiSeriesFlowAd
            //  已删：e44 实证「写而不读」，配置层改写只认 ad.series 等分类键。）
            // 界面净化
            "purify.pendant",
            "purify.pendantTips",
            "purify.mainFloat",
            "purify.continueBall",
            "purify.growth.m",
            "purify.growth.cash",
            "purify.mine",
            // 显示（跟 scope 走）
            KEY_REFRESH,
            // 本地会员判定：默认关（仅本地，不代表真实权益）
            "member.local",
            "member.badge",
            "purify.commentDeclare",
            // 系统行为（默认只对短剧安装；开关默认开）
            "sys.norefresh",
            "sys.noupdate",
            "sys.nofeedback",
            // 播放调优
            "play.quality",
            "play.speed",
    };

    /**
     * 要隐藏的底部 tab 文案。
     *
     * <p>用 volatile 不可变集合整体替换（而不是 clear()+add()），
     * 避免并发读者看到"瞬时空集合"（历史缺陷 S2）。
     */
    public static volatile Set<String> hiddenTabs = java.util.Collections.emptySet();

    /** 自定义倍速（整数百分比，150 = 1.5x）。 */
    public static volatile int speedValue = SPEED_DEFAULT;

    /** 用户手动覆盖的倍速（倍率），0 表示未覆盖；由 PlaySpeedHook 维护。 */
    public static volatile float sUserOverride;

    /** 细粒度开关快照（key → 是否开启）。 */
    public static final Map<String, Boolean> switches = new ConcurrentHashMap<>();

    /**
     * 运行时观察到的底部 tab 文案（{@code BottomTabHook} 写入）。
     * 面板据此动态生成条目，避免把 tab 名写死在代码里（历史缺陷 #7）。
     */
    public static volatile java.util.List<String> observedTabs = java.util.Collections.emptyList();
    private static final java.util.Set<String> sObservedTabs = ConcurrentHashMap.newKeySet();

    /** 记录一个真实观察到的 tab 文案（去重，上限 12 个防止误收集）。 */
    public static void recordTab(String label) {
        if (label == null || label.isEmpty() || label.length() > 8 || sObservedTabs.size() >= 12) {
            return;
        }
        if (sObservedTabs.add(label)) {
            observedTabs = java.util.Collections.unmodifiableList(
                    new java.util.ArrayList<>(sObservedTabs));
        }
    }

    /**
     * 缺失即默认「关」的开关（其余缺失默认开）。
     *
     * <p>目前为空：所有开关都默认开，与面板文案一致。
     * 历史缺陷 D3 的真因是「注释写默认关、实现默认开」的**不一致**，
     * 而不是默认值本身；现已统一为默认开，并把说明写进 UI 文案。
     * 若要让某项默认关（例如敏感能力），把 key 加进来即可。
     */
    private static final Set<String> DEFAULT_OFF = new java.util.HashSet<>(
            java.util.Arrays.asList("play.quality"));

    /**
     * 该键缺失时是否默认「关」。
     * 面板的开关显示/批量判断必须走这里，否则会和 {@link #isOn} 打架
     * （实测：play.quality 实际关，面板却显示开）。
     */
    public static boolean isDefaultOff(String key) {
        return DEFAULT_OFF.contains(key);
    }

    private static final long TTL_MS = 2000L;
    private static volatile long sLastCheck;
    private static volatile XposedInterface sXposed;
    private static volatile boolean sEverRead;
    private static volatile String sPackage = "";

    private HookPrefs() {
    }

    public static void attach(XposedInterface xposed) {
        sXposed = xposed;
    }

    /** 由模块入口在 onPackageLoaded 时告知当前进程属于哪个 App。 */
    public static void setPackage(String pkg) {
        sPackage = pkg == null ? "" : pkg;
    }

    /** 当前进程生效的 scope。 */
    /**
     * 配置前缀，**恒为 {@link #SCOPE_SHARED}**。
     *
     * <p>分应用配置已经废弃（配置改成每个宿主各存一份，天然隔离）。
     * 这里如果还跟着 {@code separate} 走，老配置里残留的 {@code separate=1} 会让读取去找
     * {@code com.phoenix.read.ad.series}，而 UI 写的是 {@code shared.ad.series} ——
     * 两边对不上，用户关掉所有开关都会被当成"默认开"。
     */
    public static String scope() {
        return SCOPE_SHARED;
    }

    /**
     * 某个细粒度开关是否开启 —— **所有拦截体的统一入口**。
     *
     * <p>两处历史缺陷在此收口：
     * <ol>
     *   <li><b>未就绪一律 false（不动作）</b>：配置还没读到时若按"默认开"放行，
     *       用户关掉的开关会被默认值架空（F2 双标 fail-open）。</li>
     *   <li><b>缺失键按各自默认</b>：{@link #DEFAULT_OFF} 里的键缺失视为关，
     *       其余缺失视为开（与面板文案一致）。</li>
     * </ol>
     */
    public static boolean isOn(String key) {
        if (!sEverRead) {
            return false;
        }
        Boolean v = switches.get(key);
        if (v != null) {
            return v;
        }
        return !DEFAULT_OFF.contains(key);
    }

    /**
     * 配置是否已读取（F2 判据）。
     *
     * <p>Application 对象可能比配置读取先就绪，用「ctx 存在」判窗口会失真；
     * 必须以 {@link #readNow()} 真正跑过一次为准。未就绪时拦截体放行（fail-open）。
     */
    public static boolean isConfigReady() {
        return sEverRead;
    }

    /**
     * 强制重读一次配置。
     *
     * <p>面板里改完开关要立刻生效，不能走 {@link #refreshIfStale()}——
     * 它带 2 秒 TTL，刚读过就直接 return，新值要等下一轮才生效（表现为"改了没反应"）。
     */
    public static void forceReload() {
        sLastCheck = 0;
        sEverRead = true;
        readNow();
    }

    /** 超过 TTL 才真正读一次文件。 */
    public static void refreshIfStale() {
        long now = SystemClock.elapsedRealtime();
        if (sEverRead && now - sLastCheck < TTL_MS) {
            return;
        }
        if (!sEverRead && sHostCtx == null && now - sLastCheck < TTL_MS) {
            // 还没拿到 Context：此时读也只能拿到空配置，别在广告位热路径上反复读 SP（历史缺陷 S5）
            return;
        }
        sLastCheck = now;
        readNow();
    }

    /**
     * 读一次配置。
     *
     * <p>真源是宿主 {@code shared_prefs/gclean_conf.xml}（{@link HostConfig}，面板直接写）；
     * 首装为空时回落 remote file 做一次迁移。旧的 ConfigProvider 跨进程读取已删（审计 D3）：
     * Android 11+ 包可见性下 provider 通道不可达，留着只是攻击面。
     */
    public static void readNow() {
        Context ctx = sHostCtx != null ? sHostCtx : currentContext();
        Map<String, String> raw = ctx == null ? new LinkedHashMap<>() : HostConfig.readAll(ctx);
        if (raw == null) {
            // 读失败 ≠ 空配置：保留上次快照，绝不把用户关掉的开关当成"默认开"。
            // 也不置 sEverRead —— 让 isOn 继续走"未就绪不动作"，避免架空用户设置。
            GcleanLog.w("配置读取失败，保留上次快照（" + switches.size() + " 项）");
            return;
        }

        // 宿主里还没有配置（首次安装/升级）：把 remote file 里的老配置搬进来，免得丢设置。
        // 迁移只做一次：做完写 meta 标记，之后「恢复默认/清空配置」就不会又被旧配置写回。
        if (raw.isEmpty() && ctx != null && !HostConfig.isMigrated(ctx)) {
            Map<String, String> legacy = readFromRemoteFile();
            if (legacy != null && !legacy.isEmpty()) {
                HostConfig.putAll(ctx, legacy);
                raw = legacy;
                if (!sSourceLogged) {
                    sSourceLogged = true;
                    GcleanLog.i("配置来源: 从 remote file 迁移 " + legacy.size() + " 项到宿主");
                }
            }
            HostConfig.markMigrated(ctx);
        } else if (ctx != null && !raw.isEmpty()) {
            // 已经是正式配置（非空）：同样打上「迁移已完成」标记。
            // 否则用户之后「恢复默认」清空配置时，仍会触发一次迁移把旧配置写回。
            HostConfig.markMigrated(ctx);
        }
        if (raw.isEmpty()) {
            // 没配置就是全默认，直接返回（apply 空 map 也会得到默认值）
            if (!sSourceLogged) {
                sSourceLogged = true;
                GcleanLog.i("配置来源: 空配置（全部默认开启）ctx=" + (ctx != null));
            }
            raw = new LinkedHashMap<>();
        } else if (!sSourceLogged) {
            sSourceLogged = true;
            GcleanLog.i("配置来源: 宿主 SharedPreferences（" + raw.size() + " 项）");
        }
        apply(raw);
        if (ctx != null) {
            // 配置已从宿主真正读取过一次（含"空配置=全默认"）才算就绪；
            // F2 fail-open 门控（HookUtil）以此为准。
            sEverRead = true;
        }
    }

    private static volatile boolean sSourceLogged;

    /** 宿主 Application Context，由模块入口延迟注入（onPackageLoaded 时还拿不到）。 */
    private static volatile Context sHostCtx;

    /** 拿到宿主 Context 后调用；会强制下一次重读配置。 */
    public static void attachContext(Context ctx) {
        if (ctx == null) {
            return;
        }
        sHostCtx = ctx;
        sSourceLogged = false;
        sEverRead = false;
        sLastCheck = 0;
        readNow();
    }

    public static Context hostContext() {
        return sHostCtx != null ? sHostCtx : currentContext();
    }

    /** 回落到 remote file（只读，注入进程唯一的本地来源）。 */
    private static Map<String, String> readFromRemoteFile() {
        XposedInterface x = sXposed;
        if (x == null) {
            return null;
        }
        Map<String, String> raw = new LinkedHashMap<>();
        try {
            ParcelFileDescriptor pfd = x.openRemoteFile(FILE);
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        raw.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                    }
                }
                sEverRead = true;
            }
            return raw;
        } catch (FileNotFoundException e) {
            sEverRead = true;
            return raw;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 版本标签 "versionName/versionCode"（缓存 key 与状态上报共用）。 */
    public static String versionTag(android.content.pm.ApplicationInfo ai) {
        try {
            Context c = hostContext();
            if (c != null && ai != null) {
                android.content.pm.PackageInfo pi = c.getPackageManager()
                        .getPackageInfo(ai.packageName, 0);
                return pi.versionName + "/" + pi.versionCode;
            }
        } catch (Throwable ignored) {
            // 拿不到就退回未知
        }
        return "?";
    }

    /** 注入进程里拿 Application Context（用于访问 ContentProvider）。 */
    private static Context currentContext() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Method m = thread.getDeclaredMethod("currentApplication");
            m.setAccessible(true);
            Object app = m.invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void apply(Map<String, String> raw) {

        for (String key : SWITCH_KEYS) {
            // 默认值按键区分：DEFAULT_OFF 里的键缺失视为关（会员伪造属敏感能力，默认不开）
            switches.put(key, bool(raw, key, !DEFAULT_OFF.contains(key)));
        }

        String tabs = value(raw, KEY_TABS_HIDDEN);
        java.util.Set<String> parsed = new java.util.HashSet<>();
        if (tabs != null) {
            for (String tab : tabs.split(",")) {
                String t = tab.trim();
                if (!t.isEmpty()) {
                    parsed.add(t);
                }
            }
        }
        hiddenTabs = java.util.Collections.unmodifiableSet(parsed);
        speedValue = clampSpeed(parseSpeed(value(raw, KEY_SPEED_VALUE)));
    }

    /**
     * 解析自定义倍速，统一换算成整数百分比（5 → 500，1.5 → 150，250 → 250）。
     * 无法解析时返回 {@link #SPEED_DEFAULT}。
     */
    static int parseSpeed(String raw) {
        if (raw == null) {
            return SPEED_DEFAULT;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return SPEED_DEFAULT;
        }
        if (s.endsWith("x") || s.endsWith("X")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return SPEED_DEFAULT;
        }
        try {
            if (s.indexOf('.') >= 0) {
                return Math.round(Float.parseFloat(s) * 100f);
            }
            int v = Integer.parseInt(s);
            return v > 0 && v <= (SPEED_MAX / 100) ? v * 100 : v;
        } catch (Throwable ignored) {
            return SPEED_DEFAULT;
        }
    }

    /** 把任意值夹到合法区间（0.75x ~ 6.0x）。 */
    static int clampSpeed(int percent) {
        if (percent < SPEED_MIN) {
            return SPEED_MIN;
        }
        if (percent > SPEED_MAX) {
            return SPEED_MAX;
        }
        return percent;
    }

    /** 自定义倍速的倍率形式（150 → 1.5f）。 */
    public static float speed() {
        refreshIfStale();
        return speedValue / 100f;
    }

    /** 当前实际生效倍速：用户手动调速后返回用户值，否则返回模块配置值。 */
    public static float effectiveSpeed() {
        float u = sUserOverride;
        if (u > 0f) {
            return u;
        }
        return speed();
    }

    public static int effectiveSpeedPercent() {
        return Math.round(effectiveSpeed() * 100f);
    }

    public static String effectiveSpeedLabel() {
        return formatSpeed(effectiveSpeedPercent());
    }

    /** 自定义倍速的整数百分比形式（150 → 150）。 */
    public static int speedPercent() {
        refreshIfStale();
        return speedValue;
    }

    public static String speedLabel() {
        return formatSpeed(speedValue);
    }

    /** 百分比格式化：200 → "2x"，150 → "1.5x"，125 → "1.25x"。 */
    public static String formatSpeed(int percent) {
        if (percent % 100 == 0) {
            return (percent / 100) + "x";
        }
        if (percent % 10 == 0) {
            return (percent / 100f) + "x";
        }
        return (percent / 100f) + "x";
    }

    /** 取值顺序：当前 scope → 共用 → 无前缀（兼容旧配置）。 */
    private static String value(Map<String, String> raw, String base) {
        String scoped = scope() + "." + base;
        String v = raw.get(scoped);
        if (v == null && !SCOPE_SHARED.equals(scope())) {
            v = raw.get(SCOPE_SHARED + "." + base);
        }
        if (v == null) {
            v = raw.get(base);
        }
        return v;
    }

    private static boolean bool(Map<String, String> raw, String base, boolean def) {
        String v = value(raw, base);
        return v == null ? def : "1".equals(v);
    }

    public static String summary() {
        int on = 0;
        for (Boolean v : switches.values()) {
            if (v) {
                on++;
            }
        }
        return "scope=" + scope() + " switches=" + on + "/" + SWITCH_KEYS.length
                + " refresh=" + isOn(KEY_REFRESH) + " tabs=" + hiddenTabs;
    }
}
