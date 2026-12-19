package dev.gclean.module;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 在**宿主进程内**弹出的设置面板，分级结构。
 *
 * <p>一级是 4 张分组卡片（广告拦截 / 界面净化 / 底部导航 / 显示），点进去二级看细粒度开关，
 * 顶部有返回。和模块 App 内的设置页共用 {@link UiSchema} 的结构定义，所以两级的内容、
 * 文案、能力判断完全一致。
 *
 * <h3>为什么是弹窗不是二级页</h3>
 * 红果设置页是 Compose，列表项全是自绘的，没有可供外部构造的原生开关组件。
 * 参考项目（红果综合模块 xyz.kejiyu.hongguo）同样是自绘弹窗，靠配色和 Switch 轨道色调准来"像"。
 *
 * <h3>两个 App 各自独立</h3>
 * 配置存在**宿主自己的 SharedPreferences**（{@link HostConfig}），
 * 天然分开；弹窗跑在各自主进程里，读到的就是自己那份。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class InHostPanel {

    private InHostPanel() {
    }

    /** 整页模式用的标记（保留兼容）。 */
    public static final String EXTRA_PANEL = "gclean.panel";

    /** 与视频播放无关的底部 tab 候选（一键去除用）。 */
    private static final String[] NON_VIDEO_TABS = {"商城", "福利", "书架"};

    // ───────────────────────── 入口 ─────────────────────────

    /** 弹出面板（一级）。 */
    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        try {
            // 先触发一次读取：老配置的迁移（remote file → 宿主 SharedPreferences）发生在
            // HookPrefs.readNow 里，不先跑一遍，面板会读到空配置、把状态全显示成"开"。
            HookPrefs.forceReload();

            // 复用宿主自带的 Material BottomSheetDialog 当外壳：圆角/遮罩/上滑动画/深浅色
            // 天生一套（红果 7.4.7.32 实测带 com.google.android.material.bottomsheet.BottomSheetDialog）。
            // 注意：这是宿主 dex 里的类，我们的类加载器看不到，必须用「宿主 ClassLoader + 反射」加载；
            // 加载不到再退回普通 Dialog 兜底（Xhongguo 同款「官方容器优先 + 兜底」策略）。
            Dialog dialog = createSheet(activity);
            sIsHostSheet = dialog.getClass().getName().contains("BottomSheet");
            // 不覆盖 window 背景：让宿主 BottomSheetDialog 自带圆角/底色/拖拽把手露出来
            // （只有回退到普通 Dialog 时才需要透明背景，见 createSheet 的兜底分支）
            // 用一个固定容器，切页面时只换里面的 View。
            // 直接 dialog.setContentView(...) 换内容会让窗口不重新布局，
            // 表现就是新页面看得见但点不动。
            LinearLayout container = new LinearLayout(activity);
            container.setOrientation(LinearLayout.VERTICAL);
            // BottomSheet 天生整宽：容器铺满宽度，高度由页面固定值决定。

            // 返回键：二级页返回一级，一级页正常关闭。
            // 不拦的话，按返回会把整个面板关掉（用户进二级后想回上一级没地方回）。
            dialog.setOnKeyListener((d, keyCode, event) -> {
                if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                        && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                    if (sCurrentGroup.get() != null) {
                        swap(container, buildLevel1(activity, dialog, container));
                        sCurrentGroup.set(null);
                        return true;   // 吃掉这次返回，不让它关面板
                    }
                }
                return false;
            });
            dialog.setContentView(container);
            container.addView(buildLevel1(activity, dialog, container), pageLp(activity));
            dialog.setCanceledOnTouchOutside(true);
            dialog.show();
            // 禁拖拽关闭 + sheet 灰底（对齐红果设置页观感）
            setupSheet(dialog, activity);
        } catch (Throwable t) {
            GcleanLog.d("面板弹出失败: " + t);
            Toast.makeText(activity, "净果面板打开失败", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 创建面板外壳：优先用宿主的 Material {@code BottomSheetDialog}（圆角/遮罩/上滑动画/深浅色
     * 天生一套），用宿主 ClassLoader 反射加载（宿主 dex 里的类，我们的 ClassLoader 看不到）；
     * 拿不到就退回普通 {@link Dialog} 兜底。两者都是 {@link Dialog}，后续代码无需区分。
     */
    private static Dialog createSheet(Activity activity) {
        try {
            Class<?> cls = Class.forName(
                    "com.google.android.material.bottomsheet.BottomSheetDialog",
                    false, activity.getClassLoader());
            return (Dialog) cls.getConstructor(Context.class).newInstance(activity);
        } catch (Throwable t) {
            GcleanLog.d("BottomSheet 不可用，回退普通 Dialog: " + t);
            return new Dialog(activity);
        }
    }

    /** 开关控件：优先宿主 Material 的 SwitchMaterial（更接近红果的 Compose 开关），拿不到退平台 Switch。 */
    private static android.widget.CompoundButton createSwitch(Activity a) {
        try {
            Class<?> cls = Class.forName(
                    "com.google.android.material.switchmaterial.SwitchMaterial",
                    false, a.getClassLoader());
            return (android.widget.CompoundButton) cls.getConstructor(Context.class).newInstance(a);
        } catch (Throwable t) {
            return new Switch(a);
        }
    }

    /**
     * 禁用宿主 BottomSheet 的拖拽关闭：否则内容滚到顶/底后再上滑或下滑，会被 BottomSheetBehavior
     * 当成下拉手势把面板关掉（用户实测的误关）。关掉后只保留 ×、点外部、返回键关闭。
     */
    private static void setupSheet(Dialog dialog, Activity a) {
        if (!sIsHostSheet) {
            return;
        }
        try {
            Palette p = Palette.of(a);
            Class<?> behCls = Class.forName(
                    "com.google.android.material.bottomsheet.BottomSheetBehavior",
                    false, a.getClassLoader());
            java.lang.reflect.Method from = behCls.getMethod("from", View.class);
            View sheet = findSheetView(dialog.getWindow().getDecorView(), from);
            if (sheet == null) {
                GcleanLog.d("未找到 sheet view");
                return;
            }
            // 1) 禁用拖拽关闭（内容滚到边界再上/下滑会被误当成下拉关闭）
            try {
                Object behavior = from.invoke(null, sheet);
                if (behavior != null) {
                    try {
                        behCls.getMethod("setDraggable", boolean.class).invoke(behavior, false);
                    } catch (Throwable ignored) {
                    }
                    try {
                        behCls.getMethod("setHideable", boolean.class).invoke(behavior, false);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            // 2) 底色改成页面灰（对齐红果设置页：灰底 + 白卡），只圆顶部两角
            float r = dp(a, 24);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.page);
            bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            sheet.setBackground(bg);
            GcleanLog.d("sheet 已禁用拖拽 + 设为页面灰底");
        } catch (Throwable t) {
            GcleanLog.d("sheet 设置失败: " + t);
        }
    }

    /** 遍历视图树，找到挂了 BottomSheetBehavior 的那个 sheet 容器 view。 */
    private static View findSheetView(View root, java.lang.reflect.Method from) {
        java.util.ArrayList<View> stack = new java.util.ArrayList<>();
        stack.add(root);
        while (!stack.isEmpty()) {
            View v = stack.remove(stack.size() - 1);
            try {
                if (from.invoke(null, v) != null) {
                    return v;
                }
            } catch (Throwable ignored) {
                // 非 sheet 容器会抛 IllegalArgumentException，跳过
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    stack.add(g.getChildAt(i));
                }
            }
        }
        return null;
    }

    /** 换页面：只换容器里的内容，Dialog 本身不动。 */
    private static void swap(ViewGroup container, View content) {
        try {
            container.removeAllViews();
            Activity a = content.getContext() instanceof Activity
                    ? (Activity) content.getContext() : null;
            container.addView(content, a != null ? pageLp(a) : matchWidth());
            // 双保险：页面自身也带上固定尺寸（部分 ROM 的 addView LP 会被内容覆盖）
            if (a != null) {
                content.setLayoutParams(pageLp(a));
            }
        } catch (Throwable t) {
            GcleanLog.d("切换页面失败: " + t);
        }
    }

    /**
     * 页面固定高度：一级 / 二级窗口大小完全一致（用户明确不想点进二级时窗口变大）。
     * 页面内部用「标题栏 + 权重列表」，行数多就内部滚动，窗口不跟着长。
     */
    private static LinearLayout.LayoutParams pageLp(Activity a) {
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        int h = (int) (dm.heightPixels * 0.68f);
        h = Math.max(dp(a, 470), Math.min(dp(a, 620), h));
        // BottomSheet 整宽：宽度 MATCH_PARENT，高度固定（两级页窗口一致，不随内容长）
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h);
    }

    /** 当前在哪个二级页（null = 一级），返回键靠它判断要不要回退。 */
    private static final java.util.concurrent.atomic.AtomicReference<UiSchema.Group> sCurrentGroup =
            new java.util.concurrent.atomic.AtomicReference<>(null);

    static void markLevel2(UiSchema.Group g) {
        sCurrentGroup.set(g);
    }

    static void markLevel1() {
        sCurrentGroup.set(null);
    }

    /** 子页面撑满容器宽度（配合 container 的 minimumWidth 决定弹窗宽度）。 */
    private static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 切到某个分组的二级页。 */
    private static void openGroup(Activity activity, Dialog dialog, ViewGroup container,
                                  UiSchema.Group group) {
        sCurrentGroup.set(group);
        swap(container, buildLevel2(activity, dialog, container, group));
    }

    /** 回到一级。 */
    private static void backToRoot(Activity activity, Dialog dialog, ViewGroup container) {
        sCurrentGroup.set(null);
        swap(container, buildLevel1(activity, dialog, container));
    }

    // ───────────────────────── 一级：分组卡片 ─────────────────────────

    private static View buildLevel1(Activity a, Dialog dialog, ViewGroup container) {
        Palette p = Palette.of(a);
        LinearLayout root = shell(a, p);

        // 标题栏：标题 + 右上角「×」关闭（替代原来的底部「完成」按钮）
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(a, 20), dp(a, 24), dp(a, 16), dp(a, 6));

        TextView title = new TextView(a);
        title.setText("净果设置");
        title.setTextSize(17);
        title.setTextColor(p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(title);

        // 右上角状态条：功能生效率（绿=全生效 / 红=有未生效），点击看明细
        int totalCap = 0;
        int liveCap = 0;
        for (String cap : Constants.ALL_CAP_KEYS) {
            String st = HookRegistry.stateOf(cap);
            String reason = HookRegistry.reasonOf(cap);
            if (HookRegistry.SKIP.equals(st) && reason != null
                    && reason.startsWith("宿主无此功能")) {
                continue;   // 宿主本来没有的功能不计入
            }
            totalCap++;
            if (HookRegistry.available(cap)) {
                liveCap++;
            }
        }
        int pct = totalCap == 0 ? 100 : liveCap * 100 / totalCap;
        TextView pill = new TextView(a);
        pill.setText("生效 " + pct + "%");
        pill.setTextSize(11);
        pill.setTextColor(0xFFFFFFFF);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(a, 10), dp(a, 4), dp(a, 10), dp(a, 4));
        // 固定语义色：100% 绿 / 否则红（面板主题色本身偏红，不能复用 accent）
        pill.setBackground(round(pct >= 100 ? 0xFF1F8A4C : 0xFFD32F2F, dp(a, 10)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.rightMargin = dp(a, 6);
        pill.setLayoutParams(plp);
        final int liveCapF = liveCap;
        final int totalCapF = totalCap;
        pill.setOnClickListener(v -> dev.gclean.module.ui.UiKit.viewer(
                a, "功能生效明细 · " + liveCapF + "/" + totalCapF, effDetail(), "复制", () -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) a.getSystemService(
                                    android.content.Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText(
                                "gclean-eff", effDetail()));
                    }
                    Toast.makeText(a, "已复制", Toast.LENGTH_SHORT).show();
                }));
        bar.addView(pill);

        TextView close = new TextView(a);
        close.setText("×");
        close.setTextSize(24);
        close.setTextColor(p.textSecondary);
        close.setPadding(dp(a, 8), dp(a, 4), dp(a, 4), dp(a, 4));
        close.setOnClickListener(v -> dialog.dismiss());
        bar.addView(close);
        root.addView(bar);

        TextView sub = new TextView(a);
        sub.setText("改动后重启应用生效");
        sub.setTextSize(12);
        sub.setTextColor(p.textSecondary);
        sub.setPadding(dp(a, 20), 0, dp(a, 20), dp(a, 4));
        root.addView(sub);

        // 生效率已挪到标题栏右上角状态条（不再占用列表首行）

        ScrollView sv = new ScrollView(a);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        // 底部留白给固定页脚（否则最后一张卡片会被按钮压住）
        list.setPadding(dp(a, 16), 0, dp(a, 16), dp(a, 78));
        sv.addView(list);
        // 权重撑满固定高度的页面：窗口尺寸不随内容/级别变化
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sv);


        for (UiSchema.Group g : UiSchema.GROUPS) {
            int n = UiSchema.supportedCount(g, a2 -> supported(a, a2));
            list.addView(groupCard(a, p, g, n, () -> {
                if (n == 0) {
                    Toast.makeText(a, "当前版本不支持该功能", Toast.LENGTH_SHORT).show();
                    return;
                }
                openGroup(a, dialog, container, g);
            }));
        }

        // 一级底部：「打开净果管理」——模块 App 的恢复入口。
        // 隐藏桌面图标后 launcher 无入口、LSPosed 跳转按钮也可能消失（launch intent 为 null），
        // 宿主内这条显式 intent 是唯一稳定入口（SettingsActivity 保持 exported）。
        TextView openMgr = new TextView(a);
        openMgr.setText("打开净果管理");
        openMgr.setTextSize(13);
        openMgr.setTextColor(p.accent);
        openMgr.setGravity(Gravity.CENTER);
        openMgr.setPadding(dp(a, 18), dp(a, 11), dp(a, 18), dp(a, 11));
        // 描边次级按钮：与红色「关闭应用」拉开层级，避免两个实心按钮分不清轻重
        android.graphics.drawable.GradientDrawable openBg =
                (android.graphics.drawable.GradientDrawable) round(p.surface, dp(a, 12));
        openBg.setStroke(Math.max(1, dp(a, 1)), p.accent);
        openMgr.setBackground(openBg);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(a, 4);
        openMgr.setLayoutParams(mlp);
        openMgr.setOnClickListener(v -> {
            try {
                android.content.Intent it = new android.content.Intent();
                it.setClassName("io.github.harrysuta.gclean",
                        "dev.gclean.app.ui.MainActivity");
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(it);
            } catch (Throwable t) {
                GcleanLog.w("打开净果管理失败: " + t);
                android.widget.Toast.makeText(a, "打开失败：模块 App 未安装？",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        // 一级底部：「关闭应用」按钮——让设置/hook 立即重载（DOUX「重启抖音」同款），
        // 一键直点，不绕二级页。确认面板与模块 App 同风格。
        TextView closeBtn = new TextView(a);
        closeBtn.setText("关闭应用（使设置生效）");
        closeBtn.setTextSize(13);
        closeBtn.setTextColor(0xFFFFFFFF);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(dp(a, 18), dp(a, 11), dp(a, 18), dp(a, 11));
        closeBtn.setBackground(round(p.warn, dp(a, 12)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(a, 4);
        closeBtn.setLayoutParams(blp);
        closeBtn.setOnClickListener(v -> dev.gclean.module.ui.UiKit.confirm(a,
                "关闭应用", "关闭后需要重新打开宿主，设置与 hook 才会生效。",
                "关闭", "取消", () -> restartHost(a)));

        // 「恢复默认配置」：清空宿主侧全部开关（回到默认开启），并阻止旧配置从 remote file 迁回
        TextView resetBtn = new TextView(a);
        resetBtn.setText("恢复默认配置");
        resetBtn.setTextSize(12);
        resetBtn.setTextColor(p.textSecondary);
        resetBtn.setGravity(Gravity.CENTER);
        resetBtn.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(a, 6);
        resetBtn.setLayoutParams(rlp);
        resetBtn.setOnClickListener(v -> dev.gclean.module.ui.UiKit.confirm(a,
                "恢复默认配置",
                "清空本模块的全部开关：全部回到「开启」，底栏恢复显示全部 tab。\n"
                        + "不影响宿主自己的设置。恢复后需重启应用生效。",
                "恢复", "取消", () -> {
                    dev.gclean.module.HostConfig.clearAll(a);
                    dev.gclean.module.HookPrefs.forceReload();
                    android.widget.Toast.makeText(a, "已恢复默认，重启应用生效",
                            android.widget.Toast.LENGTH_SHORT).show();
                }));

        // 固定页脚：主按钮整行 + 两个次按钮并排（原三个竖排太挤，历史缺陷 #6）
        LinearLayout footer = new LinearLayout(a);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 10));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        openMgr.setLayoutParams(olp);
        footer.addView(openMgr, olp);

        LinearLayout row2 = new LinearLayout(a);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.topMargin = dp(a, 8);
        half.rightMargin = dp(a, 6);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.topMargin = dp(a, 8);
        // 次按钮弱化：描边而非实心，减少视觉重量
        closeBtn.setBackground(round(0x00000000, dp(a, 12)));
        closeBtn.setTextColor(p.accent);
        closeBtn.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10));
        resetBtn.setTextColor(p.textSecondary);
        resetBtn.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10));
        row2.addView(closeBtn, half);
        row2.addView(resetBtn, half2);
        footer.addView(row2);
        root.addView(footer);

        root.setLayoutParams(pageLp(a));
        return root;
    }

    // （原「应用设置」二级页已移除：关闭入口改为一级直点按钮 + 统一确认面板）
    private static void restartHost(Activity a) {
        try {
            a.finishAffinity();
        } catch (Throwable ignored) {
            // 退不掉也没关系，下面直接杀
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                android.os.Process.killProcess(android.os.Process.myPid());
            } catch (Throwable t) {
                GcleanLog.w("关闭宿主失败: " + t);
            }
        }, 300L);
    }

    private static View groupCard(Activity a, Palette p, UiSchema.Group g,
                                  int supported, Runnable onClick) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(a, 18), dp(a, 16), dp(a, 18), dp(a, 16));
        // 带 ripple 的圆角背景：点按有涟漪反馈，更像原生（灰底 sheet 上用白卡）
        GradientDrawable cardBg = round(p.surface, dp(a, 18));
        card.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(p.accentSoft), cardBg, cardBg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(a, 14);
        card.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(a);
        t.setText(g.title);
        t.setTextSize(15);
        t.setTextColor(p.text);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(t);

        TextView d = new TextView(a);
        d.setText(supported == 0 ? "当前版本不支持" : g.desc);
        d.setTextSize(11);
        d.setTextColor(supported == 0 ? p.warn : p.textSecondary);
        d.setPadding(0, dp(a, 4), 0, 0);
        texts.addView(d);
        card.addView(texts);

        TextView arrow = new TextView(a);
        arrow.setText("›");
        arrow.setTextSize(20);
        arrow.setTextColor(p.textSecondary);
        card.addView(arrow);

        card.setOnClickListener(v -> onClick.run());
        return card;
    }

    // ───────────────────────── 二级：细粒度开关 ─────────────────────────

    private static View buildLevel2(Activity a, Dialog dialog, ViewGroup container, UiSchema.Group group) {
        Palette p = Palette.of(a);
        LinearLayout root = shell(a, p);

        // 标题栏：← 返回 + 分组名
        LinearLayout bar = new LinearLayout(a);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(a, 12), dp(a, 16), dp(a, 16), dp(a, 8));

        TextView back = new TextView(a);
        back.setText("←");
        back.setTextSize(20);
        back.setTextColor(p.text);
        back.setPadding(dp(a, 8), dp(a, 4), dp(a, 12), dp(a, 4));
        back.setOnClickListener(v -> backToRoot(a, dialog, container));
        bar.addView(back);

        LinearLayout titleBox = new LinearLayout(a);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(a);
        t.setText(group.title);
        t.setTextSize(17);
        t.setTextColor(p.text);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(t);
        TextView d = new TextView(a);
        d.setText(group.desc);
        d.setTextSize(11);
        d.setTextColor(p.textSecondary);
        d.setPadding(0, dp(a, 3), 0, 0);
        titleBox.addView(d);
        bar.addView(titleBox);

        // 右上角一个「全选 / 全不选」切换按钮：文案跟着当前状态走，
        // 比底部两个按钮省事，也不用滚到底。
        TextView batch = new TextView(a);
        batch.setTextSize(13);
        batch.setTextColor(p.accent);
        batch.setPadding(dp(a, 12), dp(a, 8), dp(a, 4), dp(a, 8));
        bar.addView(batch);
        root.addView(bar);

        ScrollView sv = new ScrollView(a);
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(a, 16), dp(a, 6), dp(a, 16), dp(a, 6));
        if (sIsHostSheet) {
            // 灰底 sheet 上给二级开关列表一个白卡底（对齐红果设置项容器）
            sv.setPadding(dp(a, 12), dp(a, 4), dp(a, 12), dp(a, 8));
            list.setBackground(round(p.surface, dp(a, 18)));
        }
        sv.addView(list);
        // 与一级同权重：二级窗口不再变大
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sv);

        Map<String, String> conf = HostConfig.readAll(a);
        if (conf == null) {
            conf = new java.util.LinkedHashMap<>();
        }
        Set<String> hiddenTabs = parseTabs(value(conf, HookPrefs.KEY_TABS_HIDDEN));

        // 当前这一组里有多少项是开的，决定右上角按钮显示「全选」还是「全不选」
        int onCount = 0;
        int switchTotal = 0;
        for (UiSchema.Item it : group.items) {
            if (!supported(a, it.cap)) {
                continue;
            }
            switchTotal++;
            boolean v = "tab".equals(it.kind)
                    ? hiddenTabs.contains(it.keys[0])
                    : allOn(conf, it.keys);
            if (v) {
                onCount++;
            }
        }
        // 统计页面上**全部**开关（含 tab），与 setGroup 批量口径一致（历史缺陷 #5）
        final boolean allOn = switchTotal > 0 && onCount >= switchTotal;

        // 右上角按钮的文案跟开关实时联动：每次拨开关都重算一次。
        // 不做的话，你拨了几个开关后它还显示「全不选」，看着像没反应。
        final Runnable refreshBatch = () -> {
            Map<String, String> c = HostConfig.readAll(a);
        if (c == null) {
            c = new java.util.LinkedHashMap<>();
        }
            // 统计页面上全部开关（含 tab），与 setGroup 批量口径一致
            Set<String> ht = parseTabs(value(c, HookPrefs.KEY_TABS_HIDDEN));
            int on = 0;
            int cnt = 0;
            for (UiSchema.Item it : group.items) {
                if (!supported(a, it.cap)) {
                    continue;
                }
                cnt++;
                boolean v = "tab".equals(it.kind)
                        ? ht.contains(it.keys[0])
                        : allOn(c, it.keys);
                if (v) {
                    on++;
                }
            }
            boolean all = cnt > 0 && on >= cnt;
            batch.setText(all ? "全不选" : "全选");
            batch.setOnClickListener(v -> setGroup(a, dialog, container, group, !all));
        };

        // 「底部导航」不给全选：全选 = 隐藏所有 tab，用户误操作就回不来了。
        // 其它组的全选是「启用全部」，语义安全。
        // 全选按钮只作用于开关类项（tab 逐个勾选，见 setGroup）。
        // 以前按 group.id=="tabs" 藏按钮，tab 合并进「导航与显示」后 id 变成 "nav"，
        // 保护失效导致文案语义混乱（历史缺陷 #5）。
        if (switchTotal == 0) {
            batch.setVisibility(View.GONE);
        } else {
            batch.setText(allOn ? "全不选" : "全选");
            batch.setOnClickListener(v -> {
                boolean target = !allOn;
                // 「全选」会把 tab 项也勾上（= 隐藏对应底部 tab），可能把底栏清空，先确认
                if (target && hasTabItems(group)) {
                    dev.gclean.module.ui.UiKit.confirm(a, "全选",
                            "「全选」会打开本页所有开关，包括隐藏对应的底部 tab。\n"
                                    + "底栏若被清空，用页脚「恢复默认配置」可找回。",
                            "全选", "取消",
                            () -> setGroup(a, dialog, container, group, true));
                } else {
                    setGroup(a, dialog, container, group, target);
                }
            });
        }

        boolean hasTabs = hasTabItems(group);
        boolean first = !hasTabs;
        if (hasTabs) {
            list.addView(removeUnrelatedRow(a, p, refreshBatch));
        }
        int shown = 0;
        for (UiSchema.Item item : group.items) {
            if (!supported(a, item.cap)) {
                continue;   // 能力探测：不支持的项直接不显示
            }
            if (!first) {
                list.addView(divider(a, p));
            }
            first = false;
            shown++;
            if ("tab".equals(item.kind)) {
                list.addView(tabRow(a, p, item, hiddenTabs.contains(item.keys[0]), refreshBatch));
            } else if ("speed".equals(item.kind)) {
                list.addView(speedRow(a, p, item, refreshBatch));
            } else {
                list.addView(switchRow(a, p, item, allOn(conf, item.keys), refreshBatch));
            }
        }

        if (shown == 0) {
            // 一项都不支持时，右上角那个「全选」按钮没意义，藏掉
            batch.setVisibility(View.GONE);
            TextView tip = new TextView(a);
            tip.setText("当前版本不支持此功能");
            tip.setTextSize(13);
            tip.setTextColor(p.textSecondary);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, dp(a, 24), 0, dp(a, 24));
            list.addView(tip);
            root.setLayoutParams(pageLp(a));
            return root;
        }

        // 全选/全不选已挪到标题栏右上角（一个按钮切换），底部不再放
        root.setLayoutParams(pageLp(a));
        return root;
    }

    private static View switchRow(Activity a, Palette p, UiSchema.Item item, boolean on,
                                  Runnable onChanged) {
        LinearLayout row = rowShell(a, item.title, item.desc, p);

        android.widget.CompoundButton sw = createSwitch(a);
        sw.setChecked(on);
        tintSwitch(a, p, sw);
        sw.setOnCheckedChangeListener((button, checked) -> {
            boolean ok = true;
            for (String k : item.keys) {
                ok &= HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + k, checked ? "1" : "0");
            }
            if (ok) {
                HookPrefs.forceReload();
                GcleanLog.i("面板: " + item.title + " -> " + checked);
                if (onChanged != null) {
                    onChanged.run();   // 让右上角按钮的文案跟着变
                }
            } else {
                button.setChecked(!checked);
                Toast.makeText(a, "保存失败", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(sw);
        return row;
    }

    /**
     * 倍速行：左侧开关（是否启用自定义默认倍速），右侧数值按钮（点开选档位 / 自定义）。
     * 值单独存 {@link HookPrefs#KEY_SPEED_VALUE}，与启用开关解耦。
     */
    private static View speedRow(Activity a, Palette p, UiSchema.Item item, Runnable onChanged) {
        LinearLayout row = rowShell(a, item.title, item.desc, p);

        Map<String, String> conf = HostConfig.readAll(a);
        boolean on = allOn(conf, item.keys);
        int percent = HookPrefs.parseSpeed(value(conf, HookPrefs.KEY_SPEED_VALUE));

        TextView value = new TextView(a);
        value.setText(HookPrefs.formatSpeed(percent) + " ›");
        value.setTextSize(13);
        value.setTextColor(p.accent);
        value.setPadding(dp(a, 10), dp(a, 8), dp(a, 8), dp(a, 8));
        value.setOnClickListener(v -> showSpeedPicker(a, percent, picked -> {
            boolean ok = HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + HookPrefs.KEY_SPEED_VALUE,
                    String.valueOf(picked));
            if (ok) {
                HookPrefs.forceReload();
                value.setText(HookPrefs.formatSpeed(picked) + " ›");
                GcleanLog.i("面板: 默认倍速 -> " + HookPrefs.formatSpeed(picked));
                if (onChanged != null) {
                    onChanged.run();
                }
            } else {
                Toast.makeText(a, "保存失败", Toast.LENGTH_SHORT).show();
            }
        }));
        row.addView(value);

        android.widget.CompoundButton sw = createSwitch(a);
        sw.setChecked(on);
        tintSwitch(a, p, sw);
        sw.setOnCheckedChangeListener((button, checked) -> {
            boolean ok = true;
            for (String k : item.keys) {
                ok &= HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + k, checked ? "1" : "0");
            }
            if (ok) {
                HookPrefs.forceReload();
                value.setAlpha(checked ? 1f : 0.4f);
                GcleanLog.i("面板: " + item.title + " -> " + checked);
                if (onChanged != null) {
                    onChanged.run();
                }
            } else {
                button.setChecked(!checked);
                Toast.makeText(a, "保存失败", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(sw);
        value.setAlpha(on ? 1f : 0.4f);
        return row;
    }

    private interface SpeedPick {
        void onPick(int percent);
    }

    /** 倍速选择器：预设档位网格 + 自定义输入（0.75x ~ 6x）。 */
    private static void showSpeedPicker(Activity a, int current, SpeedPick onPick) {
        Palette p = Palette.of(a);
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(p.surface, dp(a, 18)));
        box.setPadding(dp(a, 18), dp(a, 16), dp(a, 18), dp(a, 12));

        TextView title = new TextView(a);
        title.setText("默认倍速");
        title.setTextSize(16);
        title.setTextColor(p.text);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView sub = new TextView(a);
        sub.setText("起播时按这个倍率播放（0.75x ~ 6x，可超出宿主 3x 上限）");
        sub.setTextSize(11);
        sub.setTextColor(p.textSecondary);
        sub.setPadding(0, dp(a, 4), 0, dp(a, 10));
        box.addView(sub);

        TextView tip = new TextView(a);
        tip.setText("4x 以上超出宿主自带档位，由本模块直接下发");
        tip.setTextSize(10);
        tip.setTextColor(p.accent);
        tip.setPadding(0, 0, 0, dp(a, 10));
        box.addView(tip);

        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        int[] presets = HookPrefs.SPEED_PRESETS;
        int perRow = 4;
        for (int i = 0; i < presets.length; i += perRow) {
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = i; j < Math.min(i + perRow, presets.length); j++) {
                final int percent = presets[j];
                TextView chip = new TextView(a);
                chip.setText(HookPrefs.formatSpeed(percent));
                chip.setTextSize(12);
                chip.setGravity(Gravity.CENTER);
                boolean selected = percent == current;
                chip.setTextColor(selected ? 0xFFFFFFFF : p.text);
                chip.setBackground(round(selected ? p.accent : p.page, dp(a, 9)));
                chip.setPadding(0, dp(a, 8), 0, dp(a, 8));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.setMargins(dp(a, 2), dp(a, 2), dp(a, 2), dp(a, 2));
                chip.setLayoutParams(clp);
                chip.setOnClickListener(v -> {
                    dialog.dismiss();
                    onPick.onPick(percent);
                });
                line.addView(chip);
            }
            for (int k = Math.min(i + perRow, presets.length); k < i + perRow; k++) {
                View filler = new View(a);
                LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                flp.setMargins(dp(a, 2), 0, dp(a, 2), 0);
                filler.setLayoutParams(flp);
                line.addView(filler);
            }
            grid.addView(line);
        }
        ScrollView gridScroll = new ScrollView(a);
        gridScroll.setVerticalScrollBarEnabled(false);
        gridScroll.addView(grid);
        int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.34);
        box.addView(gridScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min(maxH, dp(a, 260))));

        LinearLayout custom = new LinearLayout(a);
        custom.setOrientation(LinearLayout.HORIZONTAL);
        custom.setGravity(Gravity.CENTER_VERTICAL);
        custom.setPadding(0, dp(a, 12), 0, 0);

        android.widget.EditText input = new android.widget.EditText(a);
        input.setHint("自定义，如 1.8");
        input.setTextSize(13);
        input.setTextColor(p.text);
        input.setHintTextColor(p.textSecondary);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText((current % 100 == 0)
                ? String.valueOf(current / 100) : String.valueOf(current / 100f));
        input.setBackground(round(p.page, dp(a, 10)));
        input.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
        input.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        custom.addView(input);

        TextView apply = new TextView(a);
        apply.setText("应用");
        apply.setTextSize(13);
        apply.setTextColor(0xFFFFFFFF);
        apply.setGravity(Gravity.CENTER);
        apply.setBackground(round(p.accent, dp(a, 10)));
        apply.setPadding(dp(a, 18), dp(a, 9), dp(a, 18), dp(a, 9));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = dp(a, 8);
        apply.setLayoutParams(alp);
        apply.setOnClickListener(v -> {
            String raw = input.getText() == null ? "" : input.getText().toString().trim();
            if (raw.isEmpty()) {
                Toast.makeText(a, "请输入倍率", Toast.LENGTH_SHORT).show();
                return;
            }
            int parsed = HookPrefs.parseSpeed(raw);
            if (parsed < HookPrefs.SPEED_MIN || parsed > HookPrefs.SPEED_MAX) {
                Toast.makeText(a, "范围 0.75x ~ 6x", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            onPick.onPick(parsed);
        });
        custom.addView(apply);
        box.addView(custom);

        TextView cancel = new TextView(a);
        cancel.setText("取消");
        cancel.setTextSize(13);
        cancel.setTextColor(p.textSecondary);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(a, 12), 0, dp(a, 6));
        cancel.setOnClickListener(v -> dialog.dismiss());
        box.addView(cancel);

        dialog.setContentView(box);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            int width = (int) (a.getResources().getDisplayMetrics().widthPixels * 0.86);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    /** 一键去除与视频播放无关的底部 tab（商城 / 福利 / 书架）。 */
    private static View removeUnrelatedRow(Activity a, Palette p, Runnable onChanged) {
        LinearLayout row = rowShell(a, "去除无关入口",
                "一键去除商城 / 福利 / 书架等与视频播放无关的底部 tab", p);
        TextView btn = new TextView(a);
        btn.setText("一键去除");
        btn.setTextSize(13);
        btn.setTextColor(0xFFFFFFFF);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
        btn.setBackground(round(p.accent, dp(a, 10)));
        btn.setOnClickListener(v -> {
            Set<String> set = parseTabs(valueOf(a, HookPrefs.KEY_TABS_HIDDEN));
            for (String label : NON_VIDEO_TABS) {
                set.add(label);
            }
            boolean ok = HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + HookPrefs.KEY_TABS_HIDDEN,
                    String.join(",", set));
            if (ok) {
                HookPrefs.forceReload();
                GcleanLog.i("面板: 一键去除无关入口 -> " + set);
                Toast.makeText(a, "已去除无关入口，重启应用生效", Toast.LENGTH_SHORT).show();
                if (onChanged != null) {
                    onChanged.run();
                }
            } else {
                Toast.makeText(a, "保存失败", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(btn);
        return row;
    }

    /** 底部导航：显式“去除 / 已去除”按钮（开 = 隐藏，前端不创建该 tab）。 */
    private static View tabRow(Activity a, Palette p, UiSchema.Item item, boolean hidden,
                               Runnable onChanged) {
        LinearLayout row = rowShell(a, item.title, item.desc, p);

        TextView btn = new TextView(a);
        btn.setTextSize(13);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
        btn.setText(hidden ? "已去除" : "去除");
        btn.setTextColor(hidden ? p.textSecondary : 0xFFFFFFFF);
        btn.setBackground(round(hidden ? p.page : p.accent, dp(a, 10)));
        btn.setOnClickListener(v -> {
            String label = item.keys[0];
            Set<String> set = parseTabs(valueOf(a, HookPrefs.KEY_TABS_HIDDEN));
            boolean nowHidden;
            if (set.contains(label)) {
                set.remove(label);
                nowHidden = false;
            } else {
                set.add(label);
                nowHidden = true;
            }
            boolean ok = HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + HookPrefs.KEY_TABS_HIDDEN,
                    String.join(",", set));
            if (ok) {
                HookPrefs.forceReload();
                btn.setText(nowHidden ? "已去除" : "去除");
                btn.setTextColor(nowHidden ? p.textSecondary : 0xFFFFFFFF);
                btn.setBackground(round(nowHidden ? p.page : p.accent, dp(a, 10)));
                GcleanLog.i("面板: " + (nowHidden ? "去除" : "恢复") + label);
                Toast.makeText(a, (nowHidden ? "已去除 " : "已恢复 ") + label
                        + "，重启应用生效", Toast.LENGTH_SHORT).show();
                if (onChanged != null) {
                    onChanged.run();   // 更新右上角全选/全不选文案
                }
            } else {
                Toast.makeText(a, "保存失败", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(btn);
        return row;
    }

    /** 批量设置该组里所有「支持」的项。 */
    /** 本组里是否含底部 tab 项（决定批量「全选」要不要先确认）。 */
    private static boolean hasTabItems(UiSchema.Group group) {
        for (UiSchema.Item it : group.items) {
            if ("tab".equals(it.kind)) {
                return true;
            }
        }
        return false;
    }

    private static void setGroup(Activity a, Dialog dialog, ViewGroup container, UiSchema.Group group, boolean on) {
        int n = 0;
        for (UiSchema.Item item : group.items) {
            if (!supported(a, item.cap)) {
                continue;
            }
            n++;
            if ("tab".equals(item.kind)) {
                // tab 项的开关语义：勾上 = 隐藏该 tab。批量要和逐个勾选口径一致，
                // 所以「全选」= 全部勾上 = 隐藏这些 tab（历史缺陷 #5：此前被排除在批量外）。
                Set<String> set = parseTabs(valueOf(a, HookPrefs.KEY_TABS_HIDDEN));
                if (on) {
                    set.add(item.keys[0]);
                } else {
                    set.remove(item.keys[0]);
                }
                HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + HookPrefs.KEY_TABS_HIDDEN,
                        String.join(",", set));
            } else {
                for (String k : item.keys) {
                    HostConfig.put(a, HookPrefs.SCOPE_SHARED + "." + k, on ? "1" : "0");
                }
            }
        }
        HookPrefs.forceReload();
        Toast.makeText(a, (on ? "已全选 " : "已全不选 ") + n + " 项，重启应用后生效",
                Toast.LENGTH_SHORT).show();
        swap(container, buildLevel2(a, dialog, container, group));
    }

    // ───────────────────────── 通用小件 ─────────────────────────

    /** 当前外壳是否为宿主 BottomSheetDialog（true=背景交给宿主画；false=兜底自己画圆角）。 */
    private static volatile boolean sIsHostSheet = true;

    private static LinearLayout shell(Activity a, Palette p) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        if (sIsHostSheet) {
            // 背景透明：外壳（圆角/底色/遮罩/上滑动画）交给宿主 BottomSheetDialog 自己画
            root.setBackgroundColor(0x00000000);
        } else {
            // 兜底：普通 Dialog 需要自己画顶部圆角背景
            float r = dp(a, 24);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.page);
            bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
            bg.setStroke(Math.max(1, dp(a, 1)), p.divider);
            root.setBackground(bg);
            root.setClipToOutline(true);
        }
        return root;
    }

    /** 逐项挂载明细（与扫描弹窗三档口径一致）。 */
    private static String effDetail() {
        StringBuilder sb = new StringBuilder();
        for (String cap : Constants.ALL_CAP_KEYS) {
            String st = HookRegistry.stateOf(cap);
            String label = Constants.labelOf(cap);
            if (HookRegistry.SKIP.equals(st)) {
                sb.append("未适配 · ").append(label);
                String r = HookRegistry.reasonOf(cap);
                if (r != null && !r.isEmpty()) {
                    sb.append("（").append(r).append("）");
                }
            } else if (HookRegistry.HIT.equals(st)) {
                sb.append("已命中 · ").append(label)
                        .append(" · 命中 ").append(HookRegistry.hitsOf(cap)).append(" 次");
            } else {
                sb.append("已挂载 · ").append(label);
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    private static LinearLayout rowShell(Activity a, String title, String desc, Palette p) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(a, 12), 0, dp(a, 12));

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = new TextView(a);
        t.setText(title);
        t.setTextSize(14);
        t.setTextColor(p.text);
        texts.addView(t);

        if (desc != null) {
            TextView d = new TextView(a);
            d.setText(desc);
            d.setTextSize(11);
            d.setTextColor(p.textSecondary);
            d.setPadding(0, dp(a, 4), dp(a, 8), 0);
            texts.addView(d);
        }
        row.addView(texts);
        return row;
    }

    private static TextView text(Activity a, Palette p, String s, int size, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private static TextView text(Activity a, Palette p, String s, int size, int color,
                                 Runnable onClick) {
        TextView t = text(a, p, s, size, color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setOnClickListener(v -> onClick.run());
        return t;
    }

    /** 行间分隔线：左右内缩到和卡片文字对齐，颜色稍深一点才看得见。 */
    private static View divider(Activity a, Palette p) {
        View v = new View(a);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(a, 1)));
        lp.setMargins(dp(a, 16), dp(a, 2), dp(a, 16), dp(a, 2));
        v.setLayoutParams(lp);
        return v;
    }

    /** 开关轨道/滑块色跟宿主深浅色走（平台 Switch 与宿主 SwitchMaterial 都走反射着色）。 */
    private static void tintSwitch(Activity a, Palette p, android.widget.CompoundButton sw) {
        try {
            int[][] states = {
                    {android.R.attr.state_checked},
                    {-android.R.attr.state_checked},
            };
            ColorStateList thumb = new ColorStateList(states, new int[]{p.accent, p.switchOffThumb});
            ColorStateList track = new ColorStateList(states, new int[]{p.switchOnTrack, p.switchOffTrack});
            try {
                sw.getClass().getMethod("setThumbTintList", ColorStateList.class).invoke(sw, thumb);
                sw.getClass().getMethod("setTrackTintList", ColorStateList.class).invoke(sw, track);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
            // 某些 ROM 的开关不支持 tint，保留默认
        }
    }

    // ───────────────────────── 能力判断 ─────────────────────────

    /**
     * 开关显隐：**只读注入侧台账**（{@link HookRegistry}，每个 hook 安装时登记的真实结果）。
     *
     * <p>不再用 Class.forName 猜「类在不在」——类在 ≠ hook 挂上了（历史问题：
     * 类都在、方法签名变了、开关按了没反应）。台账与扫描诊断弹窗、复制诊断信息同源。
     */
    private static boolean supported(Activity a, String capKey) {
        return HookRegistry.available(capKey);
    }

    // ───────────────────────── 配置读写 ─────────────────────────

    /** 多个 key 全开才算开。 */
    /**
     * 这一项是否「开」。与 {@link HookPrefs#isOn} 口径一致：
     * 显式 "0" = 关；缺失时看默认值（{@link HookPrefs#isDefaultOff}）。
     */
    private static boolean allOn(Map<String, String> conf, String[] keys) {
        for (String k : keys) {
            String v = value(conf, k);
            if (v != null) {
                if ("0".equals(v)) {
                    return false;
                }
            } else if (HookPrefs.isDefaultOff(k)) {
                return false;
            }
        }
        return true;
    }

    /** 取配置值；conf 为 null（读失败）时返回 null，调用方按"未知"处理。 */
    private static String value(Map<String, String> conf, String key) {
        if (conf == null) {
            return null;
        }
        String v = conf.get(HookPrefs.SCOPE_SHARED + "." + key);
        return v != null ? v : conf.get(key);
    }

    private static String valueOf(Context ctx, String key) {
        return value(HostConfig.readAll(ctx), key);
    }

    private static Set<String> parseTabs(String raw) {
        Set<String> set = new LinkedHashSet<>();
        if (raw == null) {
            return set;
        }
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                set.add(t);
            }
        }
        return set;
    }

    // ───────────────────────── 样式 ─────────────────────────

    /** 深浅色两套 token，照抄红果综合模块的 panelPalette（MIT）。 */
    private static final class Palette {
        int page;
        int surface;
        int text;
        int textSecondary;
        int accent;
        int accentSoft;
        int warn;
        int divider;
        int switchOffThumb;
        int switchOffTrack;
        int switchOnTrack;

        static Palette of(Context ctx) {
            Palette p = new Palette();
            boolean night;
            try {
                night = (ctx.getResources().getConfiguration().uiMode & 0x30) == 0x20;
            } catch (Throwable t) {
                night = false;
            }
            if (night) {
                p.page = rgb(15, 17, 20);
                p.surface = rgb(25, 28, 32);
                p.text = rgb(245, 247, 250);
                p.textSecondary = rgb(167, 175, 186);
                p.accent = rgb(255, 107, 74);
                p.accentSoft = rgb(52, 35, 31);
                p.warn = rgb(255, 138, 112);
                p.divider = argb(30, 255, 255, 255);
                p.switchOffThumb = rgb(210, 214, 220);
                p.switchOffTrack = rgb(84, 90, 99);
                p.switchOnTrack = rgb(151, 72, 55);
            } else {
                p.page = rgb(246, 247, 249);
                p.surface = rgb(255, 255, 255);
                p.text = rgb(23, 25, 28);
                p.textSecondary = rgb(91, 99, 111);
                p.accent = rgb(255, 90, 60);
                p.accentSoft = rgb(255, 237, 232);
                p.warn = rgb(214, 69, 69);
                p.divider = argb(20, 0, 0, 0);
                p.switchOffThumb = rgb(247, 247, 248);
                p.switchOffTrack = rgb(194, 199, 206);
                p.switchOnTrack = rgb(255, 168, 150);
            }
            return p;
        }

        private static int rgb(int r, int g, int b) {
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        private static int argb(int a, int r, int g, int b) {
            return (a << 24) | (r << 16) | (g << 8) | b;
        }
    }

    private static GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int dp(Context ctx, int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
