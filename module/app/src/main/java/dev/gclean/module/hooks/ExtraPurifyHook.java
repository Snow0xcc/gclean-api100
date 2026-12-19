package dev.gclean.module.hooks;

import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 补充界面净化：信息流红包卡片、金币宝盒附着。参考 hongguo（GPL-3.0），挂点一致。
 *
 * <p>红包卡片 {@code VideoRedPacketHolder}：类名不混淆但 bind 时机难抓，hook 该类的
 * 全部实例方法，proceed 后反射读 {@code itemView} 设 GONE、尺寸归零——不管宿主
 * 从哪条路 bind 它都拦得住。设 GONE 幂等，重复执行无害。
 *
 * <p>金币宝盒 {@code BsGoldBoxServiceImpl.tryAttach}：挂到容器上才有 UI，短路入口。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class ExtraPurifyHook {

    private static final String CLS_RED_PACKET =
            "com.dragon.read.component.biz.impl.bookmall.holder.video.VideoRedPacketHolder";
    private static final String CLS_GOLD_BOX =
            "com.dragon.read.component.biz.impl.BsGoldBoxServiceImpl";

    private static final java.util.Set<String> LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ExtraPurifyHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        n += hookRedPacket(xposed, cl);
        n += hookGoldBoxAttach(xposed, cl);
        n += hookMineCells(xposed, cl);
        n += hookMainRecommendFloat(xposed, cl);
        if (n > 0) {
            GcleanLog.i("补充净化: 红包卡片/金币宝盒/我的页/首页浮窗 共 " + n + " 条");
        }
        return n;
    }

    /**
     * 首页推荐悬浮窗/插屏的**源头**拦截（mytomato v1.9.24 实测）。
     *
     * <p>宿主在 {@code pages.main.p1}（MainDataHelper）里用 {@code f(Activity, MessageType)}
     * 分派 TOAST_GOLD / TOAST_CASH / TOAST_OPERATION / BOOK_SNAPSHOT——运营浮窗的文案和
     * 落地页全部由服务端下发，本地没有固定关键词。所以只能在这个入口按消息类型短路，
     * 连 View 都不让它创建（比事后移除干净，用户看不到闪烁）。
     *
     * <p>找不到这个类就跳过，由 {@code FloatWindowPurifyHook} 兜底。
     */
    private static int hookMainRecommendFloat(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, "com.dragon.read.pages.main.p1");
        if (cls == null) {
            GcleanLog.d("补充净化: 无 pages.main.p1（跳过）");
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"f".equals(m.getName()) || m.getParameterCount() < 2) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            // 第二个参数是枚举（MessageType）
            if (!p[1].isEnum()) {
                continue;
            }
            final String enumName = p[1].getName();
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("purify.mainFloat")) {
                                return chain.proceed();
                            }
                            Object arg = chain.getArg(1);
                            if (arg instanceof Enum) {
                                String name = ((Enum<?>) arg).name();
                                if (name.startsWith("TOAST_") || "BOOK_SNAPSHOT".equals(name)) {
                                    dev.gclean.module.HookRegistry.hit(
                                            dev.gclean.module.Constants.CAP_PURIFY_MAIN_FLOAT);
                                    if (LOGGED.add("toast:" + name)) {
                                        GcleanLog.i("补充净化: 拦截首页推荐浮窗 " + name
                                                + "（" + enumName + "）");
                                    }
                                    return null;   // 不创建浮窗
                                }
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("补充净化: mainFloat hook 失败 " + t);
            }
        }
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PURIFY_MAIN_FLOAT);
        } else {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PURIFY_MAIN_FLOAT,
                    "pages.main.p1 不存在（该宿主无此途径）");
        }
        return n;
    }

    /**
     * 精简「我的」页推广入口（readguo GPL-3.0 同款挂点）。
     *
     * <p>实现是接口 {@code IBsMineTabCellService} 的匿名类，挂在接口静态字段 {@code IMPL}
     * 上——匿名类名跨版本不稳，顺着字段拿实例再按方法名找，只要宿主不改 SPI 结构就有效。
     * {@code isCellTypeShowable(int)} 答 false 那一格根本不建；{@code hideMiniGame()}
     * 答 true 隐藏小游戏卡。
     */
    private static int hookMineCells(XposedInterface xposed, ClassLoader cl) {
        Class<?> iface = HookUtil.load(cl,
                "com.dragon.read.component.biz.impl.mine.card.IBsMineTabCellService");
        if (iface == null) {
            GcleanLog.d("补充净化: 无 IBsMineTabCellService，跳过");
            return 0;
        }
        Object impl;
        try {
            java.lang.reflect.Field f = iface.getDeclaredField("IMPL");
            f.setAccessible(true);
            impl = f.get(null);
        } catch (Throwable t) {
            GcleanLog.d("补充净化: cell IMPL 取不到 " + t);
            return 0;
        }
        if (impl == null) {
            return 0;
        }
        int n = 0;
        try {
            Method show = impl.getClass().getMethod("isCellTypeShowable", int.class);
            try {
                xposed.deoptimize(show);
            } catch (Throwable ignored) {
                // 退化
            }
            xposed.hook(show)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!HookPrefs.isOn("purify.mine")) {
                            return chain.proceed();
                        }
                        dev.gclean.module.HookRegistry.hit(
                                dev.gclean.module.Constants.CAP_PURIFY_MINE);
                        return Boolean.FALSE;
                    });
            n++;
            GcleanLog.i("补充净化: 我的页推广格 → 隐藏");
        } catch (Throwable t) {
            GcleanLog.d("补充净化: cell hook 失败 " + t);
        }
        try {
            Method mini = impl.getClass().getMethod("hideMiniGame");
            try {
                xposed.deoptimize(mini);
            } catch (Throwable ignored) {
            }
            xposed.hook(mini)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!HookPrefs.isOn("purify.mine")) {
                            return chain.proceed();
                        }
                        dev.gclean.module.HookRegistry.hit(
                                dev.gclean.module.Constants.CAP_PURIFY_MINE);
                        return Boolean.TRUE;
                    });
            n++;
            GcleanLog.i("补充净化: 小游戏卡 → 隐藏");
        } catch (Throwable t) {
            GcleanLog.d("补充净化: minigame hook 失败 " + t);
        }
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PURIFY_MINE);
        } else {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PURIFY_MINE,
                    "mine cells 方法未匹配");
        }
        return n;
    }

    private static int hookRedPacket(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_RED_PACKET);
        if (cls == null) {
            GcleanLog.d("补充净化: 无 VideoRedPacketHolder，跳过");
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
                // 退化
            }
            try {
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            if (HookPrefs.isOn("purify.pendant")) {
                                dev.gclean.module.HookRegistry.hit(
                                        dev.gclean.module.Constants.CAP_PURIFY_PENDANT);
                                hideItemView(call.getThisObject());
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("补充净化: redpacket " + m.getName() + " 失败 " + t);
            }
        }
        return n;
    }

    private static void hideItemView(Object holder) {
        try {
            Field f = findField(holder.getClass(), "itemView");
            Object v = f.get(holder);
            if (v instanceof View) {
                ((View) v).setVisibility(View.GONE);
                ((View) v).setLayoutParams(new ViewGroup.LayoutParams(0, 0));
                if (LOGGED.add("redpacket")) {
                    GcleanLog.i("补充净化: 已隐藏红包卡片");
                }
            }
        } catch (Throwable ignored) {
            // 静默
        }
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                // 继续往父类找
            }
        }
        return null;
    }

    private static int hookGoldBoxAttach(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_GOLD_BOX);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"tryAttach".equals(m.getName())) {
                continue;
            }
            n += HookUtil.hookNoOp(xposed, m, "extrapurify.goldbox.tryAttach");
            GcleanLog.i("补充净化: 已短路金币宝盒 tryAttach");
        }
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PURIFY_PENDANT);
        }
        return n;
    }
}
