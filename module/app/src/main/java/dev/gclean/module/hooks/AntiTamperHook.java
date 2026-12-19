package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.compat.XposedInterface;

/**
 * 防反制：禁用宿主的热更新与升级弹窗。
 *
 * <p>实现照抄 readguo（GPL-3.0，{@code com.wodi.redguotools}），挂点经反编译确证。
 *
 * <h3>为什么禁热修复</h3>
 * 字节 Reparo 框架能在启动时加载云端下发的补丁——宿主可以在不改 APK 的情况下
 * 推送针对性代码（例如检测 Xposed 后改变行为）。禁掉它，模块的行为才可预期。
 *
 * <p>两个方法**必须一起拦**（readguo 的注释讲透了）：
 * <ul>
 *   <li>只拦 {@code loadRemotePatch} → 不再下载新补丁，但已落盘的补丁每次启动仍会被加载</li>
 *   <li>只拦 {@code doInit} → 不加载旧补丁，但后续回调仍会调 {@code loadRemotePatch}，
 *       此时 Reparo 未初始化，反而可能 NPE</li>
 * </ul>
 * 所以 {@code doInit} 与 {@code loadRemotePatch} 都短路为 no-op。
 *
 * <h3>升级弹窗</h3>
 * {@code UpdateManager.h()} 是升级弹窗的唯一创建入口，三条 UI 通路都汇聚到这里，
 * 且所有调用点都不读取返回值——短路安全。宿主自带的「成本优化」开关只在
 * 非正式版本分支里生效，直接拦 {@code h()} 无此缺口。
 *
 * <p>Google Play 版（{@code com.phoenix.read.oversea.gp}）没有 Reparo 类，
 * 自动跳过，不影响其余 hook。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class AntiTamperHook {

    /** 字节 Reparo 热修复的初始化服务（7.3.9.32 起类名稳定）。 */
    private static final String CLS_HOTFIX =
            "com.dragon.read.base.hotfix.ReparoHotFixInitServiceImpl";
    /** 升级弹窗唯一入口（三条 UI 通路汇聚点）。 */
    private static final String CLS_UPDATE =
            "com.dragon.read.component.biz.impl.update.UpdateManager";

    private AntiTamperHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        n += blockHotfix(xposed, cl);
        n += blockUpdateDialog(xposed, cl);
        if (n > 0) {
            GcleanLog.i("防反制: 热修复/升级弹窗 共拦 " + n + " 条");
        }
        return n;
    }

    /** 禁用 Reparo 热修复：doInit 与 loadRemotePatch 都短路。 */
    private static int blockHotfix(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_HOTFIX);
        if (cls == null) {
            // Play 版整包缺失，正常跳过
            GcleanLog.d("防反制: 无 Reparo（Play 版或已改名），跳过");
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            boolean isDoInit = "doInit".equals(m.getName())
                    && m.getParameterCount() == 1
                    && "android.app.Application".equals(m.getParameterTypes()[0].getName());
            boolean isLoadRemote = "loadRemotePatch".equals(m.getName())
                    && m.getParameterCount() == 0;
            if (!isDoInit && !isLoadRemote) {
                continue;
            }
            n += HookUtil.hookNoOp(xposed, m, "antitamper.hotfix." + m.getName());
            GcleanLog.i("防反制: 已短路 " + (isDoInit ? "热修复 doInit" : "热修复 loadRemotePatch"));
        }
        return n;
    }

    /** 短路升级弹窗的唯一入口 h()。 */
    private static int blockUpdateDialog(XposedInterface xposed, ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_UPDATE);
        if (cls == null) {
            GcleanLog.d("防反制: 无 UpdateManager，跳过");
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if ("h".equals(m.getName()) && m.getParameterCount() == 0
                    && void.class == m.getReturnType()) {
                n += HookUtil.hookNoOp(xposed, m, "antitamper.update.h");
                GcleanLog.i("防反制: 已短路升级弹窗 h()");
            }
        }
        if (n == 0) {
            // 7.4.5.32：升级弹窗/更新检查入口为 static void b(Context, com.ss.android.update.z, boolean)
            for (Method m : cls.getDeclaredMethods()) {
                if (!"b".equals(m.getName()) || m.getParameterCount() != 3
                        || m.getReturnType() != void.class) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p[0] != android.content.Context.class || p[2] != boolean.class) {
                    continue;
                }
                n += HookUtil.hookNoOp(xposed, m, "antitamper.update.b");
                GcleanLog.i("防反制: 已短路升级弹窗入口 b(Context, "
                        + p[1].getSimpleName() + ", boolean)");
            }
        }
        if (n == 0) {
            GcleanLog.d("防反制: UpdateManager 更新弹窗入口没匹配到（宿主可能改了方法名）");
        }
        return n;
    }
}
