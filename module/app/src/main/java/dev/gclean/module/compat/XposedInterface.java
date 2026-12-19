package dev.gclean.module.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;

/**
 * 面向 libxposed API 100 的精简兼容接口。
 *
 * <p>API 100 的拦截模型是「before / after 回调」，没有 API 101+ 的 Chain 拦截器：
 * <ul>
 *   <li>前置拦截（按开关决定放行或短路）：用 {@link #hook(Method)} 返回的
 *       {@link HookBuilder#intercept(Hooker)}，回调里调用 {@code chain.proceed()} 表示放行，
 *       不调用则按返回值短路；</li>
 *   <li>后置处理（读取/改写原方法返回值）：用 {@link HookBuilder#interceptAfter(AfterHooker)}。</li>
 * </ul>
 *
 * <p>实现类（{@code GcleanModule}）同时是框架的 {@code XposedInterface}，因此允许直接以
 * 本接口作为 hook 安装方法的参数类型，不需要额外包装。
 */
public interface XposedInterface {

    /** 与 API 101 同名，保留现有调用点；API 100 无此概念，仅作兼容占位。 */
    enum ExceptionMode {
        DEFAULT,
        PROTECTIVE,
        PASSTHROUGH
    }

    /** 前置链：只支持放行/改参数/短路。 */
    interface Chain {
        Object getThisObject();

        Object getArg(int index);

        Object[] getArgs();

        /** 放行原方法（可先改参数）；返回值为占位 null，真实返回值由框架原样返回。 */
        Object proceed() throws Throwable;

        /** 替换参数后放行原方法。 */
        Object proceed(Object[] args) throws Throwable;

        /** 短路原方法并抛出指定异常（例如伪造包不存在）。 */
        void throwAndSkip(Throwable t);
    }

    /** 后置链：读取原方法结果并可选改写。 */
    interface AfterChain {
        Object getThisObject();

        Object getArg(int index);

        Object[] getArgs();

        Object getResult();

        void setResult(Object result);

        boolean isSkipped();

        Throwable getThrowable();
    }

    @FunctionalInterface
    interface Hooker {
        Object intercept(Chain chain) throws Throwable;
    }

    @FunctionalInterface
    interface AfterHooker {
        void after(AfterChain chain) throws Throwable;
    }

    final class HookBuilder {
        private final io.github.libxposed.api.XposedInterface mBase;
        private final Executable mOrigin;

        HookBuilder(io.github.libxposed.api.XposedInterface base, Executable origin) {
            mBase = base;
            mOrigin = origin;
        }

        /** API 100 没有 hook id，仅作源码兼容占位。 */
        public HookBuilder setId(String id) {
            return this;
        }

        /** API 100 没有 ExceptionMode；保留方法签名让原有 hook 调用点无需改动。 */
        public HookBuilder setExceptionMode(ExceptionMode mode) {
            return this;
        }

        public HookBuilder setPriority(int priority) {
            return this;
        }

        public void intercept(Hooker hooker) {
            XposedCompat.registerPre(mBase, mOrigin, hooker);
        }

        public void interceptAfter(AfterHooker hooker) {
            XposedCompat.registerAfter(mBase, mOrigin, hooker);
        }
    }

    default HookBuilder hook(Method origin) {
        return new HookBuilder((io.github.libxposed.api.XposedInterface) this, origin);
    }

    default HookBuilder hook(Constructor<?> origin) {
        return new HookBuilder((io.github.libxposed.api.XposedInterface) this, origin);
    }

    /** 由框架实现类（XposedModule）继承提供，用于规避内联。 */
    boolean deoptimize(Method method);

    /** 由框架实现类（XposedModule）继承提供，用于规避内联（Constructor 版本）。 */
    <T> boolean deoptimize(Constructor<T> constructor);
}
