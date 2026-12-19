package dev.gclean.module.hooks;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.InHostPanel;
import dev.gclean.module.compat.XposedInterface;

/**
 * 在红果自己的**设置页**底部加一条「净果设置」入口。
 *
 * <h3>为什么是叠加而不是插入</h3>
 * 红果 7.4.7.32 的设置页是 {@code KmpRootSettingsActivity}，整页一个
 * {@code androidx.compose.ui.platform.ComposeView}——列表项全是 Compose 自绘的，
 * 没有 RecyclerView 可以插桩，也没有原生容器能 addView 进去。
 * （早期版本的 {@code SettingsActivity} 是原生 RecyclerView，已保留兼容。）
 *
 * <p>所以做成**贴在设置页底部的浮动条目**：样式照抄设置项（白底圆角、标题 + 右箭头），
 * 位置固定不随列表滚动，视觉上就是设置页的一部分。每次 onResume 检查一次，
 * 已存在就不重复添加（用 tag 标记）。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class SettingsEntryHook {

    private static final String TAG_VIEW = "gclean_settings_entry";

    private SettingsEntryHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        // 新版（Compose）+ 旧版（RecyclerView）都挂，谁在就插谁
        n += hookActivity(xposed, cl, Constants.CLS_KMP_SETTINGS);
        n += hookActivity(xposed, cl, Constants.CLS_HONGGUO_SETTINGS);
        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_ENTRY);
            GcleanLog.i("设置入口: 已挂到红果设置页");
        }
        return n;
    }

    private static int hookActivity(XposedInterface xposed, ClassLoader cl, String className) {
        Class<?> clazz = HookUtil.load(cl, className);
        if (clazz == null) {
            return 0;
        }
        Method onResume = HookUtil.methodOf(clazz, "onResume");
        if (onResume == null) {
            GcleanLog.d("设置入口: " + className + " 没有 onResume");
            return 0;
        }
        try {
            xposed.deoptimize(onResume);
        } catch (Throwable ignored) {
            // 取不到就退化成普通 hook
        }
        try {
            xposed.hook(onResume)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .interceptAfter(call -> {
                        if (call.getThrowable() != null) {
                            return;
                        }
                        Object self = call.getThisObject();
                        if (self instanceof Activity) {
                            Activity a = (Activity) self;
                            // 等这一帧布局完成，否则 decorView 还没有尺寸
                            a.getWindow().getDecorView().post(() -> attach(a));
                        }
                    });
            return 1;
        } catch (Throwable t) {
            GcleanLog.d("设置入口: hook " + className + " 失败 " + t);
            return 0;
        }
    }

    /** 往设置页底部贴一条入口，已存在就跳过。包内可见：供其它入口路线运行期失败时退回。 */
    static void attach(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) {
                return;
            }
            ViewGroup root = (ViewGroup) decor;
            if (root.findViewWithTag(TAG_VIEW) != null) {
                return;
            }
            View entry = buildRow(activity);
            entry.setTag(TAG_VIEW);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM;
            // 抬到底部安全区之上，避开手势条
            lp.bottomMargin = dp(activity, 24) + navBarHeight(activity);
            lp.leftMargin = dp(activity, 12);
            lp.rightMargin = dp(activity, 12);

            root.addView(entry, lp);
            GcleanLog.i("设置入口: 已贴到设置页底部");
        } catch (Throwable t) {
            GcleanLog.d("设置入口: 添加失败 " + t);
        }
    }

    /** 一行「净果设置」：白底圆角卡片 + 标题 + 右箭头，样式对齐宿主设置项。 */
    private static View buildRow(Context ctx) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(ctx, 20);
        int padV = dp(ctx, 16);
        row.setPadding(padH, padV, padH, padV);
        row.setElevation(dp(ctx, 4));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(dev.gclean.module.ui.UiKit.palette(ctx).card);
        bg.setCornerRadius(dp(ctx, 14));
        bg.setStroke(Math.max(1, dp(ctx, 1)), 0x14000000);
        row.setBackground(bg);

        TextView title = new TextView(ctx);
        title.setText("净果设置");
        title.setTextSize(15);
        title.setTextColor(dev.gclean.module.ui.UiKit.palette(ctx).title);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(title);

        TextView arrow = new TextView(ctx);
        arrow.setText("›");
        arrow.setTextSize(18);
        arrow.setTextColor(dev.gclean.module.ui.UiKit.palette(ctx).sub);
        row.addView(arrow);

        // 点开直接在宿主内弹面板，不跳转到模块 App（抖X 那类模块的做法）
        row.setOnClickListener(v -> {
            if (ctx instanceof Activity) {
                InHostPanel.show((Activity) ctx);
            } else {
                GcleanLog.d("设置入口: Context 不是 Activity，无法弹面板");
            }
        });
        return row;
    }

    private static int navBarHeight(Context ctx) {
        int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id) : dp(ctx, 24);
    }

    private static int dp(Context ctx, int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
