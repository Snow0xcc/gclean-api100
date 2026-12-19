package dev.gclean.module;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 常量、广告位清单与判定逻辑。
 *
 * <h3>为什么是「黑名单放行」而不是「白名单拦截」</h3>
 * 早期版本只拦 4 个已知位置（白名单），宿主新增一个广告位就漏一个。
 * 现在改成：**被动广告位默认全部拦，只有显式登记为「用户主动触发」的位置放行**——宿主
 * 以后新增的任何广告位都会自动被拦，不需要改代码。
 *
 * <p>两份位置清单来自于对宿主全量调用图的静态复核（参考 FanqieHook，MIT），
 * 每条都标注了调用点依据，不是靠名字猜的。
 *
 * <p>用户主动位（{@link #PRESERVED_POSITIONS}）永远放行，不受任何开关影响：
 * 那是用户点「看视频得金币」「看视频免广告」自己换来的，拦了等于断功能。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class Constants {

    private Constants() {
    }

    public static final String TAG = "Gclean";

    /**
     * 模块自身的包名与设置页类名。
     *
     * <p>注入进程用它拉起模块的设置页（长按底栏「首页」）。改 applicationId 时要同步
     * {@code module/app/build.gradle.kts} 里的值。
     */
    public static final String MODULE_PKG = "io.github.harrysuta.gclean";
    public static final String SETTINGS_CLASS = "dev.gclean.app.ui.MainActivity";

    /** 模块 App → 宿主进程 的命令广播 action（宿主侧动态注册接收器）。 */
    public static final String CMD_ACTION = "dev.gclean.CMD";

    /** 红果免费短剧 */
    public static final String PKG_HONGGUO = "com.phoenix.read";
    public static final Set<String> TARGET_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Collections.singletonList(PKG_HONGGUO)));

    // ───────────────────────── 功能台账 capKey 全集 ─────────────────────────
    // 面板开关显隐 / 扫描诊断 / 诊断信息 三处共用这一份 key 集合与用户可读名。

    public static final String CAP_AD_GATE = "ad.gate";
    public static final String CAP_AD_SPLASH = "ad.splash";
    public static final String CAP_TABS = "tabs";
    public static final String CAP_PURIFY_PENDANT = "purify.pendant";
    public static final String CAP_PURIFY_PENDANT_TIPS = "purify.pendantTips";
    public static final String CAP_PURIFY_MAIN_FLOAT = "purify.mainFloat";
    public static final String CAP_PURIFY_CONTINUE_BALL = "purify.continueBall";
    public static final String CAP_PURIFY_GROWTH_M = "purify.growth.m";
    public static final String CAP_PURIFY_GROWTH_CASH = "purify.growth.cash";
    public static final String CAP_PURIFY_MINE = "purify.mine";
    public static final String CAP_PLAY_QUALITY = "play.quality";
    public static final String CAP_PLAY_SPEED = "play.speed";
    public static final String CAP_REFRESH = "refresh";

    /** 本地会员判定（仅本地层，不代表真实权益）。 */
    public static final String CAP_MEMBER_LOCAL = "member.local";

    /** 我的页 VIP 徽标（ZEN 移植，只改显示层）。 */
    public static final String CAP_MEMBER_BADGE = "member.badge";

    /** 评论区声明/热评框隐藏（ZEN 移植）。 */
    public static final String CAP_PURIFY_COMMENT_DECLARE = "purify.commentDeclare";

    /** 系统行为：禁用下拉刷新（本地层）。 */
    public static final String CAP_SYS_NO_REFRESH = "sys.norefresh";

    /** 系统行为：禁止更新检测与提示（本地层）。 */
    public static final String CAP_SYS_NO_UPDATE = "sys.noupdate";

    /** 禁止观看后评价调查弹窗（按「五星好评」文案识别，hook Dialog.show）。 */
    public static final String CAP_SYS_NO_FEEDBACK = "sys.nofeedback";

    /** 反环境检测：包枚举隐藏敏感包 + 观测 exec 探测命令（仅 Java 层）。 */
    public static final String CAP_SYS_NO_DETECT = "sys.nodetect";

    /** 设置页入口（诊断用，不参与面板显隐）。 */
    public static final String CAP_ENTRY = "entry";

    /** 净化类 capKey（供 hook id 前缀映射）。 */
    public static final String[] PURIFY_CAP_KEYS = {
            CAP_PURIFY_PENDANT, CAP_PURIFY_PENDANT_TIPS, CAP_PURIFY_MAIN_FLOAT,
            CAP_PURIFY_COMMENT_DECLARE,
            CAP_PURIFY_CONTINUE_BALL, CAP_PURIFY_GROWTH_M, CAP_PURIFY_GROWTH_CASH,
            CAP_PURIFY_MINE,
    };

    /** 全部 capKey（诊断/弹窗排序用）。 */
    public static final String[] ALL_CAP_KEYS = {
            CAP_AD_GATE, CAP_AD_SPLASH,
            CAP_PURIFY_PENDANT, CAP_PURIFY_PENDANT_TIPS, CAP_PURIFY_MAIN_FLOAT,
            CAP_PURIFY_CONTINUE_BALL, CAP_PURIFY_GROWTH_M, CAP_PURIFY_GROWTH_CASH,
            CAP_PURIFY_MINE, CAP_TABS, CAP_PLAY_QUALITY, CAP_PLAY_SPEED,
            CAP_REFRESH, CAP_MEMBER_LOCAL, CAP_MEMBER_BADGE,
            CAP_PURIFY_COMMENT_DECLARE,
            CAP_SYS_NO_REFRESH, CAP_SYS_NO_UPDATE, CAP_SYS_NO_FEEDBACK,
            CAP_SYS_NO_DETECT, CAP_ENTRY,
    };

    /** capKey → 用户可读名（诊断弹窗逐行标题用，与面板文案同源）。 */
    public static String labelOf(String capKey) {
        switch (capKey) {
            case CAP_AD_GATE:
                return "位置层拦截（切集/信息流等广告位）";
            case CAP_AD_SPLASH:
                return "开屏 / 全屏广告";

            case CAP_TABS:
                return "底部导航";
            case CAP_PURIFY_PENDANT:
                return "金币红包挂件";
            case CAP_PURIFY_PENDANT_TIPS:
                return "一键领红包";
            case CAP_PURIFY_MAIN_FLOAT:
                return "首页弹窗 / 浮层";
            case CAP_PURIFY_CONTINUE_BALL:
                return "继续观看悬浮球";
            case CAP_PURIFY_GROWTH_M:
                return "提现引导条（m）";
            case CAP_PURIFY_GROWTH_CASH:
                return "提现引导条（cash）";
            case CAP_PURIFY_MINE:
                return "我的页推广入口";
            case CAP_PLAY_QUALITY:
                return "1080P 画质";
            case CAP_PLAY_SPEED:
                return "默认倍速（自定义）";
            case CAP_REFRESH:
                return "强制高刷";
            case CAP_MEMBER_LOCAL:
                return "本地会员判定";
            case CAP_MEMBER_BADGE:
                return "VIP 徽标";
            case CAP_PURIFY_COMMENT_DECLARE:
                return "评论声明框";
            case CAP_SYS_NO_REFRESH:
                return "禁用下拉刷新";
            case CAP_SYS_NO_UPDATE:
                return "禁止更新提示";
            case CAP_SYS_NO_FEEDBACK:
                return "禁止评价弹窗";
            case CAP_SYS_NO_DETECT:
                return "反环境检测";
            case CAP_ENTRY:
                return "设置页入口";
            default:
                return capKey;
        }
    }

    /**
     * 兼容表（README 同源）。两侧缓存与「版本超出适配表」判定都读它。
     * 注意：代码里没有版本门控，适配靠「类/方法存在性」；此表只用于**状态展示**。
     */
    public static final Map<String, String[]> COMPAT = buildCompat();

    private static Map<String, String[]> buildCompat() {
        Map<String, String[]> m = new LinkedHashMap<>();
        m.put(PKG_HONGGUO, new String[]{"7.2.5.32", "7.4.5.32", "7.4.7.32"});
        return Collections.unmodifiableMap(m);
    }

    /** 广告位判定接口（实现类被混淆，靠 DEX 反查）。 */
    public static final String IFACE_AD_CONFIG_MANAGER = "com.dragon.read.ad.manager.NsAdConfigManagerApi";
    /** 广告能力门面，类名稳定，可作为兜底 hook 点。 */
    public static final String CLS_NS_AD_IMPL = "com.dragon.read.component.biz.impl.NsAdImpl";

    /**
     * 红果设置页。
     *
     * <p>{@code KmpRootSettingsActivity} 是实际生效的那个（Compose 渲染，整页一个
     * {@code ComposeView}）；{@code SettingsActivity} 是早期版本的原生 RecyclerView 实现，
     * 留着作为兼容锚点。两个都挂，谁在就插谁。
     */
    public static final String CLS_KMP_SETTINGS =
            "com.dragon.read.component.biz.impl.mine.settings.KmpRootSettingsActivity";
    public static final String CLS_HONGGUO_SETTINGS =
            "com.dragon.read.component.biz.impl.mine.settings.SettingsActivity";
    public static final String METHOD_CHECK_AD_AVAILABLE = "checkAdAvailable";

    // ───────────────────────── 广告位分类 ─────────────────────────

    /** 短剧：切集、横屏、暂停、banner。 */
    public static final String CAT_SERIES = "series";
    /** 推荐流 / 信息流里的广告卡。 */
    public static final String CAT_FEED = "feed";
    /** 开屏。 */
    public static final String CAT_SPLASH = "splash";
    /** 评论区广告。 */
    public static final String CAT_COMMENT = "comment";
    /** 故事插页、创作者广告、进度条插入。 */
    public static final String CAT_CONTENT = "content";
    /** 听书信息流 / 贴片。 */
    public static final String CAT_AUDIO = "audio";
    /** 阅读器内广告（番茄系形态；红果命中与否都无害）。 */
    public static final String CAT_READER = "reader";
    /** 宿主新增、清单里没有的位置。 */
    public static final String CAT_UNKNOWN = "unknown";

    /**
     * 被动广告位 → 分类。**只用于 UI 分组和日志**，拦截判定不看这张表。
     *
     * <p>来源：对宿主（73532 / 73732 / 73932）全量调用图做常量流分析，
     * 把真正会到达 {@code checkAdAvailable} 的 position 常量全部提取出来，
     * 再逐个调用点判定「被动展示」还是「用户主动」。
     */
    private static final Map<String, String> POSITION_CATEGORY;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        // 短剧
        for (String p : new String[]{
                "short_series_ad", "landscape_short_series_ad",
                "landscape_short_series_pause_ad", "series_pause_ad", "short_series_banner"}) {
            m.put(p, CAT_SERIES);
        }
        // 推荐流
        m.put("recommend_video", CAT_FEED);
        // 开屏
        m.put("splash_ad", CAT_SPLASH);
        // 评论区
        for (String p : new String[]{"comment_list_ad", "series_comment_ad"}) {
            m.put(p, CAT_COMMENT);
        }
        // 故事插页 / 创作者 / 短视频进度条
        for (String p : new String[]{"story_ad", "creator_ad", "processed_ad"}) {
            m.put(p, CAT_CONTENT);
        }
        // 听书
        for (String p : new String[]{"audio_info_flow_ad", "audio_patch_ad"}) {
            m.put(p, CAT_AUDIO);
        }
        // 阅读器
        for (String p : new String[]{
                "page_front_ad", "page_middle_ad", "page_end_ad", "reader_banner",
                "reader_text_link_ad", "reader_disconnected_ad", "reader_ad_for_sati",
                "video_reader_ad"}) {
            m.put(p, CAT_READER);
        }
        POSITION_CATEGORY = Collections.unmodifiableMap(m);
    }

    /**
     * 用户主动触发的激励 / 金币广告位 —— **永远放行**。
     *
     * <p>判据是调用点证据，不是名字：这些位置都是由「看视频得金币」「看视频免广告」
     * 「看视频解锁章节」这类用户点击进入的流程发起。放行后宿主的发奖流程照原样跑，
     * 发不发奖仍由服务端校验。
     */
    public static final Set<String> PRESERVED_POSITIONS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    // 金币弹窗 / 听书激励 / 礼包 / 催更
                    "reader_gold_coin_popup",
                    "video_tts_ad",
                    "video_voice_ad",
                    "video_reward_gift_ad",
                    "video_reader_end_urge_update",
                    // AB 表里的金币 / 奖励位
                    "gold_coin_reward_box_other",
                    "gold_coin_reward_box_welfare",
                    "gold_coin_reward_dialog_ad_audio_page",
                    "gold_coin_reward_dialog_ad_general",
                    "gold_coin_reward_dialog_ad_open_treasure",
                    "video_gold_coin_reward_dialog_audio_page",
                    "video_gold_coin_reward_dialog_general",
                    "video_gold_coin_reward_dialog_open_treasure",
                    "listen_coin",
                    "video_coin_ad",
                    // 「看视频解锁 / 换取某功能」的用户主动流程
                    "video_chapter_front",
                    "video_chapter_middle",
                    "video_book_download",
                    "video_comic_book_download",
                    "video_reader_ad_free_dialog",
                    "video_reader_auto_page_turn",
                    "video_reader_offline_reading",
                    "video_reading_latest_chapter",
                    "video_short_story")));

    /** 全部被动广告位（清单，仅用于展示与统计）。 */
    public static final Set<String> PASSIVE_POSITIONS =
            Collections.unmodifiableSet(new LinkedHashSet<>(POSITION_CATEGORY.keySet()));

    /** 某个位置属于哪个分类（未知位置返回 {@link #CAT_UNKNOWN}）。 */
    public static String categoryOf(String position) {
        String cat = POSITION_CATEGORY.get(position);
        return cat == null ? CAT_UNKNOWN : cat;
    }

    /**
     * 是否拦截这个广告位。
     *
     * <p>规则：空值放行 → 用户主动位放行 → 其余按分类开关判断（未知位置归 unknown）。
     */
    public static boolean shouldBlock(String position) {
        if (position == null || position.isEmpty()) {
            return false;
        }
        if (PRESERVED_POSITIONS.contains(position)) {
            return false;
        }
        HookPrefs.refreshIfStale();
        return HookPrefs.isOn("ad." + categoryOf(position));
    }

    // ───────────────────────── 配置字段改写 ─────────────────────────

    /**
     * 需要强制置 false 的配置字段（按字段名识别，不认类名，抗混淆）。
     * 作为位置过滤的第二道保险：位置层漏了，配置层还能拦住。
     */
    public static final String[] FALSE_BOOLEAN_FIELDS = {
            "shortVideoAdEnable",           // 竖屏中插总开关
            "landscapeInsertAdEnable",      // 横屏插入广告开关
            "enableMultiSeriesFlowAd",      // 连续看剧插入广告开关
    };

    /** 承载「广告位是否可用」的字段名（Map&lt;String, AdAvailableConfig&gt;）。 */
    public static final String FIELD_AD_AVAILABLE_CONFIG = "adAvailableConfig";

    /** 该 Map value 上的开关字段名。 */
    public static final String FIELD_IS_ENABLED = "isEnabled";
}
