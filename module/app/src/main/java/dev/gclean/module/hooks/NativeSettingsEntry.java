package dev.gclean.module.hooks;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.InHostPanel;
import dev.gclean.module.compat.XposedInterface;

/**
 * 在红果设置页里插入一行**宿主自己渲染**的「净果设置」。
 *
 * <h3>做法来源</h3>
 * 照抄 {@code xyz.kejiyu.hongguo}（红果综合模块）的 {@code SettingsRowDiscovery.kt}——
 * 同一个宿主上已经做成的实现，不自己猜结构。核心三步：
 * <ol>
 *   <li>hook 设置页门面类里「返回 List 的静态方法」（就是那个组装行列表的函数）</li>
 *   <li>在返回值前面**追加一个 row**，row 里包一个 group、group 里包一个 item，
 *       三层都是宿主的类</li>
 *   <li>点击回调用 {@link Proxy} 实现宿主定义的接口，命中就弹我们的面板</li>
 * </ol>
 * 宿主用自己的主题、圆角、按压反馈、深浅色渲染这一行，所以看不出区别。
 *
 * <h3>为什么不是插原生开关行</h3>
 * 试过构造 {@code tf6.e}（宿主的开关条目）塞进二级页，但它有一堆非空字段要填，
 * 字节的 {@code CheckNpeV2} 一查就崩设置页。hongguo 自己也不插开关行，就是插一行入口
 * 再弹面板。**照它做**，不自创。
 *
 * <h3>安全</h3>
 * 全链路 try/catch：任何一步结构对不上就原样返回原列表，绝不让设置页崩。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class NativeSettingsEntry {

    private static final String CLS_SETTINGS_PAGE =
            "com.dragon.read.kmp.mine.settings.ui.KmpSettingsPageKt";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** row 构造器的参数形状（照抄 hongguo 的 shape）。 */
    private static final Class<?>[] SHAPE = {
            String.class, String.class, String.class, String.class,
            null, null, int.class, String.class, String.class,
            boolean.class, boolean.class,
    };

    private NativeSettingsEntry() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        Class<?> page = HookUtil.load(cl, CLS_SETTINGS_PAGE);
        if (page == null) {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_ENTRY,
                    "设置页门面类不存在（旧版本）");
            GcleanLog.d("原生入口: 找不到设置页门面类");
            return 0;
        }
        Method rowsMethod = findRowsMethod(page);
        if (rowsMethod == null) {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_ENTRY,
                    "行列表方法未匹配");
            GcleanLog.d("原生入口: 没找到组装行列表的方法");
            return 0;
        }
        try {
            xposed.deoptimize(rowsMethod);
        } catch (Throwable ignored) {
            // 退化
        }
        try {
            xposed.hook(rowsMethod)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .interceptAfter(call -> {
                        if (call.getThrowable() != null) {
                            return;
                        }
                        Object original = call.getResult();
                        try {
                            call.setResult(insertEntry(call, original, cl));
                        } catch (Throwable t) {
                            // 任何异常都退回原列表——设置页崩是不可接受的
                            GcleanLog.w("原生入口: 插入失败，保留原列表（"
                                    + t.getClass().getSimpleName() + ": " + t.getMessage() + "）");
                            call.setResult(original);
                        }
                    });
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_ENTRY);
            GcleanLog.i("原生入口: 定位到 " + CLS_SETTINGS_PAGE + "#" + rowsMethod.getName());
            return 1;
        } catch (Throwable t) {
            GcleanLog.w("原生入口安装失败: " + t);
            return 0;
        }
    }

    /**
     * 定位「组装行列表」的方法。条件照抄 hongguo：
     * 静态、返回 List、两个参数（第一个不是接口、第二个是接口）、
     * 且那个接口有无参返回 List 和无参返回 String 的方法。
     */
    private static Method findRowsMethod(Class<?> page) {
        for (Method m : page.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            if (m.getReturnType() != List.class) {
                continue;
            }
            Class<?>[] p = m.getParameterTypes();
            if (p.length != 2 || p[0].isInterface() || !p[1].isInterface()) {
                continue;
            }
            boolean hasList = false;
            boolean hasText = false;
            for (Method im : p[1].getMethods()) {
                if (im.getParameterTypes().length == 0) {
                    if (im.getReturnType() == List.class) {
                        hasList = true;
                    } else if (im.getReturnType() == String.class) {
                        hasText = true;
                    }
                }
            }
            if (hasList && hasText) {
                return m;
            }
        }
        return null;
    }

    private static Object insertEntry(XposedInterface.AfterChain call, Object original,
                                      ClassLoader cl) throws Throwable {
        if (!(original instanceof List)) {
            return original;
        }
        List<?> rows = (List<?>) original;
        Object provider = call.getArg(1);
        if (provider == null || rows.isEmpty()) {
            return original;
        }

        // 拿到设置页 Activity（hongguo 是从 provider 的字段里反射出来的）
        Field activityField = findActivityField(provider);
        if (activityField == null) {
            return original;
        }
        activityField.setAccessible(true);
        Object act = activityField.get(provider);
        if (!(act instanceof Activity)) {
            return original;
        }
        Activity activity = (Activity) act;
        if (activity.isFinishing() || activity.isDestroyed()) {
            return original;
        }
        // 只在红果短剧插：设置页是 Compose 布局，
        // 行结构对不上会直接把设置页搞崩；失败回落浮层兜底。
        // （失败回落 SettingsEntryHook 浮层）。
        if (!"com.phoenix.read".equals(activity.getPackageName())) {
            return original;
        }

        // 用「宿主已经有的行」推导出三层结构的构造器
        Constructor<?> rowCtor = findRowCtor(rows, provider);
        if (rowCtor == null) {
            GcleanLog.w("原生入口: 行构造器不匹配，保留原列表");
            return original;
        }
        Constructor<?> groupCtor = findGroupCtor(rowCtor);
        if (groupCtor == null) {
            return original;
        }
        Constructor<?> itemCtor = findItemCtor(groupCtor);
        if (itemCtor == null) {
            return original;
        }

        // 点击回调：Proxy 实现宿主定义的接口
        Class<?> callbackType = itemCtor.getParameterTypes()[1];
        Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{callbackType}, (self, m, args) -> {
            String name = m.getName();
            if ("hashCode".equals(name)) {
                return System.identityHashCode(self);
            }
            if ("equals".equals(name)) {
                return self == (args != null && args.length > 0 ? args[0] : null);
            }
            if ("toString".equals(name)) {
                return "GcleanSettings";
            }
            // 其它方法一律当作「点击」，弹我们的面板
            MAIN.post(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    InHostPanel.show(activity);
                }
            });
            return null;
        });

        // 三层组装（顺序照抄 hongguo：item → group → row）
        String title = "净果设置";
        String groupKey = "root.gclean";
        itemCtor.setAccessible(true);
        Object item = itemCtor.newInstance(title, cb);
        groupCtor.setAccessible(true);
        Object group = groupCtor.newInstance(item, groupKey);
        rowCtor.setAccessible(true);
        Object row = rowCtor.newInstance(
                "gclean.module.settings", title, title, null, group, provider,
                0, groupKey, null, false, true);

        ArrayList<Object> result = new ArrayList<>(rows.size() + 1);
        result.add(row);
        result.addAll(rows);
        GcleanLog.i("原生入口: 已在设置页插入「" + title + "」");
        return result;
    }

    /** 找 provider 里那个指向设置页 Activity 的字段。 */
    private static Field findActivityField(Object provider) {
        for (Field f : provider.getClass().getDeclaredFields()) {
            if (Activity.class.isAssignableFrom(f.getType())) {
                return f;
            }
        }
        return null;
    }

    /** 从宿主已有的行推导 row 构造器（11 参、形状对得上、第 6 个是 provider 的类型）。 */
    private static Constructor<?> findRowCtor(List<?> rows, Object provider) {
        for (Object row : rows) {
            if (row == null) {
                continue;
            }
            for (Constructor<?> c : row.getClass().getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length != SHAPE.length) {
                    continue;
                }
                if (p[5].isInterface() || p[5] != provider.getClass()) {
                    continue;
                }
                boolean ok = true;
                for (int i = 0; i < SHAPE.length; i++) {
                    if (SHAPE[i] != null && SHAPE[i] != p[i]) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    return c;
                }
            }
        }
        return null;
    }

    /** group 构造器：两个参数，第二个是 String。 */
    private static Constructor<?> findGroupCtor(Constructor<?> rowCtor) {
        Class<?> groupType = rowCtor.getParameterTypes()[4];
        for (Constructor<?> c : groupType.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 2 && p[1] == String.class) {
                return c;
            }
        }
        return null;
    }

    /** item 构造器：两个参数，第一个是 CharSequence，第二个不是基本类型。 */
    private static Constructor<?> findItemCtor(Constructor<?> groupCtor) {
        Class<?> modelType = groupCtor.getParameterTypes()[0];
        for (Constructor<?> c : modelType.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 2 && p[0] == CharSequence.class && !p[1].isPrimitive()) {
                return c;
            }
        }
        return null;
    }
}
