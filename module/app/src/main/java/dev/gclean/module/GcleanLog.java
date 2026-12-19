package dev.gclean.module;

import android.util.Log;

import io.github.libxposed.api.XposedInterface;

/**
 * 日志出口。
 *
 * <p>框架已挂上时只写框架日志——Vector/LSPosed 会把它转进 logcat 并带上 "模块包名: " 前缀；
 * 若再直接写一次 Log 就会出现每行两条。框架未挂（理论上不会发生）时才退回 logcat。
 */
public final class GcleanLog {

    private static volatile XposedInterface sXposed;
    private static volatile boolean sVerbose = true;

    /** 文件日志：logcat/框架日志都不可靠（MIUI 日志开关、框架吞日志），宿主 filesDir 是稳定取证通道。 */
    private static volatile java.io.File sLogFile;
    private static final java.util.ArrayDeque<String> sPending = new java.util.ArrayDeque<>();
    private static final long MAX_LOG_BYTES = 262144L;

    private GcleanLog() {
    }

    public static void attach(XposedInterface xposed) {
        sXposed = xposed;
    }

    /**
     * 取本宿主日志尾部（注入进程自读自己的 filesDir，免 root）。
     * 供状态上报带一条给模块 App 显示；读不到返回空串。
     */
    public static String tail(int maxChars) {
        java.io.File f = sLogFile;
        if (f == null || !f.exists()) {
            return "";
        }
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long start = Math.max(0, len - maxChars);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            raf.close();
            return new String(buf, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    public static boolean isVerbose() {
        return sVerbose;
    }

    /** 拿到宿主 Context 后开启文件日志（缓存的早期日志一并落盘）。 */
    public static void attachContext(android.content.Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "gclean.log");
            synchronized (sPending) {
                sLogFile = f;
                if (!sPending.isEmpty()) {
                    java.io.Writer w = new java.io.FileWriter(f, true);
                    while (!sPending.isEmpty()) {
                        w.write(sPending.poll());
                    }
                    w.close();
                }
            }
        } catch (Throwable ignored) {
            // 日志通道失败不能影响功能
        }
    }

    public static void setVerbose(boolean verbose) {
        sVerbose = verbose;
    }

    public static void i(String msg) {
        emit(Log.INFO, msg, null);
    }

    public static void d(String msg) {
        if (sVerbose) {
            emit(Log.DEBUG, msg, null);
        }
    }

    public static void w(String msg) {
        emit(Log.WARN, msg, null);
    }

    public static void e(String msg, Throwable tr) {
        emit(Log.ERROR, msg, tr);
    }

    private static void emit(int priority, String msg, Throwable tr) {
        XposedInterface x = sXposed;
        if (x != null) {
            // API 100 只有 log(String) / log(String, Throwable)，优先级与 tag 拼进消息里
            String line = "[" + priorityName(priority) + "/" + Constants.TAG + "] " + msg;
            if (tr != null) {
                x.log(line, tr);
            } else {
                x.log(line);
            }
        }
        // 框架日志在部分版本会被静默吞掉（Vector 2.2 实测 x.log 不透传 logcat），
        // 始终双写一份到 logcat，保证「adb logcat -s Gclean」是稳定取证通道。
        switch (priority) {
            case Log.DEBUG:
                Log.d(Constants.TAG, msg);
                break;
            case Log.WARN:
                Log.w(Constants.TAG, msg);
                break;
            case Log.ERROR:
                Log.e(Constants.TAG, msg, tr);
                break;
            default:
                Log.i(Constants.TAG, msg);
                break;
        }
        appendFile(priority + "/" + Constants.TAG + ": " + msg
                + (tr != null ? " (" + tr + ")" : ""));
    }

    private static String priorityName(int priority) {
        switch (priority) {
            case Log.DEBUG:
                return "D";
            case Log.WARN:
                return "W";
            case Log.ERROR:
                return "E";
            default:
                return "I";
        }
    }

    /** 追加一行到宿主 filesDir/gclean.log；超过上限先清空（简单轮转）。 */
    private static void appendFile(String line) {
        String s = System.currentTimeMillis() + " " + line + "\n";
        // 整段持有锁：否则 appendFile 在锁外写文件，会与 attachContext 排空 sPending 的写交错，
        // 早期日志可能丢行/顺序错乱（历史缺陷 S4）。
        synchronized (sPending) {
            java.io.File f = sLogFile;
            if (f == null) {
                if (sPending.size() < 400) {
                    sPending.add(s);
                }
                return;
            }
            try {
                if (f.length() > MAX_LOG_BYTES) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                java.io.Writer w = new java.io.FileWriter(f, true);
                w.write(s);
                w.close();
            } catch (Throwable ignored) {
                // 日志写失败不能影响功能
            }
        }
    }
}
