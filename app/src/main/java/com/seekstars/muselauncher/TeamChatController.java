package com.seekstars.muselauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 内置「AI 团队群聊（总管 + 多角色专员 + 四栏交接单）」控制器。
 * 复用 MainActivity 的隔离 WebView 与每账号独立 Mihomo 代理，支持：
 * - 多群：自建群、按模板建群、切换、重命名、复制群配置、删除；
 * - 三层上下文：群背景 + 群记忆板 + 钉选结论按预算注入 Prompt，网页会话按群隔离；
 * - 总管自主调度循环：每一步由总管决定派工、任命角色、更新任务看板、向用户提问或收尾；
 * - 关闭自主调度时走固定三段：总管拆解派工 → 专员依次执行 → 可选评审轮（退件返工一轮）→ 总管汇总并回写群记忆板；
 * - 任何一步失败都停在该步，可重试、手动补录或跳过，不丢前面专员的成果。
 */
final class TeamChatController {

    interface Host {
        List<Account> getAccounts();
        boolean isDarkTheme();
        Context themedContext();
        /** 切换到指定账号（含其独立 Profile 与 Mihomo 节点），在主线程回调对应的 WebView（页面未必已加载完） */
        void prepareAccountWebView(Account account, WebViewCallback callback);
        /** 暂时收起群聊以查看某账号的真实 WebView（例如需要手动登录/过验证码） */
        void peekAccountWebView(Account account);
        void onTeamConfigUpdated();
    }

    interface WebViewCallback {
        void onReady(WebView webView);
    }

    interface ReplyCallback {
        void onReply(String text, boolean ok, String note);
    }

    /** 一步执行的两种出路：拿到回复（自动抓取或手动补录），或被用户跳过 */
    private interface StepHandler {
        void onReply(String reply);
        void onSkip();
    }

    private interface ReadyCallback {
        /** ok 为 false 时 failNote 是给用户看的原因；url 是探测到的当前页面地址 */
        void onResult(boolean ok, String failNote, String url);
    }

    private interface TextCallback {
        void onText(String text);
    }

    /** 一次调度的上下文：记下所属群，流程中途的消息都落到这个群 */
    private static final class Run {
        final int token;
        final long roomId;
        String goal = "";
        TeamChatModels.TeamConfig cfg;
        Account chief;
        List<TeamOrchestrator.DispatchTask> tasks = new ArrayList<>();
        final List<Handoff> handoffs = new ArrayList<>();
        /** 本次调度里已经准备好网页会话的账号，同一账号的后续步骤接着用同一条会话 */
        final Set<Long> threadReady = new HashSet<>();
        /** 总管自主调度循环 */
        boolean autonomous;
        /** 自主循环里总管走到了第几步 */
        int step;
        /** 最后一步遇到 [ASK_USER] 时只多给总管一步，避免反复提问停不下来 */
        boolean askOverflowUsed;
        /** 本轮目前为止的消息（用户目标、总管说明、专员交接、用户补充） */
        final List<TeamChatModels.TeamMessage> transcript = new ArrayList<>();

        Run(int token, long roomId) {
            this.token = token;
            this.roomId = roomId;
        }
    }

    private static final class Handoff {
        final TeamOrchestrator.DispatchTask task;
        TeamChatModels.TeamMessage msg;

        Handoff(TeamOrchestrator.DispatchTask task, TeamChatModels.TeamMessage msg) {
            this.task = task;
            this.msg = msg;
        }
    }

    private static final long POLL_INTERVAL_MS = 900L;
    private static final long STABLE_WAIT_MS = 2600L;
    private static final long STEP_TIMEOUT_MS = 75_000L;
    private static final long READY_POLL_MS = 600L;
    private static final long READY_TIMEOUT_MS = 15_000L;
    /** 发起跳转后，这段时间内仍停在旧地址的「就绪」不算数 */
    private static final long NAV_GRACE_MS = 5_000L;
    private static final int MAX_SHARE_CHARS = 100_000;

    private final Activity activity;
    private final Host host;
    private final TeamChatStore store;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final View overlay;
    private final View topBar;
    private final View stripBar;
    private final View bottomBar;
    private final View divider1;
    private final View divider2;
    private final android.widget.ImageButton btnBack;
    private final View titleBox;
    private final TextView titleView;
    private final TextView subtitleView;
    private final TextView btnMemory;
    private final TextView btnSetup;
    private final LinearLayout memberStrip;
    private final View statusBanner;
    private final ProgressBar statusProgress;
    private final ProgressBar statusProgressLine;
    private final TextView statusText;
    private final TextView btnActionPrimary;
    private final TextView btnActionSecondary;
    private final View recoverRow;
    private final TextView btnRetry;
    private final TextView btnManual;
    private final TextView btnSkip;
    private final View boardContainer;
    private final View boardHeader;
    private final TextView boardChevron;
    private final TextView boardTitle;
    private final TextView btnBoardClear;
    private final ScrollView boardScroll;
    private final LinearLayout boardList;
    private final View askBar;
    private final TextView askTitle;
    private final TextView askQuestion;
    private final EditText askInput;
    private final TextView btnAskReply;
    private final TextView btnAskStop;
    private final ScrollView msgScroll;
    private final LinearLayout msgList;
    private final TextView btnScrollBottom;
    private final TextView btnModeChief;
    private final TextView btnModeDirect;
    private final TextView handoffHint;
    private final EditText inputView;
    private final TextView btnSend;

    private boolean chiefMode = true;
    private boolean running = false;
    private int runToken = 0;
    private long activeAccountId = -1L;
    private Runnable pendingApprovalContinue = null;
    /** 总管 [ASK_USER] 暂停时等待用户回答的回调 */
    private TextCallback pendingAskReply = null;
    private boolean boardCollapsed = false;
    /** 消息 id -> 时间线里的视图，任务看板点选时滚动定位用 */
    private final Map<Long, View> msgViews = new HashMap<>();
    /** 正在跑的调度所属的群，没有为 -1 */
    private long activeRunRoomId = -1L;
    /** 当前这一步的状态条文案和开始时刻（elapsedRealtime），用来显示已用时长 */
    private String stepBannerText = null;
    private long stepStartMs = 0L;
    /** 看板条目 id -> 转为进行中的时刻 */
    private final Map<String, Long> boardRunningSince = new HashMap<>();
    /** 看板里当前显示的进行中胶囊：条目 id -> 胶囊 */
    private final Map<String, TextView> boardRunningPills = new HashMap<>();
    private boolean scrollBottomShown = false;
    private boolean forceScrollBottom = true;
    private long renderedRoomId = -1L;
    private final Runnable elapsedTicker = new Runnable() {
        @Override
        public void run() {
            if (!running || activity.isFinishing() || activity.isDestroyed()) return;
            updateElapsedLabels();
            main.postDelayed(this, 1000L);
        }
    };

    TeamChatController(Activity activity, View root, Host host, TeamChatStore store) {
        this.activity = activity;
        this.host = host;
        this.store = store;

        this.overlay = root.findViewById(R.id.teamChatOverlay);
        this.topBar = root.findViewById(R.id.teamTopBar);
        this.stripBar = root.findViewById(R.id.teamStripBar);
        this.bottomBar = root.findViewById(R.id.teamBottomBar);
        this.divider1 = root.findViewById(R.id.teamDivider1);
        this.divider2 = root.findViewById(R.id.teamDivider2);
        this.btnBack = root.findViewById(R.id.btnTeamBack);
        this.titleBox = root.findViewById(R.id.teamTitleBox);
        this.titleView = root.findViewById(R.id.teamChatTitle);
        this.subtitleView = root.findViewById(R.id.teamChatSubtitle);
        this.btnMemory = root.findViewById(R.id.btnTeamMemory);
        this.btnSetup = root.findViewById(R.id.btnTeamSetup);
        this.memberStrip = root.findViewById(R.id.teamMemberStrip);
        this.statusBanner = root.findViewById(R.id.teamStatusBanner);
        this.statusProgress = root.findViewById(R.id.teamProgress);
        this.statusProgressLine = root.findViewById(R.id.teamProgressLine);
        this.statusText = root.findViewById(R.id.teamStatusText);
        this.btnActionPrimary = root.findViewById(R.id.btnTeamActionPrimary);
        this.btnActionSecondary = root.findViewById(R.id.btnTeamActionSecondary);
        this.recoverRow = root.findViewById(R.id.teamRecoverRow);
        this.btnRetry = root.findViewById(R.id.btnTeamRetry);
        this.btnManual = root.findViewById(R.id.btnTeamManual);
        this.btnSkip = root.findViewById(R.id.btnTeamSkip);
        this.boardContainer = root.findViewById(R.id.teamBoardContainer);
        this.boardHeader = root.findViewById(R.id.teamBoardHeader);
        this.boardChevron = root.findViewById(R.id.teamBoardChevron);
        this.boardTitle = root.findViewById(R.id.teamBoardTitle);
        this.btnBoardClear = root.findViewById(R.id.btnTeamBoardClear);
        this.boardScroll = root.findViewById(R.id.teamBoardScroll);
        this.boardList = root.findViewById(R.id.teamBoardList);
        this.askBar = root.findViewById(R.id.teamAskUserBar);
        this.askTitle = root.findViewById(R.id.teamAskUserTitle);
        this.askQuestion = root.findViewById(R.id.teamAskUserQuestion);
        this.askInput = root.findViewById(R.id.etTeamAskUser);
        this.btnAskReply = root.findViewById(R.id.btnTeamAskReply);
        this.btnAskStop = root.findViewById(R.id.btnTeamAskStop);
        this.msgScroll = root.findViewById(R.id.teamMsgScroll);
        this.msgList = root.findViewById(R.id.teamMsgList);
        this.btnScrollBottom = root.findViewById(R.id.btnScrollBottom);
        this.btnModeChief = root.findViewById(R.id.btnTeamModeOrchestrate);
        this.btnModeDirect = root.findViewById(R.id.btnTeamModeDirect);
        this.handoffHint = root.findViewById(R.id.teamHandoffHint);
        this.inputView = root.findViewById(R.id.etTeamInput);
        this.btnSend = root.findViewById(R.id.btnTeamSend);

        btnBack.setOnClickListener(v -> close());
        titleBox.setOnClickListener(v -> showRoomsDialog());
        btnMemory.setOnClickListener(v -> showMemoryDialog());
        btnSetup.setOnClickListener(v -> showSetupDialog());

        btnModeChief.setOnClickListener(v -> setChiefMode(true));
        btnModeDirect.setOnClickListener(v -> setChiefMode(false));
        btnSend.setOnClickListener(v -> onSendClicked());
        boardHeader.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boardCollapsed = !boardCollapsed;
            renderBoard();
        });
        btnBoardClear.setOnClickListener(v -> {
            store.clearTaskBoard(store.getCurrentRoomId());
            renderBoard();
        });
        askQuestion.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        inputView.setHorizontallyScrolling(false);
        inputView.setMaxLines(5);
        btnScrollBottom.setOnClickListener(v -> scrollToBottom(true));
        msgScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateScrollBottomButton());
        msgScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateScrollBottomButton());
        msgList.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateScrollBottomButton());
        loadPersistedDomRules();
        applyTheme();
    }

    private static final String PREF_DOM_RULES = "team_dom_rules_v1";
    private static final String KEY_DOM_RULES_JSON = "custom_site_rules_json";
    private final android.util.LruCache<String, CharSequence> markdownCache = new android.util.LruCache<>(128);
    private final List<Long> renderedMsgIds = new ArrayList<>();

    private void loadPersistedDomRules() {
        try {
            String saved = activity.getSharedPreferences(PREF_DOM_RULES, Context.MODE_PRIVATE)
                    .getString(KEY_DOM_RULES_JSON, "");
            if (saved != null && !saved.trim().isEmpty()) {
                WebChatBridge.importCustomRulesJson(saved);
            }
        } catch (Exception ignored) {
        }
    }

    private void savePersistedDomRules() {
        try {
            String json = WebChatBridge.exportCustomRulesJson();
            activity.getSharedPreferences(PREF_DOM_RULES, Context.MODE_PRIVATE)
                    .edit().putString(KEY_DOM_RULES_JSON, json).apply();
        } catch (Exception ignored) {
        }
    }

    void destroy() {
        runToken++;
        running = false;
        main.removeCallbacksAndMessages(null);
        markdownCache.evictAll();
        msgViews.clear();
        renderedMsgIds.clear();
    }

    void applyTheme() {
        markdownStyle = null;
        markdownCache.evictAll();
        renderedMsgIds.clear();
        Context tc = host.themedContext();
        int bg = ContextCompat.getColor(tc, R.color.bg);
        int drawerBg = ContextCompat.getColor(tc, R.color.drawer_bg);
        int border = ContextCompat.getColor(tc, R.color.border_subtle);
        int textPrimary = ContextCompat.getColor(tc, R.color.text_primary);
        int textMuted = ContextCompat.getColor(tc, R.color.text_muted);
        int textDim = ContextCompat.getColor(tc, R.color.text_dim);
        int accentText = ContextCompat.getColor(tc, R.color.accent_text);
        int onPrimary = ContextCompat.getColor(tc, R.color.on_primary);

        overlay.setBackgroundColor(bg);
        topBar.setBackgroundColor(drawerBg);
        stripBar.setBackgroundColor(drawerBg);
        divider1.setBackgroundColor(border);
        divider2.setBackgroundColor(border);
        bottomBar.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_bottom_bar));
        btnBack.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_icon_btn));
        btnBack.setImageTintList(android.content.res.ColorStateList.valueOf(textPrimary));
        titleView.setTextColor(textPrimary);
        subtitleView.setTextColor(textMuted);
        btnMemory.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
        btnMemory.setTextColor(textPrimary);
        btnSetup.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_btn_primary_soft));
        btnSetup.setTextColor(accentText);
        statusBanner.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_card));
        statusText.setTextColor(textPrimary);
        android.content.res.ColorStateList lineTint = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(tc, R.color.blue));
        statusProgressLine.setIndeterminateTintList(lineTint);
        statusProgressLine.setProgressTintList(lineTint);
        btnScrollBottom.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_primary));
        btnScrollBottom.setTextColor(onPrimary);
        btnActionPrimary.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_primary));
        btnActionPrimary.setTextColor(onPrimary);
        btnActionSecondary.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
        btnActionSecondary.setTextColor(textPrimary);
        btnRetry.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_primary));
        btnRetry.setTextColor(onPrimary);
        btnManual.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_btn_primary_soft));
        btnManual.setTextColor(accentText);
        btnSkip.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
        btnSkip.setTextColor(textPrimary);
        boardContainer.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_card));
        boardChevron.setTextColor(textMuted);
        boardTitle.setTextColor(textPrimary);
        btnBoardClear.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
        btnBoardClear.setTextColor(textMuted);
        int amber = ContextCompat.getColor(tc, R.color.status_medium);
        GradientDrawable askBg = new GradientDrawable();
        askBg.setCornerRadius(dp(16));
        askBg.setColor(ContextCompat.getColor(tc, R.color.card_bg));
        askBg.setStroke(dp(1), withAlpha(amber, 0x99));
        askBar.setBackground(askBg);
        askTitle.setTextColor(amber);
        askQuestion.setTextColor(textPrimary);
        askInput.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_input));
        askInput.setTextColor(textPrimary);
        askInput.setHintTextColor(textDim);
        btnAskReply.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_primary));
        btnAskReply.setTextColor(onPrimary);
        btnAskStop.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
        btnAskStop.setTextColor(textPrimary);
        handoffHint.setTextColor(textDim);
        inputView.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_input));
        inputView.setTextColor(textPrimary);
        inputView.setHintTextColor(textDim);
        btnSend.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_blue_btn));
        btnSend.setTextColor(onPrimary);
        updateModeButtons();
        // 成员胶囊和消息气泡是动态生成的，换主题后按新主题重建
        if (isOpen()) renderAll();
    }

    boolean isOpen() {
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    void open() {
        if (overlay == null) return;
        forceScrollBottom = true;
        store.ensureConfigForAccounts(host.getAccounts());
        overlay.setVisibility(View.VISIBLE);
        applyTheme();
        host.onTeamConfigUpdated();
    }

    void close() {
        if (overlay != null) overlay.setVisibility(View.GONE);
    }

    String badgeText() {
        List<Account> accounts = host.getAccounts();
        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);
        int sp = cfg.activeSpecialists().size();
        if (accounts.isEmpty()) return "0";
        int rooms = store.listRooms().size();
        if (rooms > 1) return activity.getString(R.string.team_entry_badge_multi_fmt, rooms, sp);
        return activity.getString(R.string.team_entry_badge_fmt, sp);
    }

    private void setChiefMode(boolean chief) {
        this.chiefMode = chief;
        updateModeButtons();
    }

    private void updateModeButtons() {
        Context tc = host.themedContext();
        int onPrimary = ContextCompat.getColor(tc, R.color.on_primary);
        int muted = ContextCompat.getColor(tc, R.color.text_muted);
        btnModeChief.setBackground(ContextCompat.getDrawable(tc,
                chiefMode ? R.drawable.bg_pill_btn_primary : R.drawable.bg_pill_btn_muted));
        btnModeChief.setTextColor(chiefMode ? onPrimary : muted);
        btnModeDirect.setBackground(ContextCompat.getDrawable(tc,
                !chiefMode ? R.drawable.bg_pill_btn_primary : R.drawable.bg_pill_btn_muted));
        btnModeDirect.setTextColor(!chiefMode ? onPrimary : muted);
        inputView.setHint(chiefMode ? R.string.team_input_hint_chief : R.string.team_input_hint_direct);
    }

    private Map<Long, Account> accountMap() {
        Map<Long, Account> map = new HashMap<>();
        for (Account a : host.getAccounts()) map.put(a.id, a);
        return map;
    }

    private String chiefLabel() {
        return TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF);
    }

    private String contextModeShortLabel(String mode) {
        String m = TeamChatModels.normalizeContextMode(mode);
        if (TeamChatModels.CONTEXT_COMPACT.equals(m)) return activity.getString(R.string.team_ctx_short_compact);
        if (TeamChatModels.CONTEXT_TURN_ONLY.equals(m)) return activity.getString(R.string.team_ctx_short_turn_only);
        if (TeamChatModels.CONTEXT_STANDARD.equals(m)) return activity.getString(R.string.team_ctx_short_standard);
        if (TeamChatModels.CONTEXT_FULL.equals(m)) return activity.getString(R.string.team_ctx_short_full);
        return activity.getString(R.string.team_ctx_short_delta);
    }

    void renderAll() {
        List<Account> accounts = host.getAccounts();
        TeamChatModels.TeamRoom room = store.getCurrentRoom(accounts);
        TeamChatModels.TeamConfig cfg = room.config;
        Map<Long, Account> accMap = accountMap();
        Account chief = accMap.get(cfg.chiefAccountId);
        List<TeamChatModels.TeamMember> specialists = cfg.activeSpecialists();

        titleView.setText(activity.getString(R.string.team_title_fmt, room.name));
        String chiefName = chief != null ? chief.name : activity.getString(R.string.team_no_chief);
        subtitleView.setText(activity.getString(
                R.string.team_subtitle_fmt, chiefName, specialists.size()));
        handoffHint.setText(contextModeShortLabel(room.contextBudgetMode) + " · " + activity.getString(
                cfg.enforceHandoffContract ? R.string.team_handoff_short_on : R.string.team_handoff_short_off));

        renderMemberStrip(cfg, accMap);
        renderMessages(accMap);
        renderBoard();
    }

    // ───────── 总管任务看板 ─────────

    private void renderBoard() {
        TeamChatModels.TeamRoom room = store.getRoom(store.getCurrentRoomId());
        List<TeamChatModels.BoardItem> items = room != null
                ? new ArrayList<>(room.taskBoard) : new ArrayList<TeamChatModels.BoardItem>();
        if (items.isEmpty()) {
            boardContainer.setVisibility(View.GONE);
            boardRunningPills.clear();
            boardRunningSince.clear();
            return;
        }
        Context tc = host.themedContext();
        int done = 0;
        for (TeamChatModels.BoardItem b : items) {
            if (TeamChatModels.BOARD_DONE.equals(b.status)) done++;
        }
        boardContainer.setVisibility(View.VISIBLE);
        boardTitle.setText(activity.getString(R.string.team_board_title_fmt, done, items.size()));
        boardChevron.setText(boardCollapsed
                ? R.string.team_board_chevron_closed : R.string.team_board_chevron_open);
        boardScroll.setVisibility(boardCollapsed ? View.GONE : View.VISIBLE);
        boardList.removeAllViews();
        boardRunningPills.clear();
        trackBoardRunning(room, items);
        if (boardCollapsed) return;
        for (TeamChatModels.BoardItem b : items) boardList.addView(buildBoardRow(tc, b));
        // 项目多时看板只占 4 行半的高度，其余在看板里滚动，不挤占消息流
        ViewGroup.LayoutParams lp = boardScroll.getLayoutParams();
        lp.height = items.size() > 4 ? dp(138) : ViewGroup.LayoutParams.WRAP_CONTENT;
        boardScroll.setLayoutParams(lp);
    }

    /** 记下看板条目转为进行中的时刻；只在调度正在跑的那个群里计时 */
    private void trackBoardRunning(TeamChatModels.TeamRoom room, List<TeamChatModels.BoardItem> items) {
        if (!running || room == null || room.id != activeRunRoomId) {
            boardRunningSince.clear();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        Set<String> runningIds = new HashSet<>();
        for (TeamChatModels.BoardItem b : items) {
            if (!TeamChatModels.BOARD_RUNNING.equals(b.status)) continue;
            runningIds.add(b.id);
            if (!boardRunningSince.containsKey(b.id)) boardRunningSince.put(b.id, now);
        }
        boardRunningSince.keySet().retainAll(runningIds);
    }

    private String withElapsed(String label, long sinceMs) {
        return activity.getString(R.string.team_v19_elapsed_fmt, label,
                SimpleMarkdownRenderer.formatElapsed(SystemClock.elapsedRealtime() - sinceMs));
    }

    /** 每秒刷新状态条和看板进行中条目上的已用时长 */
    private void updateElapsedLabels() {
        if (stepBannerText != null && statusBanner.getVisibility() == View.VISIBLE) {
            statusText.setText(withElapsed(stepBannerText, stepStartMs));
        }
        String runningLabel = activity.getString(R.string.team_board_status_running);
        for (Map.Entry<String, TextView> e : boardRunningPills.entrySet()) {
            Long since = boardRunningSince.get(e.getKey());
            if (since != null) e.getValue().setText(withElapsed(runningLabel, since));
        }
    }

    private View buildBoardRow(Context tc, TeamChatModels.BoardItem item) {
        LinearLayout row = new LinearLayout(tc);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(30));
        row.setPadding(dp(6), dp(3), dp(6), dp(3));

        int fg;
        int soft;
        int label;
        if (TeamChatModels.BOARD_DONE.equals(item.status)) {
            fg = R.color.status_fast;
            soft = R.color.status_fast_soft;
            label = R.string.team_board_status_done;
        } else if (TeamChatModels.BOARD_RUNNING.equals(item.status)) {
            fg = R.color.accent_text;
            soft = R.color.primary_soft;
            label = R.string.team_board_status_running;
        } else if (TeamChatModels.BOARD_BLOCKED.equals(item.status)) {
            fg = R.color.status_medium;
            soft = R.color.status_medium_soft;
            label = R.string.team_board_status_blocked;
        } else {
            fg = R.color.status_neutral_text;
            soft = R.color.status_neutral_soft;
            label = R.string.team_board_status_pending;
        }
        TextView pill = new TextView(tc);
        Long runningSince = TeamChatModels.BOARD_RUNNING.equals(item.status)
                ? boardRunningSince.get(item.id) : null;
        if (runningSince != null) {
            pill.setText(withElapsed(activity.getString(label), runningSince));
            pill.setMaxLines(1);
            boardRunningPills.put(item.id, pill);
        } else {
            pill.setText(label);
        }
        pill.setTextSize(10f);
        pill.setTextColor(ContextCompat.getColor(tc, fg));
        pill.setGravity(Gravity.CENTER);
        pill.setMinWidth(dp(46));
        pill.setPadding(dp(7), dp(2), dp(7), dp(2));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(9));
        pillBg.setColor(ContextCompat.getColor(tc, soft));
        pill.setBackground(pillBg);
        row.addView(pill);

        boolean isDone = TeamChatModels.BOARD_DONE.equals(item.status);
        TextView title = new TextView(tc);
        title.setText(item.title);
        title.setTextSize(12.5f);
        title.setTextColor(ContextCompat.getColor(tc, isDone ? R.color.text_muted : R.color.text_primary));
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(8);
        row.addView(title, tlp);

        if (!item.ownerLabel.isEmpty()) {
            TextView owner = new TextView(tc);
            owner.setText("@" + item.ownerLabel);
            owner.setTextSize(10.5f);
            owner.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
            owner.setMaxLines(1);
            owner.setPadding(dp(7), dp(1), dp(7), dp(1));
            GradientDrawable ownerBg = new GradientDrawable();
            ownerBg.setCornerRadius(dp(9));
            ownerBg.setStroke(dp(1), ContextCompat.getColor(tc, R.color.border_subtle));
            owner.setBackground(ownerBg);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.leftMargin = dp(8);
            row.addView(owner, olp);
        }

        final long linked = item.linkedMessageId;
        row.setOnClickListener(v -> {
            if (linked <= 0 || !scrollToMessage(linked)) {
                Toast.makeText(activity, R.string.team_board_no_link, Toast.LENGTH_SHORT).show();
            }
        });
        return row;
    }

    /** 把消息流平滑滚到指定消息并闪一下；消息已不在时间线里返回 false */
    private boolean scrollToMessage(long messageId) {
        View target = msgViews.get(messageId);
        if (target == null || target.getParent() != msgList) return false;
        msgScroll.post(() -> {
            msgScroll.smoothScrollTo(0, Math.max(0, msgList.getTop() + target.getTop() - dp(6)));
            target.setAlpha(0.35f);
            target.animate().alpha(1f).setStartDelay(250L).setDuration(600L).start();
        });
        return true;
    }

    private void renderMemberStrip(TeamChatModels.TeamConfig cfg, Map<Long, Account> accMap) {
        memberStrip.removeAllViews();
        Context tc = host.themedContext();
        Account chief = accMap.get(cfg.chiefAccountId);
        if (chief != null) {
            memberStrip.addView(buildMemberChip(tc, chief,
                    chiefLabel(), true));
        }
        for (TeamChatModels.TeamMember m : cfg.activeSpecialists()) {
            Account a = accMap.get(m.accountId);
            if (a != null) {
                memberStrip.addView(buildMemberChip(tc, a, m.roleLabel, false));
            }
        }
    }

    private View buildMemberChip(Context tc, Account acc, String roleLabel, boolean isChief) {
        boolean isActive = running && acc.id == activeAccountId;
        LinearLayout chip = new LinearLayout(tc);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(8), dp(5), dp(10), dp(5));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        int blue = ContextCompat.getColor(tc, R.color.blue);
        int cardBg = ContextCompat.getColor(tc, R.color.card_bg);
        int border = ContextCompat.getColor(tc, R.color.border_subtle);
        bg.setColor(isActive ? withAlpha(blue, 0x26) : cardBg);
        bg.setStroke(dp(1), isActive ? blue : (isChief ? withAlpha(blue, 0x80) : border));
        chip.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        chip.setLayoutParams(lp);

        ImageView icon = new ImageView(tc);
        icon.setImageBitmap(SiteIconHelper.renderPlatformBadge(tc, acc.siteId, 20, host.isDarkTheme()));
        chip.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView tv = new TextView(tc);
        tv.setText(roleLabel + " · " + acc.name);
        tv.setTextSize(11.5f);
        tv.setTextColor(ContextCompat.getColor(tc, isChief ? R.color.accent_text : R.color.text_primary));
        if (isChief || isActive) tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(6);
        chip.addView(tv, tlp);

        chip.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            String cur = inputView.getText() != null ? inputView.getText().toString() : "";
            String mention = "@" + roleLabel + " ";
            if (!cur.contains(mention)) {
                inputView.setText(cur.isEmpty() ? mention : (cur + " " + mention));
                inputView.setSelection(inputView.getText().length());
            }
            if (chiefMode && !isChief) setChiefMode(false);
        });
        chip.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            close();
            host.peekAccountWebView(acc);
            Toast.makeText(activity, activity.getString(R.string.team_peek_toast_fmt, acc.name), Toast.LENGTH_SHORT).show();
            return true;
        });
        return chip;
    }

    private void renderMessages(Map<Long, Account> accMap) {
        final long roomId = store.getCurrentRoomId();
        // 用户往上翻看历史时不被新消息拽回底部；换群或自己刚发言时回到底部
        final boolean stick = forceScrollBottom || roomId != renderedRoomId
                || msgViews.isEmpty() || distanceFromBottom() <= dp(140);
        forceScrollBottom = false;
        Context tc = host.themedContext();
        List<TeamChatModels.TeamMessage> msgs = store.listMessages(roomId);

        // 增量快路径：同群且旧消息序列未变，仅追加新增消息 View，避免重绘整页
        if (roomId == renderedRoomId && !renderedMsgIds.isEmpty() && msgs.size() >= renderedMsgIds.size()) {
            boolean prefixMatches = true;
            for (int i = 0; i < renderedMsgIds.size(); i++) {
                if (msgs.get(i).id != renderedMsgIds.get(i)) {
                    prefixMatches = false;
                    break;
                }
            }
            if (prefixMatches) {
                if (msgs.size() > renderedMsgIds.size()) {
                    SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
                    for (int i = renderedMsgIds.size(); i < msgs.size(); i++) {
                        TeamChatModels.TeamMessage m = msgs.get(i);
                        View view = buildMessageView(tc, roomId, m, accMap, fmt);
                        msgViews.put(m.id, view);
                        renderedMsgIds.add(m.id);
                        msgList.addView(view);
                    }
                    msgScroll.post(() -> {
                        if (stick) scrollToBottom(false);
                        else updateScrollBottomButton();
                    });
                }
                return;
            }
        }

        renderedRoomId = roomId;
        msgList.removeAllViews();
        msgViews.clear();
        renderedMsgIds.clear();
        markdownStyle = null;

        if (msgs.isEmpty()) {
            msgList.addView(buildEmptyGuideCard(tc));
            return;
        }

        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        for (TeamChatModels.TeamMessage m : msgs) {
            View view = buildMessageView(tc, roomId, m, accMap, fmt);
            msgViews.put(m.id, view);
            renderedMsgIds.add(m.id);
            msgList.addView(view);
        }
        msgScroll.post(() -> {
            if (stick) scrollToBottom(false);
            else updateScrollBottomButton();
        });
    }

    private int distanceFromBottom() {
        if (msgScroll.getChildCount() == 0) return 0;
        return msgScroll.getChildAt(0).getBottom() + msgScroll.getPaddingBottom()
                - (msgScroll.getScrollY() + msgScroll.getHeight());
    }

    private void scrollToBottom(boolean smooth) {
        if (msgScroll.getChildCount() == 0) return;
        int y = Math.max(0, msgScroll.getChildAt(0).getBottom() + msgScroll.getPaddingBottom()
                - msgScroll.getHeight());
        if (smooth) msgScroll.smoothScrollTo(0, y);
        else msgScroll.scrollTo(0, y);
        updateScrollBottomButton();
    }

    /** 离底部超过一屏的小半时浮出「回到底部」，回到底部附近就收起 */
    private void updateScrollBottomButton() {
        boolean show = distanceFromBottom() > dp(140);
        if (show == scrollBottomShown) return;
        scrollBottomShown = show;
        btnScrollBottom.animate().cancel();
        if (show) {
            btnScrollBottom.setAlpha(0f);
            btnScrollBottom.setVisibility(View.VISIBLE);
            btnScrollBottom.animate().alpha(1f).setDuration(150L).withEndAction(null).start();
        } else {
            btnScrollBottom.animate().alpha(0f).setDuration(120L)
                    .withEndAction(() -> btnScrollBottom.setVisibility(View.GONE)).start();
        }
    }

    private SimpleMarkdownRenderer.Style markdownStyle;

    private SimpleMarkdownRenderer.Style markdownStyle(Context tc, float textSizeSp) {
        if (markdownStyle == null) {
            SimpleMarkdownRenderer.Style st = new SimpleMarkdownRenderer.Style();
            android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            st.density = dm.density;
            st.textSizePx = android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, textSizeSp, dm);
            st.codeBackground = withAlpha(ContextCompat.getColor(tc, R.color.text_dim), 0x2B);
            st.codeText = ContextCompat.getColor(tc, R.color.text_primary);
            st.quoteBar = withAlpha(ContextCompat.getColor(tc, R.color.blue), 0x99);
            st.quoteText = ContextCompat.getColor(tc, R.color.text_muted);
            st.ruleText = ContextCompat.getColor(tc, R.color.border_strong);
            markdownStyle = st;
        }
        return markdownStyle;
    }

    private View buildEmptyGuideCard(Context tc) {
        LinearLayout card = new LinearLayout(tc);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView title = new TextView(tc);
        title.setText(R.string.team_empty_title);
        title.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        title.setTextSize(15f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView desc = new TextView(tc);
        desc.setText(R.string.team_empty_desc);
        desc.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
        desc.setTextSize(12.5f);
        desc.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(8);
        card.addView(desc, dlp);

        TextView tip = new TextView(tc);
        tip.setText(R.string.team_empty_tip);
        tip.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        tip.setTextSize(12f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(10);
        card.addView(tip, tlp);

        return card;
    }

    private View buildMessageView(
            Context tc, long roomId, TeamChatModels.TeamMessage m,
            Map<Long, Account> accMap, SimpleDateFormat fmt) {
        if (TeamChatModels.SENDER_SYSTEM.equals(m.senderType)) {
            TextView sys = new TextView(tc);
            sys.setText(m.content);
            sys.setTextColor(ContextCompat.getColor(tc, R.color.text_dim));
            sys.setTextSize(11.5f);
            sys.setGravity(Gravity.CENTER);
            sys.setPadding(dp(10), dp(4), dp(10), dp(4));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(4);
            slp.bottomMargin = dp(6);
            sys.setLayoutParams(slp);
            return sys;
        }

        if (TeamChatModels.SENDER_ACTION.equals(m.senderType)) return buildActionCard(tc, m);

        boolean isUser = TeamChatModels.SENDER_USER.equals(m.senderType);
        boolean isChief = TeamChatModels.SENDER_CHIEF.equals(m.senderType);

        LinearLayout wrap = new LinearLayout(tc);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(isUser ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(10);
        wrap.setLayoutParams(wlp);

        LinearLayout bubble = new LinearLayout(tc);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(12), dp(10), dp(12), dp(10));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        int blue = ContextCompat.getColor(tc, R.color.blue);
        if (isUser) {
            bg.setColor(blue);
        } else {
            bg.setColor(ContextCompat.getColor(tc, R.color.card_bg));
            bg.setStroke(dp(1), isChief
                    ? withAlpha(blue, 0x99)
                    : ContextCompat.getColor(tc, R.color.border_subtle));
        }
        bubble.setBackground(bg);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (isUser) blp.leftMargin = dp(48);
        else blp.rightMargin = dp(24);
        wrap.addView(bubble, blp);

        if (!isUser) {
            LinearLayout head = new LinearLayout(tc);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            ImageView iv = new ImageView(tc);
            iv.setImageBitmap(SiteIconHelper.renderPlatformBadge(tc, m.siteId, 18, host.isDarkTheme()));
            head.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

            TextView nameTv = new TextView(tc);
            String title = (m.roleLabel != null && !m.roleLabel.isEmpty() ? m.roleLabel + " · " : "") + m.senderName;
            nameTv.setText(title);
            nameTv.setTextColor(ContextCompat.getColor(tc, isChief ? R.color.accent_text : R.color.text_primary));
            nameTv.setTextSize(12f);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.leftMargin = dp(6);
            head.addView(nameTv, nlp);

            if (TeamChatModels.SENDER_SPECIALIST.equals(m.senderType) && m.handoffComplete) {
                TextView tag = new TextView(tc);
                tag.setText(R.string.team_handoff_ok_tag);
                tag.setTextColor(ContextCompat.getColor(tc, R.color.status_fast));
                tag.setTextSize(10f);
                tag.setBackgroundResource(R.drawable.bg_badge_fast);
                tag.setPadding(dp(6), dp(1), dp(6), dp(1));
                LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tagLp.leftMargin = dp(6);
                head.addView(tag, tagLp);
            }

            if (m.timestampMs > 0) {
                TextView timeTv = new TextView(tc);
                timeTv.setText(fmt.format(new Date(m.timestampMs)));
                timeTv.setTextColor(ContextCompat.getColor(tc, R.color.text_dim));
                timeTv.setTextSize(10.5f);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.leftMargin = dp(8);
                head.addView(timeTv, tlp);
            }
            bubble.addView(head);
        }

        TextView body = new TextView(tc);
        if (isUser) {
            body.setText(m.content);
        } else {
            String content = m.content == null ? "" : m.content;
            String cacheKey = m.id + ":" + content.hashCode();
            CharSequence rendered = markdownCache.get(cacheKey);
            if (rendered == null) {
                rendered = SimpleMarkdownRenderer.render(content, markdownStyle(tc, 13.5f));
                markdownCache.put(cacheKey, rendered);
            }
            body.setText(rendered);
        }
        body.setTextColor(isUser ? Color.WHITE : ContextCompat.getColor(tc, R.color.text_primary));
        body.setTextSize(13.5f);
        body.setLineSpacing(dp(2), 1f);
        body.setTextIsSelectable(true);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!isUser) bodyLp.topMargin = dp(6);
        bubble.addView(body, bodyLp);

        if (!isUser) {
            LinearLayout actions = new LinearLayout(tc);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = dp(7);
            bubble.addView(actions, alp);

            TextView copyBtn = makeMiniAction(tc, activity.getString(R.string.team_copy));
            copyBtn.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("team_msg", m.content));
                Toast.makeText(activity, R.string.team_copied, Toast.LENGTH_SHORT).show();
            });
            actions.addView(copyBtn);

            TextView relayBtn = makeMiniAction(tc, activity.getString(R.string.team_relay));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.leftMargin = dp(8);
            relayBtn.setOnClickListener(v -> showRelayPicker(m));
            actions.addView(relayBtn, rlp);

            Account srcAcc = accMap.get(m.accountId);
            if (srcAcc != null) {
                TextView peekBtn = makeMiniAction(tc, activity.getString(R.string.team_peek_page));
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                plp.leftMargin = dp(8);
                peekBtn.setOnClickListener(v -> {
                    close();
                    host.peekAccountWebView(srcAcc);
                });
                actions.addView(peekBtn, plp);
            }

            TextView pinBtn = makeMiniAction(tc, activity.getString(R.string.team_pin_action));
            pinBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                store.pinMessageToMemory(roomId, m.content);
                Toast.makeText(activity, R.string.team_pinned_toast, Toast.LENGTH_SHORT).show();
            });
            actions.addView(pinBtn, miniActionLp());
        }
        return wrap;
    }

    /** 总管动作（派工、任命、收尾）的紧凑卡片：左侧强调条 + 前缀 + 次要色正文 */
    private View buildActionCard(Context tc, TeamChatModels.TeamMessage m) {
        LinearLayout wrap = new LinearLayout(tc);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(8);
        wrap.setLayoutParams(wlp);

        LinearLayout card = new LinearLayout(tc);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(8), dp(6), dp(11), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(ContextCompat.getColor(tc, R.color.surface_sunken));
        bg.setStroke(dp(1), ContextCompat.getColor(tc, R.color.border_subtle));
        card.setBackground(bg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(24);
        wrap.addView(card, clp);

        View accent = new View(tc);
        GradientDrawable accentBg = new GradientDrawable();
        accentBg.setCornerRadius(dp(2));
        accentBg.setColor(ContextCompat.getColor(tc, R.color.blue));
        accent.setBackground(accentBg);
        card.addView(accent, new LinearLayout.LayoutParams(dp(3), dp(16)));

        TextView prefix = new TextView(tc);
        prefix.setText(R.string.team_action_prefix);
        prefix.setTextSize(11f);
        prefix.setTypeface(Typeface.DEFAULT_BOLD);
        prefix.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        prefix.setMaxLines(1);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(7);
        card.addView(prefix, plp);

        TextView body = new TextView(tc);
        body.setText(m.content);
        body.setTextSize(11.5f);
        body.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
        body.setMaxLines(3);
        body.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(7);
        card.addView(body, blp);
        return wrap;
    }

    private TextView makeMiniAction(Context tc, String label) {
        TextView tv = new TextView(tc);
        tv.setText(label);
        tv.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        tv.setTextSize(11f);
        tv.setPadding(dp(8), dp(3), dp(8), dp(3));
        tv.setBackgroundResource(R.drawable.bg_pill_btn_muted);
        return tv;
    }

    private void onSendClicked() {
        String text = inputView.getText() != null ? inputView.getText().toString().trim() : "";
        if (text.isEmpty()) return;
        forceScrollBottom = true;
        if (running && pendingAskReply != null) {
            // 总管正在等用户回答：底部输入框发出的内容就当作这次的回复
            inputView.setText("");
            pendingAskReply.onText(text);
            return;
        }
        if (running) {
            Toast.makeText(activity, R.string.team_busy_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        List<Account> accounts = host.getAccounts();
        if (accounts.isEmpty()) return;
        TeamChatModels.TeamRoom room = store.getCurrentRoom(accounts);
        Map<Long, Account> accMap = accountMap();

        inputView.setText("");
        store.addMessageToRoom(room.id, TeamChatModels.SENDER_USER, -1L,
                activity.getString(R.string.team_me), "", "", text);
        renderAll();

        if (chiefMode) {
            startChiefWorkflow(room, text, accMap);
        } else {
            startDirectMentionWorkflow(room, text, accMap);
        }
    }

    // ───────── 总管编排流程 ─────────

    private void startChiefWorkflow(TeamChatModels.TeamRoom room, String userGoal, Map<Long, Account> accMap) {
        TeamChatModels.TeamConfig cfg = room.config;
        Account chief = accMap.get(cfg.chiefAccountId);
        List<TeamChatModels.TeamMember> specialists = cfg.activeSpecialists();
        if (chief == null) {
            Toast.makeText(activity, R.string.team_no_chief, Toast.LENGTH_SHORT).show();
            return;
        }
        if (room.autonomousChief && (!specialists.isEmpty()
                || (room.allowDynamicRoleAssign && accMap.size() > 1))) {
            startAutonomousWorkflow(room, userGoal, chief);
            return;
        }
        if (specialists.isEmpty()) {
            // 只有总管时直接单发给总管
            runSingleAccountDirect(room.id, chief, chiefLabel(), TeamChatModels.SENDER_CHIEF, userGoal);
            return;
        }

        Run run = beginRun(room.id);
        run.goal = userGoal;
        run.cfg = cfg;
        run.chief = chief;

        String prompt = TeamOrchestrator.buildChiefDispatchPrompt(room, userGoal, specialists, accMap);
        runStep(run, chief, chiefLabel(),
                activity.getString(R.string.team_step_chief_dispatch_fmt, chief.name), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        addRoomMessage(run, TeamChatModels.SENDER_CHIEF, chief, chiefLabel(), reply);
                        renderAll();
                        startSpecialists(run, reply, specialists, accMap);
                    }

                    @Override
                    public void onSkip() {
                        // 跳过总管拆解：把原始目标直接派给专员，流程不中断
                        startSpecialists(run, "", specialists, accMap);
                    }
                });
    }

    private void startSpecialists(
            Run run, String chiefReply, List<TeamChatModels.TeamMember> specialists, Map<Long, Account> accMap) {
        run.tasks = TeamOrchestrator.parseChiefDispatches(chiefReply, specialists, accMap, run.goal);
        if (run.tasks.isEmpty()) {
            endRun();
            return;
        }
        runSpecialistStep(run, 0);
    }

    private void runSpecialistStep(Run run, int index) {
        if (!isRunActive(run.token)) return;
        if (index >= run.tasks.size()) {
            runReviewerOrSynthesize(run);
            return;
        }
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        TeamOrchestrator.DispatchTask task = run.tasks.get(index);
        String label = task.member.roleLabel;
        String prompt = TeamOrchestrator.buildSpecialistPrompt(
                room, task.member, run.goal, task.subtask, run.cfg.enforceHandoffContract);
        runStep(run, task.account, label,
                activity.getString(R.string.team_step_specialist_fmt,
                        index + 1, run.tasks.size(), label, task.account.name),
                prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        TeamChatModels.TeamMessage msg = addRoomMessage(
                                run, TeamChatModels.SENDER_SPECIALIST, task.account, label, reply);
                        if (msg != null) run.handoffs.add(new Handoff(task, msg));
                        renderAll();
                        continueAfterHandoff(run, label, msg, () -> runSpecialistStep(run, index + 1));
                    }

                    @Override
                    public void onSkip() {
                        runSpecialistStep(run, index + 1);
                    }
                });
    }

    /** 交接单里写了「需要批准」时先停下等用户点头 */
    private void continueAfterHandoff(Run run, String roleLabel, TeamChatModels.TeamMessage msg, Runnable next) {
        if (msg != null && msg.approvalNote != null && !msg.approvalNote.isEmpty()) {
            pauseForUserApproval(run, roleLabel, msg.approvalNote, next);
        } else {
            next.run();
        }
    }

    private static List<TeamChatModels.TeamMessage> handoffMessages(Run run) {
        List<TeamChatModels.TeamMessage> out = new ArrayList<>();
        for (Handoff h : run.handoffs) out.add(h.msg);
        return out;
    }

    private void runReviewerOrSynthesize(Run run) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (run.handoffs.isEmpty() || room == null) {
            endRun();
            return;
        }
        TeamChatModels.TeamMember reviewer = run.cfg.enableReviewerRound ? run.cfg.findReviewer() : null;
        Account revAcc = reviewer != null ? accountMap().get(reviewer.accountId) : null;
        if (reviewer == null || revAcc == null) {
            runChiefSynthesis(run, "");
            return;
        }
        String prompt = TeamOrchestrator.buildReviewerPrompt(room, run.goal, handoffMessages(run));
        runStep(run, revAcc, reviewer.roleLabel,
                activity.getString(R.string.team_step_review_fmt, revAcc.name), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String revReply) {
                        addRoomMessage(run, TeamChatModels.SENDER_SPECIALIST, revAcc, reviewer.roleLabel, revReply);
                        renderAll();
                        TeamOrchestrator.ReviewResult result = TeamOrchestrator.parseReviewResult(revReply);
                        Handoff target = result.passed
                                ? null : findReworkTarget(run.handoffs, run.cfg, result);
                        if (target == null) {
                            runChiefSynthesis(run, revReply);
                        } else {
                            runRevision(run, target, revReply, note -> runChiefSynthesis(run, note));
                        }
                    }

                    @Override
                    public void onSkip() {
                        runChiefSynthesis(run, "");
                    }
                });
    }

    /** 退件对象：评审员 @ 点名的专员；没点名或对不上时取最后一份非评审员的交接单 */
    private Handoff findReworkTarget(
            List<Handoff> handoffs, TeamChatModels.TeamConfig cfg, TeamOrchestrator.ReviewResult result) {
        TeamChatModels.TeamMember hit = TeamOrchestrator.resolveReviewTarget(
                result, cfg.activeSpecialists(), accountMap());
        if (hit != null) {
            for (int i = handoffs.size() - 1; i >= 0; i--) {
                Handoff h = handoffs.get(i);
                if (h.task.member.accountId == hit.accountId) return h;
            }
        }
        for (int i = handoffs.size() - 1; i >= 0; i--) {
            Handoff h = handoffs.get(i);
            if (!TeamChatModels.ROLE_REVIEWER.equals(h.task.member.role)) return h;
        }
        return null;
    }

    /** 评审退件后的返工轮（只做一轮，返工稿不再送审）；next 收到要转给总管的评审意见 */
    private void runRevision(Run run, Handoff target, String reviewFeedback, TextCallback next) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        TeamChatModels.TeamMember member = target.task.member;
        Account acc = target.task.account;
        String label = member.roleLabel;
        addSystemMessage(run, activity.getString(R.string.team_review_reject_notice_fmt, label));
        renderAll();

        String prompt = TeamOrchestrator.buildRevisionPrompt(
                room, member, run.goal, target.task.subtask, target.msg.content,
                reviewFeedback, run.cfg.enforceHandoffContract);
        runStep(run, acc, label,
                activity.getString(R.string.team_step_revision_fmt, label, acc.name), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        TeamChatModels.TeamMessage msg = addRoomMessage(
                                run, TeamChatModels.SENDER_SPECIALIST, acc, label, reply);
                        if (msg != null) {
                            target.msg = msg;
                            run.transcript.add(msg);
                        }
                        renderAll();
                        String note = reviewFeedback + "\n\n"
                                + activity.getString(R.string.team_review_note_reworked_fmt, label);
                        continueAfterHandoff(run, label, msg, () -> next.onText(note));
                    }

                    @Override
                    public void onSkip() {
                        // 没返工成：带着原交接单和评审意见交给总管定夺
                        next.onText(reviewFeedback);
                    }
                });
    }

    private void runChiefSynthesis(Run run, String reviewNote) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        Account chief = run.chief;
        String prompt = TeamOrchestrator.buildChiefSynthesisPrompt(room, run.goal, handoffMessages(run), reviewNote);
        runStep(run, chief, chiefLabel(),
                activity.getString(R.string.team_step_synthesis_fmt, chief.name), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String finalReply) {
                        String memUpdate = TeamOrchestrator.extractMemoryUpdate(finalReply);
                        String clean = TeamOrchestrator.stripMemoryUpdateBlock(finalReply);
                        addRoomMessage(run, TeamChatModels.SENDER_CHIEF, chief, chiefLabel(),
                                clean.isEmpty() ? finalReply : clean);
                        if (!memUpdate.isEmpty()) {
                            TeamChatModels.TeamRoom r = store.getRoom(run.roomId);
                            String before = r != null ? r.sharedMemory : "";
                            String after = store.appendSharedMemory(run.roomId, memUpdate);
                            if (!after.equals(before)) {
                                addSystemMessage(run, activity.getString(R.string.team_memory_updated_notice));
                            }
                        }
                        if (run.autonomous) {
                            addActionMessage(run, activity.getString(R.string.team_action_done_fmt, run.step));
                        }
                        endRun();
                    }

                    @Override
                    public void onSkip() {
                        endRun();
                    }
                });
    }

    // ───────── 总管自主调度循环 ─────────

    /**
     * 自主模式：总管每一步自己决定派工、任命、更新任务板、向用户提问或收尾，
     * 专员做完后再把结果交回总管看下一步，直到 [FINAL] 或走满步数。
     */
    private void startAutonomousWorkflow(TeamChatModels.TeamRoom room, String userGoal, Account chief) {
        Run run = beginRun(room.id);
        run.goal = userGoal;
        run.cfg = room.config;
        run.chief = chief;
        run.autonomous = true;
        for (int i = room.messages.size() - 1; i >= 0; i--) {
            TeamChatModels.TeamMessage m = room.messages.get(i);
            if (TeamChatModels.SENDER_USER.equals(m.senderType)) {
                run.transcript.add(m);
                break;
            }
        }
        boardCollapsed = false;
        runAutoStep(run, 1);
    }

    /** 给某个账号的 Prompt 前面拼上它的群上下文块（增量同步模式下只含它没见过的消息） */
    private static String withAccountContext(TeamChatModels.TeamRoom room, long accountId, String prompt) {
        String ctx = TeamOrchestrator.buildContextBlockForAccount(room, accountId);
        return ctx.isEmpty() ? prompt : ctx + "\n\n" + prompt;
    }

    /** 只进本轮进展、不落库的提示，让总管下一步知道哪里没成 */
    private void addTranscriptNote(Run run, String text) {
        run.transcript.add(new TeamChatModels.TeamMessage(0L, TeamChatModels.SENDER_SPECIALIST, -1L, "",
                activity.getString(R.string.team_note_sender), "", text, System.currentTimeMillis()));
    }

    private void runAutoStep(Run run, int step) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        final int max = TeamChatModels.clampAutonomousSteps(room.maxAutonomousSteps);
        if (step > max) {
            runAutoWrapUp(run, max);
            return;
        }
        run.cfg = room.config;
        run.step = step;
        List<Account> accounts = host.getAccounts();
        Map<Long, Account> accMap = accountMap();
        Account chief = run.chief;
        String prompt = TeamOrchestrator.buildAutonomousChiefPrompt(
                room, run.goal, step, run.transcript, accounts, accMap);
        runStep(run, chief, chiefLabel(),
                activity.getString(R.string.team_step_chief_auto_fmt, chief.name, step, max), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        handleChiefDecision(run, step, max, reply);
                    }

                    @Override
                    public void onSkip() {
                        if (!run.handoffs.isEmpty()) {
                            runAutoWrapUp(run, max);
                            return;
                        }
                        // 第一步就跳过总管：和经典流程一样，把原始目标直接派给专员
                        List<TeamOrchestrator.DispatchTask> fallback = step == 1 && step < max
                                ? TeamOrchestrator.parseChiefDispatches(
                                        "", run.cfg.activeSpecialists(), accMap, run.goal)
                                : new ArrayList<TeamOrchestrator.DispatchTask>();
                        if (fallback.isEmpty()) {
                            endRun();
                        } else {
                            runAutoCalls(run, step, max, fallback, 0, new ArrayList<Handoff>());
                        }
                    }
                });
    }

    private void handleChiefDecision(Run run, int step, int max, String reply) {
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        TeamOrchestrator.ChiefDecision d = TeamOrchestrator.parseChiefDecision(
                reply, room, host.getAccounts(), accountMap());

        // 气泡里只放给人看的正文，[CALL] / [BOARD] / [ASSIGN] 由动作卡片和任务看板呈现
        String display = TeamOrchestrator.stripMemoryUpdateBlock(d.cleanDisplayText);
        if (!display.isEmpty()) {
            TeamChatModels.TeamMessage msg = addRoomMessage(
                    run, TeamChatModels.SENDER_CHIEF, run.chief, chiefLabel(), display);
            if (msg != null) run.transcript.add(msg);
        }

        if (room.allowDynamicRoleAssign) {
            boolean assigned = false;
            for (TeamOrchestrator.RoleAssignment a : d.assignments) {
                TeamChatModels.TeamMember m = store.assignOrUpdateRole(
                        run.roomId, a.account.id, a.roleLabel, a.instruction);
                if (m == null) continue;
                assigned = true;
                addActionMessage(run, a.instruction.isEmpty()
                        ? activity.getString(R.string.team_action_assign_fmt, a.account.name, m.roleLabel)
                        : activity.getString(R.string.team_action_assign_inst_fmt,
                                a.account.name, m.roleLabel, a.instruction));
            }
            if (assigned) host.onTeamConfigUpdated();
        }
        for (TeamOrchestrator.BoardUpdate b : d.boardUpdates) {
            store.upsertBoardItem(run.roomId, b.title, b.status, b.ownerLabel, 0L);
        }
        for (String tag : d.unresolvedCallTags) {
            addActionMessage(run, activity.getString(R.string.team_action_unresolved_fmt, tag));
            addTranscriptNote(run, activity.getString(R.string.team_note_unresolved_fmt, tag));
        }

        final boolean canDispatch = !d.calls.isEmpty() && step < max;
        if (d.needsUserInput) {
            addActionMessage(run, activity.getString(R.string.team_action_ask));
            renderAll();
            pauseForAskUser(run, d.askUserQuestion, answer -> {
                if (canDispatch) {
                    runAutoCalls(run, step, max, d.calls, 0, new ArrayList<Handoff>());
                    return;
                }
                int next = step + 1;
                if (next > max && !run.askOverflowUsed) {
                    // 最后一步才提问：用户答完后让总管再走一步把话说完
                    run.askOverflowUsed = true;
                    next = max;
                }
                runAutoStep(run, next);
            });
            return;
        }

        // 最后一步不能再派工：有 [FINAL] 内容就直接收尾
        if (d.isFinal || (step >= max && !d.finalAnswer.isEmpty())) {
            if (display.isEmpty()) {
                String answer = TeamOrchestrator.stripMemoryUpdateBlock(d.finalAnswer);
                if (!answer.isEmpty()) {
                    addRoomMessage(run, TeamChatModels.SENDER_CHIEF, run.chief, chiefLabel(), answer);
                }
            }
            applyMemoryUpdate(run, TeamOrchestrator.extractMemoryUpdate(reply));
            addActionMessage(run, activity.getString(R.string.team_action_done_fmt, step));
            endRun();
            return;
        }

        renderAll();
        if (canDispatch) {
            runAutoCalls(run, step, max, d.calls, 0, new ArrayList<Handoff>());
        } else if (step >= max) {
            runAutoWrapUp(run, max);
        } else {
            runAutoStep(run, step + 1);
        }
    }

    private void applyMemoryUpdate(Run run, String memUpdate) {
        if (memUpdate == null || memUpdate.isEmpty()) return;
        TeamChatModels.TeamRoom r = store.getRoom(run.roomId);
        String before = r != null ? r.sharedMemory : "";
        String after = store.appendSharedMemory(run.roomId, memUpdate);
        if (!after.equals(before)) {
            addSystemMessage(run, activity.getString(R.string.team_memory_updated_notice));
        }
    }

    /** 走满步数总管还没 [FINAL]：用汇总 Prompt 收尾，保证用户拿到结论 */
    private void runAutoWrapUp(Run run, int max) {
        if (!isRunActive(run.token)) return;
        run.step = max;
        addActionMessage(run, activity.getString(R.string.team_action_wrapup_fmt, max));
        renderAll();
        runChiefSynthesis(run, "");
    }

    /**
     * 派工时让任务看板跟着动：该角色名下有没做完的项就把它标成进行中，没有就按子任务新建一项。
     * 返回这一项的标题，后面据此更新状态。
     */
    private String markBoardRunning(TeamChatModels.TeamRoom room, String roleLabel, String subtask) {
        String title = null;
        for (TeamChatModels.BoardItem b : room.taskBoard) {
            if (b.ownerLabel.equalsIgnoreCase(roleLabel) && !TeamChatModels.BOARD_DONE.equals(b.status)) {
                title = b.title;
                break;
            }
        }
        if (title == null) {
            String flat = subtask != null ? subtask.replaceAll("\\s+", " ").trim() : "";
            title = flat.length() > 36 ? flat.substring(0, 35) + "…" : flat;
            if (title.isEmpty()) title = roleLabel;
        }
        TeamChatModels.BoardItem item = store.upsertBoardItem(
                room.id, title, TeamChatModels.BOARD_RUNNING, roleLabel, 0L);
        return item != null ? item.title : null;
    }

    private void runAutoCalls(
            Run run, int step, int max, List<TeamOrchestrator.DispatchTask> calls, int index,
            List<Handoff> stepHandoffs) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        if (index >= calls.size()) {
            runAutoReview(run, stepHandoffs, () -> runAutoStep(run, step + 1));
            return;
        }
        TeamOrchestrator.DispatchTask raw = calls.get(index);
        // 刚被 [ASSIGN] 任命的角色：以落库后的成员为准（重名时角色名可能带了后缀）
        TeamChatModels.TeamMember stored = room.config.findMember(raw.account.id);
        final TeamOrchestrator.DispatchTask task = stored != null && stored != raw.member
                ? new TeamOrchestrator.DispatchTask(stored, raw.account, raw.subtask) : raw;
        final String label = task.member.roleLabel;
        final Account acc = task.account;

        addActionMessage(run, activity.getString(R.string.team_action_call_fmt, label, acc.name, step, max));
        final String boardTitle = markBoardRunning(room, label, task.subtask);
        renderAll();

        String prompt = withAccountContext(room, acc.id, TeamOrchestrator.buildSpecialistPrompt(
                task.member, run.goal, task.subtask, room.config.enforceHandoffContract));
        runStep(run, acc, label,
                activity.getString(R.string.team_step_specialist_fmt, index + 1, calls.size(), label, acc.name),
                prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        TeamChatModels.TeamMessage msg = addRoomMessage(
                                run, TeamChatModels.SENDER_SPECIALIST, acc, label, reply);
                        if (msg != null) {
                            Handoff h = new Handoff(task, msg);
                            run.handoffs.add(h);
                            stepHandoffs.add(h);
                            run.transcript.add(msg);
                        }
                        final boolean needsApproval = msg != null && msg.approvalNote != null
                                && !msg.approvalNote.isEmpty();
                        if (boardTitle != null) {
                            store.upsertBoardItem(run.roomId, boardTitle,
                                    needsApproval ? TeamChatModels.BOARD_BLOCKED : TeamChatModels.BOARD_DONE,
                                    null, msg != null ? msg.id : 0L);
                        }
                        renderAll();
                        continueAfterHandoff(run, label, msg, () -> {
                            if (needsApproval && boardTitle != null) {
                                store.upsertBoardItem(run.roomId, boardTitle, TeamChatModels.BOARD_DONE, null, 0L);
                                renderBoard();
                            }
                            runAutoCalls(run, step, max, calls, index + 1, stepHandoffs);
                        });
                    }

                    @Override
                    public void onSkip() {
                        if (boardTitle != null) {
                            store.upsertBoardItem(run.roomId, boardTitle, TeamChatModels.BOARD_PENDING, null, 0L);
                        }
                        addTranscriptNote(run, activity.getString(R.string.team_note_skipped_fmt, label));
                        renderBoard();
                        runAutoCalls(run, step, max, calls, index + 1, stepHandoffs);
                    }
                });
    }

    /**
     * 自主循环里的评审轮：开了评审且这一步有新交接单（总管没亲自点评审员）时，评审员过一遍，
     * 退件则被点名的专员返工一轮，然后回到总管的下一步。
     */
    private void runAutoReview(Run run, List<Handoff> stepHandoffs, Runnable next) {
        if (!isRunActive(run.token)) return;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            endRun();
            return;
        }
        TeamChatModels.TeamConfig cfg = room.config;
        TeamChatModels.TeamMember reviewer = cfg.enableReviewerRound ? cfg.findReviewer() : null;
        Account revAcc = reviewer != null ? accountMap().get(reviewer.accountId) : null;
        boolean reviewerCalled = false;
        if (reviewer != null) {
            for (Handoff h : stepHandoffs) {
                if (h.task.account.id == reviewer.accountId) reviewerCalled = true;
            }
        }
        if (reviewer == null || revAcc == null || reviewerCalled || stepHandoffs.isEmpty()) {
            next.run();
            return;
        }
        List<TeamChatModels.TeamMessage> msgs = new ArrayList<>();
        for (Handoff h : stepHandoffs) msgs.add(h.msg);
        String prompt = withAccountContext(room, revAcc.id,
                TeamOrchestrator.buildReviewerPrompt(run.goal, msgs));
        runStep(run, revAcc, reviewer.roleLabel,
                activity.getString(R.string.team_step_review_fmt, revAcc.name), prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String revReply) {
                        TeamChatModels.TeamMessage msg = addRoomMessage(
                                run, TeamChatModels.SENDER_SPECIALIST, revAcc, reviewer.roleLabel, revReply);
                        if (msg != null) run.transcript.add(msg);
                        renderAll();
                        TeamOrchestrator.ReviewResult result = TeamOrchestrator.parseReviewResult(revReply);
                        Handoff target = result.passed ? null : findReworkTarget(stepHandoffs, cfg, result);
                        if (target == null) {
                            next.run();
                        } else {
                            runRevision(run, target, revReply, note -> next.run());
                        }
                    }

                    @Override
                    public void onSkip() {
                        next.run();
                    }
                });
    }

    // ───────── @点名直发 / 转发 ─────────

    /** 直发消息不经过编排 Prompt，这里补上群上下文块，新开的网页会话也能接上群里的背景 */
    private String withRoomContext(long roomId, String text) {
        String ctx = TeamOrchestrator.buildContextBlock(store.getRoom(roomId));
        return ctx.isEmpty() ? text : ctx + "\n\n" + text;
    }

    private void startDirectMentionWorkflow(
            TeamChatModels.TeamRoom room, String text, Map<Long, Account> accMap) {
        TeamChatModels.TeamConfig cfg = room.config;
        List<TeamChatModels.TeamMember> allMembers = new ArrayList<>();
        if (accMap.containsKey(cfg.chiefAccountId)) {
            allMembers.add(new TeamChatModels.TeamMember(
                    cfg.chiefAccountId, TeamChatModels.ROLE_CHIEF, chiefLabel(), "", true));
        }
        allMembers.addAll(cfg.activeSpecialists());

        List<TeamChatModels.TeamMember> targets = TeamOrchestrator.parseUserMentions(text, allMembers, accMap);
        if (targets.isEmpty()) {
            // 未 @ 任何人时默认发给总管（或第一个账号）
            if (!allMembers.isEmpty()) targets.add(allMembers.get(0));
        }
        if (targets.isEmpty()) return;

        Run run = beginRun(room.id);
        run.cfg = cfg;
        runDirectStep(run, 0, targets, withRoomContext(room.id, text), accMap);
    }

    private void runDirectStep(
            Run run, int idx, List<TeamChatModels.TeamMember> targets,
            String prompt, Map<Long, Account> accMap) {
        if (!isRunActive(run.token)) return;
        if (idx >= targets.size()) {
            endRun();
            return;
        }
        TeamChatModels.TeamMember m = targets.get(idx);
        Account acc = accMap.get(m.accountId);
        if (acc == null) {
            runDirectStep(run, idx + 1, targets, prompt, accMap);
            return;
        }
        String senderType = TeamChatModels.ROLE_CHIEF.equals(m.role)
                ? TeamChatModels.SENDER_CHIEF : TeamChatModels.SENDER_SPECIALIST;
        runStep(run, acc, m.roleLabel,
                activity.getString(R.string.team_step_specialist_fmt,
                        idx + 1, targets.size(), m.roleLabel, acc.name),
                prompt,
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        addRoomMessage(run, senderType, acc, m.roleLabel, reply);
                        renderAll();
                        runDirectStep(run, idx + 1, targets, prompt, accMap);
                    }

                    @Override
                    public void onSkip() {
                        runDirectStep(run, idx + 1, targets, prompt, accMap);
                    }
                });
    }

    private void runSingleAccountDirect(
            long roomId, Account acc, String roleLabel, String senderType, String text) {
        Run run = beginRun(roomId);
        runStep(run, acc, roleLabel,
                activity.getString(R.string.team_step_direct_fmt, roleLabel, acc.name),
                withRoomContext(roomId, text),
                new StepHandler() {
                    @Override
                    public void onReply(String reply) {
                        addRoomMessage(run, senderType, acc, roleLabel, reply);
                        endRun();
                    }

                    @Override
                    public void onSkip() {
                        endRun();
                    }
                });
    }

    private void showRelayPicker(TeamChatModels.TeamMessage sourceMsg) {
        if (running) {
            Toast.makeText(activity, R.string.team_busy_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        List<Account> accounts = host.getAccounts();
        List<Account> targets = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        TeamChatModels.TeamRoom room = store.getCurrentRoom(accounts);
        TeamChatModels.TeamConfig cfg = room.config;
        String fallbackLabel = TeamChatModels.defaultRoleLabel(null);
        for (Account a : accounts) {
            if (a.id == sourceMsg.accountId) continue;
            String role = a.id == cfg.chiefAccountId
                    ? chiefLabel()
                    : (cfg.findMember(a.id) != null ? cfg.findMember(a.id).roleLabel : fallbackLabel);
            targets.add(a);
            labels.add(role + " · " + a.name);
        }
        if (targets.isEmpty()) return;

        new AlertDialog.Builder(host.themedContext())
                .setTitle(R.string.team_relay_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (running) return;
                    Account target = targets.get(which);
                    TeamChatModels.TeamMember m = cfg.findMember(target.id);
                    String roleLabel = target.id == cfg.chiefAccountId
                            ? chiefLabel() : (m != null ? m.roleLabel : fallbackLabel);
                    String senderType = target.id == cfg.chiefAccountId
                            ? TeamChatModels.SENDER_CHIEF : TeamChatModels.SENDER_SPECIALIST;
                    String relayPrompt = "以下是团队成员【" + sourceMsg.roleLabel + " · " + sourceMsg.senderName
                            + "】的上一轮输出，请你基于你的角色继续完善、评审或执行下一步：\n\n" + sourceMsg.content;
                    store.addMessageToRoom(room.id, TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                            activity.getString(R.string.team_relay_notice_fmt, sourceMsg.senderName, target.name));
                    renderAll();
                    runSingleAccountDirect(room.id, target, roleLabel, senderType, relayPrompt);
                })
                .show();
    }

    // ───────── 单步执行：就绪探测 → 会话隔离 → 发送 → 抓取回复 ─────────

    private TeamChatModels.TeamMessage addRoomMessage(
            Run run, String senderType, Account acc, String roleLabel, String content) {
        TeamChatModels.TeamMessage msg = store.addMessageToRoom(
                run.roomId, senderType, acc.id, acc.name, roleLabel, acc.siteId, content);
        // 自己刚说的话当然看过了：推进增量同步游标
        if (msg != null) store.markAccountSeenUpTo(run.roomId, acc.id, msg.id);
        return msg;
    }

    private void addActionMessage(Run run, String text) {
        store.addMessageToRoom(run.roomId, TeamChatModels.SENDER_ACTION, -1L, "", "", "", text);
    }

    private void addSystemMessage(Run run, String text) {
        store.addMessageToRoom(run.roomId, TeamChatModels.SENDER_SYSTEM, -1L, "", "", "", text);
    }

    /**
     * 执行一步并把结果交给 handler。失败（超时、要登录、没输入框、空回复）时不往下走，
     * 停在这一步等用户选择重试、手动补录或跳过。
     */
    private void runStep(
            Run run, Account acc, String roleLabel, String bannerText, String prompt, StepHandler handler) {
        if (!isRunActive(run.token)) return;
        showRunningBanner(run, bannerText, acc);
        // Prompt 是按此刻的群消息拼的：账号收到并回复后，游标推进到这里（跳过的不算收到）
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        final long seenUpTo = room != null ? room.latestMessageId() : 0L;
        final StepHandler tracked = new StepHandler() {
            @Override
            public void onReply(String reply) {
                store.markAccountSeenUpTo(run.roomId, acc.id, seenUpTo);
                handler.onReply(reply);
            }

            @Override
            public void onSkip() {
                handler.onSkip();
            }
        };
        dispatchToAccount(run, acc, prompt, (reply, ok, note) -> {
            if (!isRunActive(run.token)) return;
            if (ok && reply != null && !reply.trim().isEmpty()) {
                tracked.onReply(reply.trim());
                return;
            }
            pauseForRecovery(run, acc, roleLabel, note,
                    () -> runStep(run, acc, roleLabel, bannerText, prompt, handler), tracked);
        });
    }

    private void pauseForRecovery(
            Run run, Account acc, String roleLabel, String note, Runnable retry, StepHandler handler) {
        String who = roleLabel + " · " + acc.name;
        String reason = note != null && !note.isEmpty() ? note : activity.getString(R.string.team_fail_timeout);
        statusBanner.setVisibility(View.VISIBLE);
        setStatusBusy(false);
        statusText.setText(activity.getString(R.string.team_recover_banner_fmt, who, reason));
        bindPeekButton(acc);
        bindStopButton(run);
        recoverRow.setVisibility(View.VISIBLE);
        btnRetry.setOnClickListener(v -> {
            if (!isRunActive(run.token)) return;
            retry.run();
        });
        btnManual.setOnClickListener(v -> {
            if (!isRunActive(run.token)) return;
            showManualReplyDialog(who, text -> {
                if (!isRunActive(run.token)) return;
                recoverRow.setVisibility(View.GONE);
                setStatusBusy(true);
                addSystemMessage(run, activity.getString(R.string.team_recover_manual_notice_fmt, who));
                handler.onReply(text);
            });
        });
        btnSkip.setOnClickListener(v -> {
            if (!isRunActive(run.token)) return;
            recoverRow.setVisibility(View.GONE);
            addSystemMessage(run, activity.getString(R.string.team_recover_skipped_fmt, who, reason));
            renderAll();
            handler.onSkip();
        });
    }

    /** 向指定账号的真实隔离 WebView 注入消息并轮询抓取稳定回复 */
    private void dispatchToAccount(Run run, Account account, String prompt, ReplyCallback cb) {
        final int token = run.token;
        activeAccountId = account.id;
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null) {
            cb.onReply("", false, activity.getString(R.string.team_fail_webview));
            return;
        }
        renderMemberStrip(room.config, accountMap());

        host.prepareAccountWebView(account, wv -> {
            if (!isRunActive(token)) return;
            if (wv == null) {
                cb.onReply("", false, activity.getString(R.string.team_fail_webview));
                return;
            }
            prepareThread(run, account, wv, (ok, failNote, url) -> {
                if (!ok) {
                    cb.onReply("", false, failNote);
                    return;
                }
                // 刚进入一条已有会话时历史消息可能还在加载，等它稳定再拍基线，免得把旧回复当成新回复
                boolean existingThread = !run.threadReady.contains(account.id)
                        && WebChatBridge.isSpecificThreadUrl(account.siteId, url);
                if (existingThread) {
                    waitForHistorySettled(token, wv, account.siteId,
                            () -> sendAndCollect(run, account, wv, prompt, cb));
                } else {
                    sendAndCollect(run, account, wv, prompt, cb);
                }
            });
        });
    }

    /**
     * 发送前把网页切到本群该用的会话：
     * - 每次新开对话：本次调度里该账号第一次发言前新开一条会话；
     * - 每群独立会话：有绑定就回到绑定的会话，没有就新开一条（发送后再记下它的地址）。
     */
    private void prepareThread(Run run, Account account, WebView wv, ReadyCallback cb) {
        final int token = run.token;
        waitUntilReady(token, wv, account.siteId, null, (ok, failNote, url) -> {
            if (!ok) {
                cb.onResult(false, failNote, url);
                return;
            }
            TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
            if (room == null || run.threadReady.contains(account.id)) {
                cb.onResult(true, "", url);
                return;
            }
            String bound = room.usesFreshThreads() ? "" : store.getAccountThreadUrl(run.roomId, account.id);
            if (!bound.isEmpty()) {
                if (sameUrl(bound, url)) {
                    cb.onResult(true, "", url);
                    return;
                }
                wv.loadUrl(bound);
                waitUntilReady(token, wv, account.siteId, url, cb);
                return;
            }
            wv.evaluateJavascript(WebChatBridge.buildNewChatScript(account.siteId), raw -> {
                if (!isRunActive(token)) return;
                JSONObject res = WebChatBridge.parseJsJson(raw);
                String action = res != null ? res.optString("action", "") : "";
                if ("navigated".equals(action)) {
                    waitUntilReady(token, wv, account.siteId, url, cb);
                } else if ("clicked".equals(action)) {
                    // 站内路由切换需要一点时间，稍等再确认输入框可用
                    main.postDelayed(() -> {
                        if (isRunActive(token)) waitUntilReady(token, wv, account.siteId, null, cb);
                    }, READY_POLL_MS);
                } else {
                    cb.onResult(true, "", url);
                }
            });
        });
    }

    /**
     * 每 600ms 探测一次页面，直到可以发消息；最多等 15 秒。
     * 连续两次探测都像登录页就立刻判定需要登录，不再干等。
     * staleUrl 非空表示刚发起了跳转：短时间内仍停在这个旧地址的「就绪」不算数。
     */
    private void waitUntilReady(int token, WebView wv, String siteId, String staleUrl, ReadyCallback cb) {
        final long startMs = System.currentTimeMillis();
        final boolean[] finished = {false};
        final int[] loginHits = {0};
        final String[] lastUrl = {staleUrl != null ? staleUrl : ""};
        final String probe = WebChatBridge.buildReadyProbeScript(siteId);

        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (finished[0] || !isRunActive(token)) return;
                final long elapsed = System.currentTimeMillis() - startMs;
                if (elapsed > READY_TIMEOUT_MS) {
                    finished[0] = true;
                    cb.onResult(false, activity.getString(R.string.team_fail_not_ready), lastUrl[0]);
                    return;
                }
                wv.evaluateJavascript(probe, raw -> {
                    if (finished[0] || !isRunActive(token)) return;
                    JSONObject res = WebChatBridge.parseJsJson(raw);
                    if (res == null) return;
                    String url = res.optString("url", "");
                    if (!url.isEmpty()) lastUrl[0] = url;
                    boolean stale = staleUrl != null && elapsed < NAV_GRACE_MS && sameUrl(staleUrl, url);
                    if (stale) return;
                    if (res.optBoolean("loginLikely", false)) {
                        if (++loginHits[0] >= 2) {
                            finished[0] = true;
                            cb.onResult(false, activity.getString(R.string.team_fail_login), url);
                        }
                        return;
                    }
                    loginHits[0] = 0;
                    if (res.optBoolean("ready", false)) {
                        finished[0] = true;
                        cb.onResult(true, "", url);
                    }
                });
                // 下一次探测不依赖本次回调：页面跳转途中回调可能迟迟不来
                main.postDelayed(this, READY_POLL_MS);
            }
        };
        tick.run();
    }

    /** 连续两次快照的回复条数和末条内容一致（且已有内容）才算历史加载完，最多等约 4 秒 */
    private void waitForHistorySettled(int token, WebView wv, String siteId, Runnable next) {
        final int[] rounds = {0};
        final String[] lastKey = {null};
        final String script = WebChatBridge.buildSnapshotScript(siteId);
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!isRunActive(token)) return;
                wv.evaluateJavascript(script, raw -> {
                    if (!isRunActive(token)) return;
                    JSONObject snap = WebChatBridge.parseJsJson(raw);
                    int count = snap != null ? snap.optInt("count", 0) : 0;
                    String key = count + "|" + (snap != null ? snap.optString("lastText", "") : "");
                    boolean settled = count > 0 && key.equals(lastKey[0]);
                    lastKey[0] = key;
                    if (settled || ++rounds[0] >= 6) {
                        next.run();
                    } else {
                        main.postDelayed(this, 700L);
                    }
                });
            }
        };
        tick.run();
    }

    private static boolean sameUrl(String a, String b) {
        return normalizeUrl(a).equals(normalizeUrl(b));
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private void sendAndCollect(Run run, Account account, WebView wv, String prompt, ReplyCallback cb) {
        final int token = run.token;
        // 先拍基线快照（记录发消息前已有多少条回复）
        wv.evaluateJavascript(WebChatBridge.buildSnapshotScript(account.siteId), baseRaw -> {
            if (!isRunActive(token)) return;
            JSONObject base = WebChatBridge.parseJsJson(baseRaw);
            final int baseCount = base != null ? base.optInt("count", 0) : 0;
            final String baseText = base != null ? base.optString("lastText", "") : "";

            wv.evaluateJavascript(WebChatBridge.buildSendScript(account.siteId, prompt), sendRaw -> {
                if (!isRunActive(token)) return;
                JSONObject sendObj = WebChatBridge.parseJsJson(sendRaw);
                if (sendObj == null || !sendObj.optBoolean("ok", false)) {
                    String reason = sendObj != null ? sendObj.optString("reason", "unknown") : "js_error";
                    String note;
                    if ("login_required".equals(reason)) {
                        note = activity.getString(R.string.team_fail_login);
                    } else if ("no_input".equals(reason)) {
                        note = activity.getString(R.string.team_fail_no_input);
                    } else {
                        note = activity.getString(R.string.team_fail_send_fmt, reason);
                    }
                    cb.onReply("", false, note);
                    return;
                }
                // 消息已发出：本次调度里该账号后面的步骤接着用这条会话
                run.threadReady.add(account.id);
                pollForStableReply(token, wv, account.siteId, baseCount, baseText, (text, ok, note) -> {
                    bindThreadUrl(run, account, wv);
                    cb.onReply(text, ok, note);
                });
            });
        });
    }

    /** 每群独立会话：发出第一条消息后网页才有具体会话地址，这时把它绑定到「本群 × 该账号」 */
    private void bindThreadUrl(Run run, Account account, WebView wv) {
        TeamChatModels.TeamRoom room = store.getRoom(run.roomId);
        if (room == null || room.usesFreshThreads()) return;
        final long roomId = run.roomId;
        wv.evaluateJavascript(WebChatBridge.buildCurrentUrlScript(), raw -> {
            JSONObject res = WebChatBridge.parseJsJson(raw);
            String url = res != null ? res.optString("url", "") : "";
            if (WebChatBridge.isSpecificThreadUrl(account.siteId, url)) {
                store.setAccountThreadUrl(roomId, account.id, url);
            }
        });
    }

    private void pollForStableReply(
            int token, WebView wv, String siteId, int baseCount, String baseText, ReplyCallback cb) {
        final long startMs = System.currentTimeMillis();
        final String[] lastSeen = {""};
        final long[] lastChangeMs = {startMs};
        final boolean[] sawNew = {false};
        final boolean[] finished = {false};

        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (finished[0] || !isRunActive(token)) return;
                long now = System.currentTimeMillis();
                if (now - startMs > STEP_TIMEOUT_MS) {
                    finished[0] = true;
                    if (!lastSeen[0].isEmpty()) {
                        cb.onReply(lastSeen[0], true, "");
                    } else {
                        cb.onReply("", false, activity.getString(R.string.team_fail_timeout));
                    }
                    return;
                }
                wv.evaluateJavascript(WebChatBridge.buildSnapshotScript(siteId), raw -> {
                    if (finished[0] || !isRunActive(token)) return;
                    JSONObject snap = WebChatBridge.parseJsJson(raw);
                    if (snap != null) {
                        int count = snap.optInt("count", 0);
                        String text = snap.optString("lastText", "").trim();
                        boolean streaming = snap.optBoolean("streaming", false)
                                || snap.optBoolean("generating", false);
                        boolean isNew = (count > baseCount && !text.isEmpty())
                                || (!text.isEmpty() && !text.equals(baseText));
                        if (isNew) {
                            sawNew[0] = true;
                            if (!text.equals(lastSeen[0])) {
                                lastSeen[0] = text;
                                lastChangeMs[0] = System.currentTimeMillis();
                            }
                        }
                        if (sawNew[0] && !streaming
                                && (System.currentTimeMillis() - lastChangeMs[0] >= STABLE_WAIT_MS)) {
                            finished[0] = true;
                            cb.onReply(WebChatBridge.cleanCapturedReply(lastSeen[0]), true, "");
                            return;
                        }
                    }
                    main.postDelayed(this, POLL_INTERVAL_MS);
                });
            }
        };
        main.postDelayed(tick, 1400L);
    }

    // ───────── 运行状态 ─────────

    private Run beginRun(long roomId) {
        running = true;
        pendingApprovalContinue = null;
        pendingAskReply = null;
        btnSend.setAlpha(0.5f);
        activeRunRoomId = roomId;
        stepBannerText = null;
        boardRunningSince.clear();
        main.removeCallbacks(elapsedTicker);
        main.postDelayed(elapsedTicker, 1000L);
        return new Run(++runToken, roomId);
    }

    private boolean isRunActive(int token) {
        return running && token == runToken && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void endRun() {
        running = false;
        activeAccountId = -1L;
        activeRunRoomId = -1L;
        stepBannerText = null;
        boardRunningSince.clear();
        main.removeCallbacks(elapsedTicker);
        pendingApprovalContinue = null;
        pendingAskReply = null;
        btnSend.setAlpha(1f);
        askBar.setVisibility(View.GONE);
        statusBanner.setVisibility(View.GONE);
        recoverRow.setVisibility(View.GONE);
        renderAll();
    }

    private void bindPeekButton(Account acc) {
        btnActionPrimary.setVisibility(acc != null ? View.VISIBLE : View.GONE);
        btnActionPrimary.setText(R.string.team_peek_page);
        btnActionPrimary.setOnClickListener(v -> {
            if (acc == null) return;
            close();
            host.peekAccountWebView(acc);
            Toast.makeText(activity, activity.getString(R.string.team_peek_toast_fmt, acc.name),
                    Toast.LENGTH_SHORT).show();
        });
    }

    private void bindStopButton(Run run) {
        btnActionSecondary.setText(R.string.team_stop_btn);
        btnActionSecondary.setOnClickListener(v -> stopRun(run));
    }

    private void stopRun(Run run) {
        if (!isRunActive(run.token)) return;
        runToken++;
        addSystemMessage(run, activity.getString(R.string.team_stopped_notice));
        endRun();
    }

    /** 总管 [ASK_USER]：停下来把问题摆给用户，回答后落成一条用户消息再继续 */
    private void pauseForAskUser(Run run, String question, TextCallback onAnswer) {
        activeAccountId = -1L;
        statusBanner.setVisibility(View.GONE);
        setStatusBusy(false);
        recoverRow.setVisibility(View.GONE);
        askQuestion.setText(question);
        askQuestion.scrollTo(0, 0);
        askInput.setText("");
        askBar.setVisibility(View.VISIBLE);
        btnSend.setAlpha(1f);
        pendingAskReply = text -> {
            if (!isRunActive(run.token)) return;
            pendingAskReply = null;
            askBar.setVisibility(View.GONE);
            askInput.setText("");
            btnSend.setAlpha(0.5f);
            TeamChatModels.TeamMessage msg = store.addMessageToRoom(run.roomId, TeamChatModels.SENDER_USER,
                    -1L, activity.getString(R.string.team_me), "", "", text);
            if (msg != null) run.transcript.add(msg);
            renderAll();
            onAnswer.onText(text);
        };
        btnAskReply.setOnClickListener(v -> {
            String text = askInput.getText() != null ? askInput.getText().toString().trim() : "";
            if (text.isEmpty()) {
                Toast.makeText(activity, R.string.team_ask_empty_toast, Toast.LENGTH_SHORT).show();
                return;
            }
            if (pendingAskReply != null) pendingAskReply.onText(text);
        });
        btnAskStop.setOnClickListener(v -> stopRun(run));
    }

    /** 转圈和顶部细进度条一起开关；不在执行时停掉这一步的计时 */
    private void setStatusBusy(boolean busy) {
        statusProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        statusProgressLine.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (!busy) stepBannerText = null;
    }

    private void showRunningBanner(Run run, String text, Account currentAcc) {
        askBar.setVisibility(View.GONE);
        statusBanner.setVisibility(View.VISIBLE);
        setStatusBusy(true);
        recoverRow.setVisibility(View.GONE);
        stepBannerText = text;
        stepStartMs = SystemClock.elapsedRealtime();
        statusText.setText(withElapsed(text, stepStartMs));
        bindPeekButton(currentAcc);
        bindStopButton(run);
    }

    private void pauseForUserApproval(Run run, String roleLabel, String approvalNote, Runnable onApprove) {
        pendingApprovalContinue = onApprove;
        statusBanner.setVisibility(View.VISIBLE);
        setStatusBusy(false);
        recoverRow.setVisibility(View.GONE);
        statusText.setText(activity.getString(R.string.team_approval_banner_fmt, roleLabel, approvalNote));
        btnActionPrimary.setVisibility(View.VISIBLE);
        btnActionPrimary.setText(R.string.team_approve_continue);
        btnActionPrimary.setOnClickListener(v -> {
            if (!isRunActive(run.token)) return;
            Runnable next = pendingApprovalContinue;
            pendingApprovalContinue = null;
            if (next != null) next.run();
        });
        bindStopButton(run);
    }

    /** 团队角色配置弹窗（选 1 个总管 + 勾选 1–6 个专员与角色 + 四栏交接/评审开关） */
    void showSetupDialog() {
        List<Account> accounts = host.getAccounts();
        if (accounts.isEmpty()) return;
        Context tc = host.themedContext();
        TeamChatModels.TeamRoom setupRoom = store.getCurrentRoom(accounts);
        final long roomId = setupRoom.id;
        TeamChatModels.TeamConfig cfg = setupRoom.config;

        LinearLayout root = dialogRoot(tc);

        TextView title = new TextView(tc);
        title.setText(R.string.team_setup_title);
        title.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        title.setTextSize(16.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView hint = new TextView(tc);
        hint.setText(R.string.team_setup_subtitle);
        hint.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
        hint.setTextSize(12f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(4);
        root.addView(hint, hlp);

        // 总管选择行
        final long[] chosenChiefId = {cfg.chiefAccountId};
        LinearLayout chiefRow = new LinearLayout(tc);
        chiefRow.setOrientation(LinearLayout.HORIZONTAL);
        chiefRow.setGravity(Gravity.CENTER_VERTICAL);
        chiefRow.setBackgroundResource(R.drawable.bg_card);
        chiefRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(12);
        root.addView(chiefRow, crlp);

        TextView chiefLabel = new TextView(tc);
        chiefLabel.setText(R.string.team_chief_label);
        chiefLabel.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        chiefLabel.setTextSize(13f);
        chiefLabel.setTypeface(Typeface.DEFAULT_BOLD);
        chiefRow.addView(chiefLabel);

        TextView chiefValue = new TextView(tc);
        Account initChief = accountMap().get(chosenChiefId[0]);
        chiefValue.setText(initChief != null ? initChief.name : accounts.get(0).name);
        chiefValue.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        chiefValue.setTextSize(13f);
        chiefValue.setGravity(Gravity.END);
        chiefRow.addView(chiefValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 专员列表容器
        // 专员列表和下面的开关一起滚动，小屏上保存按钮始终可见
        ScrollView sv = new ScrollView(tc);
        LinearLayout scrollBody = new LinearLayout(tc);
        scrollBody.setOrientation(LinearLayout.VERTICAL);
        sv.addView(scrollBody);
        LinearLayout listWrap = new LinearLayout(tc);
        listWrap.setOrientation(LinearLayout.VERTICAL);
        scrollBody.addView(listWrap);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svlp.topMargin = dp(10);
        root.addView(sv, svlp);

        Map<Long, TeamChatModels.TeamMember> draft = new HashMap<>();
        for (TeamChatModels.TeamMember m : cfg.members) {
            draft.put(m.accountId, new TeamChatModels.TeamMember(
                    m.accountId, m.role, m.roleLabel, m.instruction, m.enabled));
        }

        final Runnable[] rebuildList = new Runnable[1];
        rebuildList[0] = () -> {
            listWrap.removeAllViews();
            String[] roles = TeamChatModels.selectableSpecialistRoles();
            String[] roleNames = new String[roles.length];
            for (int i = 0; i < roles.length; i++) roleNames[i] = TeamChatModels.defaultRoleLabel(roles[i]);

            for (Account a : accounts) {
                if (a.id == chosenChiefId[0]) continue;
                TeamChatModels.TeamMember cur = draft.get(a.id);
                if (cur == null) {
                    cur = new TeamChatModels.TeamMember(
                            a.id, TeamChatModels.ROLE_EXECUTION,
                            TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_EXECUTION), "", false);
                    draft.put(a.id, cur);
                }
                final TeamChatModels.TeamMember memberRef = cur;

                LinearLayout row = new LinearLayout(tc);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.bg_card);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(6);
                row.setLayoutParams(rlp);

                CheckBox cb = new CheckBox(tc);
                cb.setChecked(memberRef.enabled);
                cb.setOnCheckedChangeListener((b, checked) -> memberRef.enabled = checked);
                row.addView(cb);

                TextView nameTv = new TextView(tc);
                nameTv.setText(a.name);
                nameTv.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
                nameTv.setTextSize(13f);
                nameTv.setMaxLines(1);
                nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView roleBtn = new TextView(tc);
                roleBtn.setText(memberRef.roleLabel);
                roleBtn.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
                roleBtn.setTextSize(12f);
                roleBtn.setBackgroundResource(R.drawable.bg_btn_primary_soft);
                roleBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
                roleBtn.setOnClickListener(v -> new AlertDialog.Builder(tc)
                        .setTitle(a.name)
                        .setItems(roleNames, (d2, which) -> {
                            memberRef.role = roles[which];
                            memberRef.roleLabel = roleNames[which];
                            memberRef.enabled = true;
                            cb.setChecked(true);
                            roleBtn.setText(memberRef.roleLabel);
                        })
                        .show());
                row.addView(roleBtn);

                TextView editBtn = makeMiniAction(tc, activity.getString(R.string.team_member_edit_btn));
                editBtn.setPadding(dp(9), dp(5), dp(9), dp(5));
                editBtn.setOnClickListener(v -> showMemberEditDialog(a, memberRef, () -> {
                    memberRef.enabled = true;
                    cb.setChecked(true);
                    roleBtn.setText(memberRef.roleLabel);
                }));
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                elp.leftMargin = dp(6);
                row.addView(editBtn, elp);
                listWrap.addView(row);
            }
        };
        rebuildList[0].run();

        chiefRow.setOnClickListener(v -> {
            String[] names = new String[accounts.size()];
            for (int i = 0; i < accounts.size(); i++) names[i] = accounts.get(i).name;
            new AlertDialog.Builder(tc)
                    .setTitle(R.string.team_chief_label)
                    .setItems(names, (d2, which) -> {
                        chosenChiefId[0] = accounts.get(which).id;
                        chiefValue.setText(accounts.get(which).name);
                        rebuildList[0].run();
                    })
                    .show();
        });

        CheckBox cbHandoff = new CheckBox(tc);
        cbHandoff.setText(R.string.team_opt_handoff);
        cbHandoff.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        cbHandoff.setTextSize(12.5f);
        cbHandoff.setChecked(cfg.enforceHandoffContract);
        scrollBody.addView(cbHandoff);

        CheckBox cbReview = new CheckBox(tc);
        cbReview.setText(R.string.team_opt_reviewer);
        cbReview.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        cbReview.setTextSize(12.5f);
        cbReview.setChecked(cfg.enableReviewerRound);
        scrollBody.addView(cbReview);

        // 总管自主权限
        LinearLayout autoCard = new LinearLayout(tc);
        autoCard.setOrientation(LinearLayout.VERTICAL);
        autoCard.setBackgroundResource(R.drawable.bg_card);
        autoCard.setPadding(dp(12), dp(10), dp(12), dp(12));
        scrollBody.addView(autoCard, rowLp(8));
        TextView autoTitle = sectionLabel(tc, activity.getString(R.string.team_auto_section));
        autoTitle.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        autoCard.addView(autoTitle);

        android.widget.Switch swAuto = dialogSwitch(tc, activity.getString(R.string.team_auto_enable));
        swAuto.setChecked(setupRoom.autonomousChief);
        autoCard.addView(swAuto, rowLp(6));

        TextView stepsLabel = dialogHint(tc, activity.getString(R.string.team_auto_steps_label));
        autoCard.addView(stepsLabel, rowLp(8));
        final int[] stepOptions = {3, 6, 10};
        String[] stepLabels = new String[stepOptions.length];
        // 存量群的步数不在三档里时不预选，不改就保持原值
        final int[] stepSel = {-1};
        for (int i = 0; i < stepOptions.length; i++) {
            stepLabels[i] = activity.getString(R.string.team_auto_steps_fmt, stepOptions[i]);
            if (stepOptions[i] == setupRoom.maxAutonomousSteps) stepSel[0] = i;
        }
        LinearLayout stepsGroup = choiceGroup(tc, stepLabels, stepSel, 3);
        autoCard.addView(stepsGroup, rowLp(6));

        android.widget.Switch swAssign = dialogSwitch(tc, activity.getString(R.string.team_auto_allow_assign));
        swAssign.setChecked(setupRoom.allowDynamicRoleAssign);
        autoCard.addView(swAssign, rowLp(8));

        final Runnable syncAutoEnabled = () -> {
            boolean on = swAuto.isChecked();
            float alpha = on ? 1f : 0.45f;
            stepsLabel.setAlpha(alpha);
            stepsGroup.setAlpha(alpha);
            swAssign.setAlpha(alpha);
            swAssign.setEnabled(on);
        };
        swAuto.setOnCheckedChangeListener((b, checked) -> syncAutoEnabled.run());
        syncAutoEnabled.run();

        TextView btnDomRules = new TextView(tc);
        btnDomRules.setText("站点 DOM 选择器兜底（网页改版应急）");
        btnDomRules.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        btnDomRules.setTextSize(12.5f);
        btnDomRules.setGravity(Gravity.CENTER);
        btnDomRules.setBackgroundResource(R.drawable.bg_btn_primary_soft);
        btnDomRules.setPadding(dp(12), dp(9), dp(12), dp(9));
        btnDomRules.setOnClickListener(v -> showCustomDomRulesDialog());
        root.addView(btnDomRules, rowLp(10));

        TextView saveBtn = new TextView(tc);
        saveBtn.setText(R.string.config_save);
        saveBtn.setTextColor(Color.WHITE);
        saveBtn.setTextSize(14f);
        saveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setBackgroundResource(R.drawable.bg_blue_btn);
        saveBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.topMargin = dp(10);
        root.addView(saveBtn, sblp);

        Dialog dialog = newDialog(root);
        saveBtn.setOnClickListener(v -> {
            TeamChatModels.TeamConfig next = new TeamChatModels.TeamConfig();
            next.chiefAccountId = chosenChiefId[0];
            next.enforceHandoffContract = cbHandoff.isChecked();
            next.enableReviewerRound = cbReview.isChecked();
            for (Account a : accounts) {
                if (a.id == next.chiefAccountId) continue;
                TeamChatModels.TeamMember m = draft.get(a.id);
                if (m != null && m.enabled) next.members.add(m);
            }
            store.saveRoomConfig(roomId, next);
            store.updateAutonomousSettings(roomId, swAuto.isChecked(),
                    stepSel[0] >= 0 ? stepOptions[stepSel[0]] : setupRoom.maxAutonomousSteps,
                    swAssign.isChecked());
            dialog.dismiss();
            renderAll();
            host.onTeamConfigUpdated();
        });
        dialog.show();
    }

    private void showCustomDomRulesDialog() {
        Context tc = host.themedContext();
        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, "站点 DOM 选择器兜底"));
        root.addView(dialogHint(tc, "某平台网页改版导致无法发送或抓取回复时，可为该平台指定自定义 CSS 选择器；留空则使用内置规则。"), rowLp(4));

        final String[] siteIds = {
                SitePreset.MUSE.id, SitePreset.CUE.id, SitePreset.CHATGPT.id,
                SitePreset.CLAUDE.id, SitePreset.GEMINI.id, SitePreset.DEEPSEEK.id, "custom"
        };
        final String[] siteNames = {"Muse", "Cue", "ChatGPT", "Claude", "Gemini", "DeepSeek", "自定义"};
        final int[] selectedIdx = {0};

        android.widget.HorizontalScrollView siteScroll = new android.widget.HorizontalScrollView(tc);
        siteScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout siteChips = new LinearLayout(tc);
        siteChips.setOrientation(LinearLayout.HORIZONTAL);
        siteScroll.addView(siteChips);
        root.addView(siteScroll, rowLp(10));

        root.addView(sectionLabel(tc, "输入框 CSS 选择器（如 textarea, [contenteditable=\"true\"]）"), rowLp(10));
        EditText etInputSel = new EditText(tc);
        etInputSel.setBackgroundResource(R.drawable.bg_input);
        etInputSel.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        etInputSel.setHintTextColor(ContextCompat.getColor(tc, R.color.text_dim));
        etInputSel.setTextSize(12.5f);
        etInputSel.setHint("留空使用内置输入框规则");
        etInputSel.setPadding(dp(10), dp(8), dp(10), dp(8));
        etInputSel.setSingleLine(true);
        root.addView(etInputSel, rowLp(4));

        root.addView(sectionLabel(tc, "发送按钮 CSS 选择器（如 button[type=\"submit\"]）"), rowLp(8));
        EditText etSendSel = new EditText(tc);
        etSendSel.setBackgroundResource(R.drawable.bg_input);
        etSendSel.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        etSendSel.setHintTextColor(ContextCompat.getColor(tc, R.color.text_dim));
        etSendSel.setTextSize(12.5f);
        etSendSel.setHint("留空使用内置发送规则");
        etSendSel.setPadding(dp(10), dp(8), dp(10), dp(8));
        etSendSel.setSingleLine(true);
        root.addView(etSendSel, rowLp(4));

        root.addView(sectionLabel(tc, "AI 回复容器 CSS 选择器（如 .markdown, [data-message-author-role=\"assistant\"]）"), rowLp(8));
        EditText etReplySel = new EditText(tc);
        etReplySel.setBackgroundResource(R.drawable.bg_input);
        etReplySel.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        etReplySel.setHintTextColor(ContextCompat.getColor(tc, R.color.text_dim));
        etReplySel.setTextSize(12.5f);
        etReplySel.setHint("留空使用内置抓取规则");
        etReplySel.setPadding(dp(10), dp(8), dp(10), dp(8));
        etReplySel.setSingleLine(true);
        root.addView(etReplySel, rowLp(4));

        final Runnable[] renderChipsRef = new Runnable[1];
        Runnable loadSelected = () -> {
            WebChatBridge.CustomSiteRule cur = WebChatBridge.getCustomSiteRule(siteIds[selectedIdx[0]]);
            etInputSel.setText(cur != null ? cur.inputSelector : "");
            etSendSel.setText(cur != null ? cur.sendSelector : "");
            etReplySel.setText(cur != null ? cur.replySelector : "");
        };
        Runnable renderChips = () -> {
            siteChips.removeAllViews();
            int onPrimary = ContextCompat.getColor(tc, R.color.on_primary);
            int muted = ContextCompat.getColor(tc, R.color.text_muted);
            for (int i = 0; i < siteIds.length; i++) {
                final int idx = i;
                boolean hasRule = WebChatBridge.getCustomSiteRule(siteIds[i]) != null;
                boolean active = i == selectedIdx[0];
                TextView chip = new TextView(tc);
                chip.setText(hasRule ? (siteNames[i] + " ●") : siteNames[i]);
                chip.setTextSize(12f);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(10), dp(5), dp(10), dp(5));
                chip.setBackgroundResource(active ? R.drawable.bg_pill_btn_primary : R.drawable.bg_pill_btn_muted);
                chip.setTextColor(active ? onPrimary : muted);
                chip.setOnClickListener(v -> {
                    selectedIdx[0] = idx;
                    loadSelected.run();
                    if (renderChipsRef[0] != null) renderChipsRef[0].run();
                });
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) cp.leftMargin = dp(6);
                siteChips.addView(chip, cp);
            }
        };
        renderChipsRef[0] = renderChips;
        renderChips.run();
        loadSelected.run();

        LinearLayout btnRow = new LinearLayout(tc);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnReset = new TextView(tc);
        btnReset.setText("恢复默认");
        btnReset.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        btnReset.setTextSize(13f);
        btnReset.setGravity(Gravity.CENTER);
        btnReset.setBackgroundResource(R.drawable.bg_pill_btn_muted);
        btnReset.setPadding(dp(12), dp(10), dp(12), dp(10));
        btnRow.addView(btnReset, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnSaveRule = new TextView(tc);
        btnSaveRule.setText(R.string.config_save);
        btnSaveRule.setTextColor(Color.WHITE);
        btnSaveRule.setTextSize(13f);
        btnSaveRule.setTypeface(Typeface.DEFAULT_BOLD);
        btnSaveRule.setGravity(Gravity.CENTER);
        btnSaveRule.setBackgroundResource(R.drawable.bg_blue_btn);
        btnSaveRule.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        svLp.leftMargin = dp(8);
        btnRow.addView(btnSaveRule, svLp);
        root.addView(btnRow, rowLp(12));

        Dialog domDialog = newDialog(root);
        btnReset.setOnClickListener(v -> {
            WebChatBridge.clearCustomSiteRule(siteIds[selectedIdx[0]]);
            savePersistedDomRules();
            loadSelected.run();
            renderChips.run();
            Toast.makeText(activity, "已恢复 " + siteNames[selectedIdx[0]] + " 内置规则", Toast.LENGTH_SHORT).show();
        });
        btnSaveRule.setOnClickListener(v -> {
            String inSel = etInputSel.getText().toString().trim();
            String sendSel = etSendSel.getText().toString().trim();
            String repSel = etReplySel.getText().toString().trim();
            if (inSel.isEmpty() && sendSel.isEmpty() && repSel.isEmpty()) {
                WebChatBridge.clearCustomSiteRule(siteIds[selectedIdx[0]]);
            } else {
                WebChatBridge.setCustomSiteRule(siteIds[selectedIdx[0]],
                        new WebChatBridge.CustomSiteRule(inSel, sendSel, repSel));
            }
            savePersistedDomRules();
            renderChips.run();
            Toast.makeText(activity, "已保存 " + siteNames[selectedIdx[0]] + " DOM 规则", Toast.LENGTH_SHORT).show();
            domDialog.dismiss();
        });
        domDialog.show();
    }


    // ───────── 弹窗通用部件 ─────────

    private Dialog newDialog(View content) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
    }

    private LinearLayout dialogRoot(Context tc) {
        LinearLayout root = new LinearLayout(tc);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_update_dialog);
        root.setPadding(dp(18), dp(18), dp(18), dp(16));
        return root;
    }

    private LinearLayout.LayoutParams rowLp(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        return lp;
    }

    private TextView dialogTitle(Context tc, CharSequence text) {
        TextView title = new TextView(tc);
        title.setText(text);
        title.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        title.setTextSize(16.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        return title;
    }

    private TextView dialogHint(Context tc, CharSequence text) {
        TextView hint = new TextView(tc);
        hint.setText(text);
        hint.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
        hint.setTextSize(12f);
        hint.setLineSpacing(dp(2), 1f);
        return hint;
    }

    private TextView sectionLabel(Context tc, CharSequence text) {
        TextView label = new TextView(tc);
        label.setText(text);
        label.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        label.setTextSize(12.5f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        return label;
    }

    private EditText dialogInput(Context tc, CharSequence hint, int minLines, int maxLines, int maxChars) {
        EditText et = new EditText(tc);
        et.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_input));
        et.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        et.setHintTextColor(ContextCompat.getColor(tc, R.color.text_dim));
        et.setTextSize(13f);
        et.setHint(hint);
        et.setPadding(dp(12), dp(9), dp(12), dp(9));
        if (maxLines <= 1) {
            et.setSingleLine(true);
        } else {
            et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            et.setGravity(Gravity.TOP | Gravity.START);
            et.setMinLines(minLines);
            et.setMaxLines(maxLines);
        }
        if (maxChars > 0) {
            et.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxChars)});
        }
        return et;
    }

    private android.widget.Switch dialogSwitch(Context tc, CharSequence text) {
        android.widget.Switch sw = new android.widget.Switch(tc);
        sw.setText(text);
        sw.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        sw.setTextSize(12.5f);
        sw.setMinHeight(dp(34));
        return sw;
    }

    private TextView primaryButton(Context tc, CharSequence text) {
        TextView btn = new TextView(tc);
        btn.setText(text);
        btn.setTextColor(ContextCompat.getColor(tc, R.color.on_primary));
        btn.setTextSize(14f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setBackgroundResource(R.drawable.bg_blue_btn);
        btn.setPadding(dp(12), dp(11), dp(12), dp(11));
        return btn;
    }

    private TextView softButton(Context tc, CharSequence text) {
        TextView btn = new TextView(tc);
        btn.setText(text);
        btn.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
        btn.setTextSize(12.5f);
        btn.setGravity(Gravity.CENTER);
        btn.setBackgroundResource(R.drawable.bg_btn_primary_soft);
        btn.setPadding(dp(12), dp(8), dp(12), dp(8));
        return btn;
    }

    /** 单选胶囊组：selected[0] 是当前选中的下标，点选后原地更新 */
    private LinearLayout choiceGroup(Context tc, String[] labels, int[] selected, int perRow) {
        LinearLayout group = new LinearLayout(tc);
        group.setOrientation(LinearLayout.VERTICAL);
        final TextView[] chips = new TextView[labels.length];
        final Runnable restyle = () -> {
            for (int i = 0; i < chips.length; i++) {
                boolean on = i == selected[0];
                chips[i].setBackground(ContextCompat.getDrawable(tc,
                        on ? R.drawable.bg_pill_btn_primary : R.drawable.bg_pill_btn_muted));
                chips[i].setTextColor(ContextCompat.getColor(tc, on ? R.color.on_primary : R.color.text_muted));
                chips[i].setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            }
        };
        LinearLayout row = null;
        for (int i = 0; i < labels.length; i++) {
            if (i % perRow == 0) {
                row = new LinearLayout(tc);
                row.setOrientation(LinearLayout.HORIZONTAL);
                group.addView(row, rowLp(i == 0 ? 0 : 6));
            }
            final int idx = i;
            TextView chip = new TextView(tc);
            chip.setText(labels[i]);
            chip.setTextSize(11.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setMaxLines(2);
            chip.setMinHeight(dp(32));
            chip.setPadding(dp(6), dp(4), dp(6), dp(4));
            chip.setOnClickListener(v -> {
                selected[0] = idx;
                restyle.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i % perRow != 0) lp.leftMargin = dp(6);
            row.addView(chip, lp);
            chips[i] = chip;
        }
        restyle.run();
        return group;
    }

    /** 通用文本输入弹窗；空白输入不回调 */
    private void promptText(
            CharSequence title, CharSequence subtitle, String initial, CharSequence hint,
            int minLines, int maxLines, int maxChars, TextCallback cb) {
        Context tc = host.themedContext();
        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, title));
        if (subtitle != null) root.addView(dialogHint(tc, subtitle), rowLp(4));
        EditText et = dialogInput(tc, hint, minLines, maxLines, maxChars);
        if (initial != null) {
            et.setText(initial);
            et.setSelection(et.getText().length());
        }
        root.addView(et, rowLp(12));
        TextView ok = primaryButton(tc, activity.getString(android.R.string.ok));
        root.addView(ok, rowLp(12));
        Dialog dialog = newDialog(root);
        ok.setOnClickListener(v -> {
            String text = et.getText() != null ? et.getText().toString().trim() : "";
            if (text.isEmpty()) return;
            dialog.dismiss();
            cb.onText(text);
        });
        dialog.show();
    }

    private void showManualReplyDialog(String who, TextCallback cb) {
        promptText(activity.getString(R.string.team_recover_manual_title_fmt, who),
                activity.getString(R.string.team_recover_manual_hint), "", "", 5, 10, 0, cb);
    }

    private boolean blockedWhileRunning() {
        if (!running) return false;
        Toast.makeText(activity, R.string.team_busy_toast, Toast.LENGTH_SHORT).show();
        return true;
    }

    // ───────── 群聊管理 ─────────

    private String templateLabel(String templateId) {
        if (TeamChatModels.TEMPLATE_DEV.equals(templateId)) return activity.getString(R.string.team_tpl_dev);
        if (TeamChatModels.TEMPLATE_RESEARCH_WRITE.equals(templateId)) {
            return activity.getString(R.string.team_tpl_research_write);
        }
        if (TeamChatModels.TEMPLATE_COMPARE.equals(templateId)) return activity.getString(R.string.team_tpl_compare);
        return activity.getString(R.string.team_tpl_blank);
    }

    /** 群切换 / 管理弹窗：列出所有群，可切换、新建、重命名、复制群配置、清空、删除 */
    void showRoomsDialog() {
        Context tc = host.themedContext();
        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, activity.getString(R.string.team_rooms_title)));
        root.addView(dialogHint(tc, activity.getString(R.string.team_rooms_subtitle)), rowLp(4));

        ScrollView sv = new ScrollView(tc);
        LinearLayout list = new LinearLayout(tc);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svlp.topMargin = dp(12);
        root.addView(sv, svlp);

        TextView newBtn = primaryButton(tc, activity.getString(R.string.team_room_new));
        root.addView(newBtn, rowLp(10));

        Dialog dialog = newDialog(root);
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            list.removeAllViews();
            long currentId = store.getCurrentRoomId();
            Map<Long, Account> accMap = accountMap();
            for (TeamChatModels.TeamRoom room : store.listRooms()) {
                list.addView(buildRoomRow(tc, room, room.id == currentId, accMap, dialog, rebuild[0]));
            }
        };
        rebuild[0].run();
        newBtn.setOnClickListener(v -> showCreateRoomDialog(() -> {
            if (running) rebuild[0].run();
            else dialog.dismiss();
        }));
        dialog.show();
    }

    private void onRoomsChanged() {
        renderAll();
        host.onTeamConfigUpdated();
    }

    private View buildRoomRow(
            Context tc, TeamChatModels.TeamRoom room, boolean isCurrent,
            Map<Long, Account> accMap, Dialog dialog, Runnable rebuild) {
        LinearLayout row = new LinearLayout(tc);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundResource(isCurrent ? R.drawable.bg_row_active : R.drawable.bg_card);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams rlp = rowLp(0);
        rlp.bottomMargin = dp(8);
        row.setLayoutParams(rlp);

        LinearLayout head = new LinearLayout(tc);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(head);

        TextView nameTv = new TextView(tc);
        nameTv.setText(room.name);
        nameTv.setTextColor(ContextCompat.getColor(tc, isCurrent ? R.color.accent_text : R.color.text_primary));
        nameTv.setTextSize(14f);
        nameTv.setTypeface(Typeface.DEFAULT_BOLD);
        nameTv.setMaxLines(1);
        nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (isCurrent) {
            TextView badge = new TextView(tc);
            badge.setText(R.string.team_room_current);
            badge.setTextColor(ContextCompat.getColor(tc, R.color.accent_text));
            badge.setTextSize(10f);
            badge.setBackgroundResource(R.drawable.bg_badge_primary);
            badge.setPadding(dp(7), dp(1), dp(7), dp(1));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = dp(8);
            head.addView(badge, blp);
        }

        Account chief = accMap.get(room.config.chiefAccountId);
        TextView meta = new TextView(tc);
        meta.setText(activity.getString(R.string.team_room_meta_fmt,
                chief != null ? chief.name : activity.getString(R.string.team_no_chief),
                room.config.activeSpecialists().size(), room.messages.size()));
        meta.setTextColor(ContextCompat.getColor(tc, R.color.text_muted));
        meta.setTextSize(11.5f);
        row.addView(meta, rowLp(3));

        LinearLayout actions = new LinearLayout(tc);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        // 五个操作在窄屏上放不下一行时可以横向滑动
        HorizontalScrollView actionsScroll = new HorizontalScrollView(tc);
        actionsScroll.setHorizontalScrollBarEnabled(false);
        actionsScroll.addView(actions);
        row.addView(actionsScroll, rowLp(8));

        TextView renameBtn = makeMiniAction(tc, activity.getString(R.string.team_room_rename));
        renameBtn.setOnClickListener(v -> promptText(
                activity.getString(R.string.team_room_rename), null, room.name,
                activity.getString(R.string.team_room_name_hint), 1, 1,
                TeamChatModels.MAX_ROOM_NAME_CHARS, name -> {
                    store.renameRoom(room.id, name);
                    onRoomsChanged();
                    rebuild.run();
                }));
        actions.addView(renameBtn);

        TextView dupBtn = makeMiniAction(tc, activity.getString(R.string.team_room_duplicate));
        dupBtn.setOnClickListener(v -> {
            store.duplicateRoom(room.id, activity.getString(R.string.team_room_copy_suffix_fmt, room.name));
            Toast.makeText(activity, R.string.team_room_duplicated, Toast.LENGTH_SHORT).show();
            onRoomsChanged();
            rebuild.run();
        });
        actions.addView(dupBtn, miniActionLp());

        TextView exportBtn = makeMiniAction(tc, activity.getString(R.string.team_v19_export));
        exportBtn.setOnClickListener(v -> exportRoom(room.id));
        actions.addView(exportBtn, miniActionLp());

        TextView clearBtn = makeMiniAction(tc, activity.getString(R.string.team_clear_btn));
        clearBtn.setOnClickListener(v -> {
            if (blockedWhileRunning()) return;
            new AlertDialog.Builder(tc)
                    .setTitle(room.name)
                    .setMessage(R.string.team_clear_confirm)
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        if (running) return;
                        store.clearMessages(room.id);
                        onRoomsChanged();
                        rebuild.run();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
        actions.addView(clearBtn, miniActionLp());

        TextView delBtn = makeMiniAction(tc, activity.getString(R.string.team_room_delete));
        delBtn.setTextColor(ContextCompat.getColor(tc, R.color.danger));
        delBtn.setOnClickListener(v -> {
            if (blockedWhileRunning()) return;
            new AlertDialog.Builder(tc)
                    .setTitle(R.string.team_room_delete)
                    .setMessage(activity.getString(R.string.team_room_delete_confirm_fmt, room.name))
                    .setPositiveButton(android.R.string.ok, (d, w) -> {
                        if (running) return;
                        store.deleteRoom(room.id);
                        store.ensureConfigForAccounts(host.getAccounts());
                        onRoomsChanged();
                        rebuild.run();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
        actions.addView(delBtn, miniActionLp());

        row.setOnClickListener(v -> {
            if (isCurrent) {
                dialog.dismiss();
                return;
            }
            // 调度进行中不切群：状态条和消息流都属于正在跑的那个群
            if (blockedWhileRunning()) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            store.setCurrentRoomId(room.id);
            dialog.dismiss();
            onRoomsChanged();
        });
        return row;
    }

    // ───────── 导出 Markdown ─────────

    private String boardStatusLabel(String status) {
        if (TeamChatModels.BOARD_DONE.equals(status)) return activity.getString(R.string.team_board_status_done);
        if (TeamChatModels.BOARD_RUNNING.equals(status)) return activity.getString(R.string.team_board_status_running);
        if (TeamChatModels.BOARD_BLOCKED.equals(status)) return activity.getString(R.string.team_board_status_blocked);
        return activity.getString(R.string.team_board_status_pending);
    }

    private String buildRoomMarkdown(TeamChatModels.TeamRoom room) {
        List<String> board = new ArrayList<>();
        for (TeamChatModels.BoardItem b : new ArrayList<>(room.taskBoard)) {
            board.add(SimpleMarkdownRenderer.boardExportLine(
                    TeamChatModels.BOARD_DONE.equals(b.status), b.title, boardStatusLabel(b.status), b.ownerLabel));
        }
        SimpleDateFormat timeFmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        List<String[]> msgs = new ArrayList<>();
        for (TeamChatModels.TeamMessage m : store.listMessages(room.id)) {
            String who;
            if (TeamChatModels.SENDER_USER.equals(m.senderType)) {
                who = activity.getString(R.string.team_me);
            } else if (TeamChatModels.SENDER_SYSTEM.equals(m.senderType)) {
                who = activity.getString(R.string.team_v19_export_system);
            } else if (TeamChatModels.SENDER_ACTION.equals(m.senderType)) {
                who = activity.getString(R.string.team_action_prefix);
            } else {
                who = (m.roleLabel != null && !m.roleLabel.isEmpty() ? m.roleLabel + " · " : "") + m.senderName;
            }
            if (m.timestampMs > 0) who += " · " + timeFmt.format(new Date(m.timestampMs));
            msgs.add(new String[] {who, m.content});
        }
        if (board.isEmpty() && msgs.isEmpty()) return null;
        String meta = activity.getString(R.string.team_v19_export_meta_fmt,
                new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date()), msgs.size());
        return SimpleMarkdownRenderer.buildExportDocument(
                room.name, meta,
                activity.getString(R.string.team_v19_export_board_heading), board,
                activity.getString(R.string.team_v19_export_chat_heading), msgs);
    }

    /** 把群里的对话和任务看板整理成 Markdown 交给系统分享面板；分享不了就复制到剪贴板 */
    private void exportRoom(long roomId) {
        TeamChatModels.TeamRoom room = store.getRoom(roomId);
        String md = room != null ? buildRoomMarkdown(room) : null;
        if (md == null) {
            Toast.makeText(activity, R.string.team_v19_export_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        // 过长的文本塞进 Intent 会超出 Binder 上限，直接走剪贴板
        if (md.length() <= MAX_SHARE_CHARS) {
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_SUBJECT, room.name);
                send.putExtra(Intent.EXTRA_TEXT, md);
                activity.startActivity(Intent.createChooser(
                        send, activity.getString(R.string.team_v19_export_chooser)));
                return;
            } catch (RuntimeException ignored) {
            }
        }
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(room.name, md));
                Toast.makeText(activity, R.string.team_v19_export_copied, Toast.LENGTH_SHORT).show();
            }
        } catch (RuntimeException ignored) {
        }
    }

    private LinearLayout.LayoutParams miniActionLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        return lp;
    }

    /** 新建群聊：群名 + 可选群背景 + 模板 */
    private void showCreateRoomDialog(Runnable onCreated) {
        Context tc = host.themedContext();
        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, activity.getString(R.string.team_room_create_title)));

        EditText nameEt = dialogInput(tc, activity.getString(R.string.team_room_name_hint),
                1, 1, TeamChatModels.MAX_ROOM_NAME_CHARS);
        root.addView(nameEt, rowLp(12));

        EditText briefEt = dialogInput(tc, activity.getString(R.string.team_room_brief_hint),
                2, 5, TeamChatModels.MAX_BRIEF_CHARS);
        root.addView(briefEt, rowLp(8));

        root.addView(sectionLabel(tc, activity.getString(R.string.team_room_template_label)), rowLp(14));
        String[] templates = TeamChatModels.roomTemplates();
        String[] labels = new String[templates.length];
        for (int i = 0; i < templates.length; i++) labels[i] = templateLabel(templates[i]);
        final int[] selected = {0};
        root.addView(choiceGroup(tc, labels, selected, 2), rowLp(8));

        TextView createBtn = primaryButton(tc, activity.getString(R.string.team_room_create_btn));
        root.addView(createBtn, rowLp(14));

        Dialog dialog = newDialog(root);
        createBtn.setOnClickListener(v -> {
            String tpl = templates[selected[0]];
            String name = nameEt.getText() != null ? nameEt.getText().toString().trim() : "";
            String brief = briefEt.getText() != null ? briefEt.getText().toString().trim() : "";
            TeamChatModels.TeamRoom room = store.createRoom(
                    name.isEmpty() ? labels[selected[0]] : name, tpl, brief, host.getAccounts());
            if (!running) store.setCurrentRoomId(room.id);
            dialog.dismiss();
            onRoomsChanged();
            if (onCreated != null) onCreated.run();
        });
        dialog.show();
    }

    // ───────── 群记忆板与上下文 ─────────

    /** 群背景、群记忆板、钉选结论、上下文预算、网页会话隔离 */
    void showMemoryDialog() {
        Context tc = host.themedContext();
        TeamChatModels.TeamRoom room = store.getCurrentRoom(host.getAccounts());
        final long roomId = room.id;

        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, activity.getString(R.string.team_memory_title)));
        root.addView(dialogHint(tc, activity.getString(R.string.team_memory_subtitle)), rowLp(4));

        ScrollView sv = new ScrollView(tc);
        LinearLayout body = new LinearLayout(tc);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        body.addView(sectionLabel(tc, activity.getString(R.string.team_brief_label)), rowLp(12));
        EditText briefEt = dialogInput(tc, activity.getString(R.string.team_brief_hint),
                2, 5, TeamChatModels.MAX_BRIEF_CHARS);
        briefEt.setText(room.brief);
        body.addView(briefEt, rowLp(6));

        body.addView(sectionLabel(tc, activity.getString(R.string.team_shared_memory_label)), rowLp(14));
        EditText memoryEt = dialogInput(tc, activity.getString(R.string.team_shared_memory_hint),
                4, 8, TeamChatModels.MAX_SHARED_MEMORY_CHARS);
        memoryEt.setText(room.sharedMemory);
        body.addView(memoryEt, rowLp(6));

        TextView compressBtn = softButton(tc, activity.getString(R.string.team_compress_btn));
        compressBtn.setOnClickListener(v -> {
            // 先存下编辑框里的改动，压缩结果才会并在最新内容之后
            String edited = memoryEt.getText() != null ? memoryEt.getText().toString() : "";
            store.updateRoomBriefAndMemory(roomId, null, edited);
            TeamChatModels.TeamRoom r = store.getRoom(roomId);
            String before = r != null ? r.sharedMemory : "";
            String after = store.compressHistoryToMemory(roomId);
            memoryEt.setText(after);
            memoryEt.setSelection(memoryEt.getText().length());
            Toast.makeText(activity,
                    after.equals(before) ? R.string.team_compress_nothing : R.string.team_compress_done,
                    Toast.LENGTH_SHORT).show();
        });
        body.addView(compressBtn, rowLp(8));

        // 已钉选结论
        LinearLayout pinHead = new LinearLayout(tc);
        pinHead.setOrientation(LinearLayout.HORIZONTAL);
        pinHead.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(pinHead, rowLp(14));
        TextView pinLabel = sectionLabel(tc, "");
        pinHead.addView(pinLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pinClear = makeMiniAction(tc, activity.getString(R.string.team_pinned_clear));
        pinHead.addView(pinClear);
        TextView pinList = dialogHint(tc, "");
        pinList.setBackgroundResource(R.drawable.bg_card);
        pinList.setPadding(dp(12), dp(9), dp(12), dp(9));
        body.addView(pinList, rowLp(6));
        final Runnable renderPins = () -> {
            TeamChatModels.TeamRoom r = store.getRoom(roomId);
            List<String> pins = r != null ? r.pinnedFacts : new ArrayList<String>();
            pinLabel.setText(activity.getString(R.string.team_pinned_label_fmt,
                    pins.size(), TeamChatModels.MAX_PINNED_FACTS));
            pinClear.setVisibility(pins.isEmpty() ? View.GONE : View.VISIBLE);
            if (pins.isEmpty()) {
                pinList.setText(R.string.team_pinned_empty);
            } else {
                StringBuilder sb = new StringBuilder();
                for (String p : pins) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append("· ").append(p);
                }
                pinList.setText(sb);
            }
        };
        renderPins.run();
        pinClear.setOnClickListener(v -> {
            store.clearPinnedFacts(roomId);
            renderPins.run();
        });

        // 上下文预算
        body.addView(sectionLabel(tc, activity.getString(R.string.team_context_budget_label)), rowLp(14));
        final String[] ctxModes = {
                TeamChatModels.CONTEXT_DELTA, TeamChatModels.CONTEXT_FULL, TeamChatModels.CONTEXT_TURN_ONLY};
        // 旧群还在用 compact / standard 摘要模式时三项都不预选：不点就保持原模式，点了才升级
        final int[] ctxSel = {-1};
        String curCtx = TeamChatModels.normalizeContextMode(room.contextBudgetMode);
        for (int i = 0; i < ctxModes.length; i++) if (ctxModes[i].equals(curCtx)) ctxSel[0] = i;
        body.addView(choiceGroup(tc, new String[]{
                activity.getString(R.string.team_ctx_delta),
                activity.getString(R.string.team_ctx_full),
                activity.getString(R.string.team_ctx_turn_only_v2)}, ctxSel, 3), rowLp(8));
        if (ctxSel[0] < 0) {
            body.addView(dialogHint(tc, activity.getString(R.string.team_ctx_legacy_hint_fmt,
                    activity.getString(TeamChatModels.CONTEXT_COMPACT.equals(curCtx)
                            ? R.string.team_ctx_compact : R.string.team_ctx_standard))), rowLp(6));
        }

        // 网页会话隔离
        body.addView(sectionLabel(tc, activity.getString(R.string.team_thread_mode_label)), rowLp(14));
        final String[] threadModes = {TeamChatModels.THREAD_PER_ROOM, TeamChatModels.THREAD_FRESH_EACH_TASK};
        final int[] threadSel = {room.usesFreshThreads() ? 1 : 0};
        body.addView(choiceGroup(tc, new String[]{
                activity.getString(R.string.team_thread_per_room),
                activity.getString(R.string.team_thread_fresh)}, threadSel, 2), rowLp(8));

        TextView resetBtn = softButton(tc, "");
        TextView cursorBtn = softButton(tc, "");
        final Runnable renderReset = () -> {
            TeamChatModels.TeamRoom r = store.getRoom(roomId);
            resetBtn.setText(activity.getString(R.string.team_thread_reset_fmt,
                    r != null ? r.accountThreadUrls.size() : 0));
            cursorBtn.setText(activity.getString(R.string.team_cursor_reset_fmt,
                    r != null ? r.accountLastSeenMsgId.size() : 0));
        };
        renderReset.run();
        resetBtn.setOnClickListener(v -> {
            store.clearAccountThreadUrls(roomId);
            renderReset.run();
            Toast.makeText(activity, R.string.team_thread_reset_done, Toast.LENGTH_SHORT).show();
        });
        cursorBtn.setOnClickListener(v -> {
            store.resetAccountSeenCursors(roomId);
            renderReset.run();
            Toast.makeText(activity, R.string.team_cursor_reset_done, Toast.LENGTH_SHORT).show();
        });
        LinearLayout resetRow = new LinearLayout(tc);
        resetRow.setOrientation(LinearLayout.HORIZONTAL);
        resetRow.addView(resetBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout.LayoutParams cursorLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        cursorLp.leftMargin = dp(8);
        resetRow.addView(cursorBtn, cursorLp);
        body.addView(resetRow, rowLp(8));

        TextView saveBtn = primaryButton(tc, activity.getString(R.string.config_save));
        root.addView(saveBtn, rowLp(12));

        Dialog dialog = newDialog(root);
        saveBtn.setOnClickListener(v -> {
            store.updateRoomBriefAndMemory(roomId,
                    briefEt.getText() != null ? briefEt.getText().toString() : "",
                    memoryEt.getText() != null ? memoryEt.getText().toString() : "");
            store.updateRoomContextSettings(roomId,
                    ctxSel[0] >= 0 ? ctxModes[ctxSel[0]] : null, threadModes[threadSel[0]]);
            dialog.dismiss();
            renderAll();
        });
        dialog.show();
    }

    // ───────── 角色指令 ─────────

    /** 编辑某位专员的自定义角色名与角色指令（只改草稿，随角色配置一起保存） */
    private void showMemberEditDialog(Account account, TeamChatModels.TeamMember member, Runnable onChanged) {
        Context tc = host.themedContext();
        LinearLayout root = dialogRoot(tc);
        root.addView(dialogTitle(tc, activity.getString(R.string.team_member_edit_title_fmt, account.name)));

        EditText labelEt = dialogInput(tc, activity.getString(R.string.team_member_label_hint), 1, 1, 16);
        labelEt.setText(member.roleLabel);
        root.addView(labelEt, rowLp(12));

        root.addView(sectionLabel(tc, activity.getString(R.string.team_member_instruction_label)), rowLp(14));
        EditText instEt = dialogInput(tc, TeamChatModels.defaultRoleInstruction(member.role), 3, 8, 600);
        instEt.setText(member.instruction);
        root.addView(instEt, rowLp(6));

        TextView resetBtn = softButton(tc, activity.getString(R.string.team_member_reset_default));
        resetBtn.setOnClickListener(v -> {
            labelEt.setText(TeamChatModels.defaultRoleLabel(member.role));
            instEt.setText("");
        });
        root.addView(resetBtn, rowLp(8));

        TextView saveBtn = primaryButton(tc, activity.getString(android.R.string.ok));
        root.addView(saveBtn, rowLp(12));

        Dialog dialog = newDialog(root);
        saveBtn.setOnClickListener(v -> {
            // 角色名要能被 @点名 解析，去掉空白和分隔符
            String label = labelEt.getText() != null
                    ? labelEt.getText().toString().replaceAll("[\\s:：*@,，;；]+", "") : "";
            member.roleLabel = label.isEmpty() ? TeamChatModels.defaultRoleLabel(member.role) : label;
            member.instruction = instEt.getText() != null ? instEt.getText().toString().trim() : "";
            dialog.dismiss();
            if (onChanged != null) onChanged.run();
        });
        dialog.show();
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
