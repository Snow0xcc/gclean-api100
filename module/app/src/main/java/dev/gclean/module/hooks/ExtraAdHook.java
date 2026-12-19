package dev.gclean.module.hooks;

import dev.gclean.module.GcleanLog;
import dev.gclean.module.compat.XposedInterface;

/**
 * 不走 {@code checkAdAvailable} 的补充广告闸门：短剧 banner、听书。
 *
 * <p>这两类都是「开关式请求」——宿主先问一个 boolean「要不要请求这条广告」，
 * 我们再请求。和位置过滤互补：
 * <ul>
 *   <li>位置过滤管「这次展示给不给」</li>
 *   <li>这里管「连请求都不发起」，省流量也更彻底</li>
 * </ul>
 *
 * <p>只在对应分类开关开启时安装（重启应用后生效）。
 *
 * <p>实现思路参考 FanqieHook（MIT）。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class ExtraAdHook {

    private static final String CLS_NS_AD = "com.dragon.read.component.biz.impl.NsAdImpl";
    private static final String CLS_SERIES_BANNER =
            "com.dragon.read.ad.onestop.seriesbanner.config.SeriesBannerAdConfig";
    private static final String CLS_HONGGUO_BANNER =
            "com.dragon.read.ad.banner.impl.HongguoBannerServiceImpl";

    private ExtraAdHook() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;

        // 全部用 hookFalseIf：**每次调用都读开关**。
        // 原来写成「安装时 if 判断一次」，导致用户在面板里关掉开关后
        // 已经装上的 hook 仍在拦截（if 只在启动时跑过一次），表现为「关了没用」。
        n += HookUtil.hookFalseIf(xposed, cl, CLS_SERIES_BANNER, "enableBanner",
                "gclean.seriesBanner.enable", "ad.series");
        n += HookUtil.hookFalseIf(xposed, cl, CLS_SERIES_BANNER, "enableSdkSettings",
                "gclean.seriesBanner.sdk", "ad.series");
        // 红果专属的 banner 服务；找不到属于正常
        n += HookUtil.hookFalseIf(xposed, cl, CLS_HONGGUO_BANNER, "enableShortSeriesAdJoinRevert",
                "gclean.seriesBanner.joinRevert", "ad.series");

        // 听书：信息流 / 贴片
        n += HookUtil.hookFalseIf(xposed, cl, CLS_NS_AD, "enableRequestAudioInfoFlowAd",
                "gclean.audio.infoFlow", "ad.audio");
        n += HookUtil.hookFalseIf(xposed, cl, CLS_NS_AD, "enableRequestAudioPatchAd",
                "gclean.audio.patch", "ad.audio");

        // 暂停广告 / 暂停金币宝箱（ZEN VipAdUnlockHook 同款：SeriesPauseAdImpl）
        final String CLS_PAUSE_AD = "com.dragon.read.ad.onestop.seriespause.impl.SeriesPauseAdImpl";
        n += HookUtil.hookFalseIf(xposed, cl, CLS_PAUSE_AD, "canShowPauseAd",
                "gclean.pauseAd.can", "ad.series");
        n += HookUtil.hookFalseIf(xposed, cl, CLS_PAUSE_AD, "enablePauseAd",
                "gclean.pauseAd.enable", "ad.series");
        n += HookUtil.hookFalseIf(xposed, cl, CLS_PAUSE_AD, "enableCoinBox",
                "gclean.pauseAd.coin", "ad.series");
        n += HookUtil.hookNoOpIf(xposed,
                HookUtil.methodOf(HookUtil.load(cl, CLS_PAUSE_AD), "requestAd"),
                "gclean.pauseAd.request", "ad.series");
        n += HookUtil.hookNoOpIf(xposed,
                HookUtil.methodOf(HookUtil.load(cl, CLS_PAUSE_AD), "onPauseAdShow"),
                "gclean.pauseAd.show", "ad.series");

        // 片尾 / 角标广告（ZEN 同款：AdVideoEndLayer / AdIconLayer）
        n += HookUtil.hookFalseIf(xposed, cl,
                "com.dragon.read.pages.video.layers.advideoendlayer.AdVideoEndLayer",
                "handleVideoEvent", "gclean.adVideoEnd", "ad.content");
        n += HookUtil.hookFalseIf(xposed, cl,
                "com.dragon.read.pages.video.layers.adiconlayer.AdIconLayer",
                "handleVideoEvent", "gclean.adIcon", "ad.content");

        // 阅读器视频广告（ZEN 同款）
        n += HookUtil.hookFalseIf(xposed, cl, CLS_NS_AD, "canReaderVideoAdShow",
                "gclean.readerVideoAd", "ad.reader");

        if (n > 0) {
            dev.gclean.module.HookRegistry.mounted(dev.gclean.module.Constants.CAP_AD_GATE);
            GcleanLog.i("补充广告闸门: 安装 " + n + " 条 hook");
        } else {
            dev.gclean.module.HookRegistry.skip(dev.gclean.module.Constants.CAP_AD_GATE,
                    "补充闸门方法未匹配");
        }
        return n;
    }
}
