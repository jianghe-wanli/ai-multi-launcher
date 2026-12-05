package com.seekstars.muselauncher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI 团队群聊持久化仓库：多群（每群独立的成员配置、消息、群背景、群记忆板、网页会话绑定），
 * 支持 JVM 单元测试。不带 roomId 的旧接口一律作用于当前群。
 */
public final class TeamChatStore {

    private static final String PREF = "ai_launcher_team_chat";
    /** v1.6.0 单群数据；迁移后保留不动，作为备份 */
    private static final String KEY_CONFIG = "team_config_json";
    private static final String KEY_MESSAGES = "team_messages_json";
    private static final String KEY_ROOMS = "team_rooms_json";
    private static final String KEY_CURRENT_ROOM = "team_current_room_id";
    private static final int MAX_MESSAGES = 120;
    /** 压缩进群记忆板时回看的最近轮数 */
    private static final int COMPRESS_ROUNDS = 6;

    private final KeyValueStore kv;
    private final List<TeamChatModels.TeamRoom> rooms = new ArrayList<>();
    private long currentRoomId = -1L;
    private long nextRoomId = 1L;
    private long nextMsgId = 1L;

    public TeamChatStore(Context ctx) {
        this(new SharedPreferencesStore(ctx, PREF));
    }

    TeamChatStore(KeyValueStore kv) {
        this.kv = kv;
        load();
    }

    private synchronized void load() {
        rooms.clear();
        String roomsRaw = kv.getString(KEY_ROOMS, null);
        if (roomsRaw != null && !roomsRaw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(roomsRaw);
                Set<Long> seen = new HashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    TeamChatModels.TeamRoom r = TeamChatModels.TeamRoom.fromJson(arr.optJSONObject(i));
                    if (r != null && seen.add(r.id)) rooms.add(r);
                }
            } catch (Exception ignored) {
            }
        }
        boolean dirty = false;
        if (rooms.isEmpty()) {
            rooms.add(migrateLegacyRoom());
            dirty = true;
        }
        for (TeamChatModels.TeamRoom r : rooms) {
            if (r.id >= nextRoomId) nextRoomId = r.id + 1;
            for (TeamChatModels.TeamMessage m : r.messages) {
                if (m.id >= nextMsgId) nextMsgId = m.id + 1;
            }
            // 游标指向的消息可能已被清空或挤出，消息 id 不能回退到游标以下，否则新消息会被当成已读
            for (Long seen : r.accountLastSeenMsgId.values()) {
                if (seen >= nextMsgId) nextMsgId = seen + 1;
            }
        }
        currentRoomId = kv.getLong(KEY_CURRENT_ROOM, -1L);
        if (findRoom(currentRoomId) == null) {
            currentRoomId = rooms.get(0).id;
            dirty = true;
        }
        if (dirty) saveLocked();
    }

    /** 把 v1.6.0 的单群配置与消息装进 1 号群；没有旧数据时得到一个空的默认群 */
    private TeamChatModels.TeamRoom migrateLegacyRoom() {
        TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(1L, TeamChatModels.DEFAULT_ROOM_NAME);
        String cfgRaw = kv.getString(KEY_CONFIG, null);
        if (cfgRaw != null && !cfgRaw.trim().isEmpty()) {
            try {
                room.config = TeamChatModels.TeamConfig.fromJson(new JSONObject(cfgRaw));
            } catch (Exception ignored) {
            }
        }
        String msgRaw = kv.getString(KEY_MESSAGES, null);
        if (msgRaw != null && !msgRaw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(msgRaw);
                for (int i = 0; i < arr.length(); i++) {
                    TeamChatModels.TeamMessage m = TeamChatModels.TeamMessage.fromJson(arr.optJSONObject(i));
                    if (m != null) room.messages.add(m);
                }
            } catch (Exception ignored) {
            }
        }
        if (!room.messages.isEmpty()) {
            long first = room.messages.get(0).timestampMs;
            long last = room.messages.get(room.messages.size() - 1).timestampMs;
            if (first > 0) room.createdAtMs = first;
            if (last > 0) room.updatedAtMs = last;
        }
        return room;
    }

    private void saveLocked() {
        JSONArray arr = new JSONArray();
        for (TeamChatModels.TeamRoom r : rooms) arr.put(r.toJson());
        Map<String, Object> values = new HashMap<>();
        values.put(KEY_ROOMS, arr.toString());
        values.put(KEY_CURRENT_ROOM, currentRoomId);
        kv.putAll(values);
    }

    private TeamChatModels.TeamRoom findRoom(long roomId) {
        for (TeamChatModels.TeamRoom r : rooms) {
            if (r.id == roomId) return r;
        }
        return null;
    }

    private TeamChatModels.TeamRoom current() {
        TeamChatModels.TeamRoom r = findRoom(currentRoomId);
        if (r == null) {
            r = rooms.get(0);
            currentRoomId = r.id;
        }
        return r;
    }

    private void touchAndSave(TeamChatModels.TeamRoom room) {
        room.updatedAtMs = System.currentTimeMillis();
        saveLocked();
    }

    // ───────── 群管理 ─────────

    /** 所有群（创建顺序）。返回的是仓库内的群对象，请通过本类的方法修改，不要直接改字段 */
    public synchronized List<TeamChatModels.TeamRoom> listRooms() {
        return Collections.unmodifiableList(new ArrayList<>(rooms));
    }

    public synchronized TeamChatModels.TeamRoom getRoom(long roomId) {
        return findRoom(roomId);
    }

    public synchronized long getCurrentRoomId() {
        return current().id;
    }

    /** 当前群；传入账号列表时顺带清理失效账号并补齐默认成员 */
    public synchronized TeamChatModels.TeamRoom getCurrentRoom(List<Account> accounts) {
        TeamChatModels.TeamRoom room = current();
        ensureRoomConfig(room, accounts);
        return room;
    }

    /** 切换当前群；roomId 不存在时不变 */
    public synchronized void setCurrentRoomId(long roomId) {
        if (findRoom(roomId) == null || roomId == currentRoomId) return;
        currentRoomId = roomId;
        saveLocked();
    }

    /** 按模板建群（不自动切换当前群）。brief 非空时覆盖模板自带的群背景 */
    public synchronized TeamChatModels.TeamRoom createRoom(
            String name, String templateId, String brief, List<Account> accounts) {
        TeamChatModels.TeamRoom room = TeamChatModels.buildTemplateRoom(nextRoomId++, templateId, name, accounts);
        if (brief != null && !brief.trim().isEmpty()) {
            room.brief = TeamChatModels.clip(brief, TeamChatModels.MAX_BRIEF_CHARS);
        }
        rooms.add(room);
        saveLocked();
        return room;
    }

    /**
     * 复制一个群的设定（成员配置、群背景、群记忆板、钉选、上下文设置）。
     * 不复制消息和网页会话绑定：新群从空白对话开始。源群不存在返回 null。
     */
    public synchronized TeamChatModels.TeamRoom duplicateRoom(long sourceRoomId, String newName) {
        TeamChatModels.TeamRoom src = findRoom(sourceRoomId);
        if (src == null) return null;
        String name = newName != null && !newName.trim().isEmpty() ? newName : src.name + " 副本";
        TeamChatModels.TeamRoom room = new TeamChatModels.TeamRoom(nextRoomId++, name);
        room.brief = src.brief;
        room.sharedMemory = src.sharedMemory;
        room.pinnedFacts.addAll(src.pinnedFacts);
        room.contextBudgetMode = src.contextBudgetMode;
        room.threadIsolationMode = src.threadIsolationMode;
        room.autonomousChief = src.autonomousChief;
        room.maxAutonomousSteps = src.maxAutonomousSteps;
        room.allowDynamicRoleAssign = src.allowDynamicRoleAssign;
        room.config = TeamChatModels.TeamConfig.fromJson(src.config.toJson());
        rooms.add(room);
        saveLocked();
        return room;
    }

    public synchronized void renameRoom(long roomId, String newName) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        String name = TeamChatModels.clip(newName, TeamChatModels.MAX_ROOM_NAME_CHARS);
        if (room == null || name.isEmpty()) return;
        room.name = name;
        touchAndSave(room);
    }

    /**
     * 删除群。删除的是当前群时切到剩下的第一个群；删除最后一个群时换成一个全新的空默认群，
     * 保证始终至少有一个群。roomId 不存在返回 false。
     */
    public synchronized boolean deleteRoom(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return false;
        rooms.remove(room);
        if (rooms.isEmpty()) {
            rooms.add(new TeamChatModels.TeamRoom(nextRoomId++, TeamChatModels.DEFAULT_ROOM_NAME));
        }
        if (currentRoomId == roomId) currentRoomId = rooms.get(0).id;
        saveLocked();
        return true;
    }

    // ───────── 群背景 / 群记忆板 / 上下文设置 ─────────

    /** 参数传 null 表示该项不改 */
    public synchronized void updateRoomBriefAndMemory(long roomId, String brief, String sharedMemory) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return;
        if (brief != null) room.brief = TeamChatModels.clip(brief, TeamChatModels.MAX_BRIEF_CHARS);
        if (sharedMemory != null) {
            room.sharedMemory = TeamChatModels.clip(sharedMemory, TeamChatModels.MAX_SHARED_MEMORY_CHARS);
        }
        touchAndSave(room);
    }

    /** 参数传 null 表示该项不改；无法识别的取值回落到默认（delta / per_room） */
    public synchronized void updateRoomContextSettings(
            long roomId, String contextBudgetMode, String threadIsolationMode) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return;
        if (contextBudgetMode != null) {
            room.contextBudgetMode = TeamChatModels.normalizeContextMode(contextBudgetMode);
        }
        if (threadIsolationMode != null) {
            room.threadIsolationMode = TeamChatModels.normalizeThreadMode(threadIsolationMode);
        }
        touchAndSave(room);
    }

    /** 把总管汇总里的记忆更新并入群记忆板（按行去重，超出预算时丢弃最旧的行）；返回最新的群记忆板 */
    public synchronized String appendSharedMemory(long roomId, String memoryUpdate) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return "";
        String merged = TeamOrchestrator.mergeMemory(
                room.sharedMemory, memoryUpdate, TeamChatModels.MAX_SHARED_MEMORY_CHARS);
        if (!merged.equals(room.sharedMemory)) {
            room.sharedMemory = merged;
            touchAndSave(room);
        }
        return room.sharedMemory;
    }

    public synchronized void pinMessageToMemory(long roomId, String snippet) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return;
        if (room.addPinnedFact(snippet)) touchAndSave(room);
    }

    public synchronized void clearPinnedFacts(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || room.pinnedFacts.isEmpty()) return;
        room.pinnedFacts.clear();
        touchAndSave(room);
    }

    /**
     * 把最近几轮「用户目标 → 结论」确定性地压缩成一行一条，并入群记忆板（不调用模型、不删消息）。
     * 每轮的结论取该轮最后一条总管消息，没有则取最后一条专员消息。返回最新的群记忆板。
     */
    public synchronized String compressHistoryToMemory(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return "";
        List<String[]> rounds = TeamOrchestrator.summarizeRounds(room.messages, COMPRESS_ROUNDS, 60, 160);
        StringBuilder sb = new StringBuilder();
        for (String[] r : rounds) {
            sb.append("· ").append(r[0]).append(" → ").append(r[1]).append('\n');
        }
        return appendSharedMemory(roomId, sb.toString());
    }

    // ───────── 每群 × 账号 的网页会话绑定 ─────────

    /** 未绑定返回空串 */
    public synchronized String getAccountThreadUrl(long roomId, long accountId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return "";
        String url = room.accountThreadUrls.get(accountId);
        return url != null ? url : "";
    }

    /** 绑定会话 URL；空串或非 http(s) 地址视为解绑 */
    public synchronized void setAccountThreadUrl(long roomId, long accountId, String url) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || accountId <= 0) return;
        String u = url != null ? url.trim() : "";
        String lower = u.toLowerCase(java.util.Locale.ROOT);
        boolean valid = lower.startsWith("https://") || lower.startsWith("http://");
        String prev = room.accountThreadUrls.get(accountId);
        if (valid) {
            if (u.equals(prev)) return;
            room.accountThreadUrls.put(accountId, u);
        } else {
            if (prev == null) return;
            room.accountThreadUrls.remove(accountId);
        }
        // 换了或解绑了网页会话，新会话里没有之前的内容，下次要重新全量同步
        if (prev != null) room.accountLastSeenMsgId.remove(accountId);
        touchAndSave(room);
    }

    public synchronized void clearAccountThreadUrls(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || (room.accountThreadUrls.isEmpty() && room.accountLastSeenMsgId.isEmpty())) return;
        room.accountThreadUrls.clear();
        room.accountLastSeenMsgId.clear();
        touchAndSave(room);
    }

    // ───────── 增量同步游标（每群 × 账号 已看到的最大消息 id）─────────

    /** 该账号在本群已看过的最大消息 id；从未同步过返回 0 */
    public synchronized long getAccountLastSeenMsgId(long roomId, long accountId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return 0L;
        Long v = room.accountLastSeenMsgId.get(accountId);
        return v != null ? v : 0L;
    }

    /** 把游标推进到 messageId；只进不退 */
    public synchronized void markAccountSeenUpTo(long roomId, long accountId, long messageId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || accountId <= 0 || messageId <= 0) return;
        Long prev = room.accountLastSeenMsgId.get(accountId);
        if (prev != null && prev >= messageId) return;
        room.accountLastSeenMsgId.put(accountId, messageId);
        touchAndSave(room);
    }

    /** 清掉本群所有账号的游标：下次给每个账号发消息时重新全量同步 */
    public synchronized void resetAccountSeenCursors(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || room.accountLastSeenMsgId.isEmpty()) return;
        room.accountLastSeenMsgId.clear();
        touchAndSave(room);
    }

    // ───────── 总管自主编排设置 / 任务板 / 动态任命 ─────────

    public synchronized void updateAutonomousSettings(
            long roomId, boolean autonomousChief, int maxSteps, boolean allowDynamicRoleAssign) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return;
        room.autonomousChief = autonomousChief;
        room.maxAutonomousSteps = TeamChatModels.clampAutonomousSteps(maxSteps);
        room.allowDynamicRoleAssign = allowDynamicRoleAssign;
        touchAndSave(room);
    }

    /**
     * 按标题（忽略大小写）新增或更新任务板的一项，返回该项；标题为空或群不存在返回 null。
     * 更新时 status 传 null 或空串表示不改状态，ownerLabel 为空表示不改负责人，linkedMessageId <= 0 表示不改关联消息。
     * 超出上限时先丢最旧的已完成项，没有已完成项就丢最旧的一项。
     */
    public synchronized TeamChatModels.BoardItem upsertBoardItem(
            long roomId, String title, String status, String ownerLabel, long linkedMessageId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return null;
        TeamChatModels.BoardItem item = room.findBoardItem(title);
        if (item != null) {
            if (status != null && !status.trim().isEmpty()) {
                item.status = TeamChatModels.normalizeBoardStatus(status);
            }
            String owner = TeamChatModels.sanitizeRoleLabel(ownerLabel);
            if (!owner.isEmpty()) item.ownerLabel = owner;
            if (linkedMessageId > 0) item.linkedMessageId = linkedMessageId;
        } else {
            long maxId = 0L;
            for (TeamChatModels.BoardItem b : room.taskBoard) {
                try {
                    maxId = Math.max(maxId, Long.parseLong(b.id.replaceAll("\\D", "")));
                } catch (NumberFormatException ignored) {
                }
            }
            item = new TeamChatModels.BoardItem("b" + (maxId + 1), title, ownerLabel, status, linkedMessageId);
            if (item.title.isEmpty()) return null;
            room.taskBoard.add(item);
            while (room.taskBoard.size() > TeamChatModels.MAX_BOARD_ITEMS) {
                int drop = 0;
                for (int i = 0; i < room.taskBoard.size() - 1; i++) {
                    if (TeamChatModels.BOARD_DONE.equals(room.taskBoard.get(i).status)) {
                        drop = i;
                        break;
                    }
                }
                room.taskBoard.remove(drop);
            }
        }
        touchAndSave(room);
        return item;
    }

    public synchronized void clearTaskBoard(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || room.taskBoard.isEmpty()) return;
        room.taskBoard.clear();
        touchAndSave(room);
    }

    /**
     * 执行总管的 [ASSIGN]：给账号任命或改任角色并启用。已是成员就更新角色名和职责（职责为空则保留原职责），
     * 不是成员就作为专员加入。角色名与别的成员重名时自动加「-2」这类后缀，保证 `@角色名` 不歧义。
     * 不能改总管自己：accountId 是总管、无效，或群不存在时返回 null。
     * 账号是否真实存在由调用方保证。
     */
    public synchronized TeamChatModels.TeamMember assignOrUpdateRole(
            long roomId, long accountId, String roleLabel, String instruction) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || accountId <= 0 || accountId == room.config.chiefAccountId) return null;
        TeamChatModels.TeamConfig cfg = room.config;
        TeamChatModels.TeamMember member = cfg.findMember(accountId);
        if (member != null && TeamChatModels.ROLE_CHIEF.equals(member.role)) return null;

        String label = TeamChatModels.sanitizeRoleLabel(roleLabel);
        if (label.isEmpty()) {
            label = member != null ? member.roleLabel : TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CUSTOM);
        }
        String base = label;
        int n = 2;
        while (roleLabelTaken(cfg, label, accountId)) label = base + "-" + n++;
        String inst = instruction != null ? instruction.trim() : "";

        if (member == null) {
            member = new TeamChatModels.TeamMember(
                    accountId, TeamChatModels.roleForLabel(base), label, inst, true);
            cfg.members.add(member);
        } else {
            if (!label.equals(member.roleLabel)) {
                member.role = TeamChatModels.roleForLabel(base);
                member.roleLabel = label;
            }
            if (!inst.isEmpty()) member.instruction = inst;
            member.enabled = true;
        }
        touchAndSave(room);
        return member;
    }

    private static boolean roleLabelTaken(TeamChatModels.TeamConfig cfg, String label, long exceptAccountId) {
        for (TeamChatModels.TeamMember m : cfg.members) {
            if (m.accountId != exceptAccountId && label.equalsIgnoreCase(m.roleLabel)) return true;
        }
        return false;
    }

    // ───────── 成员配置 ─────────

    public synchronized TeamChatModels.TeamConfig getConfig() {
        return current().config;
    }

    /**
     * 根据当前账号列表自动初始化或清理当前群的失效账号，
     * 保证首次打开群聊就有可用的「1 总管 + 多专员」配置。
     */
    public synchronized TeamChatModels.TeamConfig ensureConfigForAccounts(List<Account> accounts) {
        TeamChatModels.TeamRoom room = current();
        ensureRoomConfig(room, accounts);
        return room.config;
    }

    private void ensureRoomConfig(TeamChatModels.TeamRoom room, List<Account> accounts) {
        if (accounts == null || accounts.isEmpty()) return;
        TeamChatModels.TeamConfig config = room.config;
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
        if (room.accountThreadUrls.keySet().retainAll(validIds)) changed = true;
        if (room.accountLastSeenMsgId.keySet().retainAll(validIds)) changed = true;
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
        if (changed) saveLocked();
    }

    public synchronized void saveConfig(TeamChatModels.TeamConfig newConfig) {
        saveRoomConfig(current().id, newConfig);
    }

    public synchronized void saveRoomConfig(long roomId, TeamChatModels.TeamConfig newConfig) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null || newConfig == null) return;
        room.config = newConfig;
        touchAndSave(room);
    }

    // ───────── 消息 ─────────

    public synchronized List<TeamChatModels.TeamMessage> listMessages() {
        return listMessages(current().id);
    }

    public synchronized List<TeamChatModels.TeamMessage> listMessages(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(room.messages));
    }

    public synchronized TeamChatModels.TeamMessage addMessage(
            String senderType, long accountId, String senderName,
            String roleLabel, String siteId, String content) {
        return addMessageToRoom(current().id, senderType, accountId, senderName, roleLabel, siteId, content);
    }

    /**
     * 往指定群追加消息。异步流程应在开始时记下 roomId 并用本方法落消息，
     * 这样用户中途切群也不会把回复写进别的群。群不存在返回 null。
     */
    public synchronized TeamChatModels.TeamMessage addMessageToRoom(
            long roomId, String senderType, long accountId, String senderName,
            String roleLabel, String siteId, String content) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return null;
        TeamChatModels.TeamMessage m = new TeamChatModels.TeamMessage(
                nextMsgId++, senderType, accountId, senderName, roleLabel, siteId, content,
                System.currentTimeMillis());
        if (TeamChatModels.SENDER_SPECIALIST.equals(senderType)) {
            TeamOrchestrator.HandoffCheck hc = TeamOrchestrator.checkHandoffContract(content);
            m.handoffComplete = hc.complete;
            m.approvalNote = hc.approvalNote;
        }
        room.messages.add(m);
        while (room.messages.size() > MAX_MESSAGES) {
            room.messages.remove(0);
        }
        touchAndSave(room);
        return m;
    }

    /** 清空当前群的消息（群背景、群记忆板、钉选与会话绑定保留） */
    public synchronized void clearMessages() {
        clearMessages(current().id);
    }

    public synchronized void clearMessages(long roomId) {
        TeamChatModels.TeamRoom room = findRoom(roomId);
        if (room == null) return;
        room.messages.clear();
        room.accountLastSeenMsgId.clear();
        touchAndSave(room);
    }
}
