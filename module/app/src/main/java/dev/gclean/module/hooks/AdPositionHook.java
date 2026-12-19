package dev.gclean.module.hooks;

import android.content.pm.ApplicationInfo;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.dex.DexIndex;
import dev.gclean.module.compat.XposedInterface;

/**
 * 第二层（位置层）：直接拦 {@code checkAdAvailable(position, source)}。
 *
 * <p>这一层不依赖配置对象，属于兜底：
 * 服务端下发新配置、或宿主某条链路绕过配置直接问「这个位置能不能出广告」时，
 * 依然返回 false。
 *
 * <p>目标方法所在类有两类：
 * <ul>
 *   <li>稳定门面 {@code com.dragon.read.component.biz.impl.NsAdImpl}（类名不混淆）；</li>
 *   <li>接口 {@code NsAdConfigManagerApi} 的真实实现（类名被混淆成 {@code ri2.a} 这类，
 *       通过 {@link DexIndex} 从 APK 的 class_def 里反查）。</li>
 * </ul>
 */
public final class AdPositionHook {

    private static final AtomicInteger sBlocked = new AtomicInteger();
    private static final AtomicInteger sSeen = new AtomicInteger();

    private AdPositionHook() {
    }

    /** 先装稳定门面，开销极小，可同步执行。 */
    public static int installFacade(XposedInterface xposed, ClassLoader cl) {
        return hookClass(xposed, cl, Constants.CLS_NS_AD_IMPL);
    }

    /** 再解析 DEX 找混淆实现类，耗时较长，放在后台线程。 */
    public static int installDiscovered(XposedInterface xposed, ClassLoader cl, ApplicationInfo ai) {
        String fingerprint = fingerprint(ai);

        // 1) 先试缓存：同一份 APK 只在首次安装/升级后扫一次
        String cached = readCache(ai, fingerprint);
        if (cached != null) {
            // 缓存里是**全部**实现类（逗号分隔）：旧格式单类也兼容。
            // 只缓存一个会导致「首启全挂、之后挂一半」（历史缺陷 F3）。
            int n = 0;
            for (String cn : cached.split(",")) {
                String c = cn.trim();
                if (!c.isEmpty()) {
                    n += hookClass(xposed, cl, c);
                }
            }
            if (n > 0) {
                GcleanLog.i("位置层: 使用缓存实现类 " + cached + "，跳过 DEX 扫描");
                return n;
            }
            writeCache(ai, null); // 缓存失效（类改名/被加固），清掉重扫
        }

        // 2) 真扫：找到即停
        Set<String> impls;
        try {
            impls = new DexIndex(ai).implementationsOf(Constants.IFACE_AD_CONFIG_MANAGER, true);
        } catch (Throwable t) {
            GcleanLog.w("DEX 反查接口实现失败: " + t);
            return 0;
        }
        if (impls.isEmpty()) {
            GcleanLog.w("DEX 里没找到 " + Constants.IFACE_AD_CONFIG_MANAGER + " 的实现类");
            return 0;
        }
        int installed = 0;
        for (String className : impls) {
            installed += hookClass(xposed, cl, className);
        }
        if (installed > 0) {
            writeCache(ai, fingerprint + "|" + String.join(",", impls));
        }
        GcleanLog.i("位置层: 反查到实现类 " + impls + "，安装 " + installed + " 条 hook");
        return installed;
    }

    private static final String CACHE_NAME = "gclean_dex.cache";

    /** 宿主 APK 指纹：versionName/versionCode + 大小 + 修改时间，升级后自然失效。 */
    private static String fingerprint(ApplicationInfo ai) {
        File f = new File(ai.sourceDir);
        return dev.gclean.module.HookPrefs.versionTag(ai)
                + "/" + f.length() + ":" + f.lastModified();
    }

    private static String readCache(ApplicationInfo ai, String fingerprint) {
        try {
            File f = new File(ai.dataDir, CACHE_NAME);
            if (!f.isFile()) {
                return null;
            }
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
            int bar = s.indexOf('|');
            if (bar <= 0 || !fingerprint.equals(s.substring(0, bar))) {
                return null;
            }
            String className = s.substring(bar + 1).trim();
            return className.isEmpty() ? null : className;
        } catch (Throwable t) {
            return null;
        }
    }

    /** content 为 null 表示清除缓存。 */
    private static void writeCache(ApplicationInfo ai, String content) {
        try {
            File f = new File(ai.dataDir, CACHE_NAME);
            if (content == null) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                return;
            }
            Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            // 缓存写不进去只是下次多扫一遍，不影响功能
        }
    }

    private static int hookClass(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> clazz;
        try {
            clazz = Class.forName(className, false, cl);
        } catch (Throwable t) {
            // 用 warn 而非 debug：debug 级常被 MIUI/框架吞掉，失败就彻底无痕（历史缺陷 F5）
            GcleanLog.w("位置层: 类不存在，跳过 " + className);
            return 0;
        }
        Method method = findCheckAdAvailable(clazz);
        if (method == null) {
            GcleanLog.w("位置层: 方法不存在，跳过 " + className + "#" + Constants.METHOD_CHECK_AD_AVAILABLE);
            return 0;
        }
        try {
            xposed.deoptimize(method);
        } catch (Throwable t) {
            GcleanLog.d("deoptimize 失败(可忽略): " + className + " " + t);
        }
        try {
            xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        dev.gclean.module.HookRegistry.hit(dev.gclean.module.Constants.CAP_AD_GATE);
                        Object arg = chain.getArg(0);
                        if (arg instanceof String) {
                            String position = (String) arg;
                            if (Constants.shouldBlock(position)) {
                                // 只在还没打满日志时才动原子计数器，稳定后这条路径只剩一次哈希查找
                                if (sBlocked.get() < 20) {
                                    int n = sBlocked.incrementAndGet();
                                    if (n <= 20) {
                                        GcleanLog.i("拦截广告位: " + position + " (via " + className + ")");
                                    }
                                }
                                return Boolean.FALSE;
                            }
                            if (sSeen.get() < 30 && sSeen.incrementAndGet() <= 30) {
                                GcleanLog.d("放行广告位: " + position + " (via " + className + ")");
                            }
                        }
                        return chain.proceed();
                    });
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_AD_GATE);
            GcleanLog.d("位置层 hook 已安装: " + className + "#" + method.getName());
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("位置层 hook 安装失败: " + className + " " + t);
            return 0;
        }
    }

    private static Method findCheckAdAvailable(Class<?> clazz) {
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!Constants.METHOD_CHECK_AD_AVAILABLE.equals(m.getName())) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 2 && p[0] == String.class && p[1] == String.class) {
                    return m;
                }
            }
        }
        return null;
    }

}
