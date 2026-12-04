package com.seekstars.muselauncher;

import org.json.JSONObject;

/**
 * 代理节点实体（来自订阅链接或单条节点链接，供内置 mihomo 核心使用）。
 */
public final class ProxyNode {
    public String name;
    public String type;
    public String server;
    public int port;
    /** 完整 mihomo proxies 列表项 YAML（以 "  - " 开头，可单行或多行） */
    public String yamlBlock;
    public static final int DELAY_UNTESTED = -1;
    public static final int DELAY_TIMEOUT = 0;
    /** 兼容值：部分调用方用 -2 表示超时，与 0 等价处理 */
    public static final int DELAY_TIMEOUT_ALT = -2;

    /** 测速延迟（ms）：-1 未测，0（或 -2）超时/不可达，>0 延迟毫秒 */
    public int delayMs = DELAY_UNTESTED;

    public ProxyNode(String name, String type, String server, int port, String yamlBlock) {
        this.name = name != null ? name : "";
        this.type = type != null ? type : "";
        this.server = server != null ? server : "";
        this.port = port;
        this.yamlBlock = yamlBlock != null ? yamlBlock : "";
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("type", type);
            o.put("server", server);
            o.put("port", port);
            o.put("yamlBlock", yamlBlock);
            o.put("delayMs", delayMs);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static ProxyNode fromJson(JSONObject o) {
        if (o == null) return null;
        String name = o.optString("name", "").trim();
        String yaml = o.optString("yamlBlock", "");
        if (name.isEmpty() || yaml.isEmpty()) return null;
        ProxyNode n = new ProxyNode(
                name,
                o.optString("type", ""),
                o.optString("server", ""),
                o.optInt("port", 0),
                yaml);
        n.delayMs = o.optInt("delayMs", -1);
        return n;
    }

    /** 已测通 */
    public boolean isAlive() {
        return delayMs > 0;
    }

    /** 还没测过速 */
    public boolean isUntested() {
        return delayMs == DELAY_UNTESTED;
    }

    /** 测过但超时/不可达 */
    public boolean isTimedOut() {
        return delayMs <= 0 && delayMs != DELAY_UNTESTED;
    }

    private static final String[] INFO_NODE_KEYWORDS = {
            "到期", "过期", "剩余", "流量", "已用", "重置", "套餐", "官网", "网址",
            "更新订阅", "公告", "通知", "客服", "群组", "电报", "防失联", "失联", "返利",
            "expire", "traffic", "remaining", "website", "official", "notice", "telegram", "support"
    };

    /** 是否为机场信息占位节点（如「到期时间：不限时」「已用：70G」），自动分配时优先跳过 */
    public boolean isInfoNode() {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String kw : INFO_NODE_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    public String delayLabel() {
        if (isAlive()) return delayMs + "ms";
        if (isTimedOut()) return "超时";
        return "";
    }
}
