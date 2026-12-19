package dev.gclean.module.hooks;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.HookRegistry;
import dev.gclean.module.compat.XposedInterface;

/**
 * 反环境检测（移植 FanqieHook 的 {@code AntiDetectHooks}，Java 层）。
 *
 * <p>宿主会通过 Java 路径查「设备上有没有装 Xposed / Magisk / Frida」：
 * <ul>
 *   <li>{@code PackageManager.getInstalledPackages/getInstalledApplications} 包枚举</li>
 *   <li>{@code Runtime.exec("su -c ..." / "ps -A | grep magisk" / getprop)} 命令行探测</li>
 * </ul>
 *
 * <p>本类只做「降低 Java 层可见性 + 把探测动作记下来」：包枚举里摘掉敏感包；
 * exec 命中探测特征时记日志（默认<b>不拦</b>，避免误伤宿主的合法 shell 调用）。
 *
 * <p><b>能力边界</b>：native 层（{@code /proc/self/maps} 扫描、ptrace 自检、seccomp）
 * 不在 LSPosed 的 ArtMethod hook 作用域内，这里明确不做——硬拦只会带来无谓风险。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class AntiDetectHooks {

    private AntiDetectHooks() {
    }

    /** 命中这些词就认为该包/命令是在做环境探测。 */
    private static final String[] SENSITIVE = {
            "lsposed", "xposed", "edxposed", "magisk", "kernelsu", "apatch",
            "frida", "riru", "zygisk", "shamiko", "susfs", "lspatch",
            "supersu", "busybox",
            "io.github.harrysuta.gclean", "io.github.harrysuta",
    };

    /** exec 命令词（须同时命中 {@link #EXEC_HINTS} 才算探测，避免把正常属性读取误判）。 */
    private static final String[] EXEC_TOKENS = {
            "su", "ps", "magisk", "frida", "xposed", "top", "cat ", "mount", "pm list", "which",
            "getprop",
    };

    private static final String[] EXEC_HINTS = {
            "magisk", "frida", "xposed", "lsposed", "riru", "zygisk", "supersu", "busybox",
            "ro.debuggable", "ro.secure", "service.adb.root", "init.svc.su",
            "/data/adb", "/data/local/tmp", "maps", "cmdline", "tracerpid",
    };

    /** 同一命令限流：前 3 次 + 每 50 次记一条，避免刷屏。 */
    private static final ConcurrentHashMap<String, Integer> EXEC_HITS = new ConcurrentHashMap<>();

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        n += filterPackageList(xposed, cl, "android.app.ApplicationPackageManager");
        n += filterPackageList(xposed, cl, "android.app.ContextImpl");
        n += filterPackageQueries(xposed, cl, "android.app.ApplicationPackageManager");
        n += observeExec(xposed);
        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_SYS_NO_DETECT);
            GcleanLog.i("反检测: 包枚举/直查过滤 + exec 观测 共 " + n + " 处");
        } else {
            HookRegistry.skip(Constants.CAP_SYS_NO_DETECT, "包管理器 / exec 未匹配");
        }
        return n;
    }

    // ───────────────── 包枚举过滤 ─────────────────

    private static int filterPackageList(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> owner = HookUtil.load(cl, className);
        if (owner == null) {
            return 0;
        }
        int n = 0;
        for (Method m : owner.getDeclaredMethods()) {
            String name = m.getName();
            if (!"getInstalledPackages".equals(name) && !"getInstalledApplications".equals(name)
                    && !"queryIntentActivities".equals(name)
                    && !"queryIntentServices".equals(name)
                    && !"queryIntentReceivers".equals(name)
                    && !"getPackagesHoldingPermissions".equals(name)
                    && !"getPreferredPackages".equals(name)) {
                continue;
            }
            if (!List.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            final String mid = "detect.pkg." + owner.getSimpleName() + "." + name + "/" + m.getParameterCount();
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (!HookPrefs.isOn(Constants.CAP_SYS_NO_DETECT)
                                    || call.getThrowable() != null) {
                                return;
                            }
                            Object raw = call.getResult();
                            if (!(raw instanceof List)) {
                                return;
                            }
                            List<?> list = (List<?>) raw;
                            List<Object> kept = new ArrayList<>(list.size());
                            int hidden = 0;
                            for (Object item : list) {
                                String pkg = itemName(item);
                                if (pkg != null && isSensitive(pkg)) {
                                    hidden++;
                                    continue;
                                }
                                kept.add(item);
                            }
                            if (hidden > 0) {
                                GcleanLog.i("反检测: 从包查询隐藏 " + hidden + " 个敏感包");
                                call.setResult(kept);
                            }
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("反检测: " + className + "#" + name + " hook 失败 " + t);
            }
        }
        return n;
    }

    /** PackageInfo / ApplicationInfo / ResolveInfo / String，都取包名。 */
    private static String itemName(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof String) {
            return (String) item;
        }
        try {
            Object v = item.getClass().getField("packageName").get(item);
            if (v instanceof String) {
                return (String) v;
            }
        } catch (Throwable ignored) {
            // ResolveInfo 等没有直接 packageName，继续取下层字段
        }
        for (String field : new String[]{"activityInfo", "serviceInfo", "providerInfo",
                "applicationInfo", "instrumentationInfo"}) {
            try {
                Object nested = item.getClass().getField(field).get(item);
                String pkg = itemName(nested);
                if (pkg != null) {
                    return pkg;
                }
            } catch (Throwable ignored) {
                // 继续尝试下一个字段
            }
        }
        return null;
    }

    private static final ConcurrentHashMap<String, Integer> QUERY_HITS = new ConcurrentHashMap<>();

    /**
     * 拦截对模块/框架包名的直接查询（getPackageInfo/getApplicationInfo），
     * 伪造为包不存在，避免宿主绕过包列表枚举直接探测模块安装状态。
     */
    private static int filterPackageQueries(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> owner = HookUtil.load(cl, className);
        if (owner == null) {
            return 0;
        }
        int n = 0;
        for (Method m : owner.getDeclaredMethods()) {
            String name = m.getName();
            if (!"getPackageInfo".equals(name) && !"getApplicationInfo".equals(name)) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length < 1 || ps[0] != String.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn(Constants.CAP_SYS_NO_DETECT)) {
                                return chain.proceed();
                            }
                            Object arg = chain.getArg(0);
                            if (arg instanceof String && isSensitive((String) arg)) {
                                String pkg = (String) arg;
                                int cnt = QUERY_HITS.merge(pkg, 1, Integer::sum);
                                if (cnt <= 3) {
                                    GcleanLog.i("反检测: 拦截敏感包直查 " + pkg);
                                }
                                chain.throwAndSkip(
                                        new android.content.pm.PackageManager.NameNotFoundException(pkg));
                                return null;
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("反检测: " + className + "#" + name + " hook 失败 " + t);
            }
        }
        return n;
    }

    private static boolean isSensitive(String name) {
        String n = name.toLowerCase();
        for (String s : SENSITIVE) {
            if (n.contains(s)) {
                return true;
            }
        }
        return false;
    }

    // ───────────────── Runtime.exec 观测 ─────────────────

    private static int observeExec(XposedInterface xposed) {
        int n = 0;
        for (Method m : Runtime.class.getDeclaredMethods()) {
            if (!"exec".equals(m.getName()) || m.getReturnType() != Process.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn(Constants.CAP_SYS_NO_DETECT)) {
                                return chain.proceed();
                            }
                            String cmd = describeCommand(chain.getArg(0));
                            if (cmd != null && looksLikeDetection(cmd)) {
                                int cnt = EXEC_HITS.merge(cut(cmd, 60), 1, Integer::sum);
                                if (cnt <= 3 || cnt % 50 == 0) {
                                    GcleanLog.w("反检测: exec(" + cut(cmd, 120) + ") caller="
                                            + callerFrames() + " n=" + cnt);
                                }
                            }
                            return chain.proceed();
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("反检测: Runtime#exec/" + m.getParameterCount() + " hook 失败 " + t);
            }
        }
        return n;
    }

    /** exec 的三种重载首参：String、String[]、String[]+env。 */
    private static String describeCommand(Object first) {
        if (first == null) {
            return null;
        }
        if (first instanceof String) {
            return (String) first;
        }
        if (first instanceof Object[]) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (Object[]) first) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(o);
            }
            return sb.toString();
        }
        return null;
    }

    private static boolean looksLikeDetection(String cmd) {
        String c = cmd.toLowerCase();
        if (c.contains("/proc/")
                && (c.contains("maps") || c.contains("cmdline") || c.contains("status")
                || c.contains("mounts") || c.contains("tracerpid"))) {
            return true;
        }
        if (c.contains("tracerpid")) {
            return true;
        }
        boolean token = false;
        for (String t : EXEC_TOKENS) {
            if (c.contains(t)) {
                token = true;
                break;
            }
        }
        if (!token) {
            return false;
        }
        for (String h : EXEC_HINTS) {
            if (c.contains(h)) {
                return true;
            }
        }
        return false;
    }

    /** 命中时的调用栈前 6 帧（过滤掉模块自身与框架帧）。 */
    private static String callerFrames() {
        StackTraceElement[] st = new Throwable().getStackTrace();
        StringBuilder sb = new StringBuilder();
        int taken = 0;
        for (StackTraceElement e : st) {
            if (taken >= 6) {
                break;
            }
            String cn = e.getClassName();
            if (cn.startsWith("dev.gclean.module") || cn.contains("Xposed")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" <- ");
            }
            sb.append(cn.substring(cn.lastIndexOf('.') + 1)).append('.').append(e.getMethodName());
            taken++;
        }
        return sb.toString();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
