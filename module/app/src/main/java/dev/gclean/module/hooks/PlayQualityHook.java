package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.compat.XposedInterface;

/**
 * 强制最高画质（1080P）。
 *
 * <p>挂点来自 readguo v2.45 的实测结论（{@code PlayerTweaks}）：
 *
 * <ul>
 *   <li><b>主挂点</b> {@code com.ss.ttvideoengine.TTVideoEngineImpl#configResolution(Resolution)}：
 *       起播时宿主以**用户所选画质**（如 540p）调用它，把参数替换为
 *       {@code Resolution.ExtremelyHigh} 即可。引擎对不可用档位**自带回退**，不会崩。</li>
 *   <li><b>辅助</b> {@code VideoModel#getSupportResolutions()}：把 1080P 追加进档位列表，
 *       让画质菜单里能选到。只改这个不够——它只影响列表显示，起播仍按默认档。</li>
 * </ul>
 *
 * <p>之前只做了辅助那一条，所以「列表里有 1080P，但默认还是 720/540」。
 *
 * <p>开关 {@code play.quality}，默认开启。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class PlayQualityHook {

    private static final String CLS_ENGINE_IMPL = "com.ss.ttvideoengine.TTVideoEngineImpl";
    private static final String CLS_ENGINE = "com.ss.ttvideoengine.TTVideoEngine";
    private static final String CLS_RESOLUTION = "com.ss.ttvideoengine.Resolution";
    private static final String CLS_MODEL = "com.ss.ttvideoengine.model.VideoModel";
    private static final String QUALITY = "ExtremelyHigh";

    private static volatile Object sMaxRes;
    private static volatile boolean sLogged;

    private PlayQualityHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        sMaxRes = staticResolution(cl);
        if (sMaxRes == null) {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PLAY_QUALITY,
                    "Resolution 枚举档位没找到");
            GcleanLog.w("播放调优: 找不到 Resolution.ExtremelyHigh，画质跳过");
            return 0;
        }
        int n = 0;
        // 主挂点：起播时把画质参数换成最高档（实测有效的那一个）
        n += hookConfigResolution(xposed, cl, CLS_ENGINE_IMPL);
        if (n == 0) {
            // 少数版本里 configResolution 直接挂在门面上
            n += hookConfigResolution(xposed, cl, CLS_ENGINE);
        }
        // 辅助：档位列表里补 1080P（让画质菜单能选到）
        n += hookSupportResolutions(xposed, cl);
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_PLAY_QUALITY);
            GcleanLog.i("播放调优: 画质 hook " + n + " 条（" + QUALITY + "）");
        } else {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_PLAY_QUALITY,
                    "configResolution 方法未匹配");
        }
        return n;
    }

    /** 把 {@code configResolution(Resolution)} 的参数替换成最高档。 */
    private static int hookConfigResolution(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!"configResolution".equals(m.getName()) || m.getParameterCount() != 1) {
                continue;
            }
            if (!m.getParameterTypes()[0].getName().equals(CLS_RESOLUTION)) {
                continue;
            }
            try {
                xposed.deoptimize(m);
            } catch (Throwable ignored) {
            }
            try {
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("play.quality")) {
                                return chain.proceed();
                            }
                            dev.gclean.module.HookRegistry.hit(dev.gclean.module.Constants.CAP_PLAY_QUALITY);
                            if (!sLogged) {
                                sLogged = true;
                                Object orig = chain.getArg(0);
                                GcleanLog.i("播放调优: 起播画质被替换 " + orig + " -> " + QUALITY);
                            }
                            return chain.proceed(new Object[]{sMaxRes});
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("播放调优: " + className + " 画质 hook 失败 " + t);
            }
        }
        return n;
    }

    /** 档位列表追加 1080P（让画质菜单能选到）。 */
    private static int hookSupportResolutions(XposedInterface xposed, ClassLoader cl) {
        Class<?> model = HookUtil.load(cl, CLS_MODEL);
        if (model == null) {
            return 0;
        }
        Method m = HookUtil.methodOf(model, "getSupportResolutions");
        if (m == null) {
            return 0;
        }
        try {
            xposed.deoptimize(m);
        } catch (Throwable ignored) {
        }
        try {
            xposed.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .interceptAfter(call -> {
                        if (call.getThrowable() != null) {
                            return;
                        }
                        Object r = call.getResult();
                        if (!HookPrefs.isOn("play.quality")
                                || r == null || !r.getClass().isArray()) {
                            return;
                        }
                        int len = java.lang.reflect.Array.getLength(r);
                        if (len == 0) {
                            return;
                        }
                        Object first = java.lang.reflect.Array.get(r, 0);
                        if (first == null) {
                            return;
                        }
                        Class<?> resEnum = first.getClass();
                        for (int i = 0; i < len; i++) {
                            Object o = java.lang.reflect.Array.get(r, i);
                            if (o != null && QUALITY.equals(((Enum<?>) o).name())) {
                                return;   // 已经含 1080P
                            }
                        }
                        if (!resEnum.isEnum()) {
                            return;
                        }
                        // 按原组件类型构造，保证返回类型与声明一致（Resolution[]）
                        Object out = java.lang.reflect.Array.newInstance(resEnum, len + 1);
                        for (int i = 0; i < len; i++) {
                            java.lang.reflect.Array.set(out, i, java.lang.reflect.Array.get(r, i));
                        }
                        java.lang.reflect.Array.set(out, len, sMaxRes);
                        call.setResult(out);
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("播放调优: 档位列表 hook 失败 " + t);
            return 0;
        }
    }

    private static Object staticResolution(ClassLoader cl) {
        Class<?> cls = HookUtil.load(cl, CLS_RESOLUTION);
        if (cls == null || !cls.isEnum()) {
            return null;
        }
        for (String name : new String[]{QUALITY, "SuperHigh", "High"}) {
            for (Object c : cls.getEnumConstants()) {
                if (name.equals(((Enum<?>) c).name())) {
                    return c;
                }
            }
        }
        return null;
    }
}  
