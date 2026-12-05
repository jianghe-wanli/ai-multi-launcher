package com.seekstars.muselauncher;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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

    private static final String D_CALL = "CALL";
    private static final String D_ASSIGN = "ASSIGN";
    private static final String D_BOARD = "BOARD";
    private static final String D_ASK = "ASK_USER";
    private static final String D_FINAL = "FINAL";
    private static final String D_PROSE = "";
    /** 整行是一条控制指令：可带列表符号、加粗、中英文方括号，指令名后可直接跟内容 */
    private static final Pattern DIRECTIVE_LINE = Pattern.compile(
            "^\\s*(?:(?:[-*•>]|\\d+[.)、])\\s+)?([*`_]*)[\\[【]\\s*(/?)\\s*"
                    + "(CALL|ASSIGN|BOARD|ASK[_\\s-]?USER|FINAL)(?![A-Za-z_])\\s*[:：]?\\s*([^\\]】]*)[\\]】]"
                    + "[*`_]*\\s*[:：]?\\s*(.*)$",
            Pattern.CASE_INSENSITIVE);
    /** 写在一行中间的控制指令（如「好的。[FINAL] 答案」），用来把这一行从指令处拆开 */
    private static final Pattern INLINE_DIRECTIVE = Pattern.compile(
            "[*`_]*[\\[【]\\s*/?\\s*(?:CALL\\s*@|ASSIGN\\s|BOARD\\s*[\\]】|｜]|ASK[_\\s-]?USER\\s*[\\]】:：]"
                    + "|FINAL\\s*[\\]】:：])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ARROW = Pattern.compile("\\s*(?:-+>|=+>|—+>|→|⇒|➜|➡)\\s*");
    private static final Pattern PIPE = Pattern.compile("\\s*[|｜]\\s*");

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

    /** 总管 [ASSIGN] 指令：给某个账号任命（或改任）角色 */
    public static final class RoleAssignment {
        public final Account account;
        public final String roleLabel;
        public final String instruction;

        public RoleAssignment(Account account, String roleLabel, String instruction) {
            this.account = account;
            this.roleLabel = roleLabel != null ? roleLabel : "";
            this.instruction = instruction != null ? instruction : "";
        }
    }

    /** 总管 [BOARD] 指令：新增或更新任务板的一项 */
    public static final class BoardUpdate {
        public final String title;
        public final String status;
        public final String ownerLabel;

        public BoardUpdate(String title, String status, String ownerLabel) {
            this.title = title != null ? title : "";
            this.status = TeamChatModels.normalizeBoardStatus(status);
            this.ownerLabel = ownerLabel != null ? ownerLabel : "";
        }
    }

    /** 总管一步回复解析出的决定。调用方应先执行 assignments，再执行 boardUpdates 和 calls */
    public static final class ChiefDecision {
        public final List<DispatchTask> calls = new ArrayList<>();
        public final List<RoleAssignment> assignments = new ArrayList<>();
        public final List<BoardUpdate> boardUpdates = new ArrayList<>();
        /** [CALL] 点了名但对不上任何可用专员的角色名，可在下一步提示总管改正 */
        public final List<String> unresolvedCallTags = new ArrayList<>();
        public String askUserQuestion = "";
        public String finalAnswer = "";
        /** 本轮到此结束：有 [FINAL] 且没有 [CALL] / [ASK_USER]，或整段回复没有任何指令 */
        public boolean isFinal;
        public boolean needsUserInput;
        /** 回复里是否出现过任何控制指令 */
        public boolean hasDirectives;
        /** 给用户看的正文：去掉控制指令后的文字，保留 [FINAL] / [ASK_USER] 的内容 */
        public String cleanDisplayText = "";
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
        if (TeamChatModels.isLargeContextMode(mode)) {
            return buildLargeContext(room, mode, -1L, false, currentGoal, null);
        }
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

    /**
     * 给某个账号看的群上下文块。
     * turn_only 只有群背景；delta 带群背景、群记忆板、钉选结论，再加该账号还没见过的其他成员消息原文
     * （游标为 0 时等同于同步最近的全部对话；群设成每次新开会话时不看游标，连该账号自己的消息也带上），上限 32000 字；
     * full 带完整群对话，上限 48000 字；旧的 compact / standard 仍返回摘要块。
     * 超出上限时保留最新的消息并注明省略了几条。发送成功后由调用方用 markAccountSeenUpTo 推进游标。
     */
    public static String buildContextBlockForAccount(TeamChatModels.TeamRoom room, long targetAccountId) {
        return buildContextBlockForAccount(room, targetAccountId, null, null);
    }

    private static String buildContextBlockForAccount(
            TeamChatModels.TeamRoom room, long targetAccountId, String currentGoal, Set<Long> excludeMsgIds) {
        if (room == null) return "";
        String mode = TeamChatModels.normalizeContextMode(room.contextBudgetMode);
        if (!TeamChatModels.isLargeContextMode(mode)) return buildContextBlock(room, currentGoal);
        return buildLargeContext(room, mode, targetAccountId,
                TeamChatModels.CONTEXT_DELTA.equals(mode), currentGoal, excludeMsgIds);
    }

    private static long lastSeenFor(TeamChatModels.TeamRoom room, long accountId) {
        // 每次任务新开网页会话时，模型那边没有任何历史，游标不作数
        if (room.usesFreshThreads()) return 0L;
        Long v = room.accountLastSeenMsgId.get(accountId);
        return v != null ? v : 0L;
    }

    private static String messageHeading(TeamChatModels.TeamMessage m) {
        if (TeamChatModels.SENDER_USER.equals(m.senderType)) return "〔用户〕";
        String role = m.roleLabel != null && !m.roleLabel.isEmpty() ? m.roleLabel
                : (TeamChatModels.SENDER_CHIEF.equals(m.senderType) ? "总管" : "专员");
        return m.senderName != null && !m.senderName.isEmpty()
                ? "〔" + role + " · " + m.senderName + "〕" : "〔" + role + "〕";
    }

    /** 把消息按原文排进 cap 字以内：从最新的往回取，放不下的更早消息省略并注明条数 */
    private static String renderMessages(List<TeamChatModels.TeamMessage> msgs, int cap) {
        int noteReserve = 40;
        List<String> entries = new ArrayList<>();
        int used = 0;
        int i = msgs.size() - 1;
        for (; i >= 0; i--) {
            TeamChatModels.TeamMessage m = msgs.get(i);
            String entry = messageHeading(m) + "\n" + m.content.trim() + "\n\n";
            int room = cap - noteReserve - used;
            if (entry.length() > room) {
                // 最新一条放不下时截短保留，更早的放不下就不带
                if (entries.isEmpty() && room > 60) {
                    entries.add(clipHead(entry, room - 2) + "\n\n");
                    i--;
                }
                break;
            }
            entries.add(0, entry);
            used += entry.length();
        }
        if (entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int omitted = i + 1;
        if (omitted > 0) sb.append("（更早的 ").append(omitted).append(" 条消息因长度省略）\n");
        for (String e : entries) sb.append(e);
        return sb.toString();
    }

    private static String buildLargeContext(
            TeamChatModels.TeamRoom room, String mode, long targetAccountId, boolean deltaOnly,
            String currentGoal, Set<Long> excludeMsgIds) {
        int budget = TeamChatModels.contextBudgetChars(mode);
        int remaining = budget - CONTEXT_HEADER.length() - CONTEXT_FOOTER.length();
        StringBuilder body = new StringBuilder();

        String brief = room.brief != null ? room.brief.trim() : "";
        if (!brief.isEmpty()) body.append("【群背景】\n").append(brief).append('\n');
        String memory = room.sharedMemory != null ? room.sharedMemory.trim() : "";
        if (!memory.isEmpty()) body.append("【群记忆板】已确认结论与待定事项\n").append(memory).append('\n');
        if (!room.pinnedFacts.isEmpty()) {
            body.append("【钉选结论】\n");
            for (String p : room.pinnedFacts) body.append("- ").append(p).append('\n');
        }
        // 这三段各有长度上限，合计远小于预算；这里只是兜底
        if (body.length() > remaining / 2) body.setLength(remaining / 2);
        remaining -= body.length();

        // 每次任务新开网页会话的群，模型那边什么都没有：不看游标，自己说过的也要带上
        if (room.usesFreshThreads()) deltaOnly = false;
        long lastSeen = deltaOnly && targetAccountId > 0 ? lastSeenFor(room, targetAccountId) : 0L;
        List<TeamChatModels.TeamMessage> picked = new ArrayList<>();
        for (TeamChatModels.TeamMessage m : pastMessages(room.messages, currentGoal)) {
            if (TeamChatModels.SENDER_SYSTEM.equals(m.senderType)
                    || TeamChatModels.SENDER_ACTION.equals(m.senderType)) continue;
            if (m.content == null || m.content.trim().isEmpty()) continue;
            if (excludeMsgIds != null && excludeMsgIds.contains(m.id)) continue;
            if (deltaOnly && targetAccountId > 0
                    && (m.id <= lastSeen || m.accountId == targetAccountId)) continue;
            picked.add(m);
        }
        String title = lastSeen > 0
                ? "【新增群消息】你上次参与之后，其他成员的新消息（原文）\n"
                : "【群对话记录】（原文，旧在前）\n";
        String rendered = renderMessages(picked, remaining - title.length());
        if (!rendered.isEmpty()) body.append(title).append(rendered.trim()).append('\n');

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

    // ───────── 总管自主编排：指令协议 ─────────

    /**
     * 构造自主总管每一步的 Prompt。stepIndex 从 1 开始，是总管在本轮的第几步；
     * roundTranscript 是本轮目前为止的消息（专员交接、用户补充等）。
     * 说明剩余步数、现有专员、可任命的空闲账号、任务板现状和五种指令的写法。
     */
    public static String buildAutonomousChiefPrompt(
            TeamChatModels.TeamRoom room,
            String userGoal,
            int stepIndex,
            List<TeamChatModels.TeamMessage> roundTranscript,
            List<Account> allAccounts,
            Map<Long, Account> accountMap) {
        if (room == null) return userGoal != null ? userGoal : "";
        List<Account> accounts = allAccounts != null ? allAccounts : new ArrayList<Account>();
        Map<Long, Account> accs = accountMapOf(accounts, accountMap);
        long chiefId = room.config.chiefAccountId;
        int maxSteps = TeamChatModels.clampAutonomousSteps(room.maxAutonomousSteps);
        int step = Math.max(1, Math.min(maxSteps, stepIndex));
        int left = maxSteps - step;
        List<TeamChatModels.TeamMessage> transcript =
                roundTranscript != null ? roundTranscript : new ArrayList<TeamChatModels.TeamMessage>();

        StringBuilder sb = new StringBuilder();
        sb.append("你是本群的【总管（Chief）】，拥有自主编排权：自己决定要不要派工、派给谁、分几步、何时收尾。\n");
        sb.append("简单问题直接回答即可，不必派工；复杂任务再拆给专员，专员做完的细节不要重做。\n\n");

        sb.append("【步数预算】当前第 ").append(step).append(" / ").append(maxSteps).append(" 步，");
        if (left > 0) {
            sb.append("之后还剩 ").append(left).append(" 步。每次回复算一步，请合理安排，尽量在同一步里并行派出互不依赖的子任务。\n\n");
        } else {
            sb.append("这是最后一步：不能再派工，必须用 [FINAL] 给出最终答复（确实缺少关键信息时用 [ASK_USER]）。\n\n");
        }

        List<TeamChatModels.TeamMember> specialists = room.config.activeSpecialists();
        Set<Long> busy = new HashSet<>();
        busy.add(chiefId);
        sb.append("【当前专员】\n");
        if (specialists.isEmpty()) sb.append("（暂无）\n");
        for (TeamChatModels.TeamMember m : specialists) {
            busy.add(m.accountId);
            Account a = accs.get(m.accountId);
            sb.append("- @").append(m.roleLabel)
                    .append("（").append(a != null ? a.name : ("账号" + m.accountId)).append("）：")
                    .append(m.effectiveInstruction()).append('\n');
        }
        if (room.allowDynamicRoleAssign) {
            StringBuilder idle = new StringBuilder();
            for (Account a : accounts) {
                if (!busy.contains(a.id)) idle.append("- ").append(a.name).append('\n');
            }
            sb.append("【空闲账号】可用 [ASSIGN] 临时任命角色；也可以用 [ASSIGN] 给现有专员改任\n")
                    .append(idle.length() > 0 ? idle : "（暂无）\n");
        }

        sb.append("【任务板】\n");
        if (room.taskBoard.isEmpty()) sb.append("（空）\n");
        for (TeamChatModels.BoardItem b : room.taskBoard) {
            sb.append("- ").append(b.title).append(" | ").append(b.status);
            if (!b.ownerLabel.isEmpty()) sb.append(" | ").append(b.ownerLabel);
            sb.append('\n');
        }

        sb.append("\n【指令写法】每条指令单独一行，指令之外可以写给用户看的说明：\n");
        if (left > 0) {
            sb.append("[CALL @角色名] 具体子任务与完成标准 —— 派工给专员，一步里可以写多条\n");
            if (room.allowDynamicRoleAssign) {
                sb.append("[ASSIGN 账号名 -> 角色名 | 职责说明] —— 任命或改任角色，同一步里随后就能 [CALL @角色名]\n");
            }
        }
        sb.append("[BOARD] 任务标题 | pending/running/done/blocked | 负责人 —— 新增或更新任务板的一项（标题相同即更新）\n");
        sb.append("[ASK_USER] 问题 —— 缺少只有用户能给的关键信息时提问，本轮暂停等用户回答\n");
        sb.append("[FINAL] 最终答复 —— 任务完成时给出完整结论，可以写多行；写了 [FINAL] 本轮即结束\n");
        sb.append("收尾时如有今后还要用到的结论，可在 [FINAL] 末尾附上：\n")
                .append("[MEMORY_UPDATE]\n- 已确认：...\n- 待定：...\n[/MEMORY_UPDATE]\n");

        sb.append("\n用户目标：\n").append(userGoal != null ? userGoal.trim() : "").append('\n');

        // 本轮进展：总管用同一个网页会话时，它自己说过的和已同步过的不再重复
        boolean delta = TeamChatModels.CONTEXT_DELTA.equals(
                TeamChatModels.normalizeContextMode(room.contextBudgetMode));
        long lastSeen = delta ? lastSeenFor(room, chiefId) : 0L;
        boolean skipOwn = delta && !room.usesFreshThreads();
        Set<Long> transcriptIds = new HashSet<>();
        List<TeamChatModels.TeamMessage> progress = new ArrayList<>();
        for (TeamChatModels.TeamMessage m : transcript) {
            if (m == null) continue;
            if (m.id > 0) transcriptIds.add(m.id);
            if (TeamChatModels.SENDER_SYSTEM.equals(m.senderType)
                    || TeamChatModels.SENDER_ACTION.equals(m.senderType)) continue;
            if (m.content == null || m.content.trim().isEmpty()) continue;
            if (TeamChatModels.SENDER_USER.equals(m.senderType) && userGoal != null
                    && userGoal.trim().equals(m.content.trim())) continue;
            if (m.id > 0 && m.id <= lastSeen) continue;
            if (skipOwn && m.accountId == chiefId) continue;
            progress.add(m);
        }
        String rendered = renderMessages(progress,
                Math.max(TeamChatModels.contextBudgetChars(TeamChatModels.CONTEXT_DELTA),
                        TeamChatModels.contextBudgetChars(room.contextBudgetMode)));
        if (!rendered.isEmpty()) {
            sb.append("\n【本轮进展】专员交接与新消息（原文）\n").append(rendered.trim()).append('\n');
        } else if (step > 1) {
            sb.append("\n【本轮进展】暂无新的专员回复。\n");
        }
        sb.append("\n请给出你这一步的决定。");

        String ctx = buildContextBlockForAccount(room, chiefId, userGoal, transcriptIds);
        return ctx.isEmpty() ? sb.toString() : ctx + "\n\n" + sb;
    }

    private static Map<Long, Account> accountMapOf(List<Account> accounts, Map<Long, Account> accountMap) {
        Map<Long, Account> out = new LinkedHashMap<>();
        if (accounts != null) {
            for (Account a : accounts) {
                if (a != null) out.put(a.id, a);
            }
        }
        if (accountMap != null) out.putAll(accountMap);
        return out;
    }

    private static final class Segment {
        final String type;
        final String inside;
        final StringBuilder text = new StringBuilder();

        Segment(String type, String inside) {
            this.type = type;
            this.inside = inside;
        }
    }

    /** 把总管回复切成「正文段 / 指令段」，保持原有顺序 */
    private static List<Segment> scanDirectives(String text) {
        List<Segment> segs = new ArrayList<>();
        if (text == null) return segs;
        List<String> lines = new ArrayList<>();
        for (String raw : text.split("\\r?\\n", -1)) {
            // 指令写在一行中间时，从指令处拆成两行
            String rest = raw;
            while (!DIRECTIVE_LINE.matcher(rest).matches()) {
                Matcher im = INLINE_DIRECTIVE.matcher(rest);
                if (rest.length() < 2 || !im.find(1) || rest.substring(0, im.start()).trim().isEmpty()) break;
                lines.add(rest.substring(0, im.start()));
                rest = rest.substring(im.start());
            }
            lines.add(rest);
        }

        Segment open = null;
        Segment prose = null;
        for (String line : lines) {
            Matcher m = DIRECTIVE_LINE.matcher(line);
            if (m.matches()) {
                String tail = m.group(5).trim();
                // 「**[ASK_USER]：** 问题」这种把冒号也包进加粗里的写法
                if (!m.group(1).isEmpty() && tail.startsWith(m.group(1))) {
                    tail = tail.substring(m.group(1).length()).trim();
                }
                if (!m.group(2).isEmpty()) {
                    // [/FINAL] 这类结束标记
                    open = null;
                    prose = null;
                    if (!tail.isEmpty()) {
                        prose = new Segment(D_PROSE, "");
                        prose.text.append(tail);
                        segs.add(prose);
                    }
                    continue;
                }
                String type = m.group(3).toUpperCase(Locale.ROOT);
                if (type.startsWith("ASK")) type = D_ASK;
                Segment seg = new Segment(type, m.group(4).trim());
                seg.text.append(D_FINAL.equals(type) || D_ASK.equals(type) ? tail : stripDanglingBold(tail));
                segs.add(seg);
                // CALL / ASK_USER 可续到下一个空行，FINAL 续到下一条指令或结尾；ASSIGN / BOARD 只占一行
                open = D_CALL.equals(type) || D_ASK.equals(type) || D_FINAL.equals(type) ? seg : null;
                prose = null;
                continue;
            }
            if (open != null && (D_FINAL.equals(open.type) || !line.trim().isEmpty())) {
                open.text.append('\n').append(line);
                continue;
            }
            open = null;
            if (prose == null) {
                prose = new Segment(D_PROSE, "");
                segs.add(prose);
            } else {
                prose.text.append('\n');
            }
            prose.text.append(line);
        }
        return segs;
    }

    private static String stripDanglingBold(String s) {
        String t = s.trim();
        int count = 0;
        for (int i = t.indexOf("**"); i >= 0; i = t.indexOf("**", i + 2)) count++;
        if (count % 2 == 1 && t.endsWith("**")) t = t.substring(0, t.length() - 2).trim();
        return t;
    }

    private static String cleanTag(String s) {
        return s == null ? "" : s.replaceAll("[*`_@＠\\s]+", "");
    }

    private static String displayTextOf(List<Segment> segs) {
        StringBuilder sb = new StringBuilder();
        for (Segment s : segs) {
            if (!D_PROSE.equals(s.type) && !D_FINAL.equals(s.type) && !D_ASK.equals(s.type)) continue;
            String t = s.text.toString().trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(t);
        }
        return sb.toString().replaceAll("\\n{3,}", "\n\n").trim();
    }

    /**
     * 去掉控制指令，得到给用户看的正文：[CALL] / [ASSIGN] / [BOARD] 整条去掉（它们由动作卡片和任务板呈现），
     * [ASK_USER] / [FINAL] 只去掉标记、保留内容。
     */
    public static String stripControlDirectives(String text) {
        return displayTextOf(scanDirectives(text));
    }

    private static Account matchAccountByName(String name, List<Account> accounts) {
        String key = name == null ? "" : name.replaceAll("[*`@＠\\s]+", "").toLowerCase(Locale.ROOT);
        if (key.isEmpty() || accounts == null) return null;
        for (Account a : accounts) {
            if (a != null && a.name != null
                    && a.name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT).equals(key)) return a;
        }
        Account hit = null;
        for (Account a : accounts) {
            if (a == null || a.name == null) continue;
            if (a.name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT).contains(key)) {
                if (hit != null) return null; // 对上不止一个账号，不猜
                hit = a;
            }
        }
        return hit;
    }

    /**
     * 解析自主总管一步的回复。
     * 认得 `[CALL @角色名] 子任务`、`[ASSIGN 账号名 -> 角色名 | 职责]`、`[BOARD] 标题 | 状态 | 负责人`、
     * `[ASK_USER] 问题`、`[FINAL] 最终答复`；没有 [CALL] 时退而认 `@角色名：子任务` 派工行。
     * 容忍中英文冒号、全角竖线、`→`、加粗、中文方括号和多行 [FINAL]。
     * [CALL] 可以点本条回复里刚用 [ASSIGN] 任命的角色，此时 DispatchTask.member 是尚未入库的临时成员，
     * 调用方先用 TeamChatStore.assignOrUpdateRole 落库再派工。
     * 群关闭了动态任命时 [ASSIGN] 被忽略；指向总管自己或对不上账号的 [ASSIGN] 也被忽略。
     * 整段回复没有任何指令时视为总管直接作答：isFinal = true，finalAnswer 为回复原文。
     */
    public static ChiefDecision parseChiefDecision(
            String chiefReply,
            TeamChatModels.TeamRoom room,
            List<Account> allAccounts,
            Map<Long, Account> accountMap) {
        ChiefDecision d = new ChiefDecision();
        if (chiefReply == null || chiefReply.trim().isEmpty()) return d;
        List<Account> accounts = allAccounts != null ? allAccounts : new ArrayList<Account>();
        if (accounts.isEmpty() && accountMap != null) accounts = new ArrayList<>(accountMap.values());
        Map<Long, Account> accs = accountMapOf(accounts, accountMap);
        long chiefId = room != null ? room.config.chiefAccountId : -1L;
        List<TeamChatModels.TeamMember> candidates = new ArrayList<>();
        if (room != null) candidates.addAll(room.config.activeSpecialists());

        List<Segment> segs = scanDirectives(chiefReply);
        d.cleanDisplayText = displayTextOf(segs);
        StringBuilder prose = new StringBuilder();
        StringBuilder finals = new StringBuilder();
        StringBuilder asks = new StringBuilder();
        boolean sawFinal = false;
        boolean sawCall = false;

        // 先处理任命，这样同一条回复里的 [CALL] 能点到新角色
        for (Segment s : segs) {
            if (D_PROSE.equals(s.type)) {
                if (prose.length() > 0) prose.append('\n');
                prose.append(s.text);
                continue;
            }
            d.hasDirectives = true;
            if (!D_ASSIGN.equals(s.type)) continue;
            if (room != null && !room.allowDynamicRoleAssign) continue;
            String body = s.inside;
            String tail = s.text.toString().trim();
            String instruction = "";
            if (body.isEmpty()) {
                body = tail;
            } else if (!tail.isEmpty()) {
                instruction = tail;
            }
            String[] lr = ARROW.split(body, 2);
            if (lr.length < 2) continue;
            String[] rp = PIPE.split(lr[1], 2);
            if (rp.length < 2) rp = lr[1].split("\\s*[:：]\\s*", 2);
            String label = TeamChatModels.sanitizeRoleLabel(rp[0]);
            if (rp.length > 1 && !rp[1].trim().isEmpty()) {
                instruction = instruction.isEmpty() ? rp[1].trim() : rp[1].trim() + " " + instruction;
            }
            Account acc = matchAccountByName(lr[0], accounts);
            if (acc == null || acc.id == chiefId || label.isEmpty()) continue;
            d.assignments.add(new RoleAssignment(acc, label, instruction));
            for (int i = candidates.size() - 1; i >= 0; i--) {
                if (candidates.get(i).accountId == acc.id) candidates.remove(i);
            }
            candidates.add(new TeamChatModels.TeamMember(
                    acc.id, TeamChatModels.roleForLabel(label), label, instruction, true));
        }

        Map<Long, DispatchTask> dedup = new LinkedHashMap<>();
        for (Segment s : segs) {
            String text = s.text.toString().trim();
            if (D_CALL.equals(s.type)) {
                sawCall = true;
                String tag = s.inside;
                String task = text;
                if (task.isEmpty()) {
                    // 「[CALL @角色名：子任务]」「[CALL @角色名 子任务]」整条写在括号里
                    String[] parts = tag.split("\\s*[:：|｜]\\s*|\\s+", 2);
                    if (parts.length == 2) {
                        tag = parts[0];
                        task = parts[1].trim();
                    }
                }
                tag = cleanTag(tag);
                if (tag.isEmpty() || task.isEmpty()) continue;
                TeamChatModels.TeamMember member = matchMemberByTag(tag, candidates, accs);
                Account acc = member != null ? accs.get(member.accountId) : null;
                if (acc == null) {
                    if (!d.unresolvedCallTags.contains(tag)) d.unresolvedCallTags.add(tag);
                    continue;
                }
                DispatchTask prev = dedup.get(acc.id);
                dedup.put(acc.id, new DispatchTask(member, acc,
                        prev == null ? task : prev.subtask + "\n" + task));
            } else if (D_BOARD.equals(s.type)) {
                String body = s.inside.isEmpty() ? text : (text.isEmpty() ? s.inside : s.inside + " | " + text);
                String[] parts = PIPE.split(body.trim());
                String title = parts.length > 0 ? stripDanglingBold(parts[0]) : "";
                if (title.isEmpty()) continue;
                d.boardUpdates.add(new BoardUpdate(title,
                        parts.length > 1 ? parts[1] : TeamChatModels.BOARD_PENDING,
                        parts.length > 2 ? TeamChatModels.sanitizeRoleLabel(parts[2]) : ""));
            } else if (D_ASK.equals(s.type)) {
                String q = text.isEmpty() ? s.inside : text;
                if (q.isEmpty()) continue;
                if (asks.length() > 0) asks.append('\n');
                asks.append(q);
            } else if (D_FINAL.equals(s.type)) {
                sawFinal = true;
                String f = text.isEmpty() ? s.inside : text;
                if (f.isEmpty()) continue;
                if (finals.length() > 0) finals.append("\n\n");
                finals.append(f);
            }
        }
        if (!sawCall && !candidates.isEmpty()) {
            // 总管没用 [CALL]，但按旧写法「@角色名：子任务」派了工
            for (DispatchTask t : parseChiefDispatches(prose.toString(), candidates, accs, null)) {
                dedup.put(t.account.id, t);
            }
        }
        d.calls.addAll(dedup.values());
        d.askUserQuestion = asks.toString().trim();
        d.needsUserInput = !d.askUserQuestion.isEmpty();
        d.finalAnswer = finals.toString().trim();
        // 写了 [FINAL] 标记但内容在标记之外时，取正文
        if (sawFinal && d.finalAnswer.isEmpty()) d.finalAnswer = prose.toString().trim();

        if (!d.hasDirectives && d.calls.isEmpty()) {
            d.finalAnswer = chiefReply.trim();
            d.cleanDisplayText = d.finalAnswer;
            d.isFinal = true;
        } else {
            d.isFinal = !d.finalAnswer.isEmpty() && d.calls.isEmpty() && !d.needsUserInput;
        }
        return d;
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
