package dev.gclean.module.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.gclean.module.GcleanLog;
import io.github.libxposed.api.XposedInterface.AfterHookCallback;
import io.github.libxposed.api.XposedInterface.BeforeHookCallback;
import io.github.libxposed.api.annotations.AfterInvocation;
import io.github.libxposed.api.annotations.BeforeInvocation;
import io.github.libxposed.api.annotations.XposedHooker;

/**
 * API 100 统一拦截分发器，兼容两代 API 100 运行时：
 * <ul>
 *   <li>LSPosed 1.9.x 等（2024 快照）：通过 {@code @XposedHooker} /
 *       {@code @BeforeInvocation} / {@code @AfterInvocation} 注解发现 hooker；</li>
 *   <li>Vector v2.0 等（2026 最终 API 100）：通过 {@code public static void before/after}
 *       方法名发现 hooker。</li>
 * </ul>
 *
 * <p>运行时探测注解类是否存在来选择对应 Hooker 类，保证同一份源码在两种实现上都能加载。
 * 所有拦截处理器都挂在同一个分发器上、按被拦截的 {@link Member} 路由；重复挂同一方法时只更新
 * 处理器，不重复向框架注册（等价于 API 102 的 same-id 替换语义）。
 */
public final class XposedCompat {

    private XposedCompat() {
    }

    private static final class Handler {
        volatile XposedInterface.Hooker pre;
        volatile XposedInterface.AfterHooker after;
    }

    private static final Map<Member, Handler> HANDLERS = new ConcurrentHashMap<>();
    private static final Set<Executable> HOOKED = ConcurrentHashMap.newKeySet();

    public static void registerPre(io.github.libxposed.api.XposedInterface base, Executable origin,
                                   XposedInterface.Hooker hooker) {
        if (origin == null || hooker == null) {
            return;
        }
        handler(origin).pre = hooker;
        ensureHooked(base, origin);
    }

    public static void registerAfter(io.github.libxposed.api.XposedInterface base, Executable origin,
                                     XposedInterface.AfterHooker hooker) {
        if (origin == null || hooker == null) {
            return;
        }
        handler(origin).after = hooker;
        ensureHooked(base, origin);
    }

    private static Handler handler(Member member) {
        return HANDLERS.computeIfAbsent(member, k -> new Handler());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void ensureHooked(io.github.libxposed.api.XposedInterface base, Executable origin) {
        if (!HOOKED.add(origin)) {
            return;
        }
        try {
            Class<? extends io.github.libxposed.api.XposedInterface.Hooker> cls =
                    annotationsAvailable() ? AnnotatedHooker.class : NamedHooker.class;
            if (origin instanceof Method) {
                base.hook((Method) origin, cls);
            } else if (origin instanceof Constructor) {
                base.hook((Constructor) origin, cls);
            }
        } catch (Throwable t) {
            HOOKED.remove(origin);
            throw t;
        }
    }

    private static volatile Boolean sAnnotations;

    /** 框架 API 是否带注解式 Hooker 发现（LSPosed 1.9.x 快照）。 */
    private static boolean annotationsAvailable() {
        Boolean b = sAnnotations;
        if (b == null) {
            try {
                Class.forName("io.github.libxposed.api.annotations.XposedHooker",
                        false, XposedCompat.class.getClassLoader());
                b = Boolean.TRUE;
            } catch (Throwable t) {
                b = Boolean.FALSE;
            }
            sAnnotations = b;
        }
        return b;
    }

    static void dispatchBefore(BeforeHookCallback callback) {
        Handler h = HANDLERS.get(callback.getMember());
        if (h == null) {
            return;
        }
        XposedInterface.Hooker pre = h.pre;
        if (pre == null) {
            return;
        }
        try {
            PreChain chain = new PreChain(callback);
            Object result = pre.intercept(chain);
            if (!chain.proceeded && !chain.skipped) {
                callback.returnAndSkip(result);
            }
        } catch (Throwable t) {
            // 保护语义：回调异常时放行原方法，不能拖垮宿主
            GcleanLog.w("hook 前置异常(" + callback.getMember() + "): " + t);
        }
    }

    static void dispatchAfter(AfterHookCallback callback) {
        Handler h = HANDLERS.get(callback.getMember());
        if (h == null) {
            return;
        }
        XposedInterface.AfterHooker after = h.after;
        if (after == null) {
            return;
        }
        try {
            after.after(new PostChain(callback));
        } catch (Throwable t) {
            GcleanLog.w("hook 后置异常(" + callback.getMember() + "): " + t);
        }
    }

    private static final class PreChain implements XposedInterface.Chain {
        private final BeforeHookCallback mCallback;
        private final Object[] mArgs;
        boolean proceeded;
        boolean skipped;

        PreChain(BeforeHookCallback callback) {
            mCallback = callback;
            mArgs = callback.getArgs();
        }

        @Override
        public Object getThisObject() {
            return mCallback.getThisObject();
        }

        @Override
        public Object getArg(int index) {
            return index >= 0 && index < mArgs.length ? mArgs[index] : null;
        }

        @Override
        public Object[] getArgs() {
            return mArgs;
        }

        @Override
        public Object proceed() {
            proceeded = true;
            return null;
        }

        @Override
        public Object proceed(Object[] args) {
            if (args != null) {
                int n = Math.min(args.length, mArgs.length);
                for (int i = 0; i < n; i++) {
                    mArgs[i] = args[i];
                }
            }
            proceeded = true;
            return null;
        }

        @Override
        public void throwAndSkip(Throwable t) {
            skipped = true;
            mCallback.throwAndSkip(t);
        }
    }

    private static final class PostChain implements XposedInterface.AfterChain {
        private final AfterHookCallback mCallback;

        PostChain(AfterHookCallback callback) {
            mCallback = callback;
        }

        @Override
        public Object getThisObject() {
            return mCallback.getThisObject();
        }

        @Override
        public Object[] getArgs() {
            return mCallback.getArgs();
        }

        @Override
        public Object getArg(int index) {
            Object[] args = mCallback.getArgs();
            return index >= 0 && index < args.length ? args[index] : null;
        }

        @Override
        public Object getResult() {
            return mCallback.getResult();
        }

        @Override
        public void setResult(Object result) {
            mCallback.setResult(result);
        }

        @Override
        public boolean isSkipped() {
            return mCallback.isSkipped();
        }

        @Override
        public Throwable getThrowable() {
            return mCallback.getThrowable();
        }
    }

    /** 注解式发现：LSPosed 1.9.x 等 API 100 实现。 */
    @XposedHooker
    public static final class AnnotatedHooker
            implements io.github.libxposed.api.XposedInterface.Hooker {
        @BeforeInvocation
        public static void before(BeforeHookCallback callback) {
            dispatchBefore(callback);
        }

        @AfterInvocation
        public static void after(AfterHookCallback callback) {
            dispatchAfter(callback);
        }
    }

    /** 命名式发现：Vector v2.0 等最终 API 100 实现。 */
    public static final class NamedHooker
            implements io.github.libxposed.api.XposedInterface.Hooker {
        public static void before(BeforeHookCallback callback) {
            dispatchBefore(callback);
        }

        public static void after(AfterHookCallback callback) {
            dispatchAfter(callback);
        }
    }
}
