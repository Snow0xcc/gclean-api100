package dev.gclean.module.hooks;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.util.Map;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookRegistry;

/**
 * 宿主内「首次适配检测」对话框（DOUX 同款流程）。
 *
 * <p>DOUX 的设计：模块装好后第一次打开宿主，宿主里直接弹「正在适配抖音 / 正在扫描功能接口，
 * 请稍候。」；扫描完显示结果，用户点「重启抖音」把宿主进程杀掉，重开后才生效
 * （smali 实锤 `Process.killProcess(Process.myPid())`）。
 *
 * <p>我们照抄这个流程：第一次进宿主（每版本一次）→ 前台跑 dex 反查 → 显示
 * 「已挂载 N 项 / 未适配 M 项」→「重启宿主」按钮 → 杀进程。
 * 任何一步失败都静默跳过（不崩优先），不阻塞宿主正常使用。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class AdaptDialog {

    private static final String SP = "gclean_adapt";
    private static final String KEY_DONE = "done_";      // + versionCode
    private static final String KEY_FORCE = "force_scan"; // 清缓存后置 true

    private AdaptDialog() {
    }

    /** 本版本是否已经做过首次适配。 */
    public static boolean isDone(Context ctx, int versionCode) {
        if (ctx == null) {
            return true;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
            if (sp.getBoolean(KEY_FORCE, false)) {
                return false;
            }
            return sp.getBoolean(KEY_DONE + versionCode, false);
        } catch (Throwable t) {
            return true;   // 读失败就当已做过，避免反复弹
        }
    }

    /** 清缓存命令命中时调用：下次启动重新前台扫描。 */
    public static void requestRescan(Context ctx) {
        try {
            ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_FORCE, true).commit();
        } catch (Throwable ignored) {
            // 写失败只影响下次是否弹窗
        }
    }

    private static void markDone(Context ctx, int versionCode) {
        try {
            ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_FORCE, false)
                    .putBoolean(KEY_DONE + versionCode, true)
                    .commit();
        } catch (Throwable ignored) {
            // 同上
        }
    }

    /**
     * 等宿主第一个 Activity 出来后弹检测框。
     *
     * @param scan 检测动作（跑 dex 反查），在后台线程执行；null 表示已跑过
     */
    public static void maybeShow(Application app, int versionCode,
                                 Runnable scan) {
        if (app == null || isDone(app, versionCode)) {
            return;
        }
        Handler h = new Handler(Looper.getMainLooper());
        pollActivity(h, app, versionCode, scan, 0);
    }

    private static void pollActivity(Handler h, Application app, int versionCode,
                                     Runnable scan, int attempt) {
        if (attempt > 40) {   // ≈20s 还没有 Activity 就放弃
            GcleanLog.d("适配弹窗: 等不到宿主 Activity，跳过（不影响功能）");
            return;
        }
        Activity a = topActivity();
        if (a == null || a.isFinishing()) {
            h.postDelayed(() -> pollActivity(h, app, versionCode, scan, attempt + 1), 500);
            return;
        }
        try {
            show(a, versionCode, scan);
        } catch (Throwable t) {
            GcleanLog.d("适配弹窗: 展示失败，跳过（" + t + "）");
        }
    }

    /** 反射拿当前前台 Activity（ActivityThread.mActivities）。 */
    private static Activity topActivity() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Field f = at.getDeclaredField("mActivities");
            f.setAccessible(true);
            Object activities = f.get(thread);
            if (!(activities instanceof Map)) {
                return null;
            }
            for (Object rec : ((Map<?, ?>) activities).values()) {
                if (rec == null) {
                    continue;
                }
                Field af = rec.getClass().getDeclaredField("activity");
                af.setAccessible(true);
                Object act = af.get(rec);
                if (act instanceof Activity) {
                    Activity activity = (Activity) act;
                    if (!activity.isFinishing()) {
                        return activity;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 拿不到就继续等
        }
        return null;
    }

    private static void show(Activity a, int versionCode, Runnable scan) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        dev.gclean.module.ui.UiKit.Palette up = dev.gclean.module.ui.UiKit.palette(a);
        box.setBackground(round(up.card, dp(a, 16)));
        box.setPadding(dp(a, 22), dp(a, 20), dp(a, 22), dp(a, 18));

        final String hostName = "红果短剧";

        TextView title = new TextView(a);
        title.setText(hostName + " · 正在检测功能");
        title.setTextSize(19);
        title.setTextColor(up.title);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView body = new TextView(a);
        body.setText("正在扫描宿主的功能接口，请稍候。");
        body.setTextSize(13);
        body.setLineSpacing(dp(a, 3), 1f);
        body.setTextColor(up.sub);
        body.setPadding(0, dp(a, 8), 0, dp(a, 12));
        box.addView(body);

        ProgressBar bar = new ProgressBar(a);
        bar.setIndeterminate(true);
        box.addView(bar);

        TextView btn = new TextView(a);
        btn.setVisibility(View.GONE);
        btn.setText("重启宿主");
        btn.setTextSize(13);
        btn.setTextColor(0xFFFFFFFF);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 10));
        btn.setBackground(round(up.accent, dp(a, 10)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(a, 14);
        btn.setLayoutParams(blp);
        box.addView(btn);

        dialog.setContentView(box);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout((int) (a.getResources().getDisplayMetrics().widthPixels * 0.86),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();

        final Context appCtx = a.getApplicationContext();
        // 一显示就标记完成（并清掉 force_scan）：扫描中途进程被杀也不会再弹第二次
        markDone(appCtx, versionCode);
        new Thread(() -> {
            try {
                if (scan != null) {
                    scan.run();
                }
            } catch (Throwable t) {
                GcleanLog.d("适配弹窗: 扫描异常（继续展示结果）: " + t);
            }
            a.runOnUiThread(() -> {
                int ok = 0;
                int bad = 0;
                for (HookRegistry.Entry e : HookRegistry.snapshot().values()) {
                    if (HookRegistry.SKIP.equals(e.state())) {
                        bad++;
                    } else {
                        ok++;
                    }
                }
                bar.setVisibility(View.GONE);
                title.setText(hostName + " · 检测完成");
                body.setText("已挂载 " + ok + " 项 · 未适配 " + bad + " 项\n\n"
                        + "重启宿主后模块才会生效。\n"
                        + "设置入口：我的 → 设置 → 净果设置");
                btn.setVisibility(View.VISIBLE);
                btn.setOnClickListener(v -> {
                    GcleanLog.i("适配弹窗: 用户确认重启宿主");
                    android.os.Process.killProcess(android.os.Process.myPid());
                });
            });
        }, "bg-adapt").start();
    }

    private static android.graphics.drawable.GradientDrawable round(int color, int radius) {
        android.graphics.drawable.GradientDrawable d =
                new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int dp(Context ctx, float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
