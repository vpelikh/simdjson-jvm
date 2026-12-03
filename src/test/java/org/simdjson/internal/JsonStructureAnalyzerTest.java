package org.simdjson.internal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.FracturedJsonOptions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JsonStructureAnalyzer}: complexity, inline length, uniformity
 * / table-column detection and layout classification.
 */
class JsonStructureAnalyzerTest {

    private DomParser parser;

    @BeforeEach
    void setUp() {
        parser = new DomParser();
    }

    @AfterEach
    void tearDown() {
        parser.close();
    }

    private JsonStructureAnalyzer analyzer() {
        return new JsonStructureAnalyzer();
    }

    private DomElement parse(String json) {
        return parser.parse(json);
    }

    private static LayoutMode layout(ElementMetrics m, FracturedJsonOptions opts) {
        return JsonStructureAnalyzer.decideLayout(m, 0, opts, false);
    }

    @Test
    void scalarIsSingleLine() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        ElementMetrics m = analyzer().analyze(parse("42"), opts);
        assertEquals(0, m.complexity);
        assertEquals(2, m.estimatedInlineLen);
        assertEquals(0, m.childCount);
        assertTrue(m.canInline);
        assertEquals(LayoutMode.SINGLE_LINE, layout(m, opts));
    }

    @Test
    void stringScalarCountsQuotesAndEscapes() {
        ElementMetrics m = analyzer().analyze(parse("\"a\\\"b\""), new FracturedJsonOptions());
        assertEquals(0, m.complexity);
        // "a\"b" -> quotes(2) + a(1) + quote(2 escape) + b(1) = 6
        assertEquals(6, m.estimatedInlineLen);
    }

    @Test
    void unicodeStringCountsUtf8Bytes() {
        // "ü" is two UTF-8 bytes: quotes(2) + 2 = 4.
        ElementMetrics m = analyzer().analyze(parse("\"ü\""), new FracturedJsonOptions());
        assertEquals(4, m.estimatedInlineLen);
    }

    @Test
    void flatArrayInline() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        ElementMetrics m = analyzer().analyze(parse("[1,2,3]"), opts);
        assertEquals(1, m.complexity);
        assertTrue(m.canInline);
        assertEquals(LayoutMode.SINGLE_LINE, layout(m, opts));
    }

    @Test
    void bracketPaddingAffectsInlineLength() {
        FracturedJsonOptions padded = new FracturedJsonOptions();
        padded.setSimpleBracketPadding(true);
        // "[ 1, 2 ]" adds two pad characters over "[1, 2]".
        ElementMetrics m = analyzer().analyze(parse("[1,2]"), padded);
        assertEquals(8, m.estimatedInlineLen);
    }

    @Test
    void tableFormatDisabledRemovesUniformArray() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setEnableTableFormat(false);
        opts.setEnableCompactMultiline(false);
        ElementMetrics m = analyzer().analyze(
                parse("[{\"a\":1},{\"a\":2},{\"a\":3}]"), opts);
        assertFalse(m.isUniformArray);
    }

    @Test
    void uniformArrayBuildsTableColumns() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        ElementMetrics m = analyzer().analyze(
                parse("[{\"id\":1,\"name\":\"a\"},{\"id\":2,\"name\":\"b\"},{\"id\":3,\"name\":\"c\"}]"), opts);
        assertTrue(m.isUniformArray);
        assertEquals(2, m.tableColumns.size());
        assertEquals("id", m.tableColumns.get(0).key());
        assertEquals("name", m.tableColumns.get(1).key());
        assertEquals(3, m.childCount);
        // Metrics are uniform; a smaller line budget is what selects the table.
        opts.setMaxTotalLineLength(60);
        assertEquals(LayoutMode.TABLE, layout(m, opts));
    }

    @Test
    void tableColumnsUnionAcrossRaggedRows() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        ElementMetrics m = analyzer().analyze(
                parse("[{\"a\":1,\"b\":2},{\"a\":3,\"c\":4}]"), opts);
        assertTrue(m.isUniformArray);
        assertEquals(3, m.tableColumns.size());
        assertEquals("a", m.tableColumns.get(0).key());
        assertEquals("b", m.tableColumns.get(1).key());
        assertEquals("c", m.tableColumns.get(2).key());
    }

    @Test
    void compactMultilineChosenForWideScalarArray() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 20; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(i);
        }
        sb.append(']');
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(40);
        ElementMetrics m = analyzer().analyze(parse(sb.toString()), opts);
        assertEquals(LayoutMode.COMPACT_MULTILINE, layout(m, opts));
    }

    @Test
    void deepObjectExpanded() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxInlineComplexity(1); // force expansion
        ElementMetrics m = analyzer().analyze(
                parse("{\"l1\":{\"l2\":{\"l3\":{\"v\":42}}}}"), opts);
        assertFalse(m.canInline);
        assertTrue(m.complexity >= 4);
        assertEquals(LayoutMode.EXPANDED, layout(m, opts));
    }

    @Test
    void alwaysExpandDepthForcesExpansion() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setAlwaysExpandDepth(0);
        ElementMetrics m = analyzer().analyze(parse("{\"a\":1,\"b\":2}"), opts);
        assertTrue(m.canInline); // metrics unchanged
        assertEquals(LayoutMode.EXPANDED, layout(m, opts)); // but layout is forced
    }

    @Test
    void alwaysExpandDepthStillAllowsTableAtRoot() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setAlwaysExpandDepth(0);
        ElementMetrics m = analyzer().analyze(
                parse("[{\"id\":1,\"name\":\"Alice\"},{\"id\":2,\"name\":\"Bob\"},{\"id\":3,\"name\":\"Carol\"}]"), opts);
        assertEquals(LayoutMode.TABLE, layout(m, opts));
    }

    @Test
    void childrenEmbeddedHierarchically() {
        ElementMetrics m = analyzer().analyze(parse("[1,[2,3],{\"a\":4}]"),
                new FracturedJsonOptions());
        assertEquals(3, m.childCount);
        assertEquals(0, m.children.get(0).complexity);
        assertEquals(1, m.children.get(1).complexity); // nested array
        assertEquals(1, m.children.get(2).complexity); // object
    }

    @Test
    void doubleEstimateMatchesEmittedToCharsForm() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        String[] literals = {"0.1", "1.111", "1.0", "0.5", "1e20", "-2.778204633331023e19"};
        for (String literal : literals) {
            double value = parse(literal).getDouble();
            ElementMetrics m = analyzer().analyze(parse(literal), opts);
            // The estimate must equal the emitted shortest-round-trip width, not the
            // former snprintf("%.17g") spelling.
            assertEquals(ToChars.toChars(value).length(), m.estimatedInlineLen, literal);
        }
        // Integral values and extremes: the width comes from canonicalLength, which must keep
        // agreeing with what the writer emits, not just for the pretty cases.
        // Every literal must reach the analyzer as a double: "100" without a fraction or exponent
        // is an int64 as far as JSON is concerned and is sized by the integer path instead.
        String[] wide = {"100.0", "0.0", "-0.0", "1e15", "9007199254740993.0", "5e-324",
                "1.7976931348623157e308", "-4.9e-324", "1e-320", "2.2250738585072014e-308",
                "123456789012345.6", "1e23", "0.0001", "1e-5", "-0.5", "9999999.9375",
                "1.0E-323", "4.9e-324", "2.5e-10"};
        for (String literal : wide) {
            double value = parse(literal).getDouble();
            ElementMetrics m = analyzer().analyze(parse(literal), opts);
            assertEquals(String.valueOf(value).length(), m.estimatedInlineLen, literal);
        }

        // The motivating cases from upstream #2933: %.17g spells 0.1 as 19 characters.
        assertEquals(3, analyzer().analyze(parse("0.1"), opts).estimatedInlineLen); // "0.1"
        assertEquals(3, analyzer().analyze(parse("1.0"), opts).estimatedInlineLen); // "1.0"
        assertEquals(5, analyzer().analyze(parse("1.111"), opts).estimatedInlineLen); // "1.111"
    }
}