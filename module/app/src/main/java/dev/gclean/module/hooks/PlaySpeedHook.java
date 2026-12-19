package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 默认倍速（支持自定义倍率）。
 *
 * <p>挂点来自 readguo v2.45 的实测结论：{@code com.ss.ttm.player.PlaybackParams#setSpeed(float)}
 * 是**唯一**的写速出口——起播时宿主写 1.0，弹层选速也走它。比之前扫
 * {@code ClassLoader.loadClass} 安全得多（那个把类加载拖垮，导致长按面板失效）。
 *
 * <h3>自定义倍速</h3>
 * 目标值不再是硬编码的 1.5x，而是配置项 {@code play.speed.value}（整数百分比，
 * 见 {@link HookPrefs#KEY_SPEED_VALUE}）。面板里改完倍率，下一次起播即按新值生效；
 * 已在播放的视频点「关闭应用」重载后生效。
 *
 * <p>目标值在**拦截体内实时读取**（{@link HookPrefs#speed()}），不是安装期快照——
 * 否则用户改完倍速要重启宿主才生效。
 *
 * <h3>只改写「非用户主动」的写速</h3>
 * 宿主除「用户选速」外还有一条**长按临时倍速**通路（硬编码 2.0），走的也是这个方法。
 * 这里用简单判据：**只把 1.0 改成目标倍速**。
 * <ul>
 *   <li>起播写 1.0 → 改成目标倍速 ✓</li>
 *   <li>长按临时 2.0 → 不是 1.0，原样放行 ✓（长按提速正常）</li>
 *   <li>用户手动选 1.25/2.0 → 不是 1.0，原样放行 ✓</li>
 * </ul>
 * 唯一副作用：用户手动选回 1.0 会被改成目标倍速——关掉开关即可，可接受。
 *
 * <p>开关 {@code play.speed}，默认开启。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class PlaySpeedHook {

    private static final String CLS_PARAMS = "com.ss.ttm.player.PlaybackParams";

    private static volatile boolean sLogged;
    private static volatile boolean sApplied;
    private static volatile int N;
    /** 上次生效的目标值，用于「改倍速」时再打一行日志。 */
    private static volatile float sLastTarget = -1f;

    /** 从调用栈里挑出最近的非系统帧，用于确认「谁在设倍速」。 */
    private static String caller() {
        try {
            for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
                String cn = e.getClassName();
                if (cn.startsWith("java.")
                        || cn.startsWith("android.")
                        || cn.startsWith("de.robv")
                        || cn.startsWith("io.github.libxposed")
                        || cn.startsWith("dev.gclean")
                        || cn.startsWith("com.ss.ttm.player.PlaybackParams")) {
                    continue;
                }
                return cn + "." + e.getMethodName() + ":" + e.getLineNumber();
            }
        } catch (Throwable ignored) {
            // 诊断失败无所谓
        }
        return "?";
    }

    private PlaySpeedHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_PARAMS);
        if (cls == null) {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PLAY_SPEED,
                    "PlaybackParams 类不存在");
            GcleanLog.d("播放调优: 无 PlaybackParams，倍速跳过");
            return 0;
        }
        Method setSpeed = HookUtil.methodOf(cls, "setSpeed", "float");
        if (setSpeed == null) {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PLAY_SPEED,
                    "setSpeed(float) 不存在");
            GcleanLog.d("播放调优: PlaybackParams 没有 setSpeed(float)");
            return 0;
        }
        try {
            xposed.deoptimize(setSpeed);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(setSpeed)
                    .setId("playtuning.speed")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object arg = chain.getArg(0);
                        if (!HookPrefs.isOn("play.speed") || !(arg instanceof Float)) {
                            return chain.proceed();
                        }
                        float v = (Float) arg;
                        // 引擎写速：**只观察，绝不修改**。
                        //
                        // 真正生效的倍速由宿主自己的 setPlaySpeed(int) 决定
                        //（见 hookSpeedControllerWrite），宿主改完状态后会
                        // 自己走到这里。我们在这里再改一次，就会让
                        //「引擎速度」和「宿主状态」分叉 —— 那正是三处 UI
                        // 各显示各的根源。所以这里只记录真实值。
                        sActual = v;
                        if (N < 4) {
                            N++;
                            GcleanLog.i("播放调优: 引擎倍速 " + v + " from " + caller());
                        }
                        return chain.proceed();
                    });
            GcleanLog.i("播放调优: 倍速 hook 已装（PlaybackParams.setSpeed）");
            // 第二层：把参数**应用给引擎**的那一刻再改一次。
            // ================== 设计（重写） ==================
            //
            // 核心事实：宿主有**唯一一份**倍速状态。三处 UI 全部从它派生：
            //   竖屏顶部标签 → VideoSpeedLayout.V1(float)
            //   竖屏面板勾选 → xh5.n.a/b(状态机)
            //   全屏底栏     → s35.y0.a(float, Context)
            //   分享面板 chip → p37.c$b.c(List) + 状态机
            //
            // 所以只有一个办法能让三处一致：**让宿主自己的状态正确**。
            // 只要倍速是通过宿主自己的 setPlaySpeed(int) 设进去的，
            // 宿主就会自己去改引擎、改状态、重绘三处 UI —— 一行伪造代码都不需要。
            //
            // 由此得出的极简设计，只有两件事：
            //   A. 档位列表注入：把模块配置值加进三处面板的列表（恒定的，不跳动）
            //   B. 起播窗口内，宿主写速时换成配置值；窗口外原样放行（用户选择）
            //
            // 删掉的东西（全部是自噬来源，逐一踩过坑）：
            //   - getSpeed / 状态机读出口伪造 → 宿主以为「已是目标值」不调速
            //   - getCurrentPlaySpeed 伪造     → 同上
            //   - TextView / s35.y0.a 文案伪造 → 只改显示不改实际，越修越乱
            //   - VideoSpeedLayout.V1 参数伪造 → 同上
            //   - 引擎 setSpeed 无条件改写    → 用户选的值被改回去
            int n = 1;   // 第 1 层：引擎 setSpeed 只「观察」，不修改
            // 第 2~6 层：档位列表注入（只影响面板里能选到哪些项）
            n += hookSpeedPresets(xposed, cl);
            n += hookPlayrateList(xposed, cl);
            n += hookPlayrateAccessor(xposed, cl);
            n += hookSmartSpeedPanel(xposed, cl);
            n += hookPlayrateMerge(xposed, cl);
            // 第 7 层：**唯一**的调速入口。宿主自己 setPlaySpeed(int) 时，
            // 起播窗口内换成配置值 —— 宿主随之更新状态与三处 UI。
            n += hookSpeedControllerWrite(xposed, cl);
            // 第 8 层：起播/切集时打开窗口（只打时间戳，不写速）
            n += hookPlayReapply(xposed, cl, "com.ss.ttvideoengine.TTVideoEngine");
            n += hookPlayReapply(xposed, cl, "com.ss.ttvideoengine.TTVideoEngineImpl");
            // 第 9 层：配置监听 —— 设置页改了倍速，正在播的视频立即跟着变。
            startConfigWatcher();
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PLAY_SPEED);
            GcleanLog.i("播放调优: 倍速 arm " + n
                    + " 处（宿主接口设速 + 档位注入，零伪造）");
            return n;
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 倍速 hook 失败 " + t);
            return 0;
        }
    }


    /**
     * 把自定义倍速插进宿主的「可选档位」列表，让它的 UI 能显示和勾选。
     *
     * <p>宿主倍速面板（{@code playspeedlayer}）遍历一个 {@code List<Integer>} 渲染档位，
     * 每项文案由 {@code vn8.a.a(int)} 生成（"3x"/"1.5x"），勾选判据是
     * {@code 当前倍速 == 该项}。宿主的档位表最高只到 2x/3x，所以 6x 既不在列表里、
     * 也无法被勾选，指示器就一直显示宿主自己的旧值。
     *
     * <p>这里 hook {@code PlaySpeedLayerFixed.b(List)}（面板显示入口），把目标值追加进去。
     * 用的是宿主自己的列表对象副本，不污染它的静态常量。
     */
    private static int hookSpeedPresets(XposedInterface xposed, ClassLoader cl) {
        Class<?> layer = HookUtil.load(cl,
                "com.dragon.read.pages.video.layers.playspeedlayer.a");
        if (layer == null) {
            return 0;
        }
        int n = 0;
        for (Method m : layer.getDeclaredMethods()) {
            // b(List)：面板「显示并绑定档位列表」的唯一入口
            if (!"b".equals(m.getName()) || m.getParameterCount() != 1) {
                continue;
            }
            if (!java.util.List.class.isAssignableFrom(m.getParameterTypes()[0])) {
                continue;
            }
            if (m.getReturnType() != void.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.presets." + m.getName())
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object arg = chain.getArg(0);
                            if (!HookPrefs.isOn("play.speed") || !(arg instanceof java.util.List)) {
                                return chain.proceed();
                            }
                            // 幂等规整：剔除上次注入的旧值，再补当前配置值。
                            // 这样配置从 5.0 改成 3.5 之后，列表里不会残留 5.0。
                            java.util.List<Integer> out = normalizePresetsInt((java.util.List<?>) arg);
                            if (LOGGED_PRESETS.add(m.getName())) {
                                GcleanLog.i("播放调优: 档位列表规整 -> "
                                        + out + "（配置 " + HookPrefs.speedPercent() + "）");
                            }
                            return chain.proceed(new Object[]{out});
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 档位 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 档位注入日志只记一次。 */
    private static final java.util.Set<String> LOGGED_PRESETS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 接管倍速文案的生成（横屏底栏 "3.0x"、竖屏提示 "已开启6.0倍速播放"）。
     *
     * <p>宿主有两处把倍速渲染成文字：
     * <ul>
     *   <li>{@code s35.y0.a(float, Context)}：横屏底栏，{@code String.format("%sx", f)}</li>
     *   <li>{@code vn8.a.a(int)}：倍速面板档位，{@code "%.2f" + "X"}</li>
     * </ul>
     * 两者拿到的都是宿主自己的倍速值（最高 3.0 / 300），所以我们只改参数值，
     * 格式化逻辑仍走宿主自己的代码——文案风格、单位、大小写都和原生一致。
     *
     * <p>只在「目标倍速 > 宿主传入值」时接管，保证用户手动选 1.25x 时显示原生值。
     */
    private static int hookSpeedText(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        // 横屏底栏：s35.y0.a(float, Context) → CharSequence
        Class<?> y0 = HookUtil.load(cl, "s35.y0");
        if (y0 != null) {
            for (Method m : y0.getDeclaredMethods()) {
                if (m.getParameterCount() != 2
                        || m.getParameterTypes()[0] != float.class
                        || m.getReturnType() != CharSequence.class) {
                    continue;
                }
                n += hookFloatSpeedArg(xposed, m, "s35.y0.a");
            }
        }
        // 注意：**不** hook vn8.a.a（chip 标签格式化）。
        // 它负责把每个档位自己的值渲染成文字；如果在这里改参数，
        // 所有低于目标值的 chip 都会被改写成目标值文案 —— 面板会全变成 "6x"。
        return n;
    }

    /** 把 float 参数的倍速换成自定义值（只在目标更高时）。 */
    private static int hookFloatSpeedArg(XposedInterface xposed, Method m, String label) {
        try {
            xposed.deoptimize(m);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(m)
                    .setId("playtuning.text." + label)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object a0 = chain.getArg(0);
                        if (!HookPrefs.isOn("play.speed") || !(a0 instanceof Float)) {
                            return chain.proceed();
                        }
                        float host = (Float) a0;
                        float ours = HookPrefs.speed();
                        if (Math.abs(ours - host) > 0.001f) {
                            if (LOGGED_TEXT.add(label)) {
                                GcleanLog.i("播放调优: 倍速文案 " + host + " -> " + ours
                                        + "（" + label + "）");
                            }
                            return chain.proceed(new Object[]{ours, chain.getArg(1)});
                        }
                        return chain.proceed();
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 文案 hook 失败 " + label + " " + t);
            return 0;
        }
    }

    /** 文案接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_TEXT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 把自定义倍速注入竖屏「当前倍速」档位条的数据源。
     *
     * <p>竖屏播放页的设置面板（{@code a45.f}）这样取档位：
     * <pre>
     * List&lt;Float&gt; list = PlayerControlPanelOpt.a.a().playrateList;
     * for (float f : list) { ...选中判据 b == f... }
     * </pre>
     * {@code playrateList} 来自服务端 AB（默认 {@code 0.75~2.0}），宿主自己最高只到 2.0/3.0。
     *
     * <p>hook 的是 {@code PlayerControlPanelOpt} 的构造：宿主在 AB 配置加载/刷新时会重建这个
     * 对象，我们在构造时把目标值并进列表，之后面板拿到的列表里就有自定义倍速了。
     * 用新列表而不是改原列表，避免污染服务端下发的对象。
     */
    private static int hookPlayrateList(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl,
                "com.dragon.read.component.shortvideo.impl.config.PlayerControlPanelOpt");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (java.lang.reflect.Constructor<?> ctor : cls.getDeclaredConstructors()) {
            Class<?>[] ps = ctor.getParameterTypes();
            // 主构造：PlayerControlPanelOpt(List, boolean)
            if (ps.length != 2 || !java.util.List.class.isAssignableFrom(ps[0]) || ps[1] != boolean.class) {
                continue;
            }
            try {
                xposed.deoptimize(ctor);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(ctor)
                        .setId("playtuning.playrateList")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object a0 = chain.getArg(0);
                            if (!HookPrefs.isOn("play.speed") || !(a0 instanceof java.util.List)) {
                                return chain.proceed();
                            }
                            // 竖屏面板：固定列出 0.75~6.0 全部档位。
                            // 列表恒定不变，配置改成任何一档都能勾上，
                            // 彻底消除「面板不重建所以显示旧值」的时序问题。
                            java.util.List<?> src = (java.util.List<?>) a0;
                            java.util.List<Float> out = fullPresetList();
                            boolean inPlace = rewriteInPlace(src, out);
                            if (LOGGED_RATE.add("rate")) {
                                GcleanLog.i("播放调优: 竖屏档位构造 "
                                        + (inPlace ? "原地更新 " : "替换对象 ") + out);
                            }
                            if (inPlace) {
                                return chain.proceed();
                            }
                            return chain.proceed(new Object[]{out, chain.getArg(1)});
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 竖屏档位 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 竖屏档位注入日志只记一次。 */
    private static final java.util.Set<String> LOGGED_RATE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 接管 {@code PlaybackParams#getSpeed()} 的返回值。
     *
     * <p>这是最底层、覆盖面最广的一层：宿主所有 UI（竖屏顶部倍速、横屏底栏、
     * 倍速面板勾选、埋点）最终都从这里拿倍速。前面几层分别堵了具体路径，
     * 这一层保证「任何漏网的读法」也拿到正确值。
     *
     * <p>只在「目标倍速 &gt; 宿主存储值」时改写，避免影响用户手动调低倍速。
     */
    private static int hookSpeedGetter(XposedInterface xposed, ClassLoader cl, Class<?> paramsCls) {
        Method get = HookUtil.methodOf(paramsCls, "getSpeed");
        if (get == null || get.getReturnType() != float.class) {
            return 0;
        }
        try {
            xposed.deoptimize(get);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(get)
                    .setId("playtuning.getSpeed")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object r = chain.proceed();
                        if (!HookPrefs.isOn("play.speed") || !(r instanceof Float)) {
                            return r;
                        }
                        // 用户已手动调速：读出口交给宿主，不伪造（否则宿主会以为
                        // 「已经是目标值」而跳过真正的调速）。
                        float stored = (Float) r;
                        float ours = HookPrefs.speed();
                        if (Math.abs(ours - stored) > 0.001f) {
                            if (LOGGED_GET.add("getSpeed")) {
                                GcleanLog.i("播放调优: getSpeed " + stored + " -> " + ours);
                            }
                            return ours;
                        }
                        return r;
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("播放调优: getSpeed hook 失败 " + t);
            return 0;
        }
    }

    /** getSpeed 接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_GET =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 接管竖屏播放状态机的倍速读出口（{@code xh5.n.a/b(xh5.c)}）。
     *
     * <p>这两个静态方法返回 float：{@code b} 是「当前倍速」、{@code a} 是「目标倍速」。
     * 竖屏设置面板拿 {@code b} 和档位值逐个比对来决定勾选哪一项，
     * 也拿它显示顶部那个 "1.5x"。
     *
     * <p>只在目标更高时改写，用户手动调低不受影响。
     */
    private static int hookSpeedStateGetter(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, "xh5.n");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() != 1 || m.getReturnType() != float.class) {
                continue;
            }
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            final String name = m.getName();
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.state." + name)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object r = chain.proceed();
                            if (!HookPrefs.isOn("play.speed") || !(r instanceof Float)) {
                                return r;
                            }
                            // 返回**引擎真正收到的倍速**（sActual），面板据此打勾。
                            //
                            // 关键分工：
                            //   - 档位列表注入用配置值（恒定，列表稳定不跳）
                            //   - 勾选判据用实际值（跟着真实播放速度走）
                            // 两者分开，才不会出现「列表里有 6x 但勾在 5x」或
                            //「列表随实际值变来变去」。
                            float actual = sActual;
                            if (actual <= 0f) {
                                return r;   // 还没起播，交回宿主原值
                            }
                            float stored = (Float) r;
                            if (Math.abs(actual - stored) > 0.001f) {
                                if (LOGGED_STATE.add(name)) {
                                    GcleanLog.i("播放调优: 状态机倍速(" + name + ") "
                                            + stored + " -> " + actual);
                                }
                                return actual;
                            }
                            return r;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 状态机倍速 hook 失败 " + name + " " + t);
            }
        }
        return n;
    }

    /** 状态机读数接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_STATE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 最近一次看到的播放控制器（adapter.a / sc5.y 实例），用来回写宿主状态机。 */
    private static volatile Object sController;
    /** 已回写过的目标值，避免重复刷状态机。 */
    private static volatile int sPumped = -1;

    /**
     * 在宿主自己调用 {@code setPlaySpeed(int)} 时，把参数换成自定义倍速。
     *
     * <p>这是「写进状态机」的落地点：宿主 UI 每次起播/切集都会自己调
     * {@code setPlaySpeed(150)}，我们把它换成 600，状态机、指示器、
     * 档位勾选就都跟着变成 6.0 —— 不用去猜每条 UI 路径读的是哪个字段。
     *
     * <p>只放大不缩小：用户手动选 1.25x 时宿主调 {@code setPlaySpeed(125)}，
     * 我们不拦（目标 600 更大，会拦）——所以额外要求「宿主传的是它自己的默认档」，
     * 即参数小于目标值时才改写。
     */
    private static int hookSpeedControllerWrite(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        for (String className : new String[]{
                "com.dragon.read.component.shortvideo.impl.v2.view.adapter.a",
                "sc5.y"}) {
            Class<?> cls = HookUtil.load(cl, className);
            if (cls == null) {
                continue;
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (!"setPlaySpeed".equals(m.getName())
                        || m.getParameterCount() != 1
                        || m.getParameterTypes()[0] != int.class) {
                    continue;
                }
                try {
                    xposed.deoptimize(m);
                } catch (Throwable ignored) {
                }
                try {
                    xposed.hook(m)
                            .setId("playtuning.write." + className.substring(className.lastIndexOf('.') + 1))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object a0 = chain.getArg(0);
                                if (!HookPrefs.isOn("play.speed") || !(a0 instanceof Integer)) {
                                    return chain.proceed();
                                }
                                Object self = chain.getThisObject();
                                if (self != null) {
                                    sController = self;
                                }
                                int host = (Integer) a0;
                                // === 唯一的调速点 ===
                                //
                                // 宿主自己的 setPlaySpeed(int) 是倍速的权威入口：
                                // 调它之后，宿主会自己更新状态机、改引擎、重绘三处 UI。
                                // 所以我们只在这里做一件事 ——
                                // 起播窗口内把宿主的初始值换成模块配置值。
                                //
                                // 窗口外一律放行：用户点任何档位都真实生效，
                                // 而且因为走的是宿主自己的接口，三处 UI 自动一致。
                                //
                                // 「起播窗口」= 每次 play/start 后的 2.5 秒。
                                // 宿主起播写 1.0 / 记忆值都在这段时间内；
                                // 用户点档位时窗口早已关闭。
                                if (!armed()) {
                                    // 用户地盘：原样放行，宿主自己会同步一切
                                    sActual = host / 100f;
                                    return chain.proceed();
                                }
                                int cfg = HookPrefs.speedPercent();
                                sActual = cfg / 100f;
                                sAppliedCfg = cfg;   // 记下已应用值，配置监听不必重复应用
                                if (cfg != host) {
                                    GcleanLog.i("播放调优: 起播接管 " + host + " -> " + cfg
                                            + "（" + className + "）");
                                    return chain.proceed(new Object[]{cfg});
                                }
                                return chain.proceed();
                            });
                    n++;
                } catch (Throwable t) {
                    GcleanLog.d("播放调优: 状态机回写 hook 失败 " + t);
                }
            }
        }
        return n;
    }

    /** 状态机回写日志只记一次。 */
    private static final java.util.Set<String> LOGGED_WRITE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 兜底层：改写倍速控件的文案。
     *
     * <p>{@code SpeedEntryTextView} 是竖屏顶部那个 "1.5x" 的控件，它重写了
     * {@code setText(CharSequence, BufferType)} 做字号排版。不管上游算出什么值，
     * 最终都要经过这里 —— 把 "1.5x" 换成 "6x" 就能保证显示与真实倍速一致，
     * 且完全复用宿主自己的排版逻辑（数字大、x 小的样式不变）。
     */
    private static int hookSpeedTextView(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl,
                "com.dragon.read.component.shortvideo.impl.catalogview.SpeedEntryTextView");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"setText".equals(m.getName()) || m.getParameterCount() != 2) {
                continue;
            }
            if (!CharSequence.class.isAssignableFrom(m.getParameterTypes()[0])) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.textview")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object a0 = chain.getArg(0);
                            if (!HookPrefs.isOn("play.speed") || a0 == null) {
                                return chain.proceed();
                            }
                            // 用户已经手动调过速：显示完全交给宿主，不再改写文案。
                            String s = a0.toString();
                            // 只处理形如 "1.5x" / "6x" 的倍速文案，别的文案原样放行
                            if (!s.endsWith("x") && !s.endsWith("X")) {
                                return chain.proceed();
                            }
                            String num = s.substring(0, s.length() - 1);
                            float shown;
                            try {
                                shown = Float.parseFloat(num);
                            } catch (Throwable ignored) {
                                return chain.proceed();
                            }
                            float ours = HookPrefs.speed();
                            if (Math.abs(ours - shown) > 0.001f) {
                                String suffix = s.substring(s.length() - 1);
                                String replaced = trimZeros(ours) + suffix;
                                if (LOGGED_TV.add("tv")) {
                                    GcleanLog.i("播放调优: 倍速控件文案 " + s + " -> " + replaced);
                                }
                                return chain.proceed(new Object[]{replaced, chain.getArg(1)});
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 倍速控件 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 6.0 → "6"，1.5 → "1.5"（去掉多余的小数零，和宿主原生写法一致）。 */
    private static String trimZeros(float v) {
        if (Math.abs(v - Math.round(v)) < 0.001f) {
            return String.valueOf(Math.round(v));
        }
        String s = String.valueOf(v);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** 控件文案接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_TV =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 根治层：把宿主的「用户默认倍速」替换成自定义值。
     *
     * <p>宿主每次起播/换集都读 {@code getUserDefaultSpeedOrNull()}（返回 Float，单位倍率）
     * 来决定这一集的速度。之前那十几层都是在宿主已经算出 1.5 之后去改显示或补一刀，
     * 换集、横竖屏切换、状态机重算都会把它冲掉，表现为「有时 6x 有时 1.5x」。
     *
     * <p>这里让宿主自己认为用户设的默认倍速就是 6x —— 之后它内部所有派生值
     * （指示器、档位勾选、埋点、实际下发给引擎的参数）都自然是 6x，无竞态。
     */
    private static int hookUserDefaultSpeed(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        for (String className : new String[]{
                "com.dragon.read.component.shortvideo.impl.NsShortVideoImpl",
                "sb5.d"}) {
            Class<?> cls = HookUtil.load(cl, className);
            if (cls == null) {
                continue;
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (!"getUserDefaultSpeedOrNull".equals(m.getName())
                        || m.getParameterCount() != 0) {
                    continue;
                }
                try {
                    xposed.deoptimize(m);
                } catch (Throwable ignored) {
                }
                try {
                    xposed.hook(m)
                            .setId("playtuning.userDefault." + className.substring(className.lastIndexOf('.') + 1))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object r = chain.proceed();
                                if (!HookPrefs.isOn("play.speed")) {
                                    return r;
                                }
                                // 用户手动调过速：把宿主自己的默认值原样还给它，
                                // 不要再伪造，否则会污染宿主的「默认倍速」记录。
                                if (HookPrefs.sUserOverride > 0f) {
                                    return r;
                                }
                                float ours = HookPrefs.speed();
                                float stored = r instanceof Float ? (Float) r : 1.0f;
                                // 只「读时抬高」，绝不写回宿主存储：宿主自己存的默认值
                                // 仍然是它原来的值，用户在原生设置里看到的也还是原值。
                                if (Math.abs(ours - stored) > 0.001f) {
                                    if (LOGGED_DEFAULT.add(className)) {
                                        GcleanLog.i("播放调优: 默认倍速(读时) " + stored + " -> " + ours
                                                + "（" + className + "）");
                                    }
                                    return ours;
                                }
                                return r;
                            });
                    n++;
                } catch (Throwable t) {
                    GcleanLog.d("播放调优: 默认倍速 hook 失败 " + t);
                }
            }
        }
        return n;
    }

    /** 默认倍速接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_DEFAULT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 全屏 Compose 倍速面板的档位注入。
     *
     * <p>目标：{@code SmartSpeedPanelsKt.d(bi6.d, List<Float>, boolean, boolean, Function0, Composer, int)}。
     * 参数 2 就是面板要渲染的档位列表（单位是倍率 float，不是百分比）。
     * 宿主原生只下发 0.75~3.0，我们把扩展档位并进去。
     */
    private static int hookSmartSpeedPanel(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, "com.dragon.read.kmp.smartspeed.SmartSpeedPanelsKt");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            // 签名：第二个参数是 List
            if (ps.length < 2 || !java.util.List.class.isAssignableFrom(ps[1])) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.smartPanel." + m.getName())
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object arg = chain.getArg(1);
                            if (!HookPrefs.isOn("play.speed") || !(arg instanceof java.util.List)) {
                                return chain.proceed();
                            }
                            // 全屏面板：与竖屏共用同一张固定档位表，三处显示完全一致。
                            java.util.List<?> srcList = (java.util.List<?>) arg;
                            java.util.List<Float> out = fullPresetList();
                            boolean inPlace = rewriteInPlace(srcList, out);
                            if (LOGGED_SMART.add(m.getName())) {
                                GcleanLog.i("播放调优: 全屏面板 "
                                        + (inPlace ? "原地更新 " : "替换对象 ") + out);
                            }
                            if (inPlace) {
                                return chain.proceed();   // 引用未变，内容已更新
                            }
                            Object[] args = new Object[ps.length];
                            for (int i = 0; i < ps.length; i++) {
                                args[i] = chain.getArg(i);
                            }
                            args[1] = out;
                            return chain.proceed(args);
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 全屏面板档位 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 全屏面板档位注入日志只记一次。 */
    private static final java.util.Set<String> LOGGED_SMART =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 竖屏顶部倍速标签的渲染入口（{@code VideoSpeedLayout#V1(float)}）。
     *
     * <p>这个控件（{@code VideoSpeedLayout} extends FrameLayout）负责竖屏播放页
     * 右上角那个 "1.5x"。它对外暴露 {@code V1(float)}：宿主把当前倍速当参数传进来，
     * 方法内部用 if-else 链生成文案（0.75x/1.0x/.../3.0x，未知值回退成 f+"x"）。
     *
     * <p>所以只需在入口把参数换成模块配置值 —— 文案仍由宿主自己生成，
     * 未知档位（比如 4.0）会走它的 f+"x" 兜底分支，显示成 "4.0x"。
     */
    private static int hookVideoSpeedLayout(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl,
                "com.dragon.read.component.seriessdk.ui.titlebar.VideoSpeedLayout");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            // V1(float) -> void
            if (m.getParameterCount() != 1
                    || m.getParameterTypes()[0] != float.class
                    || m.getReturnType() != void.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.videoSpeedLayout." + m.getName())
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object a0 = chain.getArg(0);
                            if (!HookPrefs.isOn("play.speed") || !(a0 instanceof Float)) {
                                return chain.proceed();
                            }
                            float shown = (Float) a0;
                            float ours = HookPrefs.speed();
                            if (Math.abs(ours - shown) > 0.001f) {
                                if (LOGGED_LAYOUT.add(m.getName())) {
                                    GcleanLog.i("播放调优: 竖屏顶部倍速 " + shown
                                            + " -> " + ours + "x");
                                }
                                return chain.proceed(new Object[]{ours});
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 竖屏顶部倍速 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 竖屏顶部标签接管日志只记一次。 */
    private static final java.util.Set<String> LOGGED_LAYOUT =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * **UI 应该显示的倍速**。
     *
     * <p>分工必须分清，否则三处 UI 就会各显示各的：
     * <ul>
     *   <li><b>档位列表</b>注入 → 用模块配置值（恒定）：面板里固定出现「6x + 原生档」，
     *       不会随着实际播放速度变化而跳动。</li>
     *   <li><b>UI 显示与勾选</b> → 用实际生效值 {@link #sActual}：
     *       顶部标签、底栏、面板打勾都指向真正在播的速度。</li>
     * </ul>
     *
     * <p>还没起播时（{@code sActual <= 0}）退回配置值，避免显示 0。
     */
    /** 上次已应用到播放器的配置值（百分比），用于检测设置页改倍速。 */
    private static volatile int sAppliedCfg = -1;
    /** 播放中标记：play/start 后置 true，用于决定能否立即应用新配置。 */
    private static volatile boolean sPlaying;
    /** 缓存宿主的 setPlaySpeed(int) 方法，避免每次轮询都反射查找。 */
    private static volatile Method sSetPlaySpeedMethod;

    /**
     * 配置变更监听：设置页改了倍速后，**正在播放的视频立即按新值生效**。
     *
     * <p>为什么需要它：倍速接管只在「起播窗口」（play/start 后 2.5 秒）内发生。
     * 用户在模块设置页把 3.5 改成 4.75 时，视频并没有重新起播，
     * 所以实际速度还是 3.5 —— 而列表里已经没有 3.5（非原生档位被剔除），
     * 表现就是「顶部还是 3.5x、面板一个都没勾上」。
     *
     * <p>这里每 700ms 比对一次配置：发现变了就调用宿主自己的
     * {@code setPlaySpeed(int)}，宿主随之更新状态、改引擎、重绘三处 UI。
     * 700ms 的轮询开销可以忽略（只是读一个静态字段 + 一次整数比较）。
     */
    private static void startConfigWatcher() {
        try {
            android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    try {
                        applyConfigIfChanged();
                    } catch (Throwable ignored) {
                        // 应用失败不影响播放
                    }
                    try {
                        h.postDelayed(this, 700L);
                    } catch (Throwable ignored) {
                        // 主线程没了就停
                    }
                }
            };
            h.postDelayed(r, 700L);
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 配置监听启动失败 " + t);
        }
    }

    /** 配置值变了就立刻应用到播放器。 */
    private static void applyConfigIfChanged() {
        if (!HookPrefs.isOn("play.speed") || !sPlaying) {
            return;
        }
        int cfg = HookPrefs.speedPercent();
        if (cfg <= 0 || cfg == sAppliedCfg) {
            return;
        }
        Object c = sController;
        if (c == null) {
            return;
        }
        Method m = sSetPlaySpeedMethod;
        if (m == null) {
            for (Method cand : c.getClass().getMethods()) {
                if ("setPlaySpeed".equals(cand.getName())
                        && cand.getParameterCount() == 1
                        && cand.getParameterTypes()[0] == int.class) {
                    m = cand;
                    sSetPlaySpeedMethod = cand;
                    break;
                }
            }
            if (m == null) {
                return;
            }
        }
        try {
            sAppliedCfg = cfg;
            m.setAccessible(true);
            m.invoke(c, cfg);
            GcleanLog.i("播放调优: 配置变更立即生效 -> " + cfg + "%");
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 立即应用配置失败 " + t);
        }
    }

    private static float displaySpeed() {
        float a = sActual;
        return a > 0f ? a : HookPrefs.speed();
    }

    /** 宿主原生档位上限（3.0x）。超过它的值都是本模块注入的。 */
    private static final float NATIVE_MAX = 3.001f;

    /**
     * 规整一个 {@code List<Float>} 档位列表：**先剔除所有非原生档位，再补当前配置值**。
     *
     * <p>为什么必须剔除，而不是简单追加：这些面板列表会被宿主缓存/复用
     *（{@code PlayerControlPanelOpt} 由 SsConfigMgr 持有、对话框也会留存列表快照）。
     * 只追加不清旧值的话，用户把配置从 5.0 改到 3.5 后，列表里仍留着上次注入的
     * 5.0 —— 表现就是「设置改成 3.5，面板还显示 5.0」。
     *
     * <p>本方法幂等：无论调用多少次、列表里积了多少旧值，结果都只有
     *「原生档位 + 当前配置值」。
     */
    private static java.util.List<Float> normalizePresets(java.util.List<?> src) {
        java.util.List<Float> out = new java.util.ArrayList<>();
        if (src != null) {
            for (Object o : src) {
                if (!(o instanceof Float)) {
                    continue;
                }
                float f = (Float) o;
                if (f > NATIVE_MAX) {
                    continue;   // 非原生 = 我们自己注入的旧值，丢掉
                }
                out.add(f);
            }
        }
        float cfg = HookPrefs.speed();
        boolean has = false;
        for (Float e : out) {
            if (Math.abs(e - cfg) < 0.001f) {
                has = true;
                break;
            }
        }
        if (!has && cfg > 0f) {
            out.add(cfg);
        }
        java.util.Collections.sort(out, (x, y) -> Float.compare(y, x));
        return out;
    }

    /** 整数百分比版本的规整（丢旧值 + 补配置值）。 */
    private static java.util.List<Integer> normalizePresetsInt(java.util.List<?> src) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (src != null) {
            for (Object o : src) {
                if (!(o instanceof Integer)) {
                    continue;
                }
                int p = (Integer) o;
                if (p > 300) {
                    continue;   // 非原生，丢掉
                }
                out.add(p);
            }
        }
        int cfg = HookPrefs.speedPercent();
        if (!out.contains(cfg) && cfg > 0) {
            out.add(cfg);
        }
        java.util.Collections.sort(out, (x, y) -> Integer.compare(y, x));
        return out;
    }

    /**
     * **竖屏面板专用的固定档位表**：0.75x ~ 6.0x 全部档位。
     *
     * <p>为什么不用「原生 + 当前配置值」这种动态方案：
     * 竖屏面板一旦打开就不会重建，只在打开那一刻读一次列表。
     * 用户开着面板去设置页改倍速时，面板手里的列表是旧的 ——
     * 于是出现「配置 4.75，面板还列着 4.0」这种永远修不掉的错位。
     *
     * <p>固定表彻底消除时序问题：列表恒定不变，配置改成任何一档
     * 都能在列表里找到并勾上，不需要任何刷新。
     */
    private static java.util.List<Float> fullPresetList() {
        java.util.List<Float> out = new java.util.ArrayList<>();
        for (int p : HookPrefs.SPEED_PRESETS) {
            out.add(p / 100f);
        }
        java.util.Collections.sort(out, (x, y) -> Float.compare(y, x));
        return out;
    }

    /**
     * **原地**把列表改成规整后的内容（保留宿主持有的同一个 List 引用）。
     *
     * <p>这是竖屏面板不刷新的根治办法。宿主把 {@code PlayerControlPanelOpt.playrateList}
     * 缓存起来，面板每次打开都读**那个对象**。我们若返回一个新 List，
     * 宿主手里仍是旧引用 —— 表现就是「分享页跟着配置变，竖屏面板还显示旧值」。
     * 原地 {@code clear() + addAll()} 之后，任何持有该引用的地方都会看到新内容。
     *
     * @return 是否真的改动过
     */
    @SuppressWarnings("unchecked")
    private static boolean rewriteInPlace(java.util.List<?> target, java.util.List<Float> desired) {
        if (target == null || desired == null) {
            return false;
        }
        try {
            java.util.List<Object> t = (java.util.List<Object>) target;
            if (t.size() == desired.size()) {
                boolean same = true;
                for (int i = 0; i < desired.size(); i++) {
                    Object o = t.get(i);
                    if (!(o instanceof Float) || Math.abs((Float) o - desired.get(i)) > 0.001f) {
                        same = false;
                        break;
                    }
                }
                if (same) {
                    return false;   // 已经是目标内容
                }
            }
            t.clear();
            t.addAll(desired);
            return true;
        } catch (Throwable ignored) {
            return false;   // 不可变列表就放弃（调用方会退回返回新对象）
        }
    }

    /**
     * 竖屏档位合并点注入（{@code p37.c$b.c(List)}）。
     *
     * <p>竖屏「当前倍速」chip 栏的真实数据源。宿主在这里把服务端 AB 档位
     * （{@code new_play_speed_list_v747}，默认 0.75~2.0）并进传入列表。
     *
     * <p><b>只补「当前自定义值」这一个 chip</b>：竖屏 chip 栏是单行等宽布局，
     * 宽度有限。一次塞进 20 多个档位会全部挤在一起、文字被截断成 "3...4..."，
     * 反而没法点。补一个 6x 上去，用户既能看见当前倍速、也能点回原生档位，
     * 布局也保持正常。想要更细的档位在模块 App 里选（那边是网格，放得下）。
     *
     * <p>宿主渲染 chip 时对未知档位会走 {@code floatValue + "x"} 兜底分支，
     * 所以 6.0 会显示成 "6.0x"，不需要我们改文案。
     */
    private static int hookPlayrateMerge(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, "p37.c$b");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() != 1
                    || !java.util.List.class.isAssignableFrom(m.getParameterTypes()[0])) {
                continue;
            }
            if (!java.util.List.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.playrateMerge")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            Object r = call.getResult();
                            Object arg = call.getArg(0);
                            if (!HookPrefs.isOn("play.speed")
                                    || !(r instanceof java.util.List)
                                    || !(arg instanceof java.util.List)) {
                                return;
                            }
                            // 只处理「倍率 float」那个重载（另一个是百分比 Integer）
                            java.util.List<?> src = (java.util.List<?>) r;
                            Object first = null;
                            for (Object o : src) {
                                first = o;
                                break;
                            }
                            if (first != null && !(first instanceof Float)) {
                                return;   // Integer 重载，不是竖屏 chip 用的
                            }
                            // 竖屏 chip 栏：同样固定列出全部档位
                            java.util.List<Float> out = fullPresetList();
                            boolean inPlace = rewriteInPlace(src, out);
                            if (LOGGED_MERGE.add("merge")) {
                                GcleanLog.i("播放调优: 竖屏 chip "
                                        + (inPlace ? "原地更新 " : "替换对象 ") + out);
                            }
                            if (!inPlace) {
                                call.setResult(out);
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 竖屏合并点 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 竖屏合并点注入日志只记一次。 */
    private static final java.util.Set<String> LOGGED_MERGE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 记录「用户主动调速」意图。
     *
     * <p>目标：{@code xh5.c#Q1(float, PlaybackControlSource)} —— 宿主的统一调速入口。
     * 在这里置 {@link #sUserPicked}，让 {@code setSpeed} 那一层放行一次，
     * 避免「用户在面板选了 1.25x，播放却还是 6x」。
     *
     * <p>只标记不修改参数：真正写速仍然走宿主自己的链路。
     */
    private static int hookUserSpeedIntent(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, "xh5.c");
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"Q1".equals(m.getName()) || m.getParameterCount() != 2) {
                continue;
            }
            if (m.getParameterTypes()[0] != float.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.userIntent")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object a0 = chain.getArg(0);
                            Object a1 = chain.getArg(1);
                            if (HookPrefs.isOn("play.speed") && a0 instanceof Float) {
                                float f = (Float) a0;
                                // 只有「用户从面板点档位」才算手动调速。
                                // Q1 也是宿主起播/恢复写默认值的入口，靠来源区分：
                                // PlaybackControlSource 里这些是用户主动操作：
                                //   TOP_SPEED_PANEL / TOP_SPEED_SHORTCUT / BOTTOM_SPEED_PANEL
                                //   MORE_PANEL / SHARE_PANEL / LANDSCAPE_PANEL
                                //   SMART_SPEED_PANEL / CLEAR_SCREEN_BAR / IMMERSIVE_SHORTCUT
                                // 其余（PLAYER_INTERNAL / PLAYER_RESTORE / PREFERENCE_SYNC /
                                // SPEED_LOCK / LEGACY / HORIZONTAL_DRAG / LONG_PRESS*）都算自动。
                                String src = a1 == null ? "" : a1.toString();
                                boolean byUser = src.equals("TOP_SPEED_PANEL")
                                        || src.equals("TOP_SPEED_SHORTCUT")
                                        || src.equals("BOTTOM_SPEED_PANEL")
                                        || src.equals("MORE_PANEL")
                                        || src.equals("SHARE_PANEL")
                                        || src.equals("LANDSCAPE_PANEL")
                                        || src.equals("SMART_SPEED_PANEL")
                                        || src.equals("CLEAR_SCREEN_BAR")
                                        || src.equals("IMMERSIVE_SHORTCUT");
                                // 兜底判据：起播安定后（>1.2s）收到的「原生档位」写速，
                                // 不可能是宿主自己的初始化（那都发生在起播瞬间），
                                // 只能是用户点了档位。这样即使来源枚举名变了也不会漏判。
                                boolean settled = System.currentTimeMillis() - sPlayStartAt > 1200L;
                                if (!byUser && settled && Math.abs(f - HookPrefs.speed()) > 0.001f) {
                                    byUser = true;
                                    src = src.isEmpty() ? "settled-write" : src + "/settled";
                                }
                                // 用户主动操作：**解除接管**，本集内彻底让位。
                                // 写入、重贴、显示三层都会看 armed()，所以一解除
                                // 就不会再把用户选的值拉回模块默认值。
                                if (byUser) {
                                    sArmed = false;
                                    sUserSpeed = f;
                                    GcleanLog.i("播放调优: 用户手动调速 -> " + f
                                            + "x（来源 " + src + "，本集内让位）");
                                }
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 用户调速意图 hook 失败 " + t);
            }
        }
        return n;
    }

    /**
     * 在竖屏档位配置的**访问器出口**替换 playrateList。
     *
     * <p>{@code PlayerControlPanelOpt$a.a()} 每次面板打开都会调用；Gson 反序列化不走构造，
     * 所以必须在这里替换。返回新对象（新 List + 原 style 位），不动缓存实例。
     */
    private static int hookPlayrateAccessor(XposedInterface xposed, ClassLoader cl) {
        Class<?> holder = HookUtil.load(cl,
                "com.dragon.read.component.shortvideo.impl.config.PlayerControlPanelOpt$a");
        Class<?> opt = HookUtil.load(cl,
                "com.dragon.read.component.shortvideo.impl.config.PlayerControlPanelOpt");
        if (holder == null || opt == null) {
            return 0;
        }
        int n = 0;
        for (Method m : holder.getDeclaredMethods()) {
            if (m.getParameterCount() != 0 || m.getReturnType() != opt) {
                continue;
            }
            final Class<?> optCls = opt;
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.playrateAccessor")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            Object original = call.getResult();
                            if (!HookPrefs.isOn("play.speed") || original == null) {
                                return;
                            }
                            try {
                                java.lang.reflect.Field listF = optCls.getField("playrateList");
                                listF.setAccessible(true);
                                java.util.List<?> src = (java.util.List<?>) listF.get(original);
                                // 幂等规整：剔除旧的自定义档位，只保留「原生 + 当前配置」。
                                // 这里**必须**剔除 —— PlayerControlPanelOpt 由 SsConfigMgr
                                // 持有并被复用，只追加不清旧值的话，配置从 5.0 改成 3.5 后
                                // 面板里仍留着 5.0，表现就是「设置改了但勾选还是旧的」。
                                java.util.List<Float> out = fullPresetList();
                                // **优先原地修改**：宿主缓存的是这个 List 对象，
                                // 原地改之后任何持有引用的地方都能看到新内容。
                                boolean inPlace = rewriteInPlace(src, out);
                                if (LOGGED_RATE.add("accessor")) {
                                    GcleanLog.i("播放调优: 竖屏档位(访问器) "
                                            + (inPlace ? "原地更新 " : "替换对象 ") + out);
                                }
                                if (inPlace) {
                                    return;   // 引用没变，内容已更新
                                }
                                java.lang.reflect.Field styleF = optCls.getField("useNewOptionItemStyle");
                                styleF.setAccessible(true);
                                boolean style = styleF.getBoolean(original);
                                call.setResult(optCls.getDeclaredConstructor(
                                        java.util.List.class, boolean.class)
                                        .newInstance(out, style));
                            } catch (Throwable t) {
                                GcleanLog.d("播放调优: 竖屏档位替换失败 " + t);
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 竖屏档位访问器 hook 失败 " + t);
            }
        }
        return n;
    }

    /**
     * 让宿主的「当前倍速」读数返回我们的目标值。
     *
     * <p>宿主 UI（播放页右上角「3.0x」、选集面板的倍速气泡、埋点）都读
     * {@code getCurrentPlaySpeed()}，它是 int（倍率×100）。宿主自己最高只给 3x，
     * 所以开 6x 时读数还是 300 —— 用户会以为没生效。
     *
     * <p>只在「自定义倍速开关开着、且目标值超过宿主档位上限」时才改写，
     * 免得把用户手动在宿主面板里选的 1.25x 也盖掉。
     */
    private static int hookSpeedReadback(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        for (String className : new String[]{
                "com.dragon.read.component.shortvideo.impl.v2.view.adapter.a",
                "sc5.y"}) {
            Class<?> cls = HookUtil.load(cl, className);
            if (cls == null) {
                continue;
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (!"getCurrentPlaySpeed".equals(m.getName())
                        || m.getParameterCount() != 0
                        || m.getReturnType() != int.class) {
                    continue;
                }
                try {
                    xposed.deoptimize(m);
                } catch (Throwable ignored) {
                }
                try {
                    xposed.hook(m)
                            .setId("playtuning.readback."
                                    + className.substring(className.lastIndexOf('.') + 1))
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object r = chain.proceed();
                                if (!HookPrefs.isOn("play.speed")) {
                                    return r;
                                }
                                int ours = HookPrefs.speedPercent();
                                int host = r instanceof Integer ? (Integer) r : 100;
                                // 注意：**不要**在这里记 sController。
                                // getCurrentPlaySpeed 在 adapter.a 上，而 setPlaySpeed 在 sc5.y 上，
                                // 是两个不同对象；记错了会导致回写时找不到 setPlaySpeed。
                                // 只在「我们要的比宿主当前读数高」时接管：
                                // 这样用户手动调到 1.25x（宿主读数 125）不会被改成 600。
                                if (ours > host) {
                                    if (LOGGED_READBACK.add(className)) {
                                        GcleanLog.i("播放调优: 倍速读数 " + host + " -> " + ours
                                                + "（" + className + "）");
                                    }
                                    return ours;
                                }
                                return r;
                            });
                    n++;
                } catch (Throwable t) {
                    GcleanLog.d("播放调优: 读数 hook 失败 " + t);
                }
            }
        }
        return n;
    }

    /** 读数同步只记一次日志。 */
    private static final java.util.Set<String> LOGGED_READBACK =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 记住最后一次被应用的参数对象与引擎实例，供起播后重贴。 */
    private static volatile Object sLastParams;
    private static volatile Object sLastEngine;
    private static volatile boolean sReapplied;

    /**
     * 「武装」状态：true 表示还在「用模块默认倍速」阶段，false 表示用户已接管。
     *
     * <p>这是整套方案的核心闸门，取代了之前不可靠的时间窗口：
     * <ul>
     *   <li>起播 / 切集 → 武装，之后宿主写任何倍速都替换成模块默认值</li>
     *   <li>用户在任意面板点了档位 → 解除武装，之后宿主写什么就是什么</li>
     * </ul>
     * 为什么比时间窗口可靠：宿主会在起播后任意时刻恢复它记忆的倍速
     * （实测 2.5 秒窗口过后它把 5.25x 恢复了），时间窗口堵不住。
     */
    private static volatile boolean sArmed = true;

    /** 起播时刻（毫秒），仅用于诊断日志。 */
    private static volatile long sPlayStartAt;

    /** 当前是否处于「模块默认倍速」阶段。 */
    private static boolean armed() {
        // 纯时间窗口：只有起播后 2.5 秒内才接管。
        // 窗口外（用户手动调速、宿主恢复记忆值）一律放行，绝不改写。
        long t = sPlayStartAt;
        return t != 0 && System.currentTimeMillis() - t < 2500L;
    }


    /**
     * 用户刚刚主动点了倍速档位（置位一次，下一次 setSpeed 放行）。
     *
     * <p>宿主「起播写默认档」和「用户点档位」在数值上完全一样，
     * 只能靠这个标记区分，否则会出现「切了 1.25x 还是 6x」。
     */
    private static volatile boolean sUserPicked;
    /** 用户手动选的倍速（倍率），用于诊断日志。 */
    private static volatile float sUserSpeed = -1f;
    /** 上次见到的模块配置值，用来判断用户是否在模块设置页改了倍速。 */
    private static volatile float sLastCfg = -1f;

    /**
     * **引擎实际收到的倍速**。所有显示层都跟随它。
     *
     * <p>这是唯一可靠的显示依据：不管是模块默认值还是用户手动选的值，
     * 只要真正写进了引擎，这里就会被更新，UI 就显示它 —— 永远不会出现
     * 「UI 显示 A、实际播放 B」的错位。
     */
    private static volatile float sActual = 0f;

    /** 起播后延迟 800ms 再贴一次倍速（覆盖引擎 start 时重置参数的时序）。 */
    private static int hookPlayReapply(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (String method : new String[]{"play", "start"}) {
            Method m = HookUtil.methodOf(cls, method);
            if (m == null) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setId("playtuning.reapply." + className.substring(className.lastIndexOf('.') + 1) + "." + method)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            if (!HookPrefs.isOn("play.speed")) {
                                return;
                            }
                            // 起播/切集：只有「用户没手动调过速」时才重新接管。
                            //
                            // 之前无条件 sArmed = true，导致用户在原生面板选了 1.25x，
                            // 一切集就被拉回模块默认 4x —— 这就是「切换倍速无效」的根因。
                            // 现在：用户一旦动手（sUserSpeed > 0），本集内不再重新武装；
                            // 只有用户去模块设置页改了配置（sLastCfg != 当前配置）才重置。
                            float cfg = HookPrefs.speed();
                            if (Math.abs(sLastCfg - cfg) > 0.001f) {
                                // 配置变了：尊重新配置，清掉用户覆盖并重新接管
                                sLastCfg = cfg;
                                sUserSpeed = -1f;
                                sArmed = true;
                            } else if (sUserSpeed <= 0f) {
                                // 配置没变、用户也没手动调过：正常接管起播
                                sArmed = true;
                            }
                            sPlayStartAt = System.currentTimeMillis();
                            sPlaying = true;
                            // **不再**单独反射改引擎参数。
                            //
                            // 那样会让「引擎速度」和「宿主状态」分叉，
                            // 三处 UI 就会各显示各的。起播接管统一由
                            // hookSpeedControllerWrite 走宿主自己的 setPlaySpeed 完成 ——
                            // 宿主改完状态会自己把参数送到引擎，UI 也自己重绘。
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: 重贴 hook 失败 " + t);
            }
        }
        return n;
    }

    private static void reapply(Object engine, Object params) {
        try {
            // 只在起播窗口内重贴。窗口外（用户已经在正常观看/自己调速）不动。
            if (!armed()) {
                return;
            }
            float target = HookPrefs.speed();
            Method ss = params.getClass().getMethod("setSpeed", float.class);
            ss.invoke(params, target);
            sActual = target;
            Method apply = HookUtil.methodOf(engine.getClass(), "setPlaybackParams",
                    "com.ss.ttm.player.PlaybackParams");
            if (apply != null) {
                apply.invoke(engine, params);
                if (!sReapplied || Math.abs(sLastTarget - target) > 0.001f) {
                    sReapplied = true;
                    sLastTarget = target;
                    GcleanLog.i("播放调优: 起播重贴倍速 " + HookPrefs.speedLabel());
                }
            }
            // 注意：这里**不再**调用 pumpController。
            // 反射调宿主的 setPlaySpeed 会污染它自己的状态机，
            // 导致「UI 显示切了、实际速度不变」和原生默认倍速被清空。
        } catch (Throwable ignored) {
            // 重贴失败不影响播放
        }
    }

    /**
     * 调用宿主自己的 {@code setPlaySpeed(int)}，把倍速写进宿主状态机。
     *
     * <p>为什么必须走宿主的方法：竖屏顶部倍速、档位条勾选、横屏底栏文案
     * 全都从宿主状态机（StateFlow）取快照渲染。只在读出口做文章，UI 不会刷新；
     * 让宿主自己"以为"倍速被用户改成了 6x，它才会重绘成 6x。
     */
    private static void pumpController(float target) {
        int percent = Math.round(target * 100f);
        if (sPumped == percent) {
            return;   // 已经写过这个值，不重复刷
        }
        Object c = sController;
        if (c == null) {
            // 控制器实例还没抓到：稍后重试（起播时序里 setPlaySpeed 可能比 play 晚）
            retryPump(target, 0);
            return;
        }
        try {
            Method set = null;
            for (Method mm : c.getClass().getMethods()) {
                if ("setPlaySpeed".equals(mm.getName())
                        && mm.getParameterCount() == 1
                        && mm.getParameterTypes()[0] == int.class) {
                    set = mm;
                    break;
                }
            }
            if (set == null) {
                return;
            }
            set.setAccessible(true);
            set.invoke(c, percent);
            sPumped = percent;
            if (LOGGED_PUMP.add(percent)) {
                GcleanLog.i("播放调优: 驱动宿主状态机 setPlaySpeed(" + percent + ")");
            }
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 驱动状态机失败 " + t);
        }
    }

    /** 控制器还没就绪时重试几次（最多 6 次 × 400ms ≈ 2.4s）。 */
    private static void retryPump(float target, int attempt) {
        if (attempt >= 6) {
            return;
        }
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (sController != null) {
                    pumpController(target);
                } else {
                    retryPump(target, attempt + 1);
                }
            }, 400L);
        } catch (Throwable ignored) {
            // 拿不到主线程 Looper 就放弃
        }
    }

    /** 驱动状态机日志（每个值只记一次）。 */
    private static final java.util.Set<Integer> LOGGED_PUMP =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 在 {@code setPlaybackParams(PlaybackParams)} 应用前，把参数里的倍速改掉。
     *
     * <p>宿主可能自己 new 一个参数对象、setSpeed 之后传进来；也可能复用缓存对象。
     * 在「应用」这一层改，不管上游怎么造对象都能兜住。
     */
    private static int hookApplyParams(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        Method m = HookUtil.methodOf(cls, "setPlaybackParams",
                "com.ss.ttm.player.PlaybackParams");
        if (m == null) {
            return 0;
        }
        try {
            xposed.deoptimize(m);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(m)
                    .setId("playtuning.applyParams." + className.substring(className.lastIndexOf('.') + 1))
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object p = chain.getArg(0);
                        if (HookPrefs.isOn("play.speed") && p != null) {
                            // 记下最后一次应用的对象，供起播后重贴
                            sLastParams = p;
                            sLastEngine = chain.getThisObject();
                            // 只在起播窗口内改参数；窗口外（用户自己调速）原样应用。
                            if (!armed()) {
                                return chain.proceed();
                            }
                            float target = HookPrefs.speed();
                            try {
                                Method ss = p.getClass().getMethod("setSpeed", float.class);
                                ss.invoke(p, target);
                                sActual = target;
                                if (!sApplied) {
                                    sApplied = true;
                                    String check = "?";
                                    try {
                                        Object got = p.getClass().getMethod("getSpeed").invoke(p);
                                        check = String.valueOf(got);
                                    } catch (Throwable ignored) {
                                        // 读不回就算了
                                    }
                                    GcleanLog.i("播放调优: 应用参数 " + className
                                            + " speed=" + check
                                            + "（目标 " + HookPrefs.speedLabel() + "）");
                                }
                            } catch (Throwable ignored) {
                                // 反射失败就原样应用
                            }
                        }
                        return chain.proceed();
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("播放调优: " + className + " setPlaybackParams hook 失败 " + t);
            return 0;
        }
    }
} 
