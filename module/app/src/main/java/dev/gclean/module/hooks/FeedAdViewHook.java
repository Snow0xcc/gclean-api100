package dev.gclean.module.hooks;

import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 首页推荐流「信息流视频广告」隐藏（移植 FanqieHook 的 {@code HongguoViewHooks}）。
 *
 * <p>这类广告**不走** {@code checkAdAvailable}（实测全程零调用），是服务端把广告当成一条
 * feed 数据下发、客户端当普通视频渲染。所以只能在 View 树的必经之路上处理。
 *
 * <h3>挂点 1：RecyclerView#dispatchChildAttached(View)</h3>
 * 每个 feed item 在 {@code addView} 之后、被 LayoutManager 测量**之前**都会经过这里，
 * 因此在同一次布局 pass 内把广告 item 置 {@code GONE + lp.height=0}：
 * 不闪帧、不留空白。**必须 {@code proceed()}**——该方法还负责 adapter 的 attach 分发，
 * 拦掉会破坏 RecyclerView 的回收簿记。
 *
 * <h3>挂点 2：广告 item 的 onMeasure 归零（兜底）</h3>
 * GONE + lp.height=0 只对「按 LayoutParams 生成 measure spec」的 LayoutManager 有效。
 * 宿主若用自定义 LayoutManager，GONE 的 view 仍会被量出全高占位（"广告没了位置还在"）。
 * 所以命中广告 item 后，动态给它运行时类的 {@code onMeasure(int,int)} 挂后置 hook，
 * 把测量结果高度改成 0。
 *
 * <h3>锚点</h3>
 * 红果 7.4.7.32 实测（apktool 解 public.xml 核验）：
 * {@code hap = 0x7f112b81}（feed RecyclerView）、{@code fzp = 0x7f112459}（广告容器）。
 * 资源名是混淆的、可能随版本漂移，所以运行时用 {@code Resources.getIdentifier} 解析并缓存，
 * 解析不到就直通（只打一次 WARN），不影响其它功能。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class FeedAdViewHook {

    private FeedAdViewHook() {
    }

    private static final String RV_CLASS = "androidx.recyclerview.widget.RecyclerView";
    /** feed RecyclerView 的混淆 id 名（7.4.7.32 = 0x7f112b81）。 */
    private static final String ID_FEED_RV = "hap";
    /** 广告 item 内容器锚点的混淆 id 名（7.4.7.32 = 0x7f112459）。 */
    private static final String ID_AD_ANCHOR = "fzp";
    /** 对应面板里的「拦截推荐流广告」。 */
    private static final String PREF = "ad.feed";

    private static volatile int[] sIds;
    private static volatile boolean sIdFailed;
    private static volatile Method sSetMeasured;

    /** 已挂过 onMeasure 归零的类 -> 命中计数。 */
    private static final Map<String, Integer> MEASURE_HOOKED = new ConcurrentHashMap<>();

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Class<?> rv = HookUtil.load(cl, RV_CLASS);
        if (rv == null) {
            GcleanLog.d("信息流广告: RecyclerView 类不存在");
            return 0;
        }
        Method m;
        try {
            m = rv.getDeclaredMethod("dispatchChildAttached", View.class);
            m.setAccessible(true);
        } catch (Throwable t) {
            GcleanLog.d("信息流广告: dispatchChildAttached 查找失败 " + t);
            return 0;
        }
        try {
            xposed.deoptimize(m);
            xposed.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            if (HookPrefs.isOn(PREF)) {
                                Object self = chain.getThisObject();
                                Object arg = chain.getArg(0);
                                if (self instanceof View && arg instanceof View) {
                                    View rvView = (View) self;
                                    View child = (View) arg;
                                    int[] ids = resolveIds(rvView);
                                    if (ids != null && rvView.getId() == ids[0]
                                            && hasSelfOrDescendantWithId(child, ids[1], 6)) {
                                        ViewGroup.LayoutParams lp = child.getLayoutParams();
                                        if (lp != null && lp.height != 0) {
                                            lp.height = 0;
                                        }
                                        if (child.getVisibility() != View.GONE) {
                                            child.setVisibility(View.GONE);
                                        }
                                        ensureMeasureZero(xposed, child.getClass());
                                        GcleanLog.i("信息流广告: 隐藏 item "
                                                + child.getClass().getName());
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            GcleanLog.d("信息流广告: 判定异常 " + t);
                        }
                        // 必须放行：attach / adapter 分发不能断
                        return chain.proceed();
                    });
            GcleanLog.i("信息流广告: dispatchChildAttached hook 已挂");
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("信息流广告: hook 失败 " + t);
            return 0;
        }
    }

    // ───────────────── onMeasure 归零兜底 ─────────────────

    private static void ensureMeasureZero(XposedInterface xposed, Class<?> cls) {
        String name = cls.getName();
        if (MEASURE_HOOKED.containsKey(name)) {
            return;
        }
        synchronized (MEASURE_HOOKED) {
            if (MEASURE_HOOKED.containsKey(name)) {
                return;
            }
            // onMeasure 常声明在父类，向上找
            Method target = null;
            Class<?> c = cls;
            while (c != null && c != View.class) {
                try {
                    target = c.getDeclaredMethod("onMeasure", int.class, int.class);
                    break;
                } catch (Throwable ignored) {
                    c = c.getSuperclass();
                }
            }
            if (target == null) {
                MEASURE_HOOKED.put(name, 0);
                GcleanLog.d("信息流广告: " + name + " 层级上没找到 onMeasure");
                return;
            }
            try {
                xposed.deoptimize(target);
                xposed.hook(target)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            try {
                                Object self = call.getThisObject();
                                if (self instanceof View && HookPrefs.isOn(PREF)) {
                                    View v = (View) self;
                                    if (v.getMeasuredHeight() != 0) {
                                        int[] ids = resolveIds(v);
                                        Object parent = v.getParent();
                                        if (ids != null && parent instanceof View
                                                && ((View) parent).getId() == ids[0]
                                                && hasSelfOrDescendantWithId(v, ids[1], 6)) {
                                            setMeasured(v, v.getMeasuredWidth(), 0);
                                            Integer old = MEASURE_HOOKED.get(name);
                                            int n = (old == null ? 0 : old) + 1;
                                            MEASURE_HOOKED.put(name, n);
                                            if (n <= 5 || n % 200 == 0) {
                                                GcleanLog.i("信息流广告: measure 归零[" + n
                                                        + "] " + name);
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                                // 归零失败不影响原测量结果
                            }
                        });
                MEASURE_HOOKED.put(name, 0);
            } catch (Throwable t) {
                MEASURE_HOOKED.put(name, 0);
                GcleanLog.d("信息流广告: onMeasure hook 失败 " + name + " " + t);
            }
        }
    }

    /** View#setMeasuredDimension 是 protected，反射调用并缓存。 */
    private static void setMeasured(View v, int w, int h) {
        try {
            Method m = sSetMeasured;
            if (m == null) {
                m = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
                m.setAccessible(true);
                sSetMeasured = m;
            }
            m.invoke(v, w, h);
        } catch (Throwable ignored) {
            // 反射失败就保持原测量结果
        }
    }

    // ───────────────── id 解析与树判断 ─────────────────

    private static int[] resolveIds(View v) {
        int[] cached = sIds;
        if (cached != null) {
            return cached;
        }
        if (sIdFailed) {
            return null;
        }
        synchronized (FeedAdViewHook.class) {
            if (sIds != null) {
                return sIds;
            }
            if (sIdFailed) {
                return null;
            }
            try {
                android.content.res.Resources res = v.getResources();
                String pkg = v.getContext().getPackageName();
                int a = res.getIdentifier(ID_FEED_RV, "id", pkg);
                int b = res.getIdentifier(ID_AD_ANCHOR, "id", pkg);
                if (a != 0 && b != 0) {
                    sIds = new int[]{a, b};
                    GcleanLog.i("信息流广告: 解析 id " + ID_FEED_RV + "=0x"
                            + Integer.toHexString(a) + " " + ID_AD_ANCHOR + "=0x"
                            + Integer.toHexString(b));
                    return sIds;
                }
                sIdFailed = true;
                GcleanLog.w("信息流广告: id 解析失败 " + ID_FEED_RV + "=" + a + " "
                        + ID_AD_ANCHOR + "=" + b + "（宿主资源改名，hook 直通）");
            } catch (Throwable t) {
                sIdFailed = true;
                GcleanLog.d("信息流广告: id 解析异常 " + t);
            }
        }
        return null;
    }

    // （诊断探针已删除：它在 dispatchChildAttached 热路径上遍历视图树，
    //  会拖慢滑动帧率；结论已拿到——7.4.7.32 的广告由位置层拦截，不进 RecyclerView。）

    /** 深度受限的「自身或后代含目标 id」，防止异常深树拖慢热路径。 */
    private static boolean hasSelfOrDescendantWithId(View v, int target, int maxDepth) {
        if (v.getId() == target) {
            return true;
        }
        if (maxDepth <= 0 || !(v instanceof ViewGroup)) {
            return false;
        }
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            if (hasSelfOrDescendantWithId(g.getChildAt(i), target, maxDepth - 1)) {
                return true;
            }
        }
        return false;
    }
}
