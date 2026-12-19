package dev.gclean.module.hooks;

import android.app.Dialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Method;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.HookRegistry;
import dev.gclean.module.compat.XposedInterface;

/**
 * 「喜欢「红果免费短剧」吗？/ 五星好评」评价弹窗拦截。
 *
 * <h3>为什么按文案识别，而不是 hook 某个类</h3>
 * <ul>
 *   <li>该弹窗是**服务端下发**的（文案随版本变），且宿主里同类 ViewModel 的混淆名每版都换
 *       （ZEN 的 {@code kn4.d#c(JJZ)Z} 在 7.4.7.32 已退化成纯数据类，实测失效）。</li>
 *   <li>它是普通 {@link Dialog}，弹窗里必然有「五星好评」按钮 —— 这个文案**只出现在这一个弹窗**，
 *       用它做判据误伤概率极低（对比 GodHook 那种「无差别拦弹窗」的做法）。</li>
 * </ul>
 *
 * <p>实现：hook {@link Dialog#show()}，{@code proceed()} 之后扫一遍内容视图找 TextView 文案，
 * 命中就 {@code dismiss()}。扫树有节点上限（{@link #MAX_NODES}），不会拖慢热路径。
 *
 * <p>红果 7.4.7.32 资源核验（apktool 解 public.xml / strings.xml）：
 * {@code erk}=五星好评、{@code er f}=我要反馈、{@code ern}=我们非常重视您的意见。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class FeedbackDialogHook {

    private FeedbackDialogHook() {
    }

    /** 判据 1：唯一性最高的文案（只有评价弹窗有）。 */
    private static final String MARK_STRONG = "五星好评";
    /** 判据 2：两个辅助文案同时出现也算（防止宿主换掉主按钮文案）。 */
    private static final String MARK_A = "我要反馈";
    private static final String MARK_B = "重视您的意见";

    /** 单次扫描的节点上限。 */
    private static final int MAX_NODES = 400;

    /** 扫描深度上限。 */
    private static final int MAX_DEPTH = 12;

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Method show;
        try {
            show = Dialog.class.getDeclaredMethod("show");
            show.setAccessible(true);
        } catch (Throwable t) {
            GcleanLog.d("评价弹窗: Dialog.show 查找失败 " + t);
            HookRegistry.skip(Constants.CAP_SYS_NO_FEEDBACK, "Dialog.show 查找失败");
            return 0;
        }
        int n = 0;
        for (Class<?> c : new Class<?>[]{Dialog.class,
                load(cl, "androidx.appcompat.app.AppCompatDialog")}) {
            if (c == null) {
                continue;
            }
            Method m;
            try {
                m = c.getDeclaredMethod("show");
            } catch (NoSuchMethodException missing) {
                // 子类未覆写 show 时继承 Dialog.show，已由 Dialog 挂点覆盖
                continue;
            }
            try {
                m.setAccessible(true);
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            try {
                                Object self = call.getThisObject();
                                if (self instanceof Dialog
                                        && HookPrefs.isOn(Constants.CAP_SYS_NO_FEEDBACK)) {
                                    Dialog d = (Dialog) self;
                                    if (looksLikeFeedback(d)) {
                                        d.dismiss();
                                        GcleanLog.i("评价弹窗: 已拦截 "
                                                + d.getClass().getName());
                                    }
                                }
                            } catch (Throwable ignored) {
                                // 判定失败就让弹窗正常显示
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("评价弹窗: " + c.getSimpleName() + "#show hook 失败 " + t);
            }
        }
        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_SYS_NO_FEEDBACK);
            GcleanLog.i("评价弹窗: Dialog.show hook 已挂 " + n + " 处（按文案识别）");
        } else {
            HookRegistry.skip(Constants.CAP_SYS_NO_FEEDBACK, "Dialog.show 未匹配");
        }
        return n;
    }

    private static Class<?> load(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 扫弹窗内容视图，判断是不是评价弹窗。 */
    private static boolean looksLikeFeedback(Dialog d) {
        View root;
        try {
            if (d.getWindow() == null) {
                return false;
            }
            root = d.getWindow().getDecorView();
        } catch (Throwable t) {
            return false;
        }
        int[] budget = {MAX_NODES};
        return scan(root, 0, budget, new boolean[1], new boolean[2]);
    }

    /**
     * @param budget arr[0] = 剩余可扫节点数
     * @param strong arr[0] = 是否已见「五星好评」
     * @param weak   arr[0] = 是否已见「我要反馈」，arr[1] = 是否已见「重视您的意见」
     */
    private static boolean scan(View v, int depth, int[] budget, boolean[] strong, boolean[] weak) {
        if (budget[0] <= 0 || depth > MAX_DEPTH) {
            return false;
        }
        budget[0]--;
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            String t = cs == null ? "" : cs.toString();
            if (t.contains(MARK_STRONG)) {
                strong[0] = true;
                return true;          // 命中强判据，直接结束
            }
            if (t.contains(MARK_A)) {
                weak[0] = true;
            } else if (t.contains(MARK_B)) {
                weak[1] = true;
            }
            if (weak[0] && weak[1]) {
                return true;          // 两个辅助文案同时出现
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (scan(g.getChildAt(i), depth + 1, budget, strong, weak)) {
                    return true;
                }
            }
        }
        return false;
    }
}
