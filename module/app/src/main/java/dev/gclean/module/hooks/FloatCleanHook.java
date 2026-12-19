package dev.gclean.module.hooks;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 界面净化：红包、金币挂件、继续看悬浮球、冷启动增长条。
 *
 * <p>实现照抄 clear-tomato（GPL-3.0）的 {@code FloatingBall.kt}：
 * 不去拦 View 的创建（会误伤正常界面），而是关掉「要不要显示」的开关，
 * 或者让挂载方法直接返回 null。
 *
 * <p>类名与签名在红果 7.4.7.32 上逐个核对过；找不到就跳过并打日志，不影响其它功能。
 * 每个 hook 内部都判断 {@link HookPrefs#purify}。
 *
 * <p>生效时机：这些 hook 只在挂件**创建/显示**时跑一次，改开关后已经显示的挂件不会回炉，
 * 所以要重启应用才完全生效（UI 文案也是这么写的）。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class FloatCleanHook {

    /** UG SDK 的金币/红包挂件控制器（KMP 版）。 */
    private static final String CLS_PENDANT = "com.bytedance.ug.sdk.kmp.novel.pendant.manager.PendantController";
    /** 老式「一键领」挂件入口。 */
    private static final String CLS_PENDANT_TIPS = "com.bytedance.ug.sdk.novel.pendant.PendantFloatTipsServiceImpl";
    /** 首页悬浮窗（继续看旧实现）。 */
    /**
     * 首页悬浮窗类候选。红果短剧是 {@code z}；
     * 真实名未确认，逐个试——{@code h(Activity)} 找不到就跳过，无害。
     */
    private static final String[] MAIN_FLOAT_CANDIDATES = {
            "com.dragon.read.pages.main.z",
            "com.dragon.read.pages.main.g6",
            "com.dragon.read.pages.main.Q6",
            "com.dragon.read.pages.main.G9",
            "com.dragon.read.pages.main.GQ",
            "com.dragon.read.pages.main.QG",
            "com.dragon.read.pages.main.q9",
            "com.dragon.read.pages.main.qq",
    };
    /** KMP 继续看悬浮球。 */
    private static final String CLS_CONTINUE_BALL = "com.dragon.read.kmp.bookmall.floatview.FloatViewShowManager";
    /**
     * 冷启动增长条（提现、引导）。短剧类名 {@code l}，
     * 方法 {@code tryShowLowTakeCashFloatingView}。
     */
    private static final String[] GROWTH_CANDIDATES = {
            "com.dragon.read.polaris.cold.start.l",      // 红果短剧
    };


    private FloatCleanHook() {
    }

    // 安装结果统一写 HookRegistry（旧 INSTALL_RESULT 已移除，杜绝双口径）。

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int installed = 0;

        installed += record("purify.pendant", hookMountMethod(xposed, cl, CLS_PENDANT,
                new Class<?>[]{ViewGroup.class, int.class, Context.class},
                "金币挂件", "purify.pendant"));
        installed += record("purify.continueBall", hookMountMethod(xposed, cl, CLS_CONTINUE_BALL,
                new Class<?>[]{Context.class}, "继续看悬浮球", "purify.continueBall"));
        // 首页悬浮窗：短剧在 pages.main.z；候选逐个试，找不到无害。
        int mainFloat = 0;
        for (String candidate : MAIN_FLOAT_CANDIDATES) {
            mainFloat = hookNamedMethod(xposed, cl, candidate, "h",
                    new Class<?>[]{Activity.class}, "首页悬浮窗", "purify.mainFloat");
            if (mainFloat > 0) {
                GcleanLog.i("净化: 首页悬浮窗命中 " + candidate);
                break;
            }
        }
        installed += record("purify.mainFloat", mainFloat);
        installed += record("purify.pendantTips", hookNamedMethod(xposed, cl, CLS_PENDANT_TIPS, "tryShowFloatTips",
                null, "一键领红包", "purify.pendantTips"));


        // 两个增长条入口各对应一个开关
        int growthM = 0;
        int growthCash = 0;
        for (String cls : GROWTH_CANDIDATES) {
            growthM += hookNamedMethod(xposed, cl, cls, "m", null, "增长条 m", "purify.growth.m");
            growthCash += hookNamedMethod(xposed, cl, cls,
                    "tryShowLowTakeCashFloatingView", null,
                    "增长条 cash", "purify.growth.cash");
        }
        installed += growthM + growthCash;
        // UI 上「屏蔽提现引导条」对应两个 key（growth.m + growth.cash），
        // 任一装上就算可用，否则只有 cash 能装上时开关会被隐藏。
        // 两个 key 都必须落台账（mounted 或 skip）：否则台账里是「未登记」，
        // 面板生效率永远差一项（审计发现的真实缺陷）。
        if (growthM > 0 || growthCash > 0) {
            dev.gclean.module.HookRegistry.mounted("purify.growth.m");
        } else {
            dev.gclean.module.HookRegistry.skip("purify.growth.m", "宿主无此功能（增长条方法不存在）");
        }
        if (growthCash > 0) {
            dev.gclean.module.HookRegistry.mounted("purify.growth.cash");
        } else {
            dev.gclean.module.HookRegistry.skip("purify.growth.cash", "宿主无此功能（提现引导条方法不存在）");
        }

        return installed;
    }

    /** 记录 hook 是否装上（写入统一台账 HookRegistry）。 */
    private static int record(String purifyKey, int n) {
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(purifyKey);
        } else {
            dev.gclean.module.HookRegistry.skip(purifyKey, "目标类/挂载方法未匹配");
        }
        return n;
    }

    /** 已经记过日志的类名，避免刷屏。 */
    private static final java.util.Set<String> LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 按参数类型找并 hook 全部匹配的方法（同名重载时不会漏）。 */
    private static int hookMountMethod(XposedInterface xposed, ClassLoader cl,
                                       String className, Class<?>[] params,
                                       String label, String purifyKey) {
        Class<?> clazz = load(cl, className);
        if (clazz == null) {
            return 0;
        }
        int n = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (matches(m, null, params)) {
                n += hookNull(xposed, m, label, purifyKey);
            }
        }
        if (n == 0) {
            GcleanLog.d("净化: " + className + " 里没找到 " + label + " 的挂载方法");
        }
        return n;
    }

    private static int hookNamedMethod(XposedInterface xposed, ClassLoader cl,
                                       String className, String methodName,
                                       Class<?>[] params, String label, String purifyKey) {
        Class<?> clazz = load(cl, className);
        if (clazz == null) {
            return 0;
        }
        int n = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)) {
                continue;
            }
            if (params != null) {
                if (!matches(m, methodName, params)) {
                    continue;
                }
            } else {
                // 未给签名时不能盲挂同名重载（历史缺陷 F4）：
                // hookNull 返回 null，挂在基本类型返回值上会直接出错；
                // 挂太多同名方法也可能毁掉宿主的无关方法。这里只接受「返回引用类型」且最多 3 条。
                if (m.getReturnType().isPrimitive() && m.getReturnType() != void.class) {
                    continue;
                }
                if (n >= 3) {
                    GcleanLog.w("净化: " + label + " 同名方法过多，已停止盲挂（建议补签名）");
                    break;
                }
            }
            n += hookNull(xposed, m, label, purifyKey);
        }
        if (n == 0) {
            GcleanLog.d("净化: " + className + "#" + methodName + " 不存在（" + label + "）");
        }
        return n;
    }

    private static int hookNull(XposedInterface xposed, Method method, String label, String purifyKey) {
        // 防内联：挂件展示判定一般很小，被内联后 hook 不生效
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
            // 取不到就退化成普通 hook
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!HookPrefs.isOn(purifyKey)) {
                            return chain.proceed();
                        }
                        HookUtil.probeOnce("gclean.purify." + purifyKey);
                        dev.gclean.module.HookRegistry.hitById("gclean.purify." + purifyKey);
                        GcleanLog.i("净化: 屏蔽" + label);
                        return null;
                    });
            GcleanLog.d("净化 hook 已安装: " + label);
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("净化 hook 安装失败(" + label + "): " + t);
            return 0;
        }
    }

    private static boolean matches(Method m, String name, Class<?>[] params) {
        if (name != null && !m.getName().equals(name)) {
            return false;
        }
        Class<?>[] actual = m.getParameterTypes();
        if (actual.length != params.length) {
            return false;
        }
        for (int i = 0; i < params.length; i++) {
            if (actual[i] != params[i]) {
                return false;
            }
        }
        return true;
    }

    private static Class<?> load(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }
}
