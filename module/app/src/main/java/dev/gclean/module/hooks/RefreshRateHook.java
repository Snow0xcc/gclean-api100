package dev.gclean.module.hooks;

import android.view.Window;
import android.view.WindowManager;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 强制高刷：不让宿主把窗口钉在低刷新率那一档。
 *
 * <p>实测（小米 2206122SM / Android 12）：红果主窗口与视频 Surface 的 vsync 周期都是
 * {@code 8333333ns}，也就是 120Hz，系统本身没有锁 60。真正会掉到低档的是**阅读器**：
 * 宿主 {@code com.dragon.read.reader.ui.g2} 会按 AB 配置挑一个 Display.Mode，翻页模式为
 * “仿真”时甚至专门挑**最低**刷新率那档，写进
 * {@code WindowManager.LayoutParams.preferredDisplayModeId}。
 *
 * <p>所以这里不做“硬抬刷新率”（那会和系统自适应策略打架），只做一件事：
 * <b>把宿主主动设置的 preferredDisplayModeId 清成 0（=不指定）</b>，
 * 让系统按峰值刷新率（本机 120Hz）去跑。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class RefreshRateHook {

    private static final AtomicInteger sCleared = new AtomicInteger();

    private RefreshRateHook() {
    }

    public static int install(XposedInterface xposed) {
        Method setAttributes;
        try {
            setAttributes = Window.class.getDeclaredMethod("setAttributes",
                    WindowManager.LayoutParams.class);
        } catch (Throwable t) {
            GcleanLog.w("高刷: 找不到 Window#setAttributes，跳过");
            return 0;
        }
        try {
            xposed.hook(setAttributes)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!HookPrefs.isOn(HookPrefs.KEY_REFRESH)) {
                            return chain.proceed();
                        }
                        Object arg = chain.getArg(0);
                        if (arg instanceof WindowManager.LayoutParams) {
                            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) arg;
                            if (lp.preferredDisplayModeId != 0) {
                                int old = lp.preferredDisplayModeId;
                                lp.preferredDisplayModeId = 0;
                                dev.gclean.module.HookRegistry.hit(dev.gclean.module.Constants.CAP_REFRESH);
                                int n = sCleared.incrementAndGet();
                                if (n <= 10) {
                                    GcleanLog.i("高刷: 解除刷新率锁定 modeId " + old + " -> 跟随系统峰值");
                                }
                            }
                        }
                        return chain.proceed();
                    });
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_REFRESH);
            GcleanLog.d("高刷 hook 已安装: Window#setAttributes");
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("高刷 hook 安装失败: " + t);
            return 0;
        }
    }
}
