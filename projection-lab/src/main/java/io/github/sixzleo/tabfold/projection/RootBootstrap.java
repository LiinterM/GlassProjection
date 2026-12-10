package io.github.sixzleo.tabfold.projection;

import android.content.Context;
import android.os.SystemClock;

/**
 * 只在启动时用 root 写一次权限（无障碍 / 悬浮窗 / 通知），
 * 运行时的「手机端助手」仍然走原版的 Shizuku / 无线调试配对，不再反复调用 su。
 */
public final class RootBootstrap {
    private static volatile long lastAt;

    public static void ensure(final Context context) { ensure(context, false); }

    public static void ensure(final Context context, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && now - lastAt < 300000) return;
        lastAt = now;
        final String pkg = context.getPackageName();
        final String svc = pkg + "/" + pkg + ".ProjectionService";
        new Thread(() -> {
            String script =
                    "settings put secure accessibility_enabled 1; "
                    + "CUR=$(settings get secure enabled_accessibility_services); "
                    + "[ \"$CUR\" = \"null\" ] && CUR=\"\"; "
                    + "case \"$CUR\" in *" + svc + "*) ;; *) settings put secure enabled_accessibility_services \"${CUR:+$CUR:}" + svc + "\" ;; esac; "
                    + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow; "
                    + "pm grant " + pkg + " android.permission.POST_NOTIFICATIONS 2>/dev/null";
            Process p = null;
            try {
                p = new ProcessBuilder("su", "-c", script).redirectErrorStream(true).start();
                p.waitFor();
            } catch (Exception ignored) {
            } finally {
                if (p != null) p.destroy();
            }
        }).start();
    }
}
