package dev.gclean.module.hooks;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Method;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 底部主导航精简。
 *
 * <p>注入点：{@code com.dragon.read.widget.BottomTabBarLayout#r3(ex7.g)} ——
 * 底栏每加一颗 tab 都会走这里（内部 {@code getTabButtonList().add()} + {@code addView()}），
 * 整个方法不执行就等于这颗 tab 从来没出现过。
 *
 * <p>判断依据用 tab 上的文本（首页/剧场/商城/福利/我的），比枚举名直观，
 * 用户看到什么就关什么；取不到文本就放行，不会误伤。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class BottomTabHook {

    private static final String CLS_BAR = "com.dragon.read.widget.BottomTabBarLayout";

    private BottomTabHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Class<?> bar = load(cl, CLS_BAR);
        if (bar == null) {
            GcleanLog.d("底部导航: 找不到 BottomTabBarLayout");
            return 0;
        }

        Method target = null;
        // 优先按当前版本的混淆名，其次按「单参数 + 参数是带 getView() 的接口」兜底
        try {
            for (Method m : bar.getDeclaredMethods()) {
                if ("r3".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    target = m;
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 继续走兜底
        }
        if (target == null) {
            for (Method m : bar.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 1 || !p[0].isInterface() || p[0] == View.class) {
                    continue;
                }
                boolean hasGetView = false;
                for (Method im : p[0].getMethods()) {
                    if ("getView".equals(im.getName()) && im.getParameterTypes().length == 0) {
                        hasGetView = true;
                        break;
                    }
                }
                if (hasGetView) {
                    target = m;
                    break;
                }
            }
        }
        if (target == null) {
            GcleanLog.d("底部导航: 找不到添加 tab 的方法");
            return 0;
        }

        final Method add = target;
        // 防内联：底栏构建期间会被反复调用，内联副本绕过 hook 就会漏掉某个 tab
        try {
            xposed.deoptimize(add);
        } catch (Throwable ignored) {
            // 取不到就退化成普通 hook
        }
        try {
            xposed.hook(add)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object arg = chain.getArg(0);
                        String label = labelOf(arg);
                        HookPrefs.recordTab(label);   // 记录真实 tab 文案，供面板动态生成
                        if (label != null && isHiddenTab(label)) {
                            dev.gclean.module.HookRegistry.hit(dev.gclean.module.Constants.CAP_TABS);
                            GcleanLog.i("底部导航: 去除 " + label + "（前端不创建）");
                            return null;
                        }
                        if (label != null) {
                            GcleanLog.d("底部导航: 保留 " + label);
                        }
                        return chain.proceed();
                    });
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_TABS);
            GcleanLog.i("底部导航 hook 已安装: " + add.getName());
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("底部导航 hook 安装失败: " + t);
            return 0;
        }
    }

    /** 长按哪个 tab 唤出设置页。 */
    private static final String ENTRY_TAB = "首页";

    /** 是否命中要去除的 tab；按 trim + 忽略大小写匹配，兼容面板写入的配置。 */
    private static boolean isHiddenTab(String label) {
        if (label == null) {
            return false;
        }
        HookPrefs.refreshIfStale();
        String target = label.trim();
        for (String h : HookPrefs.hiddenTabs) {
            if (h != null && h.trim().equalsIgnoreCase(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 给 tab 的 View 挂长按监听，打开模块设置页。
     *
     * <p>注入代码跑在宿主进程里，拿到的 Context 是宿主 Activity，属于「前台进程」，
     * 不受 Android 10+ 后台启动 Activity 的限制。
     */
    private static String labelOf(Object button) {
        if (button == null) {
            return null;
        }
        try {
            Method getView = button.getClass().getMethod("getView");
            getView.setAccessible(true);
            Object view = getView.invoke(button);
            if (view instanceof View) {
                return findText((View) view, 0);
            }
        } catch (Throwable ignored) {
            // 拿不到就放行
        }
        return null;
    }

    /**
     * 取 tab 按钮上最能代表它的文字。
     *
     * <p>不能简单取第一个 TextView——按钮里可能有角标（「签到」红点），深度优先会先撞上它。
     * 改为收集所有文本取**最长**的：tab 名（首页/剧场…）几乎总比角标长。
     */
    private static String findText(View view, int depth) {
        if (view == null || depth > 8) {
            return null;
        }
        String best = null;
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null) {
                String s = t.toString().trim();
                if (!s.isEmpty()) {
                    best = s;
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                String t = findText(group.getChildAt(i), depth + 1);
                if (t != null && (best == null || t.length() > best.length())) {
                    best = t;
                }
            }
        }
        return best;
    }

    private static Class<?> load(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }
}
