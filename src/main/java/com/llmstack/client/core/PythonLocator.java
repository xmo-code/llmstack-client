package com.llmstack.client.core;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 定位 Python 解释器：
 * 1. 系统属性/环境变量 llmstack.python / LLMSTACK_PYTHON
 * 2. 随安装包分发的嵌入式 Python（<appDir>/python-embed）
 * 3. 工作目录下的嵌入式 Python（workDir/python/embed）
 * 4. PATH 中的 python3 / pythonw.exe / python.exe
 */
public final class PythonLocator {
    private PythonLocator() {
    }

    public static Path locate(Path appDir, Path workDir) {
        String override = firstNonBlank(System.getProperty("llmstack.python"), System.getenv("LLMSTACK_PYTHON"));
        if (override != null) {
            Path p = Path.of(override);
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath();
            }
        }

        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");

        List<Path> candidates = new ArrayList<>();
        if (appDir != null) {
            addCandidates(candidates, appDir.resolve("python-embed"), win);
        }
        addCandidates(candidates, workDir.resolve("python").resolve("embed"), win);
        addCandidates(candidates, workDir.resolve("python-embed"), win);
        for (Path c : candidates) {
            if (Files.isRegularFile(c)) {
                return c.toAbsolutePath();
            }
        }

        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            String[] names = win ? new String[]{"pythonw.exe", "python.exe"} : new String[]{"python3", "python"};
            for (String dir : pathEnv.split(File.pathSeparator)) {
                if (dir == null || dir.isBlank()) {
                    continue;
                }
                for (String n : names) {
                    Path p = Path.of(dir.trim(), n);
                    if (Files.isRegularFile(p)) {
                        return p.toAbsolutePath();
                    }
                }
            }
        }
        return null;
    }

    private static void addCandidates(List<Path> list, Path dir, boolean win) {
        if (win) {
            list.add(dir.resolve("pythonw.exe"));
            list.add(dir.resolve("python.exe"));
        } else {
            list.add(dir.resolve("bin").resolve("python3"));
            list.add(dir.resolve("python3"));
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        if (b != null && !b.isBlank()) {
            return b;
        }
        return null;
    }
}
