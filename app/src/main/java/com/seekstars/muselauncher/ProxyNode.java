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
    /** 来源订阅名（多订阅管理用）；手动添加或旧数据为空串 */
    public String sourceName = "";

    public static final String REGION_HK = "HK";
    public static final String REGION_TW = "TW";
    public static final String REGION_JP = "JP";
    public static final String REGION_SG = "SG";
    public static final String REGION_US = "US";
    public static final String REGION_EU = "EU";
    public static final String REGION_OTHER = "OTHER";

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
            o.put("sourceName", sourceName != null ? sourceName : "");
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
        n.sourceName = o.optString("sourceName", "");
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

    /** 地区规则：{地区, 双/三字母代码（按单词边界匹配）, 关键词（包含匹配）}，按顺序取第一个命中 */
    private static final String[][][] REGION_RULES = {
            {{REGION_HK}, {"HK", "HKG"}, {"香港", "港", "HONG KONG", "HONGKONG", "\uD83C\uDDED\uD83C\uDDF0"}},
            {{REGION_TW}, {"TW", "TWN"}, {"台湾", "臺灣", "台灣", "台北", "新北", "TAIWAN", "TAIPEI",
                    "\uD83C\uDDF9\uD83C\uDDFC"}},
            {{REGION_JP}, {"JP", "JPN"}, {"日本", "东京", "東京", "大阪", "JAPAN", "TOKYO", "OSAKA",
                    "\uD83C\uDDEF\uD83C\uDDF5"}},
            {{REGION_SG}, {"SG", "SGP"}, {"新加坡", "狮城", "獅城", "SINGAPORE", "\uD83C\uDDF8\uD83C\uDDEC"}},
            {{REGION_US}, {"US", "USA"}, {"美国", "美國", "洛杉矶", "硅谷", "西雅图", "圣何塞", "纽约", "芝加哥",
                    "UNITED STATES", "AMERICA", "LOS ANGELES", "SAN JOSE", "SEATTLE", "NEW YORK", "CHICAGO",
                    "\uD83C\uDDFA\uD83C\uDDF8"}},
            {{REGION_EU}, {"EU", "UK", "GB", "DE", "FR", "NL"}, {"欧洲", "歐洲", "英国", "英國", "德国", "德國",
                    "法国", "法國", "荷兰", "荷蘭", "伦敦", "法兰克福", "巴黎", "阿姆斯特丹", "EUROPE",
                    "UNITED KINGDOM", "GERMANY", "FRANCE", "NETHERLANDS", "LONDON", "FRANKFURT", "PARIS",
                    "AMSTERDAM", "\uD83C\uDDEC\uD83C\uDDE7", "\uD83C\uDDE9\uD83C\uDDEA",
                    "\uD83C\uDDEB\uD83C\uDDF7", "\uD83C\uDDF3\uD83C\uDDF1", "\uD83C\uDDEA\uD83C\uDDFA"}},
    };

    /** 按节点名推断地区：HK / TW / JP / SG / US / EU，识别不出返回 OTHER。 */
    public static String inferRegion(String name) {
        if (name == null || name.trim().isEmpty()) return REGION_OTHER;
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        for (String[][] rule : REGION_RULES) {
            for (String kw : rule[2]) {
                if (upper.contains(kw)) return rule[0][0];
            }
        }
        for (String[][] rule : REGION_RULES) {
            for (String code : rule[1]) {
                if (containsCode(upper, code)) return rule[0][0];
            }
        }
        return REGION_OTHER;
    }

    /** 代码前后都不是英文字母才算命中，避免 RUSSIA 命中 US、DENVER 命中 DE。 */
    private static boolean containsCode(String upper, String code) {
        int from = 0;
        while (true) {
            int i = upper.indexOf(code, from);
            if (i < 0) return false;
            int end = i + code.length();
            boolean leftOk = i == 0 || !isAsciiLetter(upper.charAt(i - 1));
            boolean rightOk = end >= upper.length() || !isAsciiLetter(upper.charAt(end));
            if (leftOk && rightOk) return true;
            from = i + 1;
        }
    }

    private static boolean isAsciiLetter(char c) {
        return c >= 'A' && c <= 'Z';
    }

    public String region() {
        return inferRegion(name);
    }
}
