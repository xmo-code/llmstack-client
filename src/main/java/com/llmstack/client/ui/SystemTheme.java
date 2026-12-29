package com.llmstack.client.ui;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * 探测系统是否处于深色主题（仅 Windows 实现了注册表查询，其它平台默认浅色）。
 */
public final class SystemTheme {
    private SystemTheme() {
    }

    public static boolean isDark() {
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (!os.contains("win")) {
                return false;
            }
            Process p = new ProcessBuilder("reg", "query",
                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                    "/v", "AppsUseLightTheme")
                    .redirectErrorStream(true)
                    .start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor(1, TimeUnit.SECONDS);
            return out.contains("0x0");
        } catch (Exception e) {
            return false;
        }
    }
}
