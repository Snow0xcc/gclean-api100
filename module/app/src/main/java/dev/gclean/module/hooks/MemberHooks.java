package dev.gclean.module.hooks;

import java.lang.reflect.Method;

import dev.gclean.module.Constants;
import dev.gclean.module.GcleanLog;
import dev.gclean.module.HookPrefs;
import dev.gclean.module.HookRegistry;
import dev.gclean.module.compat.XposedInterface;

/**
 * 本地会员判定（仅客户端本地层）。
 *
 * <p>只改「客户端认为我是不是会员」，不触碰服务端订单/票据/回调；
 * 界面显示与本地放行**不代表真实权益**（README 已写明）。
 *
 * <p>覆盖链（真机日志反复验证的连锁点）：
 * <ol>
 *   <li>布尔判定：PrivilegeManager.isVip / NsCommonDependImpl.isVip /
 *       NsUserInfoDependImpl.isVip / NsComicAdDependImpl.isVipUser</li>
 *   <li>权益方法：NsVipImpl.canReadPaidBook / canListenPaidBook /
 *       canReadPaidBookEnhance / audioIsPubPay</li>
 *   <li>时间戳：AcctManager.getVipLastExpireTime / AccountServiceImpl.getVipLastExpireTime /
 *       PrivilegeInfoModel.getExpireTime（只改布尔会被时间戳挡回去）</li>
 * </ol>
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class MemberHooks {

    /** 远期到期时间（字符串形态，宿主多处按字符串比较）。 */
    private static final String FAR_FUTURE_STR = "2099-12-31 23:59:59";
    /** 远期到期时间（毫秒）。 */
    private static final long FAR_FUTURE_MS = 4102444799000L;   // 2099-12-31

    /** 日志限流：每个方法只打一次「→ true」。 */
    private static final java.util.Set<String> LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private MemberHooks() {
    }

    public static int install(XposedInterface xposed, ClassLoader cl) {
        int n = 0;
        final String PM = "com.dragon.read.component.biz.impl.privilege.PrivilegeManager";
        // 1) 布尔判定
        n += hookTrue(xposed, cl, PM, "isVip");
        n += hookTrue(xposed, cl, "com.dragon.read.component.NsCommonDependImpl", "isVip");
        n += hookTrue(xposed, cl, "com.dragon.read.component.NsUserInfoDependImpl", "isVip");
        n += hookTrue(xposed, cl, "com.dragon.read.component.NsComicAdDependImpl", "isVipUser");
        // 1.1) PrivilegeManager 全量权限（ZEN VipAdUnlockHook 同款）：
        //      VIP 免广告 / TTS / 离线 / 章节 / 免评论限制 等全套布尔权限
        for (String mn : new String[]{
                "isAnyVip", "isFakeVipActive", "hasVipShortSeriesPrivilege", "adVipAvailable",
                "canShowVipRelational",
                "hasNoAdPrivilege", "hasNoAdForShortSeries", "hasNoAdFollAllScene",
                "isForeverNoAd", "isNoAd", "hasPrivilege", "isBookAdFree",
                // ZEN chapter 通道：付费章节可读（与 canReadShortStory 配对）
                "hasReadPaidBookPrivilege",
                "hasTtsPrivilege", "hasTtsNaturePrivilege", "hasTtsConsumptionPrivilege",
                "hasTtsNewUserPrivilege",
                "hasOfflineReadingPrivilege", "hasLocalOfflineReadPrivilege",
                "hasAutoPagePrivilege", "hasBookDownloadPrivilege",
                "hasAudioDownloadPrivilege", "hasNewUserFreeDownloadPrivilege",
                "hasInspireBookPrivilege",
        }) {
            n += hookTrue(xposed, cl, PM, mn);
        }
        // 注意：不要 hook checkCommentForbidden。
        // 实测把它强制 false 会让「我的消息」的 Lynx 模板渲染失败（系统通知/评论一直转圈）——
        // 消息子系统依赖它的返回值走不同分支。ZEN 的 comment 通道在本宿主上不适用。
        // 2) 权益方法（付费阅读/听书/音频/短故事）——canReadShortStory 取自 ZEN 实测锚点
        for (String mn : new String[]{"isVip", "canReadPaidBook", "canListenPaidBook",
                "canReadPaidBookEnhance", "audioIsPubPay",
                "isSpecificVipOrHigher", "canShowVipCenter"}) {
            n += hookTrue(xposed, cl, "com.dragon.read.component.biz.impl.NsVipImpl", mn);
        }
        n += hookTrue(xposed, cl,
                "com.dragon.read.component.biz.impl.privilege.PrivilegeManager", "canReadShortStory");
        // 3) 假 VipInfoModel 注入（ZEN 的 injectFakeVipModel 手法：
        //    8 参构造 + 子类型枚举首项，返回给 getVipInfo / getVipInfoModel / getAllVipInfo）
        n += injectFakeVipModel(xposed, cl,
                "com.dragon.read.component.biz.impl.privilege.PrivilegeManager", "getVipInfo");
        n += injectFakeVipModel(xposed, cl,
                "com.dragon.read.component.NsUserInfoDependImpl", "getVipInfoModel");
        // 3) 时间戳（只改布尔会被时间戳挡回去）
        n += hookString(xposed, cl, "com.dragon.read.user.AcctManager", "getVipLastExpireTime");
        n += hookString(xposed, cl, "com.dragon.read.user.AccountServiceImpl", "getVipLastExpireTime");
        n += hookLong(xposed, cl, "com.dragon.read.user.model.PrivilegeInfoModel", "getExpireTime");

        if (n > 0) {
            HookRegistry.mounted(Constants.CAP_MEMBER_LOCAL);
            GcleanLog.i("会员: 本地判定链已挂 " + n + " 处（布尔+权益+时间戳）");
        } else {
            HookRegistry.skip(Constants.CAP_MEMBER_LOCAL, "未找到会员判定类");
        }
        return n;
    }

    /**
     * 假 VipInfoModel 注入（照搬 ZEN 的 injectFakeVipModel）：
     * 反射 8 参构造造模型，返回给 getVipInfo / getVipInfoModel / getAllVipInfo。
     */
    private static int injectFakeVipModel(XposedInterface xposed, ClassLoader cl,
                                          String className, String methodName) {
        Class<?> cls = HookUtil.load(cl, className);
        if (cls == null) {
            return 0;
        }
        Object model;
        try {
            Class<?> infoCls = Class.forName("com.dragon.read.user.model.VipInfoModel",
                    false, cl);
            Class<?> subCls = Class.forName("com.dragon.read.rpc.model.VipCommonSubType",
                    false, cl);
            java.lang.reflect.Constructor<?> ctor = infoCls.getDeclaredConstructor(
                    String.class, String.class, String.class, boolean.class,
                    boolean.class, int.class, boolean.class, subCls);
            ctor.setAccessible(true);
            Object[] constants = subCls.getEnumConstants();
            model = ctor.newInstance("2099-12-31 23:59:59", "1", "99999999",
                    true, false, 0, true, constants != null && constants.length > 0
                            ? constants[0] : null);
        } catch (Throwable t) {
            GcleanLog.d("会员: 假 VipInfoModel 构造失败 " + t);
            return 0;
        }
        final Object fake = model;
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(methodName)
                    && !("getVipInfo".equals(methodName) && "getAllVipInfo".equals(m.getName()))) {
                continue;
            }
            final boolean asList = "getAllVipInfo".equals(m.getName());
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("member.local")) {
                                return chain.proceed();
                            }
                            if (LOGGED.add("fake." + cls.getSimpleName() + "." + m.getName())) {
                                GcleanLog.i("会员: " + m.getName() + " → 假 VipInfoModel");
                            }
                            if (asList) {
                                java.util.List<Object> one = new java.util.ArrayList<>();
                                one.add(fake);
                                return one;
                            }
                            return fake;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("会员: " + className + "#" + m.getName() + " hook 失败 " + t);
            }
        }
        return n;
    }

    private static int hookTrue(XposedInterface xposed, ClassLoader cl, String cn, String mn) {
        Class<?> cls = HookUtil.load(cl, cn);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(mn)) {
                continue;
            }
            Class<?> rt = m.getReturnType();
            boolean isBool = rt == boolean.class || rt == Boolean.class;
            // canReadPaidBook 之类可能带参数（子类型），一律 true
            try {
                xposed.deoptimize(m);
                final boolean boolRet = isBool;
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("member.local")) {
                                return chain.proceed();
                            }
                            // 限流：每方法只记一次，避免刷屏
                            if (LOGGED.add(cls.getSimpleName() + "." + mn)) {
                                GcleanLog.i("会员: " + cls.getSimpleName() + "." + mn + " → true");
                            }
                            return boolRet ? Boolean.TRUE : true;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("会员: " + cn + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }

    private static int hookString(XposedInterface xposed, ClassLoader cl, String cn, String mn) {
        Class<?> cls = HookUtil.load(cl, cn);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(mn) || m.getReturnType() != String.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("member.local")) {
                                return chain.proceed();
                            }
                            GcleanLog.i("会员: " + mn + " → " + FAR_FUTURE_STR);
                            return FAR_FUTURE_STR;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("会员: " + cn + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }

    private static int hookLong(XposedInterface xposed, ClassLoader cl, String cn, String mn) {
        Class<?> cls = HookUtil.load(cl, cn);
        if (cls == null) {
            return 0;
        }
        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(mn) || m.getReturnType() != long.class) {
                continue;
            }
            try {
                xposed.deoptimize(m);
                xposed.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (!HookPrefs.isOn("member.local")) {
                                return chain.proceed();
                            }
                            return FAR_FUTURE_MS;
                        });
                n++;
            } catch (Throwable t) {
                GcleanLog.d("会员: " + cn + "#" + mn + " hook 失败 " + t);
            }
        }
        return n;
    }
}
