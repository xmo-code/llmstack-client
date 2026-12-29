package com.llmstack.client.core;

import com.llmstack.client.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class SettingsStore {
    private final Path file;

    public SettingsStore(Path file) {
        this.file = file;
    }

    public Path file() {
        return file;
    }

    public ClientSettings load() {
        try {
            if (Files.exists(file)) {
                ClientSettings s = Json.MAPPER.readValue(file.toFile(), ClientSettings.class);
                if (s != null) {
                    return s;
                }
            }
        } catch (Exception ignored) {
            // 配置损坏时回落到默认值
        }
        return new ClientSettings();
    }

    public void save(ClientSettings settings) {
        try {
            Files.createDirectories(file.getParent());
            Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), settings);
        } catch (IOException e) {
            throw new RuntimeException("保存客户端设置失败: " + e.getMessage(), e);
        }
    }
}
