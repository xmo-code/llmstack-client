package com.llmstack.client.core;

/**
 * 客户端自身设置，持久化到 workDir/config/client.json。
 * 后端配置（models.json）由 ConfigManager 管理。
 */
public class ClientSettings {
    public String theme = "light";      // light | dark | auto
    public boolean autoStart = true;    // 启动时是否自动拉起后端服务
    public String language = "zh-CN";
    public String proxyType = "none";   // none | http
    public String proxyAddress = "";    // host:port
}
