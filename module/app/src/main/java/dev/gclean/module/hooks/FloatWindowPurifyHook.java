package dev.gclean.module.hooks;

import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.TextView;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 促销浮层的兜底拦截：从 {@code WindowManagerGlobal.addView} 这一层拦。
 *
 * <p>方案照抄 mytomato v1.9.22（GPL-3.0）。它解决的是「不是所有促销浮层都是 Dialog」：
 * 有些是直接往 WindowManager 里 addView 的独立窗口（Lynx popup），
 * {@code Dialog.show} 那层拦不到，宿主也没有固定类名可 hook。
 *
 * <h3>这条为什么必要</h3>
 * 红果短剧的首页弹窗入口是 {@code pages.main.z}。
 * 这个方案**完全不依赖宿主类名**，两个 app 通用。
 *
 * <h3>只碰浮动窗口</h3>
 * 只处理 TYPE_APPLICATION / PANEL / ATTACHED_DIALOG / OVERLAY，
 * **绝不碰 activity 自己的窗口**（TYPE_BASE_APPLICATION），所以不会把正常界面搞没。
 *
 * <h3>为什么三次延迟扫描</h3>
 * Lynx 弹层是异步渲染的——addView 那一刻 View 树还是空的，700ms 常常还没出文案。
 * 700 / 1600 / 3200ms 各扫一次，覆盖慢网和动画。
 *
 * <p>开关跟随「屏蔽首页弹窗」（{@code purify.mainFloat}）。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class FloatWindowPurifyHook {

    /** 已经移除过的 View，避免重复处理刷日志。 */
    private static final java.util.Set<View> REMOVED =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private static final java.util.Set<String> LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private FloatWindowPurifyHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Class<?> wmg = HookUtil.load(cl, "android.view.WindowManagerGlobal");
        if (wmg == null) {
            GcleanLog.d("浮层兜底: 无 WindowManagerGlobal");
            return 0;
        }
        int n = 0;
        for (Method m : wmg.getDeclaredMethods()) {
            if (!"addView".equals(m.getName())) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length < 2 || !View.class.isAssignableFrom(p[0])) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            try {
                                afterAddView(call);
                            } catch (Throwable ignored) {
                                // 兜底绝不能影响宿主
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("浮层兜底: addView hook 失败 " + t);
            }
        }
        if (n > 0) {
            GcleanLog.i("浮层兜底: 已挂到 WindowManagerGlobal.addView（" + n + " 个重载）");
            // 这条兜底对任何 app 都有效，所以「屏蔽首页弹窗」应当算可用。
            // 否则这一项会被判成不支持而隐藏。
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PURIFY_MAIN_FLOAT);
        }
        return n;
    }

    private static void afterAddView(XposedInterface.AfterChain call) {
        Object view = call.getArg(0);
        if (!(view instanceof View)) {
            return;
        }
        // LayoutParams 在不同 API 上位置不同，遍历参数找
        android.view.WindowManager.LayoutParams lp = null;
        for (Object a : call.getArgs()) {
            if (a instanceof WindowManager.LayoutParams) {
                lp = (WindowManager.LayoutParams) a;
                break;
            }
        }
        if (lp == null) {
            return;
        }
        if (!isFloating(lp.type)) {
            return;
        }
        final View root = (View) view;
        final Object wmg = call.getThisObject();
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        for (long delay : new long[]{700L, 1600L, 3200L}) {
            h.postDelayed(() -> scanAndRemove(wmg, root), delay);
        }
    }

    /** 浮动窗口类型（不含 activity 主窗口）。 */
    private static boolean isFloating(int type) {
        return type == WindowManager.LayoutParams.TYPE_APPLICATION
                || type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                || type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
                || type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }

    private static void scanAndRemove(Object wmg, View root) {
        if (wmg == null || root == null || REMOVED.contains(root)) {
            return;
        }
        try {
            if (!HookPrefs.isOn("purify.mainFloat")) {
                return;   // 开关关掉就什么都不做
            }
            String hit = findPromoText(root, 0);
            if (hit == null) {
                return;
            }
            REMOVED.add(root);
            boolean ok = false;
            try {
                Method rm = wmg.getClass().getMethod("removeViewImmediate", View.class);
                rm.setAccessible(true);
                rm.invoke(wmg, root);
                ok = true;
            } catch (Throwable ignored) {
                try {
                    Method rm2 = wmg.getClass().getMethod("removeView", View.class);
                    rm2.setAccessible(true);
                    rm2.invoke(wmg, root);
                    ok = true;
                } catch (Throwable ignored2) {
                    // 移除失败就算了
                }
            }
            if (LOGGED.add(hit)) {
                GcleanLog.i("浮层兜底: " + (ok ? "已移除" : "识别到(移除失败)")
                        + "促销浮层「" + hit + "」");
            }
        } catch (Throwable ignored) {
            // 静默
        }
    }

    /** 在 View 树里找促销文案（深度优先，深度上限 12）。 */
    private static String findPromoText(View v, int depth) {
        if (v == null || depth > 12) {
            return null;
        }
        if (v instanceof TextView) {
            try {
                CharSequence cs = ((TextView) v).getText();
                if (cs != null) {
                    String t = cs.toString().trim();
                    if (!t.isEmpty() && t.length() <= 16 && isPromo(t)) {
                        return t;
                    }
                }
            } catch (Throwable ignored) {
                // 读不到就算了
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String r = findPromoText(g.getChildAt(i), depth + 1);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    /**
     * 促销文案判据。**偏保守**：只认那几个作业里实测过的短句，
     * 宁可漏拦也不要把用户正常界面里的文字当成广告。
     */
    private static boolean isPromo(String t) {
        // 签到 / 领金币 / 红包
        if (t.contains("签到") && t.length() <= 10) {
            return true;
        }
        if (t.contains("领取") && (t.contains("金币") || t.contains("红包") || t.length() <= 8)) {
            return true;
        }
        if (t.contains("可领取") || t.contains("待领取") || t.contains("去领取")) {
            return true;
        }
        if (t.contains("金币翻倍") || t.contains("金币待")) {
            return true;
        }
        // 任务类
        if (t.contains("做任务") || t.contains("任务完成")) {
            return true;
        }
        // 激励视频
        if (t.contains("激励视频") || t.contains("观看视频得")) {
            return true;
        }
        // 会员促销（服务端下发，本地没有固定词，只认最典型的两类）
        if (t.contains("限时") && (t.contains("开通") || t.contains("优惠"))) {
            return true;
        }
        if (t.contains("仅限当前设备") || t.contains("不自动续费")) {
            return true;
        }
        return false;
    }
}  
