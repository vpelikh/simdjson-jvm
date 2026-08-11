package org.simdjson.builder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.FracturedJson;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.dom.NumberListAlignment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for {@link FracturedJsonBuilder} and {@link FracturedJson}:
 * inline, expanded, compact-multiline and table layouts over parsed DOM. Expected
 * strings mirror the upstream C++ {@code tests/fractured_json_tests.cpp}.
 */
class FracturedJsonBuilderTest {

    private DomParser parser;

    @BeforeEach
    void setUp() {
        parser = new DomParser();
    }

    @AfterEach
    void tearDown() {
        parser.close();
    }

    private DomElement parse(String json) {
        return parser.parse(json);
    }

    @Test
    void inlineSimpleObject() {
        assertEquals("{\"a\": 1, \"b\": 2}",
                FracturedJson.fracturedJson(parse("{\"a\": 1, \"b\": 2}")));
    }

    @Test
    void inlineSimpleArray() {
        assertEquals("[1, 2, 3, 4, 5]",
                FracturedJson.fracturedJson(parse("[1, 2, 3, 4, 5]")));
    }

    @Test
    void emptyContainers() {
        assertEquals("[]", FracturedJson.fracturedJson(parse("[]")));
        assertEquals("{}", FracturedJson.fracturedJson(parse("{}")));
    }

    @Test
    void expandedNestedObject() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxInlineComplexity(1); // force expansion
        String out = FracturedJson.fracturedJson(
                parse("{\"level1\":{\"level2\":{\"level3\":{\"value\":42}}}}"), opts);
        assertTrue(out.startsWith("{\n    \"level1\": {\n"), out);
        parse(out); // re-parse validity
    }

    @Test
    void compactMultilineArray() {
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
        String out = FracturedJson.fracturedJson(parse(sb.toString()), opts);
        assertTrue(out.contains("\n"), out);
        parse(out); // must be valid
    }

    @Test
    void tableFormatForUniformObjects() {
        String json = "[{\"id\":1,\"name\":\"Alice\",\"score\":95},"
                + "{\"id\":2,\"name\":\"Bob\",\"score\":87},"
                + "{\"id\":3,\"name\":\"Carol\",\"score\":92},"
                + "{\"id\":4,\"name\":\"Dave\",\"score\":78}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(50);
        String out = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    {\"id\": 1, \"name\": \"Alice\", \"score\": 95},\n"
                        + "    {\"id\": 2, \"name\": \"Bob\",   \"score\": 87},\n"
                        + "    {\"id\": 3, \"name\": \"Carol\", \"score\": 92},\n"
                        + "    {\"id\": 4, \"name\": \"Dave\",  \"score\": 78}\n"
                        + "]",
                out);
        parse(out); // re-parse validity
    }

    @Test
    void optionsFlagsAreRespected() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        assertEquals(120, opts.getMaxTotalLineLength());
        assertEquals(2, opts.getMaxInlineComplexity());
        assertTrue(opts.isEnableCompactMultiline());
        assertEquals(3, opts.getMinCompactArrayRowItems());

        opts.setMaxTotalLineLength(42);
        opts.setMaxInlineComplexity(1);
        opts.setEnableCompactMultiline(false);
        opts.setMinCompactArrayRowItems(5);
        opts.setColonPadding(false);
        opts.setCommaPadding(false);
        opts.setNestedBracketPadding(false);

        assertEquals(42, opts.getMaxTotalLineLength());
        assertEquals(1, opts.getMaxInlineComplexity());
        assertEquals(5, opts.getMinCompactArrayRowItems());
        assertTrue(!opts.isEnableCompactMultiline());
        assertTrue(!opts.isColonPadding());
        assertTrue(!opts.isCommaPadding());
        assertTrue(!opts.isNestedBracketPadding());
    }

    @Test
    void disablingTableFallsBackToExpanded() {
        String json = "[{\"id\":1,\"name\":\"a\"},{\"id\":2,\"name\":\"b\"},{\"id\":3,\"name\":\"c\"}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setEnableTableFormat(false);
        opts.setEnableCompactMultiline(false);
        opts.setMaxTotalLineLength(20);
        String out = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    {\n"
                        + "        \"id\": 1,\n"
                        + "        \"name\": \"a\"\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"id\": 2,\n"
                        + "        \"name\": \"b\"\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"id\": 3,\n"
                        + "        \"name\": \"c\"\n"
                        + "    }\n"
                        + "]",
                out);
    }

    @Test
    void numberAlignmentControl() {
        String json = "[1,22,333]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(10);
        opts.setNumberAlignment(NumberListAlignment.RIGHT);
        assertEquals(
                "[\n"
                        + "      1,\n"
                        + "     22,\n"
                        + "    333\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void alwaysExpandDepthForcesRootExpansion() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setAlwaysExpandDepth(0);
        assertEquals("{\n    \"a\": 1,\n    \"b\": 2\n}",
                FracturedJson.fracturedJson(parse("{\"a\":1,\"b\":2}"), opts));
    }

    @Test
    void unicodeStringsCountEncodedBytes() {
        // The C++ analyzer measures UTF-8 bytes; inline feasibility must agree.
        String json = "[\"ü30ü語19C\"]";
        assertEquals("[\"ü30ü語19C\"]", FracturedJson.fracturedJson(parse(json)));
    }
}