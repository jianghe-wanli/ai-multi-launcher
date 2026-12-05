package com.seekstars.muselauncher;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.LineBackgroundSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 群聊气泡用的轻量 Markdown 渲染：标题、粗体、斜体、行内代码、围栏代码块、
 * 无序/有序列表、引用。解析（{@link #parseBlocks}、{@link #parseInline}）是纯 Java，
 * 只有 {@link #render} 依赖 Android 的 Span。
 */
final class SimpleMarkdownRenderer {

    enum BlockType { PARAGRAPH, HEADING, CODE, BULLET, ORDERED, QUOTE, RULE }

    static final class Block {
        final BlockType type;
        /** 标题级别（1–6）或列表缩进层级（0 起） */
        final int level;
        /** 列表项前缀（"•"、"3."、"☐"），代码块为语言名，其余为空 */
        final String marker;
        final String text;

        Block(BlockType type, int level, String marker, String text) {
            this.type = type;
            this.level = level;
            this.marker = marker != null ? marker : "";
            this.text = text != null ? text : "";
        }
    }

    static final class Inline {
        final String text;
        final boolean bold;
        final boolean italic;
        final boolean code;

        Inline(String text, boolean bold, boolean italic, boolean code) {
            this.text = text;
            this.bold = bold;
            this.italic = italic;
            this.code = code;
        }
    }

    /** 渲染用的颜色与尺寸（像素） */
    static final class Style {
        int codeBackground;
        int codeText;
        int quoteBar;
        int quoteText;
        int ruleText;
        float density = 1f;
        float textSizePx = 14f;
    }

    static final int MAX_LIST_LEVEL = 3;
    private static final String ESCAPABLE = "\\`*_#>-+.![](){}~|";
    private static final String RULE_LINE = "────────";

    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.*)$");
    private static final Pattern HEADING_TAIL = Pattern.compile("[ \\t]+#+[ \\t]*$");
    private static final Pattern QUOTE = Pattern.compile("^ {0,3}> ?(.*)$");
    private static final Pattern BULLET = Pattern.compile("^([ \\t]*)[-*+][ \\t]+(.*)$");
    private static final Pattern ORDERED = Pattern.compile("^([ \\t]*)(\\d{1,9})[.)][ \\t]+(.*)$");
    private static final Pattern RULE = Pattern.compile("^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$");
    private static final Pattern TASK = Pattern.compile("^\\[([ xX])\\][ \\t]+(.*)$");

    private SimpleMarkdownRenderer() {
    }

    // ───────── 纯解析 ─────────

    static List<Block> parseBlocks(String source) {
        List<Block> out = new ArrayList<>();
        if (source == null || source.isEmpty()) return out;
        String[] lines = source.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder para = new StringBuilder();
        StringBuilder quote = null;
        boolean blankBefore = true;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();

            if (trimmed.startsWith("```")) {
                flushParagraph(out, para);
                quote = flushQuote(out, quote);
                String lang = trimmed.substring(3).trim();
                StringBuilder code = new StringBuilder();
                int j = i + 1;
                boolean first = true;
                while (j < lines.length && !lines[j].trim().startsWith("```")) {
                    if (!first) code.append('\n');
                    code.append(lines[j]);
                    first = false;
                    j++;
                }
                out.add(new Block(BlockType.CODE, 0, lang, code.toString()));
                i = j;
                blankBefore = false;
                continue;
            }

            if (trimmed.isEmpty()) {
                flushParagraph(out, para);
                quote = flushQuote(out, quote);
                blankBefore = true;
                continue;
            }

            Matcher m = QUOTE.matcher(line);
            if (m.matches()) {
                flushParagraph(out, para);
                if (quote == null) quote = new StringBuilder();
                else quote.append('\n');
                quote.append(m.group(1));
                blankBefore = false;
                continue;
            }
            quote = flushQuote(out, quote);

            m = HEADING.matcher(line);
            if (m.matches()) {
                flushParagraph(out, para);
                String text = HEADING_TAIL.matcher(m.group(2)).replaceFirst("").trim();
                out.add(new Block(BlockType.HEADING, m.group(1).length(), "", text));
                blankBefore = false;
                continue;
            }

            if (RULE.matcher(line).matches()) {
                flushParagraph(out, para);
                out.add(new Block(BlockType.RULE, 0, "", ""));
                blankBefore = false;
                continue;
            }

            m = BULLET.matcher(line);
            if (m.matches()) {
                flushParagraph(out, para);
                String marker = "•";
                String text = m.group(2);
                Matcher task = TASK.matcher(text);
                if (task.matches()) {
                    marker = " ".equals(task.group(1)) ? "☐" : "☑";
                    text = task.group(2);
                }
                out.add(new Block(BlockType.BULLET, listLevel(m.group(1)), marker, text));
                blankBefore = false;
                continue;
            }

            m = ORDERED.matcher(line);
            if (m.matches()) {
                flushParagraph(out, para);
                out.add(new Block(BlockType.ORDERED, listLevel(m.group(1)), m.group(2) + ".", m.group(3)));
                blankBefore = false;
                continue;
            }

            // 紧跟列表项的缩进行算作该项的续行
            if (!blankBefore && para.length() == 0 && !out.isEmpty() && indentWidth(line) >= 2) {
                Block last = out.get(out.size() - 1);
                if (last.type == BlockType.BULLET || last.type == BlockType.ORDERED) {
                    out.set(out.size() - 1,
                            new Block(last.type, last.level, last.marker, last.text + "\n" + trimmed));
                    continue;
                }
            }

            if (para.length() > 0) para.append('\n');
            para.append(trimmed);
            blankBefore = false;
        }
        flushParagraph(out, para);
        flushQuote(out, quote);
        return out;
    }

    private static void flushParagraph(List<Block> out, StringBuilder para) {
        if (para.length() == 0) return;
        out.add(new Block(BlockType.PARAGRAPH, 0, "", para.toString()));
        para.setLength(0);
    }

    private static StringBuilder flushQuote(List<Block> out, StringBuilder quote) {
        if (quote != null) out.add(new Block(BlockType.QUOTE, 0, "", quote.toString()));
        return null;
    }

    private static int indentWidth(String line) {
        int w = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') w++;
            else if (c == '\t') w += 4;
            else break;
        }
        return w;
    }

    private static int listLevel(String indent) {
        return Math.min(MAX_LIST_LEVEL, indentWidth(indent) / 2);
    }

    /** 把一段文字拆成带粗体/斜体/行内代码标记的片段；配不上对的标记按原样保留 */
    static List<Inline> parseInline(String text) {
        List<Inline> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        parseInlineInto(text, false, false, out);
        return mergeAdjacent(out);
    }

    private static void parseInlineInto(String s, boolean bold, boolean italic, List<Inline> out) {
        StringBuilder plain = new StringBuilder();
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n && ESCAPABLE.indexOf(s.charAt(i + 1)) >= 0) {
                plain.append(s.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '`') {
                int run = 1;
                while (i + run < n && s.charAt(i + run) == '`') run++;
                String fence = s.substring(i, i + run);
                int close = s.indexOf(fence, i + run);
                while (close >= 0 && close + run < n && s.charAt(close + run) == '`') {
                    // 更长的一串反引号不是这一段的结束符
                    int end = close + run;
                    while (end < n && s.charAt(end) == '`') end++;
                    close = s.indexOf(fence, end);
                }
                if (close > i + run) {
                    flushPlain(plain, bold, italic, out);
                    String code = s.substring(i + run, close);
                    if (code.length() > 2 && code.startsWith(" ") && code.endsWith(" ")) {
                        code = code.substring(1, code.length() - 1);
                    }
                    out.add(new Inline(code, bold, italic, true));
                    i = close + run;
                    continue;
                }
                plain.append(fence);
                i += run;
                continue;
            }
            if (c == '*') {
                boolean dbl = i + 1 < n && s.charAt(i + 1) == '*';
                int width = dbl ? 2 : 1;
                int close = findEmphasisClose(s, i + width, dbl);
                if (close > 0) {
                    flushPlain(plain, bold, italic, out);
                    parseInlineInto(s.substring(i + width, close), bold || dbl, italic || !dbl, out);
                    i = close + width;
                    continue;
                }
                plain.append(dbl ? "**" : "*");
                i += width;
                continue;
            }
            plain.append(c);
            i++;
        }
        flushPlain(plain, bold, italic, out);
    }

    /** 找强调的闭合位置，找不到返回 -1。开头不能紧跟空白，结尾前不能是空白，不跨行内代码 */
    private static int findEmphasisClose(String s, int from, boolean dbl) {
        int n = s.length();
        if (from >= n || Character.isWhitespace(s.charAt(from))) return -1;
        int i = from;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '`') {
                int close = s.indexOf('`', i + 1);
                i = close < 0 ? i + 1 : close + 1;
                continue;
            }
            if (c != '*') {
                i++;
                continue;
            }
            int run = 1;
            while (i + run < n && s.charAt(i + run) == '*') run++;
            boolean spaceBefore = Character.isWhitespace(s.charAt(i - 1));
            if (i > from && !spaceBefore) {
                // "***" 结尾时把最后的星号留给本层：**a *b*** → 粗体里套斜体
                if (dbl && run >= 2) return i + run - 2;
                if (!dbl && run == 1) return i;
                if (!dbl && run == 3) return i + 2;
            }
            i += run;
        }
        return -1;
    }

    private static void flushPlain(StringBuilder plain, boolean bold, boolean italic, List<Inline> out) {
        if (plain.length() == 0) return;
        out.add(new Inline(plain.toString(), bold, italic, false));
        plain.setLength(0);
    }

    private static List<Inline> mergeAdjacent(List<Inline> in) {
        List<Inline> out = new ArrayList<>();
        for (Inline cur : in) {
            if (cur.text.isEmpty()) continue;
            if (!out.isEmpty()) {
                Inline prev = out.get(out.size() - 1);
                if (!prev.code && !cur.code && prev.bold == cur.bold && prev.italic == cur.italic) {
                    out.set(out.size() - 1, new Inline(prev.text + cur.text, cur.bold, cur.italic, false));
                    continue;
                }
            }
            out.add(cur);
        }
        return out;
    }

    /** 去掉 Markdown 标记后的纯文本（列表保留前缀），不依赖 Android */
    static String toPlainText(String source) {
        StringBuilder sb = new StringBuilder();
        List<Block> blocks = parseBlocks(source);
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            if (i > 0) sb.append(isTight(blocks.get(i - 1), b) ? "\n" : "\n\n");
            if (b.type == BlockType.CODE) {
                sb.append(b.text);
            } else if (b.type == BlockType.RULE) {
                sb.append(RULE_LINE);
            } else {
                if (b.type == BlockType.BULLET || b.type == BlockType.ORDERED) {
                    for (int k = 0; k < b.level; k++) sb.append("  ");
                    sb.append(b.marker).append(' ');
                }
                for (Inline in : parseInline(b.text)) sb.append(in.text);
            }
        }
        return sb.toString();
    }

    static boolean isTight(Block prev, Block next) {
        return isList(prev) && isList(next);
    }

    private static boolean isList(Block b) {
        return b.type == BlockType.BULLET || b.type == BlockType.ORDERED;
    }

    static float headingScale(int level) {
        if (level <= 1) return 1.3f;
        if (level == 2) return 1.18f;
        return 1.08f;
    }

    /**
     * 导出用 Markdown 文档：标题、说明行、任务看板清单、对话。
     * boardLines 每项是一行看板条目；messages 每项是 {发言人行, 正文}。
     */
    static String buildExportDocument(
            String title, String metaLine, String boardHeading, List<String> boardLines,
            String chatHeading, List<String[]> messages) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(oneLine(title)).append("\n");
        if (metaLine != null && !metaLine.trim().isEmpty()) {
            sb.append("\n_").append(oneLine(metaLine)).append("_\n");
        }
        List<String> board = boardLines != null ? boardLines : Collections.<String>emptyList();
        if (!board.isEmpty()) {
            sb.append("\n## ").append(oneLine(boardHeading)).append("\n\n");
            for (String line : board) sb.append(oneLine(line)).append("\n");
        }
        List<String[]> msgs = messages != null ? messages : Collections.<String[]>emptyList();
        if (!msgs.isEmpty()) {
            sb.append("\n## ").append(oneLine(chatHeading)).append("\n");
            for (String[] m : msgs) {
                if (m == null || m.length < 2) continue;
                String body = m[1] != null ? m[1].trim() : "";
                sb.append("\n### ").append(oneLine(m[0])).append("\n\n");
                sb.append(body.isEmpty() ? "…" : body).append("\n");
            }
        }
        return sb.toString();
    }

    /** 看板条目的任务清单行：- [x] 标题 — 状态 · @负责人 */
    static String boardExportLine(boolean done, String title, String statusLabel, String ownerLabel) {
        StringBuilder sb = new StringBuilder(done ? "- [x] " : "- [ ] ");
        sb.append(oneLine(title));
        boolean hasStatus = statusLabel != null && !statusLabel.isEmpty();
        boolean hasOwner = ownerLabel != null && !ownerLabel.isEmpty();
        if (hasStatus || hasOwner) sb.append(" — ");
        if (hasStatus) sb.append(statusLabel);
        if (hasStatus && hasOwner) sb.append(" · ");
        if (hasOwner) sb.append('@').append(ownerLabel);
        return sb.toString();
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    /** 8s / 1m 05s / 1h 02m */
    static String formatElapsed(long elapsedMs) {
        long sec = Math.max(0L, elapsedMs) / 1000L;
        if (sec < 60) return sec + "s";
        long min = sec / 60;
        if (min < 60) return min + "m " + two(sec % 60) + "s";
        return (min / 60) + "h " + two(min % 60) + "m";
    }

    private static String two(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    // ───────── Android 渲染 ─────────

    static CharSequence render(String source, Style style) {
        List<Block> blocks = parseBlocks(source);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (blocks.isEmpty()) return source != null ? source : "";
        float d = style.density;
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(style.textSizePx);
        int levelIndent = Math.round(14 * d);

        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            if (i > 0) {
                sb.append('\n');
                if (!isTight(blocks.get(i - 1), b)) {
                    // 段间留半行空隙
                    int gap = sb.length();
                    sb.append('\n');
                    sb.setSpan(new RelativeSizeSpan(0.45f), gap, gap + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            int start = sb.length();
            switch (b.type) {
                case HEADING:
                    appendInline(sb, b.text, style);
                    span(sb, new StyleSpan(Typeface.BOLD), start);
                    span(sb, new RelativeSizeSpan(headingScale(b.level)), start);
                    break;
                case CODE:
                    sb.append(b.text.isEmpty() ? " " : b.text);
                    span(sb, new TypefaceSpan("monospace"), start);
                    span(sb, new RelativeSizeSpan(0.9f), start);
                    span(sb, new ForegroundColorSpan(style.codeText), start);
                    span(sb, new LeadingMarginSpan.Standard(Math.round(9 * d)), start);
                    span(sb, new BlockBackgroundSpan(style.codeBackground, 6 * d, 3 * d), start);
                    break;
                case BULLET:
                case ORDERED: {
                    String marker = b.marker + " ";
                    sb.append(marker);
                    appendInline(sb, b.text, style);
                    int first = levelIndent * b.level + Math.round(2 * d);
                    int rest = first + (int) Math.ceil(paint.measureText(marker));
                    span(sb, new LeadingMarginSpan.Standard(first, rest), start);
                    break;
                }
                case QUOTE:
                    appendInline(sb, b.text, style);
                    span(sb, new ForegroundColorSpan(style.quoteText), start);
                    span(sb, new QuoteBarSpan(style.quoteBar, Math.round(3 * d), Math.round(9 * d)), start);
                    break;
                case RULE:
                    sb.append(RULE_LINE);
                    span(sb, new ForegroundColorSpan(style.ruleText), start);
                    break;
                default:
                    appendInline(sb, b.text, style);
                    break;
            }
        }
        return sb;
    }

    private static void span(SpannableStringBuilder sb, Object what, int start) {
        if (sb.length() > start) sb.setSpan(what, start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static void appendInline(SpannableStringBuilder sb, String text, Style style) {
        for (Inline in : parseInline(text)) {
            int start = sb.length();
            if (in.code) {
                // 两侧细空格让底色像一颗小药丸
                sb.append('\u2009').append(in.text).append('\u2009');
                span(sb, new TypefaceSpan("monospace"), start);
                span(sb, new RelativeSizeSpan(0.92f), start);
                span(sb, new BackgroundColorSpan(style.codeBackground), start);
                span(sb, new ForegroundColorSpan(style.codeText), start);
            } else {
                sb.append(in.text);
            }
            if (in.bold && in.italic) span(sb, new StyleSpan(Typeface.BOLD_ITALIC), start);
            else if (in.bold) span(sb, new StyleSpan(Typeface.BOLD), start);
            else if (in.italic) span(sb, new StyleSpan(Typeface.ITALIC), start);
        }
    }

    /** 引用左侧的强调竖条 */
    private static final class QuoteBarSpan implements LeadingMarginSpan {
        private final int color;
        private final int stripe;
        private final int gap;

        QuoteBarSpan(int color, int stripe, int gap) {
            this.color = color;
            this.stripe = stripe;
            this.gap = gap;
        }

        @Override
        public int getLeadingMargin(boolean first) {
            return stripe + gap;
        }

        @Override
        public void drawLeadingMargin(Canvas c, Paint p, int x, int dir, int top, int baseline, int bottom,
                                      CharSequence text, int start, int end, boolean first, Layout layout) {
            Paint.Style oldStyle = p.getStyle();
            int oldColor = p.getColor();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawRect(Math.min(x, x + dir * stripe), top, Math.max(x, x + dir * stripe), bottom, p);
            p.setStyle(oldStyle);
            p.setColor(oldColor);
        }
    }

    /** 代码块整行底色：首尾行带圆角和一点上下留白 */
    private static final class BlockBackgroundSpan implements LineBackgroundSpan {
        private final int color;
        private final float radius;
        private final float pad;

        BlockBackgroundSpan(int color, float radius, float pad) {
            this.color = color;
            this.radius = radius;
            this.pad = pad;
        }

        @Override
        public void drawBackground(Canvas c, Paint p, int left, int right, int top, int baseline, int bottom,
                                   CharSequence text, int start, int end, int lineNumber) {
            int spanStart = 0;
            int spanEnd = text.length();
            if (text instanceof Spanned) {
                spanStart = ((Spanned) text).getSpanStart(this);
                spanEnd = ((Spanned) text).getSpanEnd(this);
            }
            boolean firstLine = start <= spanStart;
            boolean lastLine = end >= spanEnd;
            Paint.Style oldStyle = p.getStyle();
            int oldColor = p.getColor();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            float t = firstLine ? top - pad : top;
            float b = lastLine ? bottom + pad : bottom;
            if (firstLine || lastLine) {
                c.drawRoundRect(left, t, right, b, radius, radius, p);
                // 只保留外侧圆角
                if (!firstLine) c.drawRect(left, t, right, t + radius, p);
                if (!lastLine) c.drawRect(left, b - radius, right, b, p);
            } else {
                c.drawRect(left, t, right, b, p);
            }
            p.setStyle(oldStyle);
            p.setColor(oldColor);
        }
    }
}
