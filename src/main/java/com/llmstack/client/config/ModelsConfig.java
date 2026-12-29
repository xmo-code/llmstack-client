package com.llmstack.client.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与 llmstack/config/models.json 对应的配置模型。
 */
public class ModelsConfig {
    public Listen listen = new Listen();
    public String api_key = "";
    public Map<String, Upstream> upstreams = new LinkedHashMap<>();
    public Map<String, String> aliases = new LinkedHashMap<>();
    public List<RouteRule> rules = new ArrayList<>();
    public String default_alias = "fast";
    public Timeouts timeouts = new Timeouts();
    public String stats_db = "stats.db";

    public static class Listen {
        public String host = "0.0.0.0";
        public int port = 8080;
    }

    public static class Upstream {
        public List<String> base_urls = new ArrayList<>();
        public String api_key = "";
        public String model = "";
    }

    public static class RouteRule {
        public String alias = "";
        public List<String> patterns = new ArrayList<>();
    }

    public static class Timeouts {
        public int connect = 5;
        public int read = 600;
    }
}
