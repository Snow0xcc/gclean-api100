package dev.gclean.module;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 注入侧统一「功能状态台账」：每个 capKey 记 registered / hit / skip + 原因。
 *
 * <h3>为什么要有它</h3>
 * 旧实现里模块 App 扫宿主 dex 判断「类在不在」，注入侧面板靠 Class.forName——
 * 两套口径互不通信，还出现过「扫到类但 hook 没挂上，开关按了没反应」的误报。
 * 现在**只有一套事实来源**：每个 hook 安装时在这里登记结果，拦截命中时记 hit。
 * 面板开关显隐、扫描诊断、复制诊断信息全部读这份台账。
 *
 * <h3>三档口径</h3>
 * <ul>
 *   <li>{@link #MOUNTED} 已挂载：hook 装上了，还没观测到运行期命中</li>
 *   <li>{@link #HIT} 已命中：装上了且至少命中过一次（有行为证据）</li>
 *   <li>{@link #SKIP} 未适配：没装上，{@link #reasonOf} 返回原因</li>
 * </ul>
 *
 * <p>热点路径（广告位每次询问都经过）用 {@link AtomicInteger}，不加锁。
 *
 * @author HarrySuta (GitHub: HarrySuta)
 */
public final class HookRegistry {

    public static final String MOUNTED = "mounted";
    public static final String HIT = "hit";
    public static final String SKIP = "skip";

    /** capKey → 条目。 */
    private static final Map<String, Entry> MAP = new ConcurrentHashMap<>();

    private HookRegistry() {
    }

    /** 一个 capKey 的当前状态（可变，读方拿快照）。 */
    public static final class Entry {
        public final String key;
        volatile String state;
        volatile String reason;
        final AtomicInteger hits = new AtomicInteger();

        Entry(String key, String state, String reason) {
            this.key = key;
            this.state = state;
            this.reason = reason;
        }

        public String state() {
            return state;
        }

        public String reason() {
            return reason;
        }

        public int hits() {
            return hits.get();
        }
    }

    /** hook 装上（registered）。保留已有 hit 计数。 */
    public static void mounted(String capKey) {
        Entry e = MAP.get(capKey);
        if (e == null) {
            MAP.put(capKey, new Entry(capKey, MOUNTED, null));
            return;
        }
        synchronized (e) {
            e.reason = null;
            e.state = e.hits.get() > 0 ? HIT : MOUNTED;
        }
    }

    /** hook 没装上（skip + 原因）。已有 mounted/hit 状态不被覆盖（同 cap 多 hook 时先赢）。 */
    public static void skip(String capKey, String reason) {
        Entry e = MAP.get(capKey);
        if (e == null) {
            MAP.put(capKey, new Entry(capKey, SKIP, reason));
            return;
        }
        synchronized (e) {
            if (SKIP.equals(e.state) && (e.reason == null || e.reason.isEmpty())) {
                e.reason = reason;
            }
        }
    }

    /** 运行期命中一次（阻塞/放行/改写/隐藏等真实动作）。 */
    public static void hit(String capKey) {
        Entry e = MAP.get(capKey);
        if (e == null) {
            Entry n = new Entry(capKey, HIT, null);
            n.hits.incrementAndGet();
            MAP.put(capKey, n);
            return;
        }
        e.hits.incrementAndGet();
        // 与 mounted() 用同一把锁：否则 mounted 可能读到 hits==0 把 HIT 回退成 MOUNTED（历史缺陷 S3）
        synchronized (e) {
            if (!HIT.equals(e.state)) {
                e.state = HIT;
            }
        }
    }

    /**
     * 按 hook id 记命中：id 前缀映射到 capKey。
     * 供 HookUtil 的统一拦截体调用，避免给每个 hook 传 capKey 改签名。
     */
    public static void hitById(String hookId) {
        String cap = capOfHookId(hookId);
        if (cap != null) {
            hit(cap);
        }
    }

    /** hook id 前缀 → capKey。 */
    public static String capOfHookId(String hookId) {
        if (hookId == null) {
            return null;
        }
        if (hookId.startsWith("gclean.splash.")) {
            return Constants.CAP_AD_SPLASH;
        }
        if (hookId.startsWith("gclean.extra.")) {
            return Constants.CAP_AD_GATE;
        }
        if (hookId.startsWith("gclean.purify.")) {
            String sub = hookId.substring("gclean.purify.".length());
            String bestKey = null;
            int bestLen = -1;
            for (String k : Constants.PURIFY_CAP_KEYS) {
                String suffix = k.substring("purify.".length());
                if (sub.startsWith(suffix) && suffix.length() > bestLen) {
                    bestKey = k;
                    bestLen = suffix.length();
                }
            }
            if (bestKey != null) {
                return bestKey;
            }
        }
        if (hookId.startsWith("gclean.quality.")) {
            return Constants.CAP_PLAY_QUALITY;
        }
        if (hookId.startsWith("gclean.speed.") || hookId.startsWith("playtuning.")) {
            return Constants.CAP_PLAY_SPEED;
        }
        if (hookId.startsWith("gclean.tab.")) {
            return Constants.CAP_TABS;
        }

        if (hookId.startsWith("gclean.refresh.")) {
            return Constants.CAP_REFRESH;
        }
        if (hookId.startsWith("zen.commentdeclare.")) {
            return Constants.CAP_PURIFY_COMMENT_DECLARE;
        }
        if (hookId.startsWith("zen.vipbadge.")) {
            return Constants.CAP_MEMBER_BADGE;
        }
        if (hookId.startsWith("member.")) {
            return Constants.CAP_MEMBER_LOCAL;
        }
        if (hookId.startsWith("sys.norefresh.")) {
            return Constants.CAP_SYS_NO_REFRESH;
        }
        if (hookId.startsWith("sys.noupdate.")) {
            return Constants.CAP_SYS_NO_UPDATE;
        }
        if (hookId.startsWith("sys.feedback.")) {
            return Constants.CAP_SYS_NO_FEEDBACK;
        }
        return null;
    }

    /** 当前状态（未知返回 {@link #SKIP}）。 */
    public static String stateOf(String capKey) {
        Entry e = MAP.get(capKey);
        return e == null ? SKIP : e.state;
    }

    public static String reasonOf(String capKey) {
        Entry e = MAP.get(capKey);
        return e == null ? "未安装（未登记）" : e.reason;
    }

    public static int hitsOf(String capKey) {
        Entry e = MAP.get(capKey);
        return e == null ? 0 : e.hits.get();
    }

    /**
     * 是否可用：mounted/hit 为 true；skip 为 false。
     * 面板开关显隐用这个（宿主进程内内存态）。
     */
    public static boolean available(String capKey) {
        if (capKey == null) {
            return true;   // 无锚点 = 无条件显示
        }
        String s = stateOf(capKey);
        return MOUNTED.equals(s) || HIT.equals(s);
    }

    /** 快照（浅拷贝，读方立即序列化）。 */
    public static Map<String, Entry> snapshot() {
        return new LinkedHashMap<>(MAP);
    }

    public static int mountedCount() {
        int n = 0;
        for (Entry e : MAP.values()) {
            if (MOUNTED.equals(e.state) || HIT.equals(e.state)) {
                n++;
            }
        }
        return n;
    }

    public static int skippedCount() {
        int n = 0;
        for (Entry e : MAP.values()) {
            if (SKIP.equals(e.state)) {
                n++;
            }
        }
        return n;
    }
}
