package com.seekstars.muselauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebView;
import android.widget.CheckBox;
import android.widget.EditText;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 内置「AI 团队群聊（总管 + 多角色专员 + 四栏交接单）」控制器。
 * 复用 MainActivity 的隔离 WebView 与每账号独立 Mihomo 代理，支持：
 * - 总管自动拆解派工 → 专员依次在各自隔离 WebView 执行并抓取回复 → 可选评审轮 → 总管最终汇总；
 * - @点名直发、一键「转给下一人」、四栏交接单校验与「需要批准」人工暂停把关。
 */
final class TeamChatController {

    interface Host {
        List<Account> getAccounts();
        boolean isDarkTheme();
        Context themedContext();
        /** 切换到指定账号（含其独立 Profile 与 Mihomo 节点），就绪后在主线程回调对应的 WebView */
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

    private static final long POLL_INTERVAL_MS = 900L;
    private static final long STABLE_WAIT_MS = 2600L;
    private static final long STEP_TIMEOUT_MS = 75_000L;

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
    private final TextView titleView;
    private final TextView subtitleView;
    private final TextView btnSetup;
    private final TextView btnClear;
    private final LinearLayout memberStrip;
    private final View statusBanner;
    private final ProgressBar statusProgress;
    private final TextView statusText;
    private final TextView btnActionPrimary;
    private final TextView btnActionSecondary;
    private final ScrollView msgScroll;
    private final LinearLayout msgList;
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
    private Runnable activeForceAccept = null;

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
        this.titleView = root.findViewById(R.id.teamChatTitle);
        this.subtitleView = root.findViewById(R.id.teamChatSubtitle);
        this.btnSetup = root.findViewById(R.id.btnTeamSetup);
        this.btnClear = root.findViewById(R.id.btnTeamClear);
        this.memberStrip = root.findViewById(R.id.teamMemberStrip);
        this.statusBanner = root.findViewById(R.id.teamStatusBanner);
        this.statusProgress = root.findViewById(R.id.teamProgress);
        this.statusText = root.findViewById(R.id.teamStatusText);
        this.btnActionPrimary = root.findViewById(R.id.btnTeamActionPrimary);
        this.btnActionSecondary = root.findViewById(R.id.btnTeamActionSecondary);
        this.msgScroll = root.findViewById(R.id.teamMsgScroll);
        this.msgList = root.findViewById(R.id.teamMsgList);
        this.btnModeChief = root.findViewById(R.id.btnTeamModeOrchestrate);
        this.btnModeDirect = root.findViewById(R.id.btnTeamModeDirect);
        this.handoffHint = root.findViewById(R.id.teamHandoffHint);
        this.inputView = root.findViewById(R.id.etTeamInput);
        this.btnSend = root.findViewById(R.id.btnTeamSend);

        btnBack.setOnClickListener(v -> close());
        btnSetup.setOnClickListener(v -> showSetupDialog());
        btnClear.setOnClickListener(v -> confirmClear());

        btnModeChief.setOnClickListener(v -> setChiefMode(true));
        btnModeDirect.setOnClickListener(v -> setChiefMode(false));
        btnSend.setOnClickListener(v -> onSendClicked());
        applyTheme();
    }

    void applyTheme() {
        Context tc = host.themedContext();
        int bg = ContextCompat.getColor(tc, R.color.bg);
        int drawerBg = ContextCompat.getColor(tc, R.color.drawer_bg);
        int border = ContextCompat.getColor(tc, R.color.border_subtle);
        int textPrimary = ContextCompat.getColor(tc, R.color.text_primary);
        int textMuted = ContextCompat.getColor(tc, R.color.text_muted);
        int textDim = ContextCompat.getColor(tc, R.color.text_dim);
        int accentText = ContextCompat.getColor(tc, R.color.accent_text);

        if (overlay != null) overlay.setBackgroundColor(bg);
        if (topBar != null) topBar.setBackgroundColor(drawerBg);
        if (stripBar != null) stripBar.setBackgroundColor(drawerBg);
        if (divider1 != null) divider1.setBackgroundColor(border);
        if (divider2 != null) divider2.setBackgroundColor(border);
        if (bottomBar != null) bottomBar.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_bottom_bar));
        if (btnBack != null) {
            btnBack.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_icon_btn));
            btnBack.setImageTintList(android.content.res.ColorStateList.valueOf(textPrimary));
        }
        if (titleView != null) titleView.setTextColor(textPrimary);
        if (subtitleView != null) subtitleView.setTextColor(textMuted);
        if (btnSetup != null) {
            btnSetup.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_btn_primary_soft));
            btnSetup.setTextColor(accentText);
        }
        if (btnClear != null) {
            btnClear.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
            btnClear.setTextColor(textMuted);
        }
        if (statusBanner != null) statusBanner.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_card));
        if (statusText != null) statusText.setTextColor(textPrimary);
        if (btnActionSecondary != null) {
            btnActionSecondary.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_pill_btn_muted));
            btnActionSecondary.setTextColor(textPrimary);
        }
        if (handoffHint != null) handoffHint.setTextColor(textDim);
        if (inputView != null) {
            inputView.setBackground(ContextCompat.getDrawable(tc, R.drawable.bg_input));
            inputView.setTextColor(textPrimary);
            inputView.setHintTextColor(textDim);
        }
        updateModeButtons();
    }

    boolean isOpen() {
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    void open() {
        if (overlay == null) return;
        store.ensureConfigForAccounts(host.getAccounts());
        applyTheme();
        overlay.setVisibility(View.VISIBLE);
        renderAll();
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

    void renderAll() {
        List<Account> accounts = host.getAccounts();
        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);
        Map<Long, Account> accMap = accountMap();
        Account chief = accMap.get(cfg.chiefAccountId);
        List<TeamChatModels.TeamMember> specialists = cfg.activeSpecialists();

        String chiefName = chief != null ? chief.name : activity.getString(R.string.team_no_chief);
        subtitleView.setText(activity.getString(
                R.string.team_subtitle_fmt, chiefName, specialists.size()));
        handoffHint.setText(cfg.enforceHandoffContract
                ? R.string.team_handoff_badge_on : R.string.team_handoff_badge_off);

        renderMemberStrip(cfg, accMap);
        renderMessages(accMap);
    }

    private void renderMemberStrip(TeamChatModels.TeamConfig cfg, Map<Long, Account> accMap) {
        memberStrip.removeAllViews();
        Context tc = host.themedContext();
        Account chief = accMap.get(cfg.chiefAccountId);
        if (chief != null) {
            memberStrip.addView(buildMemberChip(tc, chief,
                    TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF), true));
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
        msgList.removeAllViews();
        Context tc = host.themedContext();
        List<TeamChatModels.TeamMessage> msgs = store.listMessages();

        if (msgs.isEmpty()) {
            msgList.addView(buildEmptyGuideCard(tc));
            return;
        }

        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        for (TeamChatModels.TeamMessage m : msgs) {
            msgList.addView(buildMessageView(tc, m, accMap, fmt));
        }
        msgScroll.post(() -> msgScroll.fullScroll(View.FOCUS_DOWN));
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
            Context tc, TeamChatModels.TeamMessage m, Map<Long, Account> accMap, SimpleDateFormat fmt) {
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
        body.setText(m.content);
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
        }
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
        if (running) {
            Toast.makeText(activity, R.string.team_busy_toast, Toast.LENGTH_SHORT).show();
            return;
        }
        List<Account> accounts = host.getAccounts();
        if (accounts.isEmpty()) return;
        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);
        Map<Long, Account> accMap = accountMap();

        inputView.setText("");
        store.addMessage(TeamChatModels.SENDER_USER, -1L, "我", "", "", text);
        renderAll();

        if (chiefMode) {
            startChiefWorkflow(text, cfg, accMap);
        } else {
            startDirectMentionWorkflow(text, cfg, accMap);
        }
    }

    private void startChiefWorkflow(String userGoal, TeamChatModels.TeamConfig cfg, Map<Long, Account> accMap) {
        Account chief = accMap.get(cfg.chiefAccountId);
        List<TeamChatModels.TeamMember> specialists = cfg.activeSpecialists();
        if (chief == null) {
            Toast.makeText(activity, R.string.team_no_chief, Toast.LENGTH_SHORT).show();
            return;
        }
        if (specialists.isEmpty()) {
            // 只有总管时直接单发给总管
            runSingleAccountDirect(chief, TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF),
                    TeamChatModels.SENDER_CHIEF, userGoal);
            return;
        }

        final int token = beginRun();
        String dispatchPrompt = TeamOrchestrator.buildChiefDispatchPrompt(userGoal, specialists, accMap);
        showRunningBanner(activity.getString(R.string.team_step_chief_dispatch_fmt, chief.name), chief);

        dispatchToAccount(token, chief, dispatchPrompt, (chiefReply, ok, note) -> {
            if (!isRunActive(token)) return;
            if (!ok || chiefReply.isEmpty()) {
                store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                        activity.getString(R.string.team_step_failed_fmt, chief.name, note));
                endRun();
                return;
            }
            store.addMessage(TeamChatModels.SENDER_CHIEF, chief.id, chief.name,
                    TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF), chief.siteId, chiefReply);
            renderAll();

            List<TeamOrchestrator.DispatchTask> tasks = TeamOrchestrator.parseChiefDispatches(
                    chiefReply, specialists, accMap, userGoal);
            if (tasks.isEmpty()) {
                endRun();
                return;
            }
            List<TeamChatModels.TeamMessage> handoffs = new ArrayList<>();
            runSpecialistStep(token, 0, tasks, userGoal, cfg, chief, handoffs);
        });
    }

    private void runSpecialistStep(
            int token, int index, List<TeamOrchestrator.DispatchTask> tasks,
            String userGoal, TeamChatModels.TeamConfig cfg, Account chief,
            List<TeamChatModels.TeamMessage> handoffs) {
        if (!isRunActive(token)) return;
        if (index >= tasks.size()) {
            maybeRunReviewerThenSynthesize(token, userGoal, cfg, chief, handoffs);
            return;
        }

        TeamOrchestrator.DispatchTask task = tasks.get(index);
        showRunningBanner(activity.getString(
                R.string.team_step_specialist_fmt, index + 1, tasks.size(), task.member.roleLabel, task.account.name),
                task.account);
        String prompt = TeamOrchestrator.buildSpecialistPrompt(
                task.member, userGoal, task.subtask, cfg.enforceHandoffContract);

        dispatchToAccount(token, task.account, prompt, (reply, ok, note) -> {
            if (!isRunActive(token)) return;
            if (!ok || reply.isEmpty()) {
                store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                        activity.getString(R.string.team_step_failed_fmt, task.account.name, note));
                runSpecialistStep(token, index + 1, tasks, userGoal, cfg, chief, handoffs);
                return;
            }
            TeamChatModels.TeamMessage msg = store.addMessage(
                    TeamChatModels.SENDER_SPECIALIST, task.account.id, task.account.name,
                    task.member.roleLabel, task.account.siteId, reply);
            handoffs.add(msg);
            renderAll();

            Runnable nextStep = () -> runSpecialistStep(token, index + 1, tasks, userGoal, cfg, chief, handoffs);
            if (msg.approvalNote != null && !msg.approvalNote.isEmpty()) {
                pauseForUserApproval(token, task.member.roleLabel, msg.approvalNote, nextStep);
            } else {
                nextStep.run();
            }
        });
    }

    private void maybeRunReviewerThenSynthesize(
            int token, String userGoal, TeamChatModels.TeamConfig cfg, Account chief,
            List<TeamChatModels.TeamMessage> handoffs) {
        if (!isRunActive(token)) return;
        if (handoffs.isEmpty()) {
            endRun();
            return;
        }
        TeamChatModels.TeamMember reviewer = cfg.enableReviewerRound ? cfg.findReviewer() : null;
        Account revAcc = reviewer != null ? accountMap().get(reviewer.accountId) : null;
        if (reviewer != null && revAcc != null) {
            showRunningBanner(activity.getString(R.string.team_step_review_fmt, revAcc.name), revAcc);
            String revPrompt = TeamOrchestrator.buildReviewerPrompt(userGoal, handoffs);
            dispatchToAccount(token, revAcc, revPrompt, (revReply, ok, note) -> {
                if (!isRunActive(token)) return;
                String revNote = "";
                if (ok && !revReply.isEmpty()) {
                    store.addMessage(TeamChatModels.SENDER_SPECIALIST, revAcc.id, revAcc.name,
                            reviewer.roleLabel, revAcc.siteId, revReply);
                    renderAll();
                    revNote = revReply;
                }
                runChiefSynthesis(token, userGoal, chief, handoffs, revNote);
            });
        } else {
            runChiefSynthesis(token, userGoal, chief, handoffs, "");
        }
    }

    private void runChiefSynthesis(
            int token, String userGoal, Account chief,
            List<TeamChatModels.TeamMessage> handoffs, String reviewNote) {
        if (!isRunActive(token)) return;
        showRunningBanner(activity.getString(R.string.team_step_synthesis_fmt, chief.name), chief);
        String synthPrompt = TeamOrchestrator.buildChiefSynthesisPrompt(userGoal, handoffs, reviewNote);
        dispatchToAccount(token, chief, synthPrompt, (finalReply, ok, note) -> {
            if (!isRunActive(token)) return;
            if (ok && !finalReply.isEmpty()) {
                store.addMessage(TeamChatModels.SENDER_CHIEF, chief.id, chief.name,
                        TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF), chief.siteId, finalReply);
            } else {
                store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                        activity.getString(R.string.team_step_failed_fmt, chief.name, note));
            }
            endRun();
        });
    }

    private void startDirectMentionWorkflow(
            String text, TeamChatModels.TeamConfig cfg, Map<Long, Account> accMap) {
        List<TeamChatModels.TeamMember> allMembers = new ArrayList<>();
        if (accMap.containsKey(cfg.chiefAccountId)) {
            allMembers.add(new TeamChatModels.TeamMember(
                    cfg.chiefAccountId, TeamChatModels.ROLE_CHIEF,
                    TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF), "", true));
        }
        allMembers.addAll(cfg.activeSpecialists());

        List<TeamChatModels.TeamMember> targets = TeamOrchestrator.parseUserMentions(text, allMembers, accMap);
        if (targets.isEmpty()) {
            // 未 @ 任何人时默认发给总管（或第一个账号）
            if (!allMembers.isEmpty()) targets.add(allMembers.get(0));
        }
        if (targets.isEmpty()) return;

        final int token = beginRun();
        runDirectStep(token, 0, targets, text, accMap);
    }

    private void runDirectStep(
            int token, int idx, List<TeamChatModels.TeamMember> targets,
            String text, Map<Long, Account> accMap) {
        if (!isRunActive(token) || idx >= targets.size()) {
            endRun();
            return;
        }
        TeamChatModels.TeamMember m = targets.get(idx);
        Account acc = accMap.get(m.accountId);
        if (acc == null) {
            runDirectStep(token, idx + 1, targets, text, accMap);
            return;
        }
        showRunningBanner(activity.getString(
                R.string.team_step_specialist_fmt, idx + 1, targets.size(), m.roleLabel, acc.name), acc);
        dispatchToAccount(token, acc, text, (reply, ok, note) -> {
            if (!isRunActive(token)) return;
            if (ok && !reply.isEmpty()) {
                String senderType = TeamChatModels.ROLE_CHIEF.equals(m.role)
                        ? TeamChatModels.SENDER_CHIEF : TeamChatModels.SENDER_SPECIALIST;
                store.addMessage(senderType, acc.id, acc.name, m.roleLabel, acc.siteId, reply);
                renderAll();
            } else {
                store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                        activity.getString(R.string.team_step_failed_fmt, acc.name, note));
                renderAll();
            }
            runDirectStep(token, idx + 1, targets, text, accMap);
        });
    }

    private void runSingleAccountDirect(Account acc, String roleLabel, String senderType, String prompt) {
        final int token = beginRun();
        showRunningBanner(activity.getString(R.string.team_step_chief_dispatch_fmt, acc.name), acc);
        dispatchToAccount(token, acc, prompt, (reply, ok, note) -> {
            if (!isRunActive(token)) return;
            if (ok && !reply.isEmpty()) {
                store.addMessage(senderType, acc.id, acc.name, roleLabel, acc.siteId, reply);
            } else {
                store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                        activity.getString(R.string.team_step_failed_fmt, acc.name, note));
            }
            endRun();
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
        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);
        for (Account a : accounts) {
            if (a.id == sourceMsg.accountId) continue;
            String role = a.id == cfg.chiefAccountId
                    ? TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF)
                    : (cfg.findMember(a.id) != null ? cfg.findMember(a.id).roleLabel : "专员");
            targets.add(a);
            labels.add(role + " · " + a.name);
        }
        if (targets.isEmpty()) return;

        new AlertDialog.Builder(host.themedContext())
                .setTitle(R.string.team_relay_title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    Account target = targets.get(which);
                    TeamChatModels.TeamMember m = cfg.findMember(target.id);
                    String roleLabel = target.id == cfg.chiefAccountId
                            ? TeamChatModels.defaultRoleLabel(TeamChatModels.ROLE_CHIEF)
                            : (m != null ? m.roleLabel : "专员");
                    String senderType = target.id == cfg.chiefAccountId
                            ? TeamChatModels.SENDER_CHIEF : TeamChatModels.SENDER_SPECIALIST;
                    String relayPrompt = "以下是团队成员【" + sourceMsg.roleLabel + " · " + sourceMsg.senderName
                            + "】的上一轮输出，请你基于你的角色继续完善、评审或执行下一步：\n\n" + sourceMsg.content;
                    store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                            activity.getString(R.string.team_relay_notice_fmt, sourceMsg.senderName, target.name));
                    renderAll();
                    runSingleAccountDirect(target, roleLabel, senderType, relayPrompt);
                })
                .show();
    }

    /** 向指定账号的真实隔离 WebView 注入消息并轮询抓取稳定回复 */
    private void dispatchToAccount(int token, Account account, String prompt, ReplyCallback cb) {
        activeAccountId = account.id;
        renderMemberStrip(store.getConfig(), accountMap());

        host.prepareAccountWebView(account, wv -> {
            if (!isRunActive(token)) return;
            if (wv == null) {
                cb.onReply("", false, "WebView 未就绪");
                return;
            }
            // 先拍基线快照（记录发消息前已有多少条回复）
            wv.evaluateJavascript(WebChatBridge.buildSnapshotScript(account.siteId), baseRaw -> {
                if (!isRunActive(token)) return;
                JSONObject base = WebChatBridge.parseJsJson(baseRaw);
                final int baseCount = base != null ? base.optInt("count", 0) : 0;
                final String baseText = base != null ? base.optString("lastText", "") : "";

                // 注入并发送消息
                wv.evaluateJavascript(WebChatBridge.buildSendScript(account.siteId, prompt), sendRaw -> {
                    if (!isRunActive(token)) return;
                    JSONObject sendObj = WebChatBridge.parseJsJson(sendRaw);
                    if (sendObj == null || !sendObj.optBoolean("ok", false)) {
                        String reason = sendObj != null ? sendObj.optString("reason", "unknown") : "js_error";
                        cb.onReply("", false, "未找到网页输入框（请确认该账号已登录：" + reason + "）");
                        return;
                    }
                    pollForStableReply(token, wv, account.siteId, baseCount, baseText, cb);
                });
            });
        });
    }

    private void pollForStableReply(
            int token, WebView wv, String siteId, int baseCount, String baseText, ReplyCallback cb) {
        final long startMs = System.currentTimeMillis();
        final String[] lastSeen = {""};
        final long[] lastChangeMs = {startMs};
        final boolean[] sawNew = {false};
        final boolean[] finished = {false};

        activeForceAccept = () -> {
            if (finished[0] || !isRunActive(token)) return;
            finished[0] = true;
            activeForceAccept = null;
            cb.onReply(lastSeen[0], !lastSeen[0].isEmpty(), lastSeen[0].isEmpty() ? "手动跳过" : "");
        };

        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (finished[0] || !isRunActive(token)) return;
                long now = System.currentTimeMillis();
                if (now - startMs > STEP_TIMEOUT_MS) {
                    finished[0] = true;
                    activeForceAccept = null;
                    if (!lastSeen[0].isEmpty()) {
                        cb.onReply(lastSeen[0], true, "");
                    } else {
                        cb.onReply("", false, "等待回复超时，请长按成员查看原页");
                    }
                    return;
                }
                wv.evaluateJavascript(WebChatBridge.buildSnapshotScript(siteId), raw -> {
                    if (finished[0] || !isRunActive(token)) return;
                    JSONObject snap = WebChatBridge.parseJsJson(raw);
                    if (snap != null) {
                        int count = snap.optInt("count", 0);
                        String text = snap.optString("lastText", "").trim();
                        boolean streaming = snap.optBoolean("streaming", false);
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
                            activeForceAccept = null;
                            cb.onReply(lastSeen[0], true, "");
                            return;
                        }
                    }
                    main.postDelayed(this, POLL_INTERVAL_MS);
                });
            }
        };
        main.postDelayed(tick, 1400L);
    }

    private int beginRun() {
        running = true;
        pendingApprovalContinue = null;
        activeForceAccept = null;
        btnSend.setAlpha(0.5f);
        return ++runToken;
    }

    private boolean isRunActive(int token) {
        return running && token == runToken && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void endRun() {
        running = false;
        activeAccountId = -1L;
        pendingApprovalContinue = null;
        activeForceAccept = null;
        btnSend.setAlpha(1f);
        statusBanner.setVisibility(View.GONE);
        renderAll();
    }

    private void showRunningBanner(String text, Account currentAcc) {
        statusBanner.setVisibility(View.VISIBLE);
        statusProgress.setVisibility(View.VISIBLE);
        statusText.setText(text);
        btnActionPrimary.setVisibility(View.VISIBLE);
        btnActionPrimary.setText(R.string.team_peek_page);
        btnActionPrimary.setOnClickListener(v -> {
            if (currentAcc != null) {
                close();
                host.peekAccountWebView(currentAcc);
            }
        });
        btnActionSecondary.setText(R.string.team_stop_btn);
        btnActionSecondary.setOnClickListener(v -> {
            runToken++;
            store.addMessage(TeamChatModels.SENDER_SYSTEM, -1L, "", "", "",
                    activity.getString(R.string.team_stopped_notice));
            endRun();
        });
    }

    private void pauseForUserApproval(int token, String roleLabel, String approvalNote, Runnable onApprove) {
        pendingApprovalContinue = onApprove;
        statusBanner.setVisibility(View.VISIBLE);
        statusProgress.setVisibility(View.GONE);
        statusText.setText(activity.getString(R.string.team_approval_banner_fmt, roleLabel, approvalNote));
        btnActionPrimary.setVisibility(View.VISIBLE);
        btnActionPrimary.setText(R.string.team_approve_continue);
        btnActionPrimary.setOnClickListener(v -> {
            if (!isRunActive(token)) return;
            Runnable next = pendingApprovalContinue;
            pendingApprovalContinue = null;
            if (next != null) next.run();
        });
        btnActionSecondary.setText(R.string.team_stop_btn);
        btnActionSecondary.setOnClickListener(v -> {
            runToken++;
            endRun();
        });
    }

    private void confirmClear() {
        new AlertDialog.Builder(host.themedContext())
                .setTitle(R.string.team_clear_btn)
                .setMessage(R.string.team_clear_confirm)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    store.clearMessages();
                    renderAll();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 团队角色配置弹窗（选 1 个总管 + 勾选 1–6 个专员与角色 + 四栏交接/评审开关） */
    void showSetupDialog() {
        List<Account> accounts = host.getAccounts();
        if (accounts.isEmpty()) return;
        Context tc = host.themedContext();
        TeamChatModels.TeamConfig cfg = store.ensureConfigForAccounts(accounts);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(tc);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundResource(R.drawable.bg_update_dialog);
        root.setPadding(dp(18), dp(18), dp(18), dp(16));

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
        ScrollView sv = new ScrollView(tc);
        LinearLayout listWrap = new LinearLayout(tc);
        listWrap.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listWrap);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240));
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
        root.addView(cbHandoff);

        CheckBox cbReview = new CheckBox(tc);
        cbReview.setText(R.string.team_opt_reviewer);
        cbReview.setTextColor(ContextCompat.getColor(tc, R.color.text_primary));
        cbReview.setTextSize(12.5f);
        cbReview.setChecked(cfg.enableReviewerRound);
        root.addView(cbReview);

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
            store.saveConfig(next);
            dialog.dismiss();
            renderAll();
            host.onTeamConfigUpdated();
        });
        root.addView(saveBtn, sblp);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
