package com.github.catvod.crawler;

import android.util.Log;

/**
 * catvod 的日志工具（兼容垫片）。
 *
 * 真实 catvod 会把它写进 App 私有目录的日志文件，供用户「导出日志」排查。
 * 这里统一进 logcat（tag = CatVod），因为本工程的验证链路就是 adb logcat：
 * 脚本自己的日志能和宿主日志并排列在同一时间轴上，比翻两个文件快得多。
 */
public class SpiderDebug {

    private static final String TAG = "CatVod";
    private static final int MAX = 3000;

    private static volatile boolean enabled = true;

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static void log(String tag, String msg) {
        if (!enabled) return;
        Log.i(TAG, "[" + tag + "] " + trim(msg));
    }

    public static void log(String msg) {
        log("spider", msg);
    }

    public static void error(String msg) {
        if (!enabled) return;
        Log.e(TAG, trim(msg));
    }

    private static String trim(String msg) {
        if (msg == null) return "null";
        return msg.length() <= MAX ? msg : msg.substring(0, MAX) + "...(" + msg.length() + " chars)";
    }
}
