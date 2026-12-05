package com.seekstars.muselauncher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 团队群聊数据模型（总管 + 多角色专员 + 群聊消息流）。
 */
public final class TeamChatModels {

    public static final String ROLE_CHIEF = "chief";
    public static final String ROLE_RESEARCH = "research";
    public static final String ROLE_STRATEGY = "strategy";
    public static final String ROLE_EXECUTION = "execution";
    public static final String ROLE_REVIEWER = "reviewer";
    public static final String ROLE_CREATIVE = "creative";
    public static final String ROLE_CUSTOM = "custom";

    public static final String SENDER_USER = "user";
    public static final String SENDER_CHIEF = "chief";
    public static final String SENDER_SPECIALIST = "specialist";
    public static final String SENDER_SYSTEM = "system";
    /** 总管自主动作（派工、任命、任务板更新等）在时间线里的紧凑动作卡片 */
    public static final String SENDER_ACTION = "action";

    /** 旧版摘要模式：精简（约 1200 字）。v1.7 存下来的群继续可用，新群不再默认用它 */
    public static final String CONTEXT_COMPACT = "compact";
    /** 旧版摘要模式：标准（约 2800 字）。v1.7 存下来的群继续可用，新群不再默认用它 */
    public static final String CONTEXT_STANDARD = "standard";
    /** 增量同步（新群默认）：每个账号只补发它还没见过的其他成员消息，原文不截断，上限 32000 字 */
    public static final String CONTEXT_DELTA = "delta";
    /** 全量同步：每次带上完整群对话，上限 48000 字 */
    public static final String CONTEXT_FULL = "full";
    /** 上下文预算：只带本轮任务（不带历史，仅保留群背景） */
    public static final String CONTEXT_TURN_ONLY = "turn_only";

    /** 线程隔离：每个「群 × 账号」绑定一个网页会话 URL */
    public static final String THREAD_PER_ROOM = "per_room";
    /** 线程隔离：每次任务新开网页会话，完全依赖群记忆板 */
    public static final String THREAD_FRESH_EACH_TASK = "fresh";

    public static final String TEMPLATE_DEV = "dev";
    public static final String TEMPLATE_RESEARCH_WRITE = "research_write";
    public static final String TEMPLATE_COMPARE = "compare";
    public static final String TEMPLATE_BLANK = "blank";

    public static final String DEFAULT_ROOM_NAME = "默认 AI 团队";
    public static final int MAX_PINNED_FACTS = 12;
    public static final int MAX_PINNED_FACT_CHARS = 200;
    public static final int MAX_ROOM_NAME_CHARS = 40;
    public static final int MAX_BRIEF_CHARS = 2000;
    public static final int MAX_SHARED_MEMORY_CHARS = 2000;

    public static final String BOARD_PENDING = "pending";
    public static final String BOARD_RUNNING = "running";
    public static final String BOARD_DONE = "done";
    public static final String BOARD_BLOCKED = "blocked";
    public static final int MAX_BOARD_ITEMS = 30;
    public static final int MAX_BOARD_TITLE_CHARS = 80;
    public static final int MAX_ROLE_LABEL_CHARS = 20;

    public static final int MIN_AUTONOMOUS_STEPS = 1;
    public static final int MAX_AUTONOMOUS_STEPS = 12;
    public static final int DEFAULT_AUTONOMOUS_STEPS = 6;

    private TeamChatModels() {
    }

    public static String normalizeContextMode(String mode) {
        if (CONTEXT_COMPACT.equals(mode) || CONTEXT_STANDARD.equals(mode)
                || CONTEXT_TURN_ONLY.equals(mode) || CONTEXT_FULL.equals(mode)) return mode;
        return CONTEXT_DELTA;
    }

    /** delta / full 这两种带原文的大上下文模式 */
    public static boolean isLargeContextMode(String mode) {
        String m = normalizeContextMode(mode);
        return CONTEXT_DELTA.equals(m) || CONTEXT_FULL.equals(m);
    }

    public static int clampAutonomousSteps(int steps) {
        return Math.max(MIN_AUTONOMOUS_STEPS, Math.min(MAX_AUTONOMOUS_STEPS, steps));
    }

    /** 任务板状态归一化，认得常见的中英文写法；认不出的算 pending */
    public static String normalizeBoardStatus(String status) {
        if (status == null) return BOARD_PENDING;
        String s = status.replaceAll("[\\s*`_\\[\\]【】]+", "").toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty()) return BOARD_PENDING;
        if (s.contains("block") || s.contains("阻塞") || s.contains("受阻") || s.contains("卡住")
                || s.contains("失败")) return BOARD_BLOCKED;
        if (s.contains("未完成") || s.contains("未开始") || s.contains("待") || s.contains("pending")
                || s.contains("todo")) return BOARD_PENDING;
        if (s.contains("done") || s.contains("完成") || s.contains("finish") || s.contains("complete")) {
            return BOARD_DONE;
        }
        if (s.contains("run") || s.contains("进行") || s.contains("执行中") || s.contains("处理中")
                || s.contains("doing") || s.contains("progress")) return BOARD_RUNNING;
        return BOARD_PENDING;
    }

    /** 清洗角色名：去掉空白和会干扰 `@角色名` 解析的符号，限长 */
    public static String sanitizeRoleLabel(String label) {
        if (label == null) return "";
        return clip(label.replaceAll("[\\s:：*@,，;；|｜`\\[\\]【】]+", ""), MAX_ROLE_LABEL_CHARS);
    }

    /** 角色名正好是某个预设角色的默认名时返回该角色，否则是自定义角色 */
    public static String roleForLabel(String roleLabel) {
        for (String r : selectableSpecialistRoles()) {
            if (!ROLE_CUSTOM.equals(r) && defaultRoleLabel(r).equals(roleLabel)) return r;
        }
        return ROLE_CUSTOM;
    }

    public static String normalizeThreadMode(String mode) {
        return THREAD_FRESH_EACH_TASK.equals(mode) ? THREAD_FRESH_EACH_TASK : THREAD_PER_ROOM;
    }

    /** 各预算模式下上下文块的字符上限；turn_only 不带历史，返回 0 */
    public static int contextBudgetChars(String mode) {
        String m = normalizeContextMode(mode);
        if (CONTEXT_TURN_ONLY.equals(m)) return 0;
        if (CONTEXT_COMPACT.equals(m)) return 1200;
        if (CONTEXT_STANDARD.equals(m)) return 2800;
        return CONTEXT_FULL.equals(m) ? 48000 : 32000;
    }

    public static String[] roomTemplates() {
        return new String[]{TEMPLATE_DEV, TEMPLATE_RESEARCH_WRITE, TEMPLATE_COMPARE, TEMPLATE_BLANK};
    }

    public static String templateDisplayName(String templateId) {
        if (TEMPLATE_DEV.equals(templateId)) return "研发攻坚群";
        if (TEMPLATE_RESEARCH_WRITE.equals(templateId)) return "调研写作群";
        if (TEMPLATE_COMPARE.equals(templateId)) return "多模型对比群";
        return "空白自建";
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    public static String defaultRoleLabel(String role) {
        if (role == null) return "专员";
        switch (role) {
            case ROLE_CHIEF:
                return "总管";
            case ROLE_RESEARCH:
                return "调研员";
            case ROLE_STRATEGY:
                return "策略师";
            case ROLE_EXECUTION:
                return "执行员";
            case ROLE_REVIEWER:
                return "评审员";
            case ROLE_CREATIVE:
                return "创意润色";
            default:
                return "专员";
        }
    }

    public static String defaultRoleInstruction(String role) {
        if (role == null) return "聚焦分配给你的子任务，给出清晰、可验证的结论。";
        switch (role) {
            case ROLE_CHIEF:
                return "只负责拆解任务、按角色派工、检查交接单冲突并汇总最终汇报，不要重做专员已完成的细节。";
            case ROLE_RESEARCH:
                return "负责信息检索、事实核查与资料对比，每个关键结论尽量附来源或依据，不确定的直接标注。";
            case ROLE_STRATEGY:
                return "负责拆解目标、权衡方案利弊、给出清晰优先级与可执行路线图。";
            case ROLE_EXECUTION:
                return "负责落地具体产出（代码、文案、表格、操作步骤等），做到拿来就能用。";
            case ROLE_REVIEWER:
                return "负责质量把关与退件：检查事实漏洞、逻辑缺口和遗漏项，不达标直接指出需返工的点。";
            case ROLE_CREATIVE:
                return "负责结构优化、表达润色与创意延展，在不丢失准确性的前提下让成品更有感染力。";
            default:
                return "聚焦分配给你的子任务，给出清晰、可验证的结论。";
        }
    }

    public static String[] selectableSpecialistRoles() {
        return new String[]{
                ROLE_RESEARCH, ROLE_STRATEGY, ROLE_EXECUTION,
                ROLE_REVIEWER, ROLE_CREATIVE, ROLE_CUSTOM
        };
    }

    public static final class TeamMember {
        public long accountId;
        public String role = ROLE_EXECUTION;
        public String roleLabel = "执行员";
        public String instruction = "";
        public boolean enabled = true;

        public TeamMember(long accountId, String role, String roleLabel, String instruction, boolean enabled) {
            this.accountId = accountId;
            this.role = role != null && !role.isEmpty() ? role : ROLE_EXECUTION;
            this.roleLabel = roleLabel != null && !roleLabel.trim().isEmpty()
                    ? roleLabel.trim() : defaultRoleLabel(this.role);
            this.instruction = instruction != null ? instruction.trim() : "";
            this.enabled = enabled;
        }

        public String effectiveInstruction() {
            return instruction.isEmpty() ? defaultRoleInstruction(role) : instruction;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("accountId", accountId);
                o.put("role", role);
                o.put("roleLabel", roleLabel);
                o.put("instruction", instruction);
                o.put("enabled", enabled);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static TeamMember fromJson(JSONObject o) {
            if (o == null) return null;
            long id = o.optLong("accountId", -1L);
            if (id <= 0) return null;
            String role = o.optString("role", ROLE_EXECUTION);
            String label = o.optString("roleLabel", defaultRoleLabel(role));
            String inst = o.optString("instruction", "");
            boolean en = o.optBoolean("enabled", true);
            return new TeamMember(id, role, label, inst, en);
        }
    }

    public static final class TeamConfig {
        public long chiefAccountId = -1L;
        public final List<TeamMember> members = new ArrayList<>();
        public boolean enforceHandoffContract = true;
        public boolean enableReviewerRound = false;

        public TeamMember findMember(long accountId) {
            for (TeamMember m : members) {
                if (m.accountId == accountId) return m;
            }
            return null;
        }

        public List<TeamMember> activeSpecialists() {
            List<TeamMember> out = new ArrayList<>();
            for (TeamMember m : members) {
                if (m.enabled && m.accountId != chiefAccountId && !ROLE_CHIEF.equals(m.role)) {
                    out.add(m);
                }
            }
            return out;
        }

        public TeamMember findReviewer() {
            for (TeamMember m : activeSpecialists()) {
                if (ROLE_REVIEWER.equals(m.role)) return m;
            }
            return null;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("chiefAccountId", chiefAccountId);
                o.put("enforceHandoffContract", enforceHandoffContract);
                o.put("enableReviewerRound", enableReviewerRound);
                JSONArray arr = new JSONArray();
                for (TeamMember m : members) arr.put(m.toJson());
                o.put("members", arr);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static TeamConfig fromJson(JSONObject o) {
            TeamConfig c = new TeamConfig();
            if (o == null) return c;
            c.chiefAccountId = o.optLong("chiefAccountId", -1L);
            c.enforceHandoffContract = o.optBoolean("enforceHandoffContract", true);
            c.enableReviewerRound = o.optBoolean("enableReviewerRound", false);
            JSONArray arr = o.optJSONArray("members");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    TeamMember m = TeamMember.fromJson(arr.optJSONObject(i));
                    if (m != null) c.members.add(m);
                }
            }
            return c;
        }
    }

    public static final class TeamMessage {
        public long id;
        public String senderType;
        public long accountId;
        public String senderName;
        public String roleLabel;
        public String siteId;
        public String content;
        public long timestampMs;
        public boolean handoffComplete;
        public String approvalNote = "";

        public TeamMessage(long id, String senderType, long accountId, String senderName,
                           String roleLabel, String siteId, String content, long timestampMs) {
            this.id = id;
            this.senderType = senderType != null ? senderType : SENDER_SYSTEM;
            this.accountId = accountId;
            this.senderName = senderName != null ? senderName : "";
            this.roleLabel = roleLabel != null ? roleLabel : "";
            this.siteId = siteId != null ? siteId : "";
            this.content = content != null ? content : "";
            this.timestampMs = timestampMs;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("senderType", senderType);
                o.put("accountId", accountId);
                o.put("senderName", senderName);
                o.put("roleLabel", roleLabel);
                o.put("siteId", siteId);
                o.put("content", content);
                o.put("timestampMs", timestampMs);
                o.put("handoffComplete", handoffComplete);
                o.put("approvalNote", approvalNote);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static TeamMessage fromJson(JSONObject o) {
            if (o == null) return null;
            TeamMessage m = new TeamMessage(
                    o.optLong("id", 0L),
                    o.optString("senderType", SENDER_SYSTEM),
                    o.optLong("accountId", -1L),
                    o.optString("senderName", ""),
                    o.optString("roleLabel", ""),
                    o.optString("siteId", ""),
                    o.optString("content", ""),
                    o.optLong("timestampMs", 0L));
            m.handoffComplete = o.optBoolean("handoffComplete", false);
            m.approvalNote = o.optString("approvalNote", "");
            return m;
        }
    }

    /** 任务板上的一项：总管用 [BOARD] 指令维护，前端据此画实时计划板 */
    public static final class BoardItem {
        public String id;
        public String title;
        public String ownerLabel;
        public String status;
        /** 关联的群消息 id，没有为 0 */
        public long linkedMessageId;

        public BoardItem(String id, String title, String ownerLabel, String status, long linkedMessageId) {
            this.id = id != null ? id : "";
            this.title = clip(title != null ? title.replaceAll("\\s+", " ") : "", MAX_BOARD_TITLE_CHARS);
            this.ownerLabel = sanitizeRoleLabel(ownerLabel);
            this.status = normalizeBoardStatus(status);
            this.linkedMessageId = Math.max(0L, linkedMessageId);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("ownerLabel", ownerLabel);
                o.put("status", status);
                o.put("linkedMessageId", linkedMessageId);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static BoardItem fromJson(JSONObject o) {
            if (o == null) return null;
            BoardItem b = new BoardItem(
                    o.optString("id", ""),
                    o.optString("title", ""),
                    o.optString("ownerLabel", ""),
                    o.optString("status", BOARD_PENDING),
                    o.optLong("linkedMessageId", 0L));
            return b.title.isEmpty() ? null : b;
        }
    }

    /** 一个独立群聊：自己的成员配置、消息、群背景、群记忆板与网页会话绑定 */
    public static final class TeamRoom {
        public long id;
        public String name = DEFAULT_ROOM_NAME;
        /** 群背景 / 固定群规 */
        public String brief = "";
        /** L1 群记忆板：已确认结论与待定事项 */
        public String sharedMemory = "";
        /** 用户手动钉选的关键记忆条目（最多 MAX_PINNED_FACTS 条，最新在后） */
        public final List<String> pinnedFacts = new ArrayList<>();
        public String contextBudgetMode = CONTEXT_DELTA;
        public String threadIsolationMode = THREAD_PER_ROOM;
        /** accountId -> 本群绑定的网页会话 URL */
        public final Map<Long, String> accountThreadUrls = new LinkedHashMap<>();
        /** accountId -> 该账号在本群已经看过的最大消息 id（增量同步的游标） */
        public final Map<Long, Long> accountLastSeenMsgId = new LinkedHashMap<>();
        /** 总管自主编排：自己决定派谁、分几步、何时收尾 */
        public boolean autonomousChief = true;
        /** 一轮里总管最多自主走几步（1..12） */
        public int maxAutonomousSteps = DEFAULT_AUTONOMOUS_STEPS;
        /** 允许总管用 [ASSIGN] 给空闲账号临时任命角色 */
        public boolean allowDynamicRoleAssign = true;
        public final List<BoardItem> taskBoard = new ArrayList<>();
        public TeamConfig config = new TeamConfig();
        public final List<TeamMessage> messages = new ArrayList<>();
        public long createdAtMs;
        public long updatedAtMs;

        public TeamRoom(long id, String name) {
            this.id = id;
            String n = clip(name, MAX_ROOM_NAME_CHARS);
            this.name = n.isEmpty() ? DEFAULT_ROOM_NAME : n;
            this.createdAtMs = System.currentTimeMillis();
            this.updatedAtMs = this.createdAtMs;
        }

        public boolean usesFreshThreads() {
            return THREAD_FRESH_EACH_TASK.equals(threadIsolationMode);
        }

        /** 本群最新一条消息的 id，没有消息为 0 */
        public long latestMessageId() {
            long max = 0L;
            for (TeamMessage m : messages) max = Math.max(max, m.id);
            return max;
        }

        public BoardItem findBoardItem(String title) {
            String t = clip(title != null ? title.replaceAll("\\s+", " ") : "", MAX_BOARD_TITLE_CHARS);
            if (t.isEmpty()) return null;
            for (BoardItem b : taskBoard) {
                if (b.title.equalsIgnoreCase(t)) return b;
            }
            return null;
        }

        /** 钉选一条记忆；空白或重复返回 false，超出上限时丢弃最旧的一条 */
        public boolean addPinnedFact(String snippet) {
            if (snippet == null) return false;
            String s = clip(snippet.replaceAll("\\s+", " "), MAX_PINNED_FACT_CHARS);
            if (s.isEmpty() || pinnedFacts.contains(s)) return false;
            pinnedFacts.add(s);
            while (pinnedFacts.size() > MAX_PINNED_FACTS) pinnedFacts.remove(0);
            return true;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("brief", brief);
                o.put("sharedMemory", sharedMemory);
                JSONArray pins = new JSONArray();
                for (String p : pinnedFacts) pins.put(p);
                o.put("pinnedFacts", pins);
                o.put("contextBudgetMode", contextBudgetMode);
                o.put("threadIsolationMode", threadIsolationMode);
                JSONObject urls = new JSONObject();
                for (Map.Entry<Long, String> e : accountThreadUrls.entrySet()) {
                    urls.put(String.valueOf(e.getKey()), e.getValue());
                }
                o.put("accountThreadUrls", urls);
                JSONObject seen = new JSONObject();
                for (Map.Entry<Long, Long> e : accountLastSeenMsgId.entrySet()) {
                    seen.put(String.valueOf(e.getKey()), e.getValue().longValue());
                }
                o.put("accountLastSeenMsgId", seen);
                o.put("autonomousChief", autonomousChief);
                o.put("maxAutonomousSteps", maxAutonomousSteps);
                o.put("allowDynamicRoleAssign", allowDynamicRoleAssign);
                JSONArray board = new JSONArray();
                for (BoardItem b : taskBoard) board.put(b.toJson());
                o.put("taskBoard", board);
                o.put("config", config.toJson());
                JSONArray arr = new JSONArray();
                for (TeamMessage m : messages) arr.put(m.toJson());
                o.put("messages", arr);
                o.put("createdAtMs", createdAtMs);
                o.put("updatedAtMs", updatedAtMs);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static TeamRoom fromJson(JSONObject o) {
            if (o == null) return null;
            long id = o.optLong("id", -1L);
            if (id <= 0) return null;
            TeamRoom r = new TeamRoom(id, o.optString("name", DEFAULT_ROOM_NAME));
            r.brief = clip(o.optString("brief", ""), MAX_BRIEF_CHARS);
            r.sharedMemory = clip(o.optString("sharedMemory", ""), MAX_SHARED_MEMORY_CHARS);
            JSONArray pins = o.optJSONArray("pinnedFacts");
            if (pins != null) {
                for (int i = 0; i < pins.length(); i++) r.addPinnedFact(pins.optString(i, ""));
            }
            r.contextBudgetMode = normalizeContextMode(o.optString("contextBudgetMode", CONTEXT_DELTA));
            r.threadIsolationMode = normalizeThreadMode(o.optString("threadIsolationMode", THREAD_PER_ROOM));
            JSONObject urls = o.optJSONObject("accountThreadUrls");
            if (urls != null) {
                Iterator<String> it = urls.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = urls.optString(k, "");
                    try {
                        long accId = Long.parseLong(k);
                        if (accId > 0 && !v.trim().isEmpty()) r.accountThreadUrls.put(accId, v.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            JSONObject seen = o.optJSONObject("accountLastSeenMsgId");
            if (seen != null) {
                Iterator<String> it = seen.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    try {
                        long accId = Long.parseLong(k);
                        long msgId = seen.optLong(k, 0L);
                        if (accId > 0 && msgId > 0) r.accountLastSeenMsgId.put(accId, msgId);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            r.autonomousChief = o.optBoolean("autonomousChief", true);
            r.maxAutonomousSteps = clampAutonomousSteps(o.optInt("maxAutonomousSteps", DEFAULT_AUTONOMOUS_STEPS));
            r.allowDynamicRoleAssign = o.optBoolean("allowDynamicRoleAssign", true);
            JSONArray board = o.optJSONArray("taskBoard");
            if (board != null) {
                for (int i = 0; i < board.length() && r.taskBoard.size() < MAX_BOARD_ITEMS; i++) {
                    BoardItem b = BoardItem.fromJson(board.optJSONObject(i));
                    if (b != null) r.taskBoard.add(b);
                }
            }
            r.config = TeamConfig.fromJson(o.optJSONObject("config"));
            JSONArray arr = o.optJSONArray("messages");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    TeamMessage m = TeamMessage.fromJson(arr.optJSONObject(i));
                    if (m != null) r.messages.add(m);
                }
            }
            r.createdAtMs = o.optLong("createdAtMs", r.createdAtMs);
            r.updatedAtMs = o.optLong("updatedAtMs", r.createdAtMs);
            return r;
        }
    }

    /**
     * 按模板建群：第一个账号任总管，其余账号按模板依次分配角色与职责。
     * 空白模板把其余账号登记为「未启用」成员，由用户自行勾选。
     */
    public static TeamRoom buildTemplateRoom(long id, String templateId, String customName, List<Account> accounts) {
        String tpl = templateId != null ? templateId : TEMPLATE_BLANK;
        String name = customName != null && !customName.trim().isEmpty()
                ? customName : templateDisplayName(tpl);
        TeamRoom room = new TeamRoom(id, name);
        TeamConfig cfg = room.config;
        List<Account> accs = accounts != null ? accounts : new ArrayList<Account>();
        if (!accs.isEmpty()) cfg.chiefAccountId = accs.get(0).id;

        String[][] specs;
        switch (tpl) {
            case TEMPLATE_DEV:
                room.brief = "本群用于研发攻坚：先定方案再动手，产出必须可运行、可验证；"
                        + "涉及删除数据、发布上线等不可逆操作必须先请用户批准。";
                room.contextBudgetMode = CONTEXT_DELTA;
                room.threadIsolationMode = THREAD_PER_ROOM;
                cfg.enforceHandoffContract = true;
                cfg.enableReviewerRound = true;
                specs = new String[][]{
                        {ROLE_STRATEGY, "架构师", "负责澄清需求、给出技术方案与模块拆分，列明风险与取舍，不直接写大段实现。"},
                        {ROLE_EXECUTION, "开发", "负责按方案写出完整可运行的代码或操作步骤，说明如何验证。"},
                        {ROLE_REVIEWER, "代码评审", "负责审查正确性、边界情况与安全问题；不达标就退件并点名需返工的角色。"},
                        {ROLE_RESEARCH, "调研员", "负责查文档、对比现成方案与依赖，关键结论附来源，不确定的直接标注。"},
                        {ROLE_CREATIVE, "文档", "负责把成果整理成清晰的说明文档与变更摘要，不改动技术结论。"},
                };
                break;
            case TEMPLATE_RESEARCH_WRITE:
                room.brief = "本群用于调研写作：先查证事实再成文，关键结论必须有来源；"
                        + "拿不准的内容标注「待核实」，不要编造。";
                room.contextBudgetMode = CONTEXT_DELTA;
                room.threadIsolationMode = THREAD_PER_ROOM;
                cfg.enforceHandoffContract = true;
                cfg.enableReviewerRound = true;
                specs = new String[][]{
                        {ROLE_RESEARCH, "调研员", "负责检索资料、核查事实并整理要点，每个关键结论附来源或依据。"},
                        {ROLE_CREATIVE, "写作", "负责依据调研要点撰写成稿，结构清晰、表达准确，不新增未经查证的事实。"},
                        {ROLE_REVIEWER, "事实核查", "负责核对成稿中的事实、数据与逻辑；发现问题就退件并点名需返工的角色。"},
                        {ROLE_STRATEGY, "策划", "负责确定选题角度、读者定位与大纲，给出取舍理由。"},
                };
                break;
            case TEMPLATE_COMPARE:
                room.brief = "本群用于多模型对比：总管须把用户问题原样派给每一位成员（每人一行），"
                        + "各成员独立作答、互不参考；汇总时逐项对比异同并给出推荐。";
                room.contextBudgetMode = CONTEXT_COMPACT;
                room.threadIsolationMode = THREAD_FRESH_EACH_TASK;
                cfg.enforceHandoffContract = false;
                cfg.enableReviewerRound = false;
                specs = null;
                break;
            default:
                room.contextBudgetMode = CONTEXT_DELTA;
                room.threadIsolationMode = THREAD_PER_ROOM;
                specs = new String[0][];
                break;
        }

        int idx = 0;
        List<String> usedLabels = new ArrayList<>();
        for (Account a : accs) {
            if (a.id == cfg.chiefAccountId) continue;
            if (specs == null) {
                String base = a.name != null ? a.name.replaceAll("[\\s:：*@,，;；]+", "") : "";
                if (base.isEmpty()) base = "模型" + (idx + 1);
                String label = base;
                int n = 2;
                while (usedLabels.contains(label)) label = base + "-" + n++;
                usedLabels.add(label);
                cfg.members.add(new TeamMember(a.id, ROLE_CUSTOM, label,
                        "独立、完整地回答总管派来的问题，不要参考或猜测其他成员的答案。", true));
            } else if (idx < specs.length) {
                cfg.members.add(new TeamMember(a.id, specs[idx][0], specs[idx][1], specs[idx][2], true));
            } else if (specs.length == 0) {
                cfg.members.add(new TeamMember(a.id, ROLE_EXECUTION, defaultRoleLabel(ROLE_EXECUTION), "", false));
            } else {
                break;
            }
            idx++;
        }
        return room;
    }
}
