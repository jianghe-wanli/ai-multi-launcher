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

    private static final Pattern MEMORY_BLOCK = Pattern.compile(
            "(?is)[\\[【]\\s*MEMORY_UPDATE\\s*[\\]】](.*?)(?:[\\[【]\\s*/\\s*MEMORY_UPDATE\\s*[\\]】]|\\z)");
    private static final String CONTEXT_HEADER = "===== 群聊上下文（仅供参考，以本轮任务为准）=====\n";
    private static final String CONTEXT_FOOTER = "===== 上下文结束 =====";
    private static final String ELLIPSIS = "…";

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
        /** 退件时评审员用 `@角色名` 点名的返工对象；未点名或已通过时为空串 */
        public final String targetRoleTag;

        public ReviewResult(boolean passed, String reason) {
            this(passed, reason, "");
        }

        public ReviewResult(boolean passed, String reason, String targetRoleTag) {
            this.passed = passed;
            this.reason = reason != null ? reason : "";
            this.targetRoleTag = targetRoleTag != null ? targetRoleTag : "";
        }
    }

    // ───────── 三层上下文：L1 群上下文块 ─────────

    /**
     * 构造注入到 Prompt 里的群上下文块（群背景 + 群记忆板 + 钉选结论 + 最近几轮摘要），
     * 整块长度不超过该群预算：compact 约 1200 字、standard 约 2800 字；
     * turn_only 只返回群背景（没有则为空串）。没有任何内容时返回空串。
     */
    public static String buildContextBlock(TeamChatModels.TeamRoom room) {
        return buildContextBlock(room, null);
    }

    /** currentGoal 非空时，最近对话摘要不含正在进行的这一轮（它的内容已在 Prompt 正文里） */
    private static String buildContextBlock(TeamChatModels.TeamRoom room, String currentGoal) {
        if (room == null) return "";
        String mode = TeamChatModels.normalizeContextMode(room.contextBudgetMode);
        String brief = room.brief != null ? room.brief.trim() : "";
        if (TeamChatModels.CONTEXT_TURN_ONLY.equals(mode)) {
            if (brief.isEmpty()) return "";
            return "【群背景】\n" + clipHead(brief, TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_COMPACT));
        }
        boolean compact = TeamChatModels.CONTEXT_COMPACT.equals(mode);
        int budget = TeamChatModels.contextBudgetChars(mode);
        int remaining = budget - CONTEXT_HEADER.length() - CONTEXT_FOOTER.length();
        StringBuilder body = new StringBuilder();

        // 各段按优先级依次取用各自的份额，前面用不完的额度留给最后的对话摘要
        String title = "【群背景】\n";
        int cap = Math.min(remaining - title.length() - 1, budget * 25 / 100);
        if (!brief.isEmpty() && cap > 0) {
            String t = clipHead(brief, cap);
            body.append(title).append(t).append('\n');
            remaining -= title.length() + t.length() + 1;
        }

        String memory = room.sharedMemory != null ? room.sharedMemory.trim() : "";
        title = "【群记忆板】已确认结论与待定事项\n";
        cap = Math.min(remaining - title.length() - 1, budget * 30 / 100);
        if (!memory.isEmpty() && cap > 0) {
            String t = clipTail(memory, cap);
            body.append(title).append(t).append('\n');
            remaining -= title.length() + t.length() + 1;
        }

        title = "【钉选结论】\n";
        cap = Math.min(remaining - title.length(), budget * 15 / 100);
        if (!room.pinnedFacts.isEmpty() && cap > 0) {
            // 额度不够时优先保留最新钉选的
            List<String> lines = new ArrayList<>();
            int used = 0;
            for (int i = room.pinnedFacts.size() - 1; i >= 0; i--) {
                String line = "- " + room.pinnedFacts.get(i) + "\n";
                if (lines.isEmpty() && line.length() > cap && cap > 20) {
                    line = clipHead(line, cap - 1) + "\n";
                }
                if (used + line.length() > cap) break;
                lines.add(0, line);
                used += line.length();
            }
            if (!lines.isEmpty()) {
                body.append(title);
                for (String line : lines) body.append(line);
                remaining -= title.length() + used;
            }
        }

        title = "【最近对话摘要】\n";
        cap = remaining - title.length();
        List<String[]> rounds = summarizeRounds(pastMessages(room.messages, currentGoal), compact ? 2 : 4,
                compact ? 80 : 160, compact ? 160 : 320);
        if (!rounds.isEmpty() && cap > 0) {
            List<String> lines = new ArrayList<>();
            int used = 0;
            for (int i = rounds.size() - 1; i >= 0; i--) {
                String line = "用户：" + rounds.get(i)[0] + "\n结论：" + rounds.get(i)[1] + "\n";
                // 最新一轮放不下时截短保留，更早的轮次放不下就不带
                if (lines.isEmpty() && line.length() > cap && cap > 20) {
                    line = clipHead(line, cap - 1) + "\n";
                }
                if (used + line.length() > cap) break;
                lines.add(0, line);
                used += line.length();
            }
            if (!lines.isEmpty()) {
                body.append(title);
                for (String line : lines) body.append(line);
            }
        }

        if (body.length() == 0) return "";
        return CONTEXT_HEADER + body + CONTEXT_FOOTER;
    }

    private static List<TeamChatModels.TeamMessage> pastMessages(
            List<TeamChatModels.TeamMessage> messages, String currentGoal) {
        if (currentGoal == null) return messages;
        for (int i = messages.size() - 1; i >= 0; i--) {
            TeamChatModels.TeamMessage m = messages.get(i);
            if (TeamChatModels.SENDER_USER.equals(m.senderType)) {
                return currentGoal.trim().equals(m.content.trim()) ? messages.subList(0, i) : messages;
            }
        }
        return messages;
    }

    /**
     * 把消息流切成「用户目标 → 结论」的轮次，返回最近 maxRounds 轮（旧在前），每项为 {目标, 结论} 单行文本。
     * 结论取该轮最后一条总管消息（去掉记忆更新块），没有则取最后一条专员消息；没有任何回复的轮次跳过。
     */
    static List<String[]> summarizeRounds(
            List<TeamChatModels.TeamMessage> messages, int maxRounds, int goalMax, int conclusionMax) {
        List<String[]> out = new ArrayList<>();
        if (messages == null) return out;
        String goal = null;
        String chief = null;
        String specialist = null;
        for (int i = 0; i <= messages.size(); i++) {
            TeamChatModels.TeamMessage m = i < messages.size() ? messages.get(i) : null;
            if (m == null || TeamChatModels.SENDER_USER.equals(m.senderType)) {
                String conclusion = chief != null ? chief : specialist;
                if (goal != null && conclusion != null) {
                    String c = oneLine(stripMemoryUpdateBlock(conclusion));
                    if (!c.isEmpty()) {
                        out.add(new String[]{clipHead(oneLine(goal), goalMax), clipHead(c, conclusionMax)});
                    }
                }
                goal = m != null ? m.content : null;
                chief = null;
                specialist = null;
            } else if (TeamChatModels.SENDER_CHIEF.equals(m.senderType)) {
                chief = m.content;
            } else if (TeamChatModels.SENDER_SPECIALIST.equals(m.senderType)) {
                specialist = m.content;
            }
        }
        while (out.size() > Math.max(0, maxRounds)) out.remove(0);
        return out;
    }

    /**
     * 把新增内容并入群记忆板：按行去重追加，总长超过 maxChars 时从最旧的行开始丢弃。
     */
    public static String mergeMemory(String existing, String addition, int maxChars) {
        List<String> lines = new ArrayList<>();
        for (String src : new String[]{existing, addition}) {
            if (src == null) continue;
            for (String raw : src.split("\\r?\\n")) {
                String line = raw.trim();
                if (!line.isEmpty() && !lines.contains(line)) lines.add(line);
            }
        }
        int total = -1;
        for (String l : lines) total += l.length() + 1;
        while (lines.size() > 1 && total > maxChars) {
            total -= lines.remove(0).length() + 1;
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        return clipTail(sb.toString(), Math.max(0, maxChars));
    }

    /** 提取总管汇总里 [MEMORY_UPDATE]...[/MEMORY_UPDATE] 的内容；没有或写「无」时返回空串 */
    public static String extractMemoryUpdate(String chiefSynthesisReply) {
        if (chiefSynthesisReply == null) return "";
        Matcher m = MEMORY_BLOCK.matcher(chiefSynthesisReply);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String part = m.group(1).trim();
            String lower = part.toLowerCase(Locale.ROOT);
            if (part.isEmpty() || part.equals("无") || part.equals("暂无") || lower.equals("none")) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(part);
        }
        return sb.toString();
    }

    /** 去掉 [MEMORY_UPDATE] 块，得到给用户展示的干净正文 */
    public static String stripMemoryUpdateBlock(String text) {
        if (text == null) return "";
        return MEMORY_BLOCK.matcher(text).replaceAll("").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static String withContext(TeamChatModels.TeamRoom room, String userGoal, String prompt) {
        String ctx = buildContextBlock(room, userGoal);
        return ctx.isEmpty() ? prompt : ctx + "\n\n" + prompt;
    }

    public static String buildChiefDispatchPrompt(
            TeamChatModels.TeamRoom room,
            String userGoal,
            List<TeamChatModels.TeamMember> specialists,
            Map<Long, Account> accountMap) {
        return withContext(room, userGoal, buildChiefDispatchPrompt(userGoal, specialists, accountMap));
    }

    public static String buildSpecialistPrompt(
            TeamChatModels.TeamRoom room,
            TeamChatModels.TeamMember member,
            String userGoal,
            String subtask,
            boolean enforceHandoff) {
        return withContext(room, userGoal, buildSpecialistPrompt(member, userGoal, subtask, enforceHandoff));
    }

    public static String buildReviewerPrompt(
            TeamChatModels.TeamRoom room,
            String userGoal,
            List<TeamChatModels.TeamMessage> handoffs) {
        return withContext(room, userGoal, buildReviewerPrompt(userGoal, handoffs));
    }

    /** 带群上下文的最终汇总 Prompt，并要求总管在末尾附上可写入群记忆板的 [MEMORY_UPDATE] 块 */
    public static String buildChiefSynthesisPrompt(
            TeamChatModels.TeamRoom room,
            String userGoal,
            List<TeamChatModels.TeamMessage> handoffs,
            String reviewNote) {
        String base = buildChiefSynthesisPrompt(userGoal, handoffs, reviewNote);
        if (room == null) return base;
        return withContext(room, userGoal, base
                + "\n\n如果本轮产生了今后还要用到的结论或待定事项，请在回复最后另起一段，按以下格式附上不超过 5 条、"
                + "每条一行的简短记录（会写入群记忆板，已在群记忆板里的不要重复；没有就不要写这一段）：\n"
                + "[MEMORY_UPDATE]\n- 已确认：...\n- 待定：...\n[/MEMORY_UPDATE]");
    }

    /** 评审退件后，让被点名的专员按意见返工的 Prompt */
    public static String buildRevisionPrompt(
            TeamChatModels.TeamRoom room,
            TeamChatModels.TeamMember member,
            String userGoal,
            String originalSubtask,
            String previousOutput,
            String reviewFeedback,
            boolean enforceHandoff) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是团队中的【").append(member.roleLabel).append("】。评审员退回了你上一版的成果，请按评审意见返工。\n");
        sb.append("职责要求：").append(member.effectiveInstruction()).append('\n');
        sb.append("总体目标：").append(userGoal).append('\n');
        sb.append("原子任务：").append(originalSubtask).append("\n\n");
        sb.append("你上一版的成果：\n").append(truncate(previousOutput, 1600)).append("\n\n");
        sb.append("评审意见：\n").append(truncate(reviewFeedback, 800)).append("\n\n");
        sb.append("请逐条回应评审意见，给出修正后的完整成果（不要只写改动部分）；不认同的意见请说明理由。\n");
        if (enforceHandoff) appendHandoffFormat(sb);
        return withContext(room, userGoal, sb.toString());
    }

    /**
     * 把退件结果里点名的 `@角色名` 对应到具体专员（不会返回评审员自己）；未点名或对不上时返回 null。
     */
    public static TeamChatModels.TeamMember resolveReviewTarget(
            ReviewResult result,
            List<TeamChatModels.TeamMember> specialists,
            Map<Long, Account> accountMap) {
        if (result == null || result.passed || result.targetRoleTag.isEmpty() || specialists == null) return null;
        List<TeamChatModels.TeamMember> candidates = new ArrayList<>();
        for (TeamChatModels.TeamMember m : specialists) {
            if (!TeamChatModels.ROLE_REVIEWER.equals(m.role)) candidates.add(m);
        }
        Map<Long, Account> accs = accountMap != null ? accountMap : new LinkedHashMap<Long, Account>();
        TeamChatModels.TeamMember hit = matchMemberByTag(result.targetRoleTag, candidates, accs);
        if (hit != null) return hit;
        // 「@执行员补充数据」这类角色名后面紧跟正文的写法
        String lower = result.targetRoleTag.toLowerCase(Locale.ROOT);
        for (TeamChatModels.TeamMember m : candidates) {
            if (m.roleLabel != null && !m.roleLabel.isEmpty()
                    && lower.startsWith(m.roleLabel.toLowerCase(Locale.ROOT))) return m;
        }
        return null;
    }

    private static void appendHandoffFormat(StringBuilder sb) {
        sb.append("\n请务必使用以下「四栏交接单」格式回复（不确定的不要猜，如无需要批准事项写“无”）：\n");
        sb.append("产出：...\n");
        sb.append("还不确定：...\n");
        sb.append("需要批准：无（或写明需要人工拍板的高风险动作）\n");
        sb.append("证据：...\n");
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    private static String clipHead(String s, int max) {
        if (s == null || max <= 0) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max - 1) + ELLIPSIS;
    }

    private static String clipTail(String s, int max) {
        if (s == null || max <= 0) return "";
        if (s.length() <= max) return s;
        return ELLIPSIS + s.substring(s.length() - max + 1);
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
        if (enforceHandoff) appendHandoffFormat(sb);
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
        sb.append("- 若需要返工，第一行写 [REJECT]，随后明确写出需要补充或修正的点，并用 @角色名 点名需要返工的专员。");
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
        int reject = upper.indexOf("[REJECT]");
        boolean rejected;
        if (reject >= 0) {
            rejected = true;
        } else if (upper.contains("[PASS]")) {
            // 明确写了 [PASS] 时，正文里的「无需退回」之类不算退件
            rejected = false;
        } else {
            rejected = text.contains("退回") || text.contains("退件");
        }
        if (!rejected) return new ReviewResult(true, text.trim());
        String tag = "";
        Matcher m = INLINE_MENTION.matcher(text);
        if (m.find(Math.max(0, reject))) {
            tag = m.group(1).replaceAll("[*`。.、!！?？)）】\\]]+$", "").trim();
        }
        return new ReviewResult(false, text.trim(), tag);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n…(已截断)";
    }
}
