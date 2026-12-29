package com.llmstack.client.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * 启动时把 classpath 中的 backend 资源（llmstack Python 代码 + kb_bridge.py）
 * 解压到工作目录，保证客户端开箱可用。
 */
public final class ResourceExtractor {
    private ResourceExtractor() {
    }

    public static void extractBackend(Class<?> anchor, Path workDir) throws IOException {
        Path destRoot = workDir.resolve("backend");
        Files.createDirectories(destRoot);

        Path codeLocation;
        try {
            codeLocation = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | RuntimeException e) {
            throw new IOException("无法定位程序位置: " + e.getMessage(), e);
        }

        if (Files.isDirectory(codeLocation)) {
            // 开发模式：classpath 是 target/classes 目录
            Path src = codeLocation.resolve("backend");
            if (Files.isDirectory(src)) {
                copyTree(src, destRoot);
            }
        } else if (Files.isRegularFile(codeLocation)) {
            // 打包运行：从 jar 中解出 backend/ 前缀的资源
            if (!codeLocation.toString().toLowerCase().endsWith(".jar")) {
                return;
            }
            try (JarFile jar = new JarFile(codeLocation.toFile())) {
                Enumeration<JarEntry> entries = jar.entries();
                boolean any = false;
                while (entries.hasMoreElements()) {
                    JarEntry e = entries.nextElement();
                    String name = e.getName();
                    if (!name.startsWith("backend/") || e.isDirectory()) {
                        continue;
                    }
                    if (name.contains("__pycache__") || name.endsWith(".pyc")) {
                        continue;
                    }
                    Path out = workDir.resolve(name);
                    Files.createDirectories(out.getParent());
                    try (InputStream in = jar.getInputStream(e)) {
                        Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                        any = true;
                    }
                }
                if (any) {
                    Files.writeString(destRoot.resolve(".version"), "1.0.0");
                }
            }
        }
    }

    private static void copyTree(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                String relStr = src.relativize(p).toString();
                if (relStr.contains("__pycache__") || relStr.endsWith(".pyc")) {
                    continue;
                }
                Path out = dst.resolve(relStr);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(p, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
