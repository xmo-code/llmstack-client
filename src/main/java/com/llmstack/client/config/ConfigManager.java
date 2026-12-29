package com.llmstack.client.config;

import com.llmstack.client.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 管理 workDir/config/models.json：加载 / 保存 / 提供当前配置对象。
 */
public class ConfigManager {
    private final Path path;
    private ModelsConfig config = new ModelsConfig();
    private String loadWarning = "";

    public ConfigManager(Path path) {
        this.path = path;
        load();
    }

    public Path path() {
        return path;
    }

    public ModelsConfig get() {
        return config;
    }

    /** 配置损坏时的人话提示（空串表示正常），供 UI 展示。 */
    public String loadWarning() {
        return loadWarning;
    }

    public void load() {
        loadWarning = "";
        if (!Files.exists(path)) {
            config = new ModelsConfig().normalize();
            return;
        }
        try {
            ModelsConfig loaded = Json.MAPPER.readValue(path.toFile(), ModelsConfig.class);
            // 文件内容为 JSON null 时 Jackson 返回 null，按损坏处理
            if (loaded == null) {
                throw new IOException("models.json 内容为空");
            }
            config = loaded.normalize();
        } catch (Exception e) {
            // 先备份损坏的原文件再回落默认值，避免下次保存把原配置（含 api_key）覆盖没
            Path bak = backupCorrupt(path);
            loadWarning = "models.json 解析失败，已回落默认配置"
                    + (bak != null ? "，原文件备份为 " + bak.getFileName() : "");
            config = new ModelsConfig().normalize();
        }
    }

    /** 把损坏文件复制为同目录 .bak（已存在则加时间戳），失败返回 null。 */
    static Path backupCorrupt(Path file) {
        try {
            Path bak = file.resolveSibling(file.getFileName() + ".bak");
            if (Files.exists(bak)) {
                bak = file.resolveSibling(file.getFileName() + "." + System.currentTimeMillis() + ".bak");
            }
            Files.copy(file, bak, StandardCopyOption.COPY_ATTRIBUTES);
            return bak;
        } catch (Exception ignored) {
            return null;
        }
    }

    public void save() {
        try {
            Files.createDirectories(path.getParent());
            Json.MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValue(path.toFile(), config.normalize());
        } catch (IOException e) {
            throw new RuntimeException("保存 models.json 失败: " + e.getMessage(), e);
        }
    }
}
