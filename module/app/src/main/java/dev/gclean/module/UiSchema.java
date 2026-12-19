package dev.gclean.module;

/**
 * 界面结构的**唯一来源**：分组、标题、副标题、能力锚点、物理 key。
 *
 * <p>模块 App 和宿主内弹窗都读这一份，避免两边文案/分组对不上。
 *
 * <h3>设计原则（踩过坑的结论）</h3>
 * <ul>
 *   <li>分组名用**用户能感知的场景**（广告拦截 / 界面净化），不用技术实现</li>
 *   <li>项标题 = 动词 + 对象（拦截短剧广告 / 隐藏首页）</li>
 *   <li>项副标题 = 具体拦什么、什么场景出现</li>
 *   <li>**一个 UI 项可对应多个物理 key**（位置层拦截 + 配置层改写一起关才彻底），
 *       这是实现细节，不暴露给用户</li>
 * </ul>
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class UiSchema {

    private UiSchema() {
    }

    /** 一个可开关的条目。 */
    public static final class Item {
        public final String title;
        public final String desc;
        /** 功能台账 capKey，见 {@link Constants} 与 {@link HookRegistry}。为 null 表示无条件显示。 */
        public final String cap;
        /** 物理配置 key，可能多个。 */
        public final String[] keys;
        /** 特殊类型：null=普通开关，tab=底部导航（语义反转：开=隐藏） */
        public final String kind;

        Item(String title, String desc, String cap, String kind, String... keys) {
            this.title = title;
            this.desc = desc;
            this.cap = cap;
            this.kind = kind;
            this.keys = keys;
        }
    }

    /** 一个分组。 */
    public static final class Group {
        public final String id;
        public final String title;
        public final String desc;
        public final Item[] items;

        Group(String id, String title, String desc, Item... items) {
            this.id = id;
            this.title = title;
            this.desc = desc;
            this.items = items;
        }
    }

    private static Item sw(String title, String desc, String cap, String... keys) {
        return new Item(title, desc, cap, null, keys);
    }

    /** 广告拦截：按广告出现的位置分。 */
    public static final Group AD = new Group("ad", "广告拦截", "按广告出现的位置分类", new Item[]{
            sw("拦截短剧广告",
                    "切集插播、横屏插入、暂停位等",
                    Constants.CAP_AD_GATE,
                    "ad.series"),
            sw("拦截推荐流广告",
                    "首页信息流里的广告卡",
                    Constants.CAP_AD_GATE,
                    "ad.feed"),
            sw("拦截开屏广告",
                    "启动时的全屏广告",
                    Constants.CAP_AD_GATE,
                    "ad.splash"),
            sw("拦截评论区广告",
                    "评论列表里的推广",
                    Constants.CAP_AD_GATE,
                    "ad.comment"),
            sw("拦截内容广告",
                    "故事插页 · 创作者广告 · 短视频进度条插入",
                    Constants.CAP_AD_GATE,
                    "ad.content"),
            sw("拦截听书广告",
                    "听书信息流与贴片",
                    Constants.CAP_AD_GATE,
                    "ad.audio"),
            sw("拦截阅读器广告",
                    "阅读器内视频广告",
                    Constants.CAP_AD_GATE,
                    "ad.reader"),
            sw("拦截未知广告位",
                    "清单外由宿主新增的被动广告（自动兜底）",
                    Constants.CAP_AD_GATE,
                    "ad.unknown"),
            // （「拦截广告 SDK 网络请求」已删：TTNet 不走 InetAddress，e39 实证零命中。）
    });

    /** 界面净化：按用户看到的「什么东西」分。 */
    public static final Group PURIFY = new Group("purify", "界面净化", "浮在界面上的推广元素", new Item[]{
            sw("屏蔽金币红包挂件",
                    "首页与播放页的金币红包入口",
                    Constants.CAP_PURIFY_PENDANT,
                    "purify.pendant", "purify.pendantTips"),
            sw("屏蔽首页弹窗",
                    "进首页时弹出的活动 / 福利浮层",
                    Constants.CAP_PURIFY_MAIN_FLOAT,
                    "purify.mainFloat"),
            sw("屏蔽继续观看悬浮球",
                    "退出播放页后的继续看球",
                    Constants.CAP_PURIFY_CONTINUE_BALL,
                    "purify.continueBall"),
            sw("屏蔽提现引导条",
                    "冷启动时冒出来的提现 / 做任务提示",
                    Constants.CAP_PURIFY_GROWTH_M,
                    "purify.growth.m", "purify.growth.cash"),
            sw("隐藏评论区声明框",
                    "评论区顶部「声明/热评」框（ZEN 同款实现）",
                    Constants.CAP_PURIFY_COMMENT_DECLARE, "purify.commentDeclare"),
            sw("精简我的页推广入口",
                    "「我的」页里的金币 / 提现 / 小游戏推广格",
                    Constants.CAP_PURIFY_MINE,
                    "purify.mine"),
    });

    /** 底部导航：开 = 隐藏。 */
    public static final String[] TAB_LABELS = {"首页", "剧场", "商城", "福利", "我的", "书架"};

    /**
     * 导航与显示：底部 tab 逐项显隐 + 刷新率 / 画质。
     *
     * <p>合并原因：「底部导航」6 项、「显示」2 项，拆成两张一级卡片让面板显得零碎；
     * 两者都属于「界面最终长什么样」，放同一组更顺，也给后续新增项留了明确的归属。
     */
    public static final Group NAV_DISPLAY = buildNavDisplay();

    private static Group buildNavDisplay() {
        // 优先用运行时观察到的真实 tab 文案（BottomTabHook 记录），
        // 观察不到才回落到静态默认表（历史缺陷 #7：原先是纯硬编码）。
        java.util.List<String> labels = HookPrefs.observedTabs;
        String[] src = (labels == null || labels.isEmpty()) ? TAB_LABELS
                : labels.toArray(new String[0]);
        Item[] tabItems = new Item[src.length];
        for (int i = 0; i < src.length; i++) {
            String label = src[i];
            tabItems[i] = new Item("去除" + label,
                    "从底部导航去除「" + label + "」入口",
                    Constants.CAP_TABS, "tab", label);
        }
        Item[] displayItems = {
                new Item("默认倍速",
                        "起播时生效；点右侧数值选档位或自定义，范围 0.75x ~ 6x（可超出宿主 3x 上限）",
                        Constants.CAP_PLAY_SPEED, "speed", "play.speed"),
                sw("强制高刷",
                        "让界面跑满屏幕刷新率",
                        null,
                        HookPrefs.KEY_REFRESH),
                sw("强制 1080P 画质",
                        "起播时选最高画质",
                        Constants.CAP_PLAY_QUALITY,
                        "play.quality"),
        };
        Item[] all = new Item[tabItems.length + displayItems.length];
        System.arraycopy(tabItems, 0, all, 0, tabItems.length);
        System.arraycopy(displayItems, 0, all, tabItems.length, displayItems.length);
        return new Group("nav", "导航与显示", "底栏 tab 去除、刷新率、画质与默认倍速", all);
    }

    /** 一级页面按这个顺序显示。 */
    /** 会员：本地判定（不代表真实权益）。 */
    public static final Group MEMBER = new Group("member", "会员",
            "只改本地判定；服务端权益不受影响", new Item[]{
            sw("本地会员判定",
                    "本地模拟已开通会员，不代表真实权益"
                            + "离线下载 / 免广告 全套本地放行（ZEN 同款全量权限，含伪造 VipInfoModel 与远期到期时间）；"
                            + "不修改订单、票据与服务端校验，不代表真实权益",
                    Constants.CAP_MEMBER_LOCAL, "member.local"),
            sw("显示 VIP 徽标",
                    "我的页显示 VIP 标识",
                    Constants.CAP_MEMBER_BADGE, "member.badge"),
    });

    /** 系统行为：本地层，默认只对红果短剧安装。 */
    public static final Group SYSTEM = new Group("sys", "系统行为",
            "本地层；默认仅短剧生效", new Item[]{
            sw("禁用下拉刷新",
                    "下拉不再触发刷新",
                    Constants.CAP_SYS_NO_REFRESH, "sys.norefresh"),
            sw("禁止更新提示",
                    "不检查更新、不弹更新框",
                    Constants.CAP_SYS_NO_UPDATE, "sys.noupdate"),
            sw("禁止评价弹窗",
                    "不再弹「五星好评」评价调查"
                            + "（按文案识别并关闭，不影响其它弹窗）",
                    Constants.CAP_SYS_NO_FEEDBACK, "sys.nofeedback"),
            sw("反环境检测",
                    "隐藏敏感包并记录探测命令"
                            + "（仅 Java 层，不改 APK、不动 native 检测）",
                    Constants.CAP_SYS_NO_DETECT, "sys.nodetect"),
    });

    /**
     * 一级页面顺序（按功能分区，新功能请归入已有组，不要新开组）：
     * <ol>
     *   <li>广告拦截 —— 按广告出现位置</li>
     *   <li>界面净化 —— 浮在界面上的推广元素</li>
     *   <li>导航与显示 —— 底栏 tab / 刷新率 / 画质</li>
     *   <li>会员权益 —— 本地会员判定 / VIP 徽标</li>
     *   <li>系统与安全 —— 下拉刷新 / 更新提示 / 反环境检测</li>
     * </ol>
     */
    public static final Group[] GROUPS = {AD, PURIFY, NAV_DISPLAY, MEMBER, SYSTEM};

    /** 该组里「当前宿主支持」的项数——为 0 时一级卡片显示"当前版本不支持"。 */
    public static int supportedCount(Group group, Capability capChecker) {
        int n = 0;
        for (Item item : group.items) {
            if (capChecker.supported(item.cap)) {
                n++;
            }
        }
        return n;
    }

    /** 能力判断的抽象：模块 App 扫 APK，注入进程用 Class.forName。 */
    public interface Capability {
        boolean supported(String capKey);
    }

    /**
     * 自检：UI 里出现的每一个物理 key 都必须在 {@link HookPrefs#SWITCH_KEYS} 里登记。
     *
     * <p>漏登记的后果：那个开关在界面上存在、也能写，但 `HookPrefs` 读配置时不会包含它，
     * hook 侧拿到的永远是默认值 —— 表面上"开关没反应"。
     *
     * @return 未登记的 key 列表；为空表示一致
     */
    public static java.util.List<String> unregisteredKeys() {
        java.util.Set<String> known = new java.util.HashSet<>();
        for (String k : HookPrefs.SWITCH_KEYS) {
            known.add(k);
        }
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (Group g : GROUPS) {
            for (Item item : g.items) {
                if ("tab".equals(item.kind)) {
                    continue;   // tab 的 keys 存的是文案，不是配置键
                }
                for (String k : item.keys) {
                    if (!known.contains(k) && !missing.contains(k)) {
                        missing.add(k);
                    }
                }
            }
        }
        return missing;
    }
}

