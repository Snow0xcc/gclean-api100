package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.HookRegistry;
import dev.gclean.module.compat.XposedInterface;

/**
 * 从 ZEN（Hgzen 1.1.44）移植的功能实现。
 *
 * <p>来源：反编译产物 {@code tmp_zen/.../hooks/}，逐类对照后移植；
 * 每条都保留原实现的锚点与判定语义，只把日志/开关接进我们的体系。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class ZenPortHooks {

    private ZenPortHooks() {
    }

    // ───────────────── 评论声明框（ZEN: DeclareHotCommentHook） ─────────────────

    private static final String CLS_COMMENT_DECLARE =
            "com.dragon.read.component.shortvideo.impl.infobottom.ShortSeriesInfoBottomView";

    /**
     * 评论区「声明/热评」框隐藏：ZEN 在 1 参 void 方法（名 a / g6Gg9GQ9）里
     * 直接把宿主 View setVisibility(8) 并返回 null（不执行原逻辑）。
     */
    public static int installCommentDeclare(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_COMMENT_DECLARE);
        if (cls == null) {
            HookRegistry.skip(Constants.CAP_PURIFY_COMMENT_DECLARE, "声明框类不存在");
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            String name = m.getName();
            // ZEN 原锚点 a / g6Gg9GQ9；7.4.7.32 反编译探针实测该方法被重新混淆为 b(1)->void
            if (!("a".equals(name) || "b".equals(name) || "g6Gg9GQ9".equals(name))) {
                continue;
            }
            if (m.getParameterCount() != 1 || m.getReturnType() != void.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn(Constants.CAP_PURIFY_COMMENT_DECLARE)) {
                                return chain.proceed();
                            }
                            Object self = chain.getThisObject();
                            if (self instanceof android.view.View) {
                                ((android.view.View) self).setVisibility(android.view.View.GONE);
                                GcleanLog.i("净化: 隐藏评论声明框 " + name);
                            }
                            return null;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("净化: 评论声明框 hook 失败 " + t);
            }
        }
        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_PURIFY_COMMENT_DECLARE);
        } else {
            HookRegistry.skip(Constants.CAP_PURIFY_COMMENT_DECLARE, "声明 setter 未匹配");
            // 诊断：把该类方法表写进日志，便于按版本适配真实 setter
            StringBuilder sb = new StringBuilder();
            for (Method m2 : cls.getDeclaredMethods()) {
                sb.append(m2.getName()).append('(').append(m2.getParameterCount())
                        .append(")->").append(m2.getReturnType().getSimpleName()).append(' ');
            }
            GcleanLog.i("净化·探针: " + CLS_COMMENT_DECLARE + " = " + sb);
        }
        return n;
    }

    // ───────────────── VIP 徽标（ZEN: PhoenixProfileBadgeHook） ─────────────────

    /** 我的页 VIP 徽标：短剧真实锚点是 SeriesProfileHeaderTagLayout#getHasVipTag()Z。 */
    private static final String CLS_MINE = "com.dragon.read.widget.profile.SeriesProfileHeaderTagLayout";

    public static int installVipBadge(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_MINE);
        if (cls == null) {
            HookRegistry.skip(Constants.CAP_MEMBER_BADGE, "我的页 Fragment 不存在");
            return 0;
        }
        int n = 0;
        Method getHasVipTag = HookUtil.methodOf(cls, "getHasVipTag");
        if (getHasVipTag == null) {
            HookRegistry.skip(Constants.CAP_MEMBER_BADGE, "getHasVipTag 不存在");
            return 0;
        }
        try {
            xposed.deoptimize(getHasVipTag);
            xposed.hook(getHasVipTag)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!HookPrefs.isOn(Constants.CAP_MEMBER_BADGE)) {
                            return chain.proceed();
                        }
                        GcleanLog.i("会员: my页 VIP 徽标 → true");
                        return true;
                    });
            n++;
            HookRegistry.mounted(Constants.CAP_MEMBER_BADGE);
        } catch (Throwable t) {
            GcleanLog.d("会员: VIP 徽标 hook 失败 " + t);
            HookRegistry.skip(Constants.CAP_MEMBER_BADGE, "hook 失败");
        }
        return n;
    }
}
