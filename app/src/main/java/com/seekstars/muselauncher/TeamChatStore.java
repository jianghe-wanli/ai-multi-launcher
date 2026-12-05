package com.seekstars.muselauncher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * AI 团队群聊持久化仓库（团队角色配置 + 群聊消息历史，支持 JVM 单元测试）。
 */
public final class TeamChatStore {

    private static final String PREF = "ai_launcher_team_chat";
    private static final String KEY_CONFIG = "team_config_json";
    private static final String KEY_MESSAGES = "team_messages_json";
    private static final int MAX_MESSAGES = 120;

    private final KeyValueStore kv;
    private TeamChatModels.TeamConfig config = new TeamChatModels.TeamConfig();
    private final List<TeamChatModels.TeamMessage> messages = new ArrayList<>();
    private long nextMsgId = 1L;

    public TeamChatStore(Context ctx) {
        this(new SharedPreferencesStore(ctx, PREF));
    }

    TeamChatStore(KeyValueStore kv) {
        this.kv = kv;
        load();
    }

    private synchronized void load() {
        String cfgRaw = kv.getString(KEY_CONFIG, null);
        if (cfgRaw != null && !cfgRaw.trim().isEmpty()) {
            try {
                config = TeamChatModels.TeamConfig.fromJson(new JSONObject(cfgRaw));
            } catch (Exception ignored) {
                config = new TeamChatModels.TeamConfig();
            }
        }
        messages.clear();
        String msgRaw = kv.getString(KEY_MESSAGES, null);
        if (msgRaw != null && !msgRaw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(msgRaw);
                for (int i = 0; i < arr.length(); i++) {
                    TeamChatModels.TeamMessage m = TeamChatModels.TeamMessage.fromJson(arr.optJSONObject(i));
                    if (m != null) {
                        messages.add(m);
                        if (m.id >= nextMsgId) nextMsgId = m.id + 1;
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized void saveConfigLocked() {
        kv.putString(KEY_CONFIG, config.toJson().toString());
    }

    private synchronized void saveMessagesLocked() {
        JSONArray arr = new JSONArray();
        for (TeamChatModels.TeamMessage m : messages) arr.put(m.toJson());
        kv.putString(KEY_MESSAGES, arr.toString());
    }

    public synchronized TeamChatModels.TeamConfig getConfig() {
        return config;
    }

    /**
     * 根据当前账号列表自动初始化或清理失效账号，保证首次打开群聊就有可用的「1 总管 + 多专员」配置。
     */
    public synchronized TeamChatModels.TeamConfig ensureConfigForAccounts(List<Account> accounts) {
        if (accounts == null || accounts.isEmpty()) return config;
        Set<Long> validIds = new HashSet<>();
        for (Account a : accounts) validIds.add(a.id);

        boolean changed = false;
        // 清理已删除账号
        for (int i = config.members.size() - 1; i >= 0; i--) {
            if (!validIds.contains(config.members.get(i).accountId)) {
                config.members.remove(i);
                changed = true;
            }
        }
        if (config.chiefAccountId <= 0 || !validIds.contains(config.chiefAccountId)) {
            config.chiefAccountId = accounts.get(0).id;
            changed = true;
        }

        // 若还没有任何专员且有 >=2 个账号，按默认角色自动配好前几个账号（最多 5 个专员）
        if (config.members.isEmpty() && accounts.size() >= 2) {
            String[] presets = {
                    TeamChatModels.ROLE_RESEARCH,
                    TeamChatModels.ROLE_EXECUTION,
                    TeamChatModels.ROLE_REVIEWER,
                    TeamChatModels.ROLE_STRATEGY,
                    TeamChatModels.ROLE_CREATIVE
            };
            int roleIdx = 0;
            for (Account a : accounts) {
                if (a.id == config.chiefAccountId) continue;
                if (roleIdx >= presets.length) break;
                String r = presets[roleIdx++];
                config.members.add(new TeamChatModels.TeamMember(
                        a.id, r, TeamChatModels.defaultRoleLabel(r), "", true));
            }
            changed = true;
        }
        if (changed) saveConfigLocked();
        return config;
    }

    public synchronized void saveConfig(TeamChatModels.TeamConfig newConfig) {
        if (newConfig == null) return;
        this.config = newConfig;
        saveConfigLocked();
    }

    public synchronized List<TeamChatModels.TeamMessage> listMessages() {
        return Collections.unmodifiableList(new ArrayList<>(messages));
    }

    public synchronized TeamChatModels.TeamMessage addMessage(
            String senderType, long accountId, String senderName,
            String roleLabel, String siteId, String content) {
        TeamChatModels.TeamMessage m = new TeamChatModels.TeamMessage(
                nextMsgId++, senderType, accountId, senderName, roleLabel, siteId, content,
                System.currentTimeMillis());
        if (TeamChatModels.SENDER_SPECIALIST.equals(senderType)) {
            TeamOrchestrator.HandoffCheck hc = TeamOrchestrator.checkHandoffContract(content);
            m.handoffComplete = hc.complete;
            m.approvalNote = hc.approvalNote;
        }
        messages.add(m);
        while (messages.size() > MAX_MESSAGES) {
            messages.remove(0);
        }
        saveMessagesLocked();
        return m;
    }

    public synchronized void clearMessages() {
        messages.clear();
        saveMessagesLocked();
    }
}
