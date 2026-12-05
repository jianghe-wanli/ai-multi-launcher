package com.seekstars.muselauncher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Grok Bot 风格的「总管 + 多角色专员 + 四栏交接单」纯 Java 编排引擎（便于 JVM 单测）。
 */
public final class TeamOrchestrator {

    private static final Pattern DISPATCH_LINE = Pattern.compile(
            "(?m)^\\s*(?:[-*•\\d.)]+\\s*)?(?:\\*\\*)?@([^:\\s：\\*]+)(?:\\*\\*)?\\s*[:：]\\s*(.+)$");
    private static final Pattern INLINE_MENTION = Pattern.compile("@([^\\s:：,，;；@]+)");

    private TeamOrchestrator() {
    }

    public static final class DispatchTask {
        public final TeamChatModels.TeamMember member;
        public final Account account;
        public final String subtask;

        public DispatchTask(TeamChatModels.TeamMember member, Account account, String subtask) {
            this.member = member;
            this.account = account;
            this.subtask = subtask;
        }
    }

    public static final class HandoffCheck {
        public final boolean complete;
        public final List<String> missingFields;
        public final String approvalNote;

        public HandoffCheck(boolean complete, List<String> missingFields, String approvalNote) {
            this.complete = complete;
            this.missingFields = missingFields;
            this.approvalNote = approvalNote != null ? approvalNote : "";
        }

        public boolean needsApproval() {
            return !approvalNote.isEmpty();
        }
    }

    public static final class ReviewResult {
        public final boolean passed;
        public final String reason;

        public ReviewResult(boolean passed, String reason) {
            this.passed = passed;
            this.reason = reason != null ? reason : "";
        }
    }

    /** 构造总管（Chief）的拆解派工 Prompt */
    public static String buildChiefDispatchPrompt(
            String userGoal,
            List<TeamChatModels.TeamMember> specialists,
            Map<Long, Account> accountMap) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是本群的【总管（Chief）】。你只负责拆解任务、按专长派工、发现冲突与汇总，不要自己替专员做完所有细节。\n");
        sb.append("当前可用专员名单：\n");
        for (TeamChatModels.TeamMember m : specialists) {
            Account a = accountMap.get(m.accountId);
            String accName = a != null ? a.name : ("账号" + m.accountId);
            sb.append("- @").append(m.roleLabel)
                    .append("（").append(accName).append("）：")
                    .append(m.effectiveInstruction()).append('\n');
        }
        sb.append("\n请针对用户目标拆解出 1~").append(Math.min(4, Math.max(1, specialists.size())))
                .append(" 条清晰的子任务，每行严格按以下格式派工（只派给名单里的角色）：\n");
        sb.append("@角色名：具体子任务与完成标准\n\n");
        sb.append("用户目标：\n").append(userGoal);
        return sb.toString();
    }

    /** 构造专员执行 Prompt（可选强制四栏交接单） */
    public static String buildSpecialistPrompt(
            TeamChatModels.TeamMember member,
            String userGoal,
            String subtask,
            boolean enforceHandoff) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是团队中的【").append(member.roleLabel).append("】。\n");
        sb.append("职责要求：").append(member.effectiveInstruction()).append('\n');
        sb.append("总体目标：").append(userGoal).append('\n');
        sb.append("总管派给你的子任务：").append(subtask).append('\n');
        if (enforceHandoff) {
            sb.append("\n请务必使用以下「四栏交接单」格式回复（不确定的不要猜，如无需要批准事项写“无”）：\n");
            sb.append("产出：...\n");
            sb.append("还不确定：...\n");
            sb.append("需要批准：无（或写明需要人工拍板的高风险动作）\n");
            sb.append("证据：...\n");
        }
        return sb.toString();
    }

    /** 构造评审员（Reviewer）审核 Prompt */
    public static String buildReviewerPrompt(
            String userGoal,
            List<TeamChatModels.TeamMessage> handoffs) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是团队的【评审员（Reviewer）】，有权退件。\n");
        sb.append("用户目标：").append(userGoal).append("\n\n");
        sb.append("以下是各专员提交的交接成果：\n");
        for (TeamChatModels.TeamMessage m : handoffs) {
            sb.append("--- ").append(m.roleLabel).append("（").append(m.senderName).append("）---\n");
            sb.append(truncate(m.content, 1600)).append("\n\n");
        }
        sb.append("请审核是否存在事实漏洞、逻辑矛盾或明显遗漏：\n");
        sb.append("- 若整体合格，第一行写 [PASS]，随后给出简短点评；\n");
        sb.append("- 若需要返工，第一行写 [REJECT]，随后明确写出需要补充或修正的点。");
        return sb.toString();
    }

    /** 构造总管最终汇总 Prompt */
    public static String buildChiefSynthesisPrompt(
            String userGoal,
            List<TeamChatModels.TeamMessage> handoffs,
            String reviewNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是本群的【总管（Chief）】。各位专员已经完成子任务交接，请你整合去重、解决冲突，向用户输出最终可执行结论。\n");
        sb.append("用户原始目标：").append(userGoal).append("\n\n");
        for (TeamChatModels.TeamMessage m : handoffs) {
            sb.append("【").append(m.roleLabel).append(" · ").append(m.senderName).append("】\n");
            sb.append(truncate(m.content, 1800)).append("\n\n");
        }
        if (reviewNote != null && !reviewNote.trim().isEmpty()) {
            sb.append("【评审员意见】\n").append(truncate(reviewNote, 800)).append("\n\n");
        }
        sb.append("请用清晰结构给出最终方案，如有仍需用户亲自拍板或批准的事项请单列在末尾。");
        return sb.toString();
    }

    /**
     * 解析总管回复里的 `@角色名：子任务` 派工行。
     * 若总管没按标准格式输出，自动回退：把原始目标派给前 2 位非评审专员，确保流程不中断。
     */
    public static List<DispatchTask> parseChiefDispatches(
            String chiefReply,
            List<TeamChatModels.TeamMember> specialists,
            Map<Long, Account> accountMap,
            String fallbackGoal) {
        List<DispatchTask> out = new ArrayList<>();
        if (specialists == null || specialists.isEmpty()) return out;

        if (chiefReply != null && !chiefReply.trim().isEmpty()) {
            Matcher m = DISPATCH_LINE.matcher(chiefReply);
            Map<Long, DispatchTask> dedup = new LinkedHashMap<>();
            while (m.find()) {
                String tag = m.group(1).trim();
                String task = m.group(2).trim();
                if (task.isEmpty()) continue;
                TeamChatModels.TeamMember matched = matchMemberByTag(tag, specialists, accountMap);
                if (matched != null) {
                    Account acc = accountMap.get(matched.accountId);
                    if (acc != null) {
                        DispatchTask prev = dedup.get(matched.accountId);
                        if (prev == null) {
                            dedup.put(matched.accountId, new DispatchTask(matched, acc, task));
                        } else {
                            dedup.put(matched.accountId, new DispatchTask(matched, acc, prev.subtask + "\n" + task));
                        }
                    }
                }
            }
            out.addAll(dedup.values());
        }

        if (out.isEmpty() && fallbackGoal != null && !fallbackGoal.trim().isEmpty()) {
            for (TeamChatModels.TeamMember sp : specialists) {
                if (TeamChatModels.ROLE_REVIEWER.equals(sp.role) && specialists.size() > 1) continue;
                Account acc = accountMap.get(sp.accountId);
                if (acc != null) {
                    out.add(new DispatchTask(sp, acc, fallbackGoal.trim()));
                    if (out.size() >= 2) break;
                }
            }
        }
        return out;
    }

    /** 解析用户在群聊输入框手动 `@角色名` 点名 */
    public static List<TeamChatModels.TeamMember> parseUserMentions(
            String userText,
            List<TeamChatModels.TeamMember> allMembers,
            Map<Long, Account> accountMap) {
        List<TeamChatModels.TeamMember> out = new ArrayList<>();
        if (userText == null || allMembers == null || allMembers.isEmpty()) return out;
        Matcher m = INLINE_MENTION.matcher(userText);
        Map<Long, TeamChatModels.TeamMember> dedup = new LinkedHashMap<>();
        while (m.find()) {
            String tag = m.group(1).trim();
            TeamChatModels.TeamMember matched = matchMemberByTag(tag, allMembers, accountMap);
            if (matched != null) dedup.put(matched.accountId, matched);
        }
        out.addAll(dedup.values());
        return out;
    }

    private static TeamChatModels.TeamMember matchMemberByTag(
            String tag,
            List<TeamChatModels.TeamMember> members,
            Map<Long, Account> accountMap) {
        if (tag == null || tag.isEmpty()) return null;
        String lower = tag.toLowerCase(Locale.ROOT);
        for (TeamChatModels.TeamMember m : members) {
            if (m.roleLabel != null && m.roleLabel.toLowerCase(Locale.ROOT).equals(lower)) return m;
            if (m.role != null && m.role.toLowerCase(Locale.ROOT).equals(lower)) return m;
            Account a = accountMap.get(m.accountId);
            if (a != null && a.name != null && a.name.replace(" ", "").toLowerCase(Locale.ROOT).equals(lower)) {
                return m;
            }
        }
        for (TeamChatModels.TeamMember m : members) {
            if (m.roleLabel != null && m.roleLabel.toLowerCase(Locale.ROOT).contains(lower)) return m;
            Account a = accountMap.get(m.accountId);
            if (a != null && a.name != null && a.name.toLowerCase(Locale.ROOT).contains(lower)) return m;
        }
        return null;
    }

    /** 检查四栏交接单是否完整，并提取「需要批准」内容 */
    public static HandoffCheck checkHandoffContract(String text) {
        List<String> missing = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            missing.add("产出");
            missing.add("还不确定");
            missing.add("需要批准");
            missing.add("证据");
            return new HandoffCheck(false, missing, "");
        }
        boolean hasOutput = text.contains("产出") || text.contains("改了什么");
        boolean hasUncertain = text.contains("还不确定") || text.contains("不确定");
        boolean hasApprove = text.contains("需要批准") || text.contains("需批准");
        boolean hasEvidence = text.contains("证据") || text.contains("依据") || text.contains("来源");
        if (!hasOutput) missing.add("产出");
        if (!hasUncertain) missing.add("还不确定");
        if (!hasApprove) missing.add("需要批准");
        if (!hasEvidence) missing.add("证据");

        String approvalNote = extractApprovalNote(text);
        return new HandoffCheck(missing.isEmpty(), missing, approvalNote);
    }

    private static String extractApprovalNote(String text) {
        Pattern p = Pattern.compile("(?m)(?:需要批准|需批准)\\s*[:：]\\s*(.+)$");
        Matcher m = p.matcher(text);
        if (!m.find()) return "";
        String val = m.group(1).trim();
        String lower = val.toLowerCase(Locale.ROOT);
        if (val.isEmpty() || val.equals("无") || val.equals("没有") || val.equals("暂无")
                || val.equals("不需要") || val.equals("无需") || lower.equals("none")
                || lower.equals("n/a") || lower.equals("no") || val.startsWith("无（") || val.startsWith("无(")) {
            return "";
        }
        return val;
    }

    public static ReviewResult parseReviewResult(String text) {
        if (text == null || text.trim().isEmpty()) return new ReviewResult(true, "");
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("[REJECT]") || text.contains("退回") || text.contains("退件")) {
            return new ReviewResult(false, text.trim());
        }
        return new ReviewResult(true, text.trim());
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n…(已截断)";
    }
}
