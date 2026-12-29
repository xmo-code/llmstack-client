package com.llmstack.client.config;

import com.llmstack.client.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 管理 workDir/config/models.json：加载 / 保存 / 提供当前配置对象。
 */
public class ConfigManager {
    private final Path path;
    private ModelsConfig config = new ModelsConfig();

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

    public void load() {
        try {
            if (Files.exists(path)) {
                ModelsConfig loaded = Json.MAPPER.readValue(path.toFile(), ModelsConfig.class);
                if (loaded != null) {
                    config = loaded;
                }
            }
        } catch (Exception e) {
            // 配置解析失败时使用默认值，避免客户端直接启动失败
            config = new ModelsConfig();
        }
    }

    public void save() {
        try {
            Files.createDirectories(path.getParent());
            Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), config);
        } catch (IOException e) {
            throw new RuntimeException("保存 models.json 失败: " + e.getMessage(), e);
        }
    }
}
