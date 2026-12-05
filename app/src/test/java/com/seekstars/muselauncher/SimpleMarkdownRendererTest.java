package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.seekstars.muselauncher.SimpleMarkdownRenderer.Block;
import com.seekstars.muselauncher.SimpleMarkdownRenderer.BlockType;
import com.seekstars.muselauncher.SimpleMarkdownRenderer.Inline;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class SimpleMarkdownRendererTest {

    private static String describe(List<Inline> parts) {
        StringBuilder sb = new StringBuilder();
        for (Inline in : parts) {
            sb.append('[');
            if (in.bold) sb.append('B');
            if (in.italic) sb.append('I');
            if (in.code) sb.append('C');
            sb.append(':').append(in.text).append(']');
        }
        return sb.toString();
    }

    private static String inline(String text) {
        return describe(SimpleMarkdownRenderer.parseInline(text));
    }

    @Test
    public void emptyInputGivesNoBlocks() {
        assertTrue(SimpleMarkdownRenderer.parseBlocks(null).isEmpty());
        assertTrue(SimpleMarkdownRenderer.parseBlocks("").isEmpty());
        assertTrue(SimpleMarkdownRenderer.parseBlocks("\n \n").isEmpty());
        assertTrue(SimpleMarkdownRenderer.parseInline(null).isEmpty());
    }

    @Test
    public void headingsKeepLevelAndDropTrailingHashes() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("# One\n## Two ##\n### Three\n#NoSpace");
        assertEquals(4, blocks.size());
        assertEquals(BlockType.HEADING, blocks.get(0).type);
        assertEquals(1, blocks.get(0).level);
        assertEquals("One", blocks.get(0).text);
        assertEquals(2, blocks.get(1).level);
        assertEquals("Two", blocks.get(1).text);
        assertEquals(3, blocks.get(2).level);
        assertEquals(BlockType.PARAGRAPH, blocks.get(3).type);
        assertEquals("#NoSpace", blocks.get(3).text);
    }

    @Test
    public void headingScaleShrinksWithLevel() {
        assertTrue(SimpleMarkdownRenderer.headingScale(1) > SimpleMarkdownRenderer.headingScale(2));
        assertTrue(SimpleMarkdownRenderer.headingScale(2) > SimpleMarkdownRenderer.headingScale(3));
        assertTrue(SimpleMarkdownRenderer.headingScale(6) > 1f);
    }

    @Test
    public void paragraphLinesJoinAndBlankLineSplits() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("a\nb\n\n\nc\r\nd");
        assertEquals(2, blocks.size());
        assertEquals("a\nb", blocks.get(0).text);
        assertEquals("c\nd", blocks.get(1).text);
    }

    @Test
    public void fencedCodeKeepsContentVerbatim() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks(
                "before\n```java\nint a = 1;\n\n  # not heading\n- not list\n```\nafter");
        assertEquals(3, blocks.size());
        assertEquals(BlockType.CODE, blocks.get(1).type);
        assertEquals("java", blocks.get(1).marker);
        assertEquals("int a = 1;\n\n  # not heading\n- not list", blocks.get(1).text);
        assertEquals("after", blocks.get(2).text);
    }

    @Test
    public void unterminatedFenceRunsToEnd() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("```\nx\ny");
        assertEquals(1, blocks.size());
        assertEquals(BlockType.CODE, blocks.get(0).type);
        assertEquals("x\ny", blocks.get(0).text);
    }

    @Test
    public void bulletAndOrderedLists() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks(
                "- one\n* two\n  - nested\n            - deep\n1. first\n12) twelfth");
        assertEquals(6, blocks.size());
        assertEquals(BlockType.BULLET, blocks.get(0).type);
        assertEquals("•", blocks.get(0).marker);
        assertEquals("one", blocks.get(0).text);
        assertEquals(BlockType.BULLET, blocks.get(1).type);
        assertEquals(0, blocks.get(1).level);
        assertEquals(1, blocks.get(2).level);
        assertEquals(SimpleMarkdownRenderer.MAX_LIST_LEVEL, blocks.get(3).level);
        assertEquals(BlockType.ORDERED, blocks.get(4).type);
        assertEquals("1.", blocks.get(4).marker);
        assertEquals("first", blocks.get(4).text);
        assertEquals("12.", blocks.get(5).marker);
    }

    @Test
    public void listContinuationAndTaskItems() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("- [ ] todo\n  more\n- [x] done\n\n  para");
        assertEquals(3, blocks.size());
        assertEquals("☐", blocks.get(0).marker);
        assertEquals("todo\nmore", blocks.get(0).text);
        assertEquals("☑", blocks.get(1).marker);
        assertEquals(BlockType.PARAGRAPH, blocks.get(2).type);
    }

    @Test
    public void boldLineAndRuleAreNotBullets() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("**bold** start\n\n---\n\n* * *\n\n-x");
        assertEquals(4, blocks.size());
        assertEquals(BlockType.PARAGRAPH, blocks.get(0).type);
        assertEquals(BlockType.RULE, blocks.get(1).type);
        assertEquals(BlockType.RULE, blocks.get(2).type);
        assertEquals(BlockType.PARAGRAPH, blocks.get(3).type);
    }

    @Test
    public void quoteLinesMerge() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("> a\n>b\ntext\n> c");
        assertEquals(3, blocks.size());
        assertEquals(BlockType.QUOTE, blocks.get(0).type);
        assertEquals("a\nb", blocks.get(0).text);
        assertEquals(BlockType.PARAGRAPH, blocks.get(1).type);
        assertEquals("c", blocks.get(2).text);
    }

    @Test
    public void inlineBoldItalicCode() {
        assertEquals("[:a ][B:b][: ][I:c][: ][C:d][: e]", inline("a **b** *c* `d` e"));
    }

    @Test
    public void inlineNesting() {
        assertEquals("[B:a ][BI:b][B: c]", inline("**a *b* c**"));
        assertEquals("[BI:x]", inline("***x***"));
        assertEquals("[B:a ][BI:b]", inline("**a *b***"));
        assertEquals("[I:a ][BI:b][I: c]", inline("*a **b** c*"));
        assertEquals("[B:see ][BC:x*y]", inline("**see `x*y`**"));
    }

    @Test
    public void unmatchedMarkersStayLiteral() {
        assertEquals("[:2 * 3 * 4]", inline("2 * 3 * 4"));
        assertEquals("[:**open]", inline("**open"));
        assertEquals("[:a `b]", inline("a `b"));
        assertEquals("[:*]", inline("*"));
        assertEquals("[:****]", inline("****"));
        assertEquals("[:* a*]", inline("* a*"));
    }

    @Test
    public void codeSpanIsVerbatimAndSupportsDoubleBackticks() {
        assertEquals("[C:**x**]", inline("`**x**`"));
        assertEquals("[C:a`b]", inline("`` a`b ``"));
    }

    @Test
    public void backslashEscapes() {
        assertEquals("[:*not italic*]", inline("\\*not italic\\*"));
        assertEquals("[:a\\b]", inline("a\\b"));
    }

    @Test
    public void cjkTextIsHandled() {
        assertEquals("[:结论：][B:可行][:，见 ][C:方案A]", inline("结论：**可行**，见 `方案A`"));
    }

    @Test
    public void plainTextStripsMarkers() {
        String md = "# Title\n\nSome **bold** and `code`.\n\n- a\n- b\n1. c\n\n```\nx = 1\n```";
        assertEquals("Title\n\nSome bold and code.\n\n• a\n• b\n1. c\n\nx = 1",
                SimpleMarkdownRenderer.toPlainText(md));
    }

    @Test
    public void tightOnlyBetweenListItems() {
        List<Block> blocks = SimpleMarkdownRenderer.parseBlocks("p\n- a\n1. b");
        assertFalse(SimpleMarkdownRenderer.isTight(blocks.get(0), blocks.get(1)));
        assertTrue(SimpleMarkdownRenderer.isTight(blocks.get(1), blocks.get(2)));
    }

    @Test
    public void formatElapsed() {
        assertEquals("0s", SimpleMarkdownRenderer.formatElapsed(-5));
        assertEquals("8s", SimpleMarkdownRenderer.formatElapsed(8_999));
        assertEquals("1m 05s", SimpleMarkdownRenderer.formatElapsed(65_000));
        assertEquals("1h 02m", SimpleMarkdownRenderer.formatElapsed(3_725_000));
    }

    @Test
    public void exportDocument() {
        List<String> board = Arrays.asList(
                SimpleMarkdownRenderer.boardExportLine(true, "Draft\nplan", "Done", "Writer"),
                SimpleMarkdownRenderer.boardExportLine(false, "Review", "", ""));
        List<String[]> msgs = new ArrayList<>();
        msgs.add(new String[] {"Me · 10:00", "Goal"});
        msgs.add(new String[] {"Chief · GPT · 10:01", "  **Plan**\n- a  "});
        msgs.add(new String[] {"Empty", ""});
        String doc = SimpleMarkdownRenderer.buildExportDocument(
                "Room", "Exported now", "Task board", board, "Conversation", msgs);
        assertEquals("# Room\n\n_Exported now_\n\n## Task board\n\n"
                + "- [x] Draft plan — Done · @Writer\n- [ ] Review\n\n"
                + "## Conversation\n\n### Me · 10:00\n\nGoal\n\n"
                + "### Chief · GPT · 10:01\n\n**Plan**\n- a\n\n### Empty\n\n…\n", doc);
    }

    @Test
    public void exportDocumentSkipsEmptySections() {
        assertEquals("# Room\n", SimpleMarkdownRenderer.buildExportDocument(
                "Room", "", "Task board", null, "Conversation", null));
    }
}
