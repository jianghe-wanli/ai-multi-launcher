package com.seekstars.muselauncher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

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

    private TeamChatModels() {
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
}
