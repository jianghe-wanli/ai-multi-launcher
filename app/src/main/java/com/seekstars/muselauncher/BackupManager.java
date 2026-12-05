package com.seekstars.muselauncher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 配置备份与恢复（纯 Java，可单元测试）。
 *
 * 只导出账号设定与群聊设定，不含任何敏感信息：
 * - 代理地址里的 user:pass@ 凭据会被剥离；
 * - 不导出机场订阅地址、节点池、快捷方式令牌、登录 Cookie；
 * - 不导出群消息、网页会话绑定与同步游标。
 */
public final class BackupManager {

    public static final String FORMAT = "muse-launcher-backup";
    public static final int VERSION = 1;

    public static final String ERROR_EMPTY = "empty";
    public static final String ERROR_INVALID_JSON = "invalid_json";
    public static final String ERROR_WRONG_FORMAT = "wrong_format";
    public static final String ERROR_UNSUPPORTED_VERSION = "unsupported_version";

    private BackupManager() {
    }

    /** 导入解析结果；error 非 null 时 accounts / rooms 为空 */
    public static final class BackupPayload {
        public final List<Account> accounts = new ArrayList<>();
        public final List<TeamChatModels.TeamRoom> rooms = new ArrayList<>();
        public String error;

        public boolean isValid() {
            return error == null;
        }

        public boolean isEmpty() {
            return accounts.isEmpty() && rooms.isEmpty();
        }
    }

    public static String exportJson(List<Account> accounts, List<TeamChatModels.TeamRoom> rooms) {
        JSONObject root = new JSONObject();
        try {
            root.put("format", FORMAT);
            root.put("version", VERSION);
            root.put("exportedAt", System.currentTimeMillis());
            JSONArray accArr = new JSONArray();
            if (accounts != null) {
                for (Account a : accounts) {
                    if (a != null) accArr.put(accountToJson(a));
                }
            }
            root.put("accounts", accArr);
            JSONArray roomArr = new JSONArray();
            if (rooms != null) {
                for (TeamChatModels.TeamRoom r : rooms) {
                    if (r != null) roomArr.put(roomToJson(r));
                }
            }
            root.put("rooms", roomArr);
            return root.toString(2);
        } catch (Exception e) {
            return root.toString();
        }
    }

    /** 解析备份 JSON；任何非法输入都返回带 error 的结果，不抛异常。损坏的单条账号/群会被跳过。 */
    public static BackupPayload importJson(String json) {
        BackupPayload out = new BackupPayload();
        if (json == null || json.trim().isEmpty()) {
            out.error = ERROR_EMPTY;
            return out;
        }
        JSONObject root;
        try {
            root = new JSONObject(json.trim());
        } catch (Exception e) {
            out.error = ERROR_INVALID_JSON;
            return out;
        }
        if (!FORMAT.equals(root.optString("format", ""))) {
            out.error = ERROR_WRONG_FORMAT;
            return out;
        }
        int version = root.optInt("version", 0);
        if (version < 1 || version > VERSION) {
            out.error = ERROR_UNSUPPORTED_VERSION;
            return out;
        }
        JSONArray accArr = root.optJSONArray("accounts");
        if (accArr != null) {
            List<Account> parsed = AccountJsonCodec.fromJsonOrNull(accArr.toString());
            if (parsed != null) {
                for (Account a : parsed) {
                    if (a.id <= 0 || a.name == null || a.name.trim().isEmpty()) continue;
                    a.name = a.name.trim();
                    // 图片头像文件与快捷方式令牌不随备份迁移
                    a.hasImage = false;
                    a.shortcutToken = null;
                    a.proxy = sanitizeProxy(a.proxy);
                    out.accounts.add(a);
                }
            }
        }
        JSONArray roomArr = root.optJSONArray("rooms");
        if (roomArr != null) {
            for (int i = 0; i < roomArr.length(); i++) {
                TeamChatModels.TeamRoom r = TeamChatModels.TeamRoom.fromJson(roomArr.optJSONObject(i));
                if (r == null) continue;
                r.messages.clear();
                r.accountThreadUrls.clear();
                r.accountLastSeenMsgId.clear();
                r.taskBoard.clear();
                out.rooms.add(r);
            }
        }
        return out;
    }

    /**
     * 剥离地址里的 user:pass@ 凭据（支持带或不带 scheme 的代理地址），其余部分原样保留。
     * 例：socks5://u:p@1.2.3.4:1080 → socks5://1.2.3.4:1080
     */
    public static String sanitizeProxy(String proxy) {
        if (proxy == null) return "";
        String p = proxy.trim();
        if (p.isEmpty()) return "";
        int schemeEnd = p.indexOf("://");
        int authStart = schemeEnd >= 0 ? schemeEnd + 3 : 0;
        int authEnd = p.length();
        for (int i = authStart; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authEnd = i;
                break;
            }
        }
        int at = p.lastIndexOf('@', authEnd - 1);
        if (at < authStart) return p;
        return p.substring(0, authStart) + p.substring(at + 1);
    }

    /**
     * 把备份里的群成员配置换成本机账号 id（oldId -> newId）。
     * 映射里没有的账号会被移出成员表；总管不在映射里时置为 -1，由群聊模块按现有账号补齐。
     */
    public static TeamChatModels.TeamConfig remapConfig(
            TeamChatModels.TeamConfig src, Map<Long, Long> idMap) {
        TeamChatModels.TeamConfig out = new TeamChatModels.TeamConfig();
        if (src == null) return out;
        out.enforceHandoffContract = src.enforceHandoffContract;
        out.enableReviewerRound = src.enableReviewerRound;
        Long chief = idMap != null ? idMap.get(src.chiefAccountId) : null;
        out.chiefAccountId = chief != null ? chief : -1L;
        for (TeamChatModels.TeamMember m : src.members) {
            Long mapped = idMap != null ? idMap.get(m.accountId) : null;
            if (mapped == null || out.findMember(mapped) != null) continue;
            out.members.add(new TeamChatModels.TeamMember(
                    mapped, m.role, m.roleLabel, m.instruction, m.enabled));
        }
        return out;
    }

    private static JSONObject accountToJson(Account a) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", a.id);
        o.put("name", a.name != null ? a.name : "");
        o.put("siteId", a.siteId != null ? a.siteId : SitePreset.ID_MUSE);
        o.put("url", sanitizeProxy(a.effectiveUrl()));
        o.put("avatar", a.avatar != null ? a.avatar : "");
        o.put("proxy", sanitizeProxy(a.proxy));
        o.put("nodeMode", a.nodeMode != null ? a.nodeMode : Account.NODE_MODE_PROXY);
        o.put("nodeName", a.nodeName != null ? a.nodeName : "");
        JSONArray tags = new JSONArray();
        if (a.tags != null) {
            for (String t : a.tags) tags.put(t);
        }
        o.put("tags", tags);
        return o;
    }

    private static JSONObject roomToJson(TeamChatModels.TeamRoom r) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", r.id);
        o.put("name", r.name);
        o.put("brief", r.brief);
        o.put("sharedMemory", r.sharedMemory);
        JSONArray pins = new JSONArray();
        for (String p : r.pinnedFacts) pins.put(p);
        o.put("pinnedFacts", pins);
        o.put("contextBudgetMode", r.contextBudgetMode);
        o.put("threadIsolationMode", r.threadIsolationMode);
        o.put("autonomousChief", r.autonomousChief);
        o.put("maxAutonomousSteps", r.maxAutonomousSteps);
        o.put("allowDynamicRoleAssign", r.allowDynamicRoleAssign);
        o.put("config", (r.config != null ? r.config : new TeamChatModels.TeamConfig()).toJson());
        return o;
    }
}
