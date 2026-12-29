package com.llmstack.client.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与 llmstack/config/models.json 对应的配置模型。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ModelsConfig {
    public Listen listen = new Listen();
    public String api_key = "";
    public Map<String, Upstream> upstreams = new LinkedHashMap<>();
    public Map<String, String> aliases = new LinkedHashMap<>();
    public List<RouteRule> rules = new ArrayList<>();
    public String default_alias = "fast";
    public Timeouts timeouts = new Timeouts();
    public Routing routing = new Routing();
    public String stats_db = "stats.db";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Listen {
        public String host = "127.0.0.1";
        public int port = 8080;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Upstream {
        public List<String> base_urls = new ArrayList<>();
        public String api_key = "";
        public String model = "";
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RouteRule {
        public String alias = "";
        public List<String> patterns = new ArrayList<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Timeouts {
        public int connect = 5;
        public int read = 600;
    }

    /** corp/auto 自动路由参数：长上下文阈值与工具调用目标别名。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Routing {
        public int longctx_tokens = 24000;
        public String tool_alias = "coder";
        public String longctx_alias = "longctx";
    }

    /**
     * 归一化：JSON 里显式写 null 的字段用默认值补齐，避免启动 NPE。
     * 加载后必须调用；返回 this 便于链式使用。
     */
    public ModelsConfig normalize() {
        if (listen == null) listen = new Listen();
        if (listen.host == null || listen.host.isBlank()) listen.host = "127.0.0.1";
        if (listen.port < 1 || listen.port > 65535) listen.port = 8080;
        if (api_key == null) api_key = "";
        if (upstreams == null) upstreams = new LinkedHashMap<>();
        upstreams.values().removeIf(u -> u == null);
        for (Upstream u : upstreams.values()) {
            if (u.base_urls == null) u.base_urls = new ArrayList<>();
            u.base_urls.removeIf(s -> s == null || s.isBlank());
            if (u.api_key == null) u.api_key = "";
            if (u.model == null) u.model = "";
        }
        if (aliases == null) aliases = new LinkedHashMap<>();
        aliases.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        if (rules == null) rules = new ArrayList<>();
        rules.removeIf(r -> r == null);
        for (RouteRule r : rules) {
            if (r.alias == null) r.alias = "";
            if (r.patterns == null) r.patterns = new ArrayList<>();
            r.patterns.removeIf(p -> p == null || p.isBlank());
        }
        if (default_alias == null || default_alias.isBlank()) default_alias = "fast";
        if (timeouts == null) timeouts = new Timeouts();
        if (timeouts.connect <= 0) timeouts.connect = 5;
        if (timeouts.read <= 0) timeouts.read = 600;
        if (routing == null) routing = new Routing();
        if (routing.longctx_tokens <= 0) routing.longctx_tokens = 24000;
        if (routing.tool_alias == null || routing.tool_alias.isBlank()) routing.tool_alias = "coder";
        if (routing.longctx_alias == null || routing.longctx_alias.isBlank()) routing.longctx_alias = "longctx";
        if (stats_db == null || stats_db.isBlank()) stats_db = "stats.db";
        return this;
    }
}
