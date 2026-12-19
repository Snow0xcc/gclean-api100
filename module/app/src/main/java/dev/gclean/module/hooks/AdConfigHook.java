package dev.gclean.module.hooks;

import java.lang.reflect.Method;
import java.lang.reflect.Type;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.compat.XposedInterface;

/**
 * 第一层（配置层）：在宿主把服务端下发的 JSON 反序列化成配置对象之后，
 * 立即把中插相关开关改掉。
 *
 * <p>hook 的是 {@code com.google.gson.Gson#fromJson}，不依赖任何宿主业务类，
 * 因此不会因为宿主版本升级、类名混淆而失效；识别靠字段名，靠的是
 * {@code @SerializedName} 契约的稳定性。
 */
public final class AdConfigHook {

    private AdConfigHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl, AdConfigRewriter rewriter) {
        Class<?> gsonClass;
        try {
            gsonClass = Class.forName("com.google.gson.Gson", false, cl);
        } catch (Throwable t) {
            GcleanLog.w("未找到 Gson，配置层 hook 跳过: " + t);
            return 0;
        }

        int installed = 0;
        for (Method method : gsonClass.getDeclaredMethods()) {
            if (!"fromJson".equals(method.getName())) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 2) {
                continue;
            }
            // 只留 String 与 JsonReader 两种入参：
            // Gson 内部 String→Reader→JsonReader、JsonElement→JsonTreeReader 都会收敛到 JsonReader，
            // 所以 Reader / JsonElement 那几个重载是多余的（少 3 组 hook，每次解析少两次框架开销）。
            Class<?> in = params[0];
            if (in != String.class && !"com.google.gson.stream.JsonReader".equals(in.getName())) {
                continue;
            }
            boolean classOverload = params[1] == Class.class;
            boolean typeOverload = params[1] == Type.class || "java.lang.reflect.Type".equals(params[1].getName());
            if (!classOverload && !typeOverload) {
                continue;
            }
            String id = "gclean.config.fromJson." + params[1].getSimpleName() + "." + params[0].getSimpleName();
            // Gson 解析是高频调用，ART 会把小方法内联进调用方，内联出去的副本绕过 hook——
            // 表现就是"大部分时候改写了、偶尔漏一条，日志里还没有记录"
            try {
                xposed.deoptimize(method);
            } catch (Throwable ignored) {
                // 取不到就退化成普通 hook
            }
            try {
                xposed.hook(method)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .interceptAfter(call -> {
                            if (call.getThrowable() != null) {
                                return;
                            }
                            Object result = call.getResult();
                            if (result != null) {
                                try {
                                    rewriter.rewrite(result);
                                } catch (Throwable t) {
                                    GcleanLog.e("配置改写异常", t);
                                }
                            }
                            call.setResult(result);
                        });
                installed++;
                GcleanLog.d("配置层 hook 已安装: Gson.fromJson(" + params[0].getSimpleName()
                        + ", " + params[1].getSimpleName() + ")");
            } catch (Throwable t) {
                GcleanLog.w("配置层 hook 安装失败(" + id + "): " + t);
            }
        }
        return installed;
    }
}
