package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.compat.XposedInterface;

/**
 * hook 小工具：按「类名 + 方法名 + 参数类型名」定位，找不到就安静跳过。
 *
 * <p>为什么不直接引用宿主的类：那些类只在宿主 ClassLoader 里，编译期不可见；
 * 参数类型一律按**字符串比**（{@code Class#getName()}），避免加载失败。
 *
 * <p>所有 hook 一律 `deoptimize`：ART 会把被高频调用的短方法内联进调用方，
 * 内联出去的副本不经过 hook —— 表现就是「大部分时候生效、偶尔漏一条，日志里还没记录」。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
final class HookUtil {

    private HookUtil() {
    }

    static Class<?> load(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按「方法名 + 参数类型名」找方法。 */
    static Method methodOf(Class<?> clazz, String name, String... paramNames) {
        if (clazz == null) {
            return null;
        }
        for (Method m : clazz.getDeclaredMethods()) {
            if (!m.getName().equals(name)) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length != paramNames.length) {
                continue;
            }
            boolean match = true;
            for (int i = 0; i < p.length; i++) {
                if (!p[i].getName().equals(paramNames[i])) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return m;
            }
        }
        return null;
    }

    /** 让方法固定返回 false。 */
    static int hookReturnFalse(XposedInterface xposed, Method method, String id) {
        if (method == null) {
            return 0;
        }
        if (method.getReturnType() != boolean.class && method.getReturnType() != Boolean.class) {
            GcleanLog.d("跳过（返回类型不是 boolean）: " + id);
            return 0;
        }
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
            // 取不到就退化成普通 hook，不影响正确性
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        probeOnce(id);
                        dev.gclean.module.HookRegistry.hitById(id);
                        return Boolean.FALSE;
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("hook 失败(跳过): " + id + " " + t);
            return 0;
        }
    }

    /** 让方法什么都不做（不调用 proceed）。 */
    static int hookNoOp(XposedInterface xposed, Method method, String id) {
        if (method == null) {
            return 0;
        }
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
            // 同上
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        probeOnce(id);
                        dev.gclean.module.HookRegistry.hitById(id);
                        return null;
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("hook 失败(跳过): " + id + " " + t);
            return 0;
        }
    }

    /** 运行期探针：每个 id 只打一次「首次拦截」（观测缺口 U2/U3/U10）。 */
    private static final java.util.Set<String> PROBED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void probeOnce(String id) {
        if (PROBED.add(id)) {
            GcleanLog.i("运行期探针: " + id + " 首次拦截");
        }
    }

    /**
     * 运行时读开关版 hookReturnFalse：每次调用都判 {@code prefsKey}，
     * 关掉开关立即放行（修 F15：install 期判断会被冷启竞态架空）。
     */
    static int hookReturnFalseIf(XposedInterface xposed, Method method, String id, String prefsKey) {
        if (method == null) {
            return 0;
        }
        if (method.getReturnType() != boolean.class && method.getReturnType() != Boolean.class) {
            GcleanLog.d("跳过（返回类型不是 boolean）: " + id);
            return 0;
        }
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        // F2：配置未就绪（Application 未挂）前放行，避免窗口内默认全开把
                        // 用户关掉的开关架空；就绪后才按用户配置拦截。
                        if (!dev.gclean.module.HookPrefs.isConfigReady()
                                || !dev.gclean.module.HookPrefs.isOn(prefsKey)) {
                            return chain.proceed();
                        }
                        probeOnce(id);
                        dev.gclean.module.HookRegistry.hitById(id);
                        return Boolean.FALSE;
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("hook 失败(跳过): " + id + " " + t);
            return 0;
        }
    }

    /** 运行时读开关版 hookNoOp。 */
    static int hookNoOpIf(XposedInterface xposed, Method method, String id, String prefsKey) {
        if (method == null) {
            return 0;
        }
        try {
            xposed.deoptimize(method);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!dev.gclean.module.HookPrefs.isConfigReady()
                                || !dev.gclean.module.HookPrefs.isOn(prefsKey)) {
                            return chain.proceed();
                        }
                        probeOnce(id);
                        dev.gclean.module.HookRegistry.hitById(id);
                        return null;
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("hook 失败(跳过): " + id + " " + t);
            return 0;
        }
    }

    /** 批量的 {@link #hookReturnFalse}。 */
    /**
     * 让方法返回 false，但**每次都读开关**——面板关掉后立即放行。
     *
     * <p>不要用「安装时判断一次开关」的写法：那样 hook 装上就永久拦截，
     * 用户关掉开关也没用（if 判断发生在安装期，之后永远走拦截分支）。
     */
    static int hookFalseIf(XposedInterface xposed, ClassLoader cl, String className,
                           String methodName, String id, String prefsKey) {
        Method m = methodOf(load(cl, className), methodName);
        if (m == null) {
            return 0;
        }
        if (m.getReturnType() != boolean.class && m.getReturnType() != Boolean.class) {
            GcleanLog.d("跳过（返回类型不是 boolean）: " + id);
            return 0;
        }
        try {
            xposed.deoptimize(m);
        } catch (Throwable ignored) {
            // 退化
        }
        try {
            xposed.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (dev.gclean.module.HookPrefs.isConfigReady()
                                && dev.gclean.module.HookPrefs.isOn(prefsKey)) {
                            probeOnce(id);
                            dev.gclean.module.HookRegistry.hitById(id);
                            return Boolean.FALSE;
                        }
                        return chain.proceed();
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("hook 失败(跳过): " + id + " " + t);
            return 0;
        }
    }
}
