package dev.gclean.module.hooks;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.HookRegistry;
import dev.gclean.module.compat.XposedInterface;

/**
 * 系统行为类 hook（本地层，默认只对红果短剧安装）。
 *
 * <ul>
 *   <li>禁用下拉刷新：SwipeRefreshLayout / SmartRefreshLayout / SuperSwipeRefreshLayout</li>
 *   <li>禁止更新提示：com.ss.android.update.UpdateCheckerService / UpdateService</li>
 * </ul>
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class SystemHooks {

    private SystemHooks() {
    }

    /** 禁用下拉刷新（本地触摸/刷新调用层拦截，不改服务端）。 */
    public static int installNoRefresh(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        n += hookSwipe(xposed, cl, "androidx.swiperefreshlayout.widget.SwipeRefreshLayout");
        n += hookSwipe(xposed, cl, "com.scwang.smartrefresh.layout.SmartRefreshLayout");
        n += hookSwipe(xposed, cl, "com.dragon.read.widget.refresh.SuperSwipeRefreshLayout");
        // 短剧首页真正用的下拉检测层（自研，非标准刷新控件）
        n += hookPullDetect(xposed, cl,
                "com.dragon.read.component.shortvideo.impl.feedtab.PullToRefreshDetectLayout");
        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_SYS_NO_REFRESH);
        } else {
            HookRegistry.skip(Constants.CAP_SYS_NO_REFRESH, "未找到下拉刷新控件类");
        }
        return n;
    }

    private static int hookSwipe(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        Method onIntercept = HookUtil.methodOf(cls, "onInterceptTouchEvent", "android.view.MotionEvent");
        if (onIntercept != null) {
            try {
                xposed.deoptimize(onIntercept);
                xposed.hook(onIntercept)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_REFRESH)) {
                                GcleanLog.i("系统: 拦截下拉刷新 " + cls.getSimpleName());
                                return false;
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + className + " onInterceptTouchEvent hook 失败 " + t);
            }
        }
        // 真实写入口：setEnableRefresh(false)（短剧首页初始化时会调用，实测触摸拦截不触达）
        Method setEnable = HookUtil.methodOf(cls, "setEnableRefresh", "boolean");
        if (setEnable != null) {
            try {
                xposed.deoptimize(setEnable);
                xposed.hook(setEnable)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_REFRESH)) {
                                GcleanLog.i("系统: 关闭刷新使能 " + cls.getSimpleName()
                                        + "(" + chain.getArg(0) + "→false)");
                                return chain.proceed(new Object[]{false});
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + className + " setEnableRefresh hook 失败 " + t);
            }
        }

        // 兜底：刷新状态强制关（避免宿主主动触发刷新动画）
        Method setRefreshing = HookUtil.methodOf(cls, "setRefreshing", "boolean");
        if (setRefreshing != null) {
            try {
                xposed.deoptimize(setRefreshing);
                xposed.hook(setRefreshing)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_REFRESH)) {
                                return chain.proceed(new Object[]{false});
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + className + " setRefreshing hook 失败 " + t);
            }
        }
        return n;
    }

    /** 短剧首页下拉检测层：拦掉触摸拦截与消费，等同禁用下拉刷新。 */
    private static int hookPullDetect(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (String mn : new String[]{"onInterceptTouchEvent", "onTouchEvent"}) {
            Method m = HookUtil.methodOf(cls, mn, "android.view.MotionEvent");
            if (m == null) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_REFRESH)) {
                                GcleanLog.i("系统: 拦截下拉检测 " + mn);
                                return false;
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + className + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }

    /** 禁止更新检测与更新弹窗（本地判断层，不发请求/不改服务端）。 */
    public static int installNoUpdate(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        n += hookReturn(xposed, cl, "com.ss.android.update.UpdateCheckerService", "isCanUpdate", false);
        n += hookReturn(xposed, cl, "com.ss.android.update.SSUpdateChecker", "isCanUpdate", false);
        n += hookReturn(xposed, cl, "com.ss.android.update.UpdateService",
                "isShowingUpdateCheckDialog", false);
        n += hookNoOp(xposed, cl, "com.ss.android.update.UpdateCheckerService", "showUpdateAvailDialog");
        n += hookNoOp(xposed, cl, "com.ss.android.update.SSUpdateChecker", "showUpdateAvailDialog");
        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_SYS_NO_UPDATE);
        } else {
            HookRegistry.skip(Constants.CAP_SYS_NO_UPDATE, "未找到更新检查类");
        }
        return n;
    }

    private static int hookReturn(XposedInterface xposed, ClassLoader cl, String cn,
                                  String mn, boolean value) {
        Class<?> cls = HookUtil.load(cl, cn);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(mn)) {
                continue;
            }
            // 接口/抽象方法无法 hook，实现类上另有具体方法会被单独 hook
            if (Modifier.isAbstract(m.getModifiers())) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_UPDATE)) {
                                GcleanLog.i("系统: 拦截更新检查 " + mn);
                                return value;
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + cn + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }

    private static int hookNoOp(XposedInterface xposed, ClassLoader cl, String cn, String mn) {
        Class<?> cls = HookUtil.load(cl, cn);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(mn)) {
                continue;
            }
            if (Modifier.isAbstract(m.getModifiers())) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (HookPrefs.isOn(Constants.CAP_SYS_NO_UPDATE)) {
                                GcleanLog.i("系统: 拦截更新弹窗 " + mn);
                                return null;
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("系统: " + cn + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }
}
