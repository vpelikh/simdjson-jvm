package org.simdjson.dom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the public FracturedJson entry points in {@code org.simdjson.dom},
 * covering all four layout strategies and the option flags. Expected strings
 * mirror the upstream C++ {@code tests/fractured_json_tests.cpp}.
 */
class FracturedJsonTest {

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
    void inlineArray() {
        assertEquals("[1, 2, 3, 4, 5]", FracturedJson.fracturedJson(parse("[1,2,3,4,5]")));
    }

    @Test
    void inlineObjectNoPaddingForScalars() {
        // simple_bracket_padding defaults to false now.
        assertEquals("{\"a\": 1, \"b\": 2}", FracturedJson.fracturedJson(parse("{\"a\":1,\"b\":2}")));
    }

    @Test
    void nestedBracketPaddingDefault() {
        assertEquals("{ \"a\": [1, 2] }", FracturedJson.fracturedJson(parse("{\"a\":[1,2]}")));
    }

    @Test
    void nestedBracketPaddingDisabled() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setNestedBracketPadding(false);
        assertEquals("{\"a\": [1, 2]}", FracturedJson.fracturedJson(parse("{\"a\":[1,2]}"), opts));
    }

    @Test
    void simpleBracketPaddingOnlyAffectsScalarContainers() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setSimpleBracketPadding(true);
        opts.setNestedBracketPadding(false);
        // Nested container ignores simple_bracket_padding, but still pads its own
        // scalar-only array via simple_bracket_padding.
        assertEquals("{\"a\": [ 1, 2 ]}", FracturedJson.fracturedJson(parse("{\"a\":[1,2]}"), opts));
        // Scalar-only container uses it.
        assertEquals("{ \"a\": 1 }", FracturedJson.fracturedJson(parse("{\"a\":1}"), opts));
    }

    @Test
    void expandedIsDefaultWhenTooLong() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(8);
        opts.setIndentSpaces(2);
        assertEquals("{\n  \"a\": 1,\n  \"b\": 2\n}",
                FracturedJson.fracturedJson(parse("{\"a\":1,\"b\":2}"), opts));
    }

    @Test
    void compactMultilineLayout() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 40; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(i);
        }
        sb.append(']');
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(40);
        String out = FracturedJson.fracturedJson(parse(sb.toString()), opts);
        assertTrue(out.startsWith("[\n    0 , 1 , 2 , 3 , 4 , 5 , 6 , 7 , 8 ,\n"), out);
    }

    @Test
    void tableLayoutSimple() {
        String json = "[{\"id\":1,\"name\":\"Alice\"},{\"id\":2,\"name\":\"Bob\"},"
                + "{\"id\":3,\"name\":\"Carol\"},{\"id\":4,\"name\":\"Dave\"}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(40);
        assertEquals(
                "[\n"
                        + "    {\"id\": 1, \"name\": \"Alice\"},\n"
                        + "    {\"id\": 2, \"name\": \"Bob\"  },\n"
                        + "    {\"id\": 3, \"name\": \"Carol\"},\n"
                        + "    {\"id\": 4, \"name\": \"Dave\" }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableUnionColumnsWithBlankPadding() {
        String json = "{\"test\":[{\"test\":1,\"test3\":2,\"test2\":2},{\"test\":1,\"test2\":3,\"test4\":5}]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(70);
        assertEquals(
                "{\n"
                        + "    \"test\": [\n"
                        + "        {\"test\": 1, \"test3\": 2, \"test2\": 2            },\n"
                        + "        {\"test\": 1,             \"test2\": 3, \"test4\": 5}\n"
                        + "    ]\n"
                        + "}",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableNestedCellPadding() {
        String json = "[{\"a\":{\"x\":1}},{\"a\":{\"x\":22}}]";
        assertEquals(
                "[\n"
                        + "    { \"a\": {\"x\": 1 } },\n"
                        + "    { \"a\": {\"x\": 22} }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json)));
    }

    @Test
    void tableRowBracketPaddingFlags() {
        String json = "[{\"a\":{\"x\":1}},{\"a\":{\"x\":22}}]";
        FracturedJsonOptions simple = new FracturedJsonOptions();
        simple.setSimpleBracketPadding(true);
        simple.setNestedBracketPadding(false);
        assertEquals(
                "[\n"
                        + "    {\"a\": { \"x\": 1  }},\n"
                        + "    {\"a\": { \"x\": 22 }}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), simple));

        FracturedJsonOptions nested = new FracturedJsonOptions();
        nested.setSimpleBracketPadding(false);
        nested.setNestedBracketPadding(true);
        assertEquals(
                "[\n"
                        + "    { \"a\": {\"x\": 1 } },\n"
                        + "    { \"a\": {\"x\": 22} }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), nested));
    }

    @Test
    void tableRowBracketPaddingConsistentAcrossRaggedRows() {
        String json = "[{\"a\":{\"x\":1},\"b\":1},{\"b\":2}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setSimpleBracketPadding(false);
        opts.setNestedBracketPadding(true);
        assertEquals(
                "[\n"
                        + "    { \"a\": {\"x\": 1}, \"b\": 1 },\n"
                        + "    {                \"b\": 2 }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatArrayRows() {
        String json = "{\"test\":[[1,10],[1,10],[1,10],[10,1],[\"test\",1]]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(45);
        assertEquals(
                "{\n"
                        + "    \"test\": [\n"
                        + "        [1,      10],\n"
                        + "        [1,      10],\n"
                        + "        [1,      10],\n"
                        + "        [10,     1 ],\n"
                        + "        [\"test\", 1 ]\n"
                        + "    ]\n"
                        + "}",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatArrayRowsPacked() {
        String json = "{\"test\":[[1,10],[1,10],[1,10],[10,1],[\"test\",1]]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(73);
        assertEquals(
                "{\n"
                        + "    \"test\": [ [1, 10], [1, 10], [1, 10], [10, 1], [\"test\", 1] ]\n"
                        + "}",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatArrayRowsRagged() {
        String json = "[[1,2,33],[1,2]]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(17);
        assertEquals(
                "[\n"
                        + "    [1, 2, 33],\n"
                        + "    [1, 2    ]\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatRespectsMaxTotalLineLength() {
        String json = "[{\"a\":1,\"b\":2,\"c\":3},{\"a\":4,\"b\":5,\"c\":6},{\"a\":7,\"b\":8,\"c\":9}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(15);
        assertEquals(
                "[\n"
                        + "    {\n"
                        + "        \"a\": 1,\n"
                        + "        \"b\": 2,\n"
                        + "        \"c\": 3\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"a\": 4,\n"
                        + "        \"b\": 5,\n"
                        + "        \"c\": 6\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"a\": 7,\n"
                        + "        \"b\": 8,\n"
                        + "        \"c\": 9\n"
                        + "    }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatPrunesRecursiveColumnsToFitWidth() {
        String json = "{\"test\":[{\"test1\":{\"test1\":1},\"test2\":{\"test1\":1}},"
                + "{\"test1\":{\"test2\":1},\"test2\":{\"test2\":1}}]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(70);
        opts.setMaxTableRowComplexity(10);
        assertEquals(
                "{\n"
                        + "    \"test\": [\n"
                        + "        { \"test1\": {\"test1\": 1}, \"test2\": {\"test1\": 1} },\n"
                        + "        { \"test1\": {\"test2\": 1}, \"test2\": {\"test2\": 1} }\n"
                        + "    ]\n"
                        + "}",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatPrunesDeepestColumnOnly() {
        String json = "[{\"a\":{\"b\":{\"c\":1}},\"b\":{\"c\":1}},{\"a\":{\"b\":{\"d\":1}},\"b\":{\"d\":1}}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(66);
        opts.setMaxTableRowComplexity(10);
        assertEquals(
                "[\n"
                        + "    { \"a\": { \"b\": {\"c\": 1        } }, \"b\": {\"c\": 1        } },\n"
                        + "    { \"a\": { \"b\": {        \"d\": 1} }, \"b\": {        \"d\": 1} }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void tableFormatRespectsMaxTableRowComplexity() {
        String json = "[{\"a\":{\"b\":{\"x\":1}}},{\"a\":{\"b\":{\"x\":2}}},{\"a\":{\"b\":{\"x\":3}}}]";

        FracturedJsonOptions deep = new FracturedJsonOptions();
        deep.setMaxTableRowComplexity(2);
        assertEquals(
                "[\n"
                        + "    {\n"
                        + "        \"a\": { \"b\": {\"x\": 1} }\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"a\": { \"b\": {\"x\": 2} }\n"
                        + "    },\n"
                        + "    {\n"
                        + "        \"a\": { \"b\": {\"x\": 3} }\n"
                        + "    }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), deep));

        FracturedJsonOptions table = new FracturedJsonOptions();
        table.setMaxTableRowComplexity(3);
        assertEquals(
                "[\n"
                        + "    { \"a\": { \"b\": {\"x\": 1} } },\n"
                        + "    { \"a\": { \"b\": {\"x\": 2} } },\n"
                        + "    { \"a\": { \"b\": {\"x\": 3} } }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), table));
    }

    @Test
    void compactMultilineAlignedPacking() {
        String json = "[{\"id\":1,\"name\":\"Alice\"},{\"id\":2,\"name\":\"Bob\"},"
                + "{\"id\":3,\"name\":\"Carol\"},{\"id\":4,\"name\":\"Dave\"},{\"id\":5,\"name\":\"Eve\"}]";

        FracturedJsonOptions table = new FracturedJsonOptions();
        table.setMaxTotalLineLength(40);
        assertEquals(
                "[\n"
                        + "    {\"id\": 1, \"name\": \"Alice\"},\n"
                        + "    {\"id\": 2, \"name\": \"Bob\"  },\n"
                        + "    {\"id\": 3, \"name\": \"Carol\"},\n"
                        + "    {\"id\": 4, \"name\": \"Dave\" },\n"
                        + "    {\"id\": 5, \"name\": \"Eve\"  }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), table));

        FracturedJsonOptions aligned = new FracturedJsonOptions();
        aligned.setMaxTotalLineLength(110);
        assertEquals(
                "[\n"
                        + "    {\"id\": 1, \"name\": \"Alice\"}, {\"id\": 2, \"name\": \"Bob\"  }, {\"id\": 3, \"name\": \"Carol\"},\n"
                        + "    {\"id\": 4, \"name\": \"Dave\" }, {\"id\": 5, \"name\": \"Eve\"  }\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), aligned));
    }

    @Test
    void compactMultilineScalarListAlignment() {
        FracturedJsonOptions numbers = new FracturedJsonOptions();
        numbers.setMaxTotalLineLength(40);
        numbers.setSimpleBracketPadding(false);
        assertEquals(
                "[\n"
                        + "    1    , 10   , 4    , 10   , 10   ,\n"
                        + "    10   , 10   , 10   , 10   , 1.111,\n"
                        + "    null \n"
                        + "]",
                FracturedJson.fracturedJson(parse("[1, 10, 4, 10, 10, 10, 10, 10, 10, 1.111, null]"), numbers));

        FracturedJsonOptions strings = new FracturedJsonOptions();
        strings.setMaxTotalLineLength(15);
        assertEquals(
                "[\n"
                        + "    \"a\" ,\n"
                        + "    \"bb\",\n"
                        + "    null\n"
                        + "]",
                FracturedJson.fracturedJson(parse("[\"a\", \"bb\", null]"), strings));

        FracturedJsonOptions mixed = new FracturedJsonOptions();
        mixed.setMaxTotalLineLength(15);
        assertEquals(
                "[\n"
                        + "    \"a\",\n"
                        + "    1,\n"
                        + "    \"bb\",\n"
                        + "    22\n"
                        + "]",
                FracturedJson.fracturedJson(parse("[\"a\", 1, \"bb\", 22]"), mixed));
    }

    @Test
    void tableCommaPlacement() {
        String json = "[{\"a\":1,\"b\":\"x\",\"c\":5},{\"a\":22,\"b\":\"yy\",\"c\":5}]";

        FracturedJsonOptions exceptNumbers = new FracturedJsonOptions();
        exceptNumbers.setMaxTotalLineLength(40);
        exceptNumbers.setCommaPlacement(TableCommaPlacement.BEFORE_PADDING_EXCEPT_NUMBERS);
        assertEquals(
                "[\n"
                        + "    {\"a\": 1 , \"b\": \"x\",  \"c\": 5},\n"
                        + "    {\"a\": 22, \"b\": \"yy\", \"c\": 5}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), exceptNumbers));

        FracturedJsonOptions beforePadding = new FracturedJsonOptions();
        beforePadding.setMaxTotalLineLength(40);
        beforePadding.setCommaPlacement(TableCommaPlacement.BEFORE_PADDING);
        assertEquals(
                "[\n"
                        + "    {\"a\": 1,  \"b\": \"x\",  \"c\": 5},\n"
                        + "    {\"a\": 22, \"b\": \"yy\", \"c\": 5}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), beforePadding));

        FracturedJsonOptions afterPadding = new FracturedJsonOptions();
        afterPadding.setMaxTotalLineLength(40);
        afterPadding.setCommaPlacement(TableCommaPlacement.AFTER_PADDING);
        assertEquals(
                "[\n"
                        + "    {\"a\": 1 , \"b\": \"x\" , \"c\": 5},\n"
                        + "    {\"a\": 22, \"b\": \"yy\", \"c\": 5}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), afterPadding));
    }

    @Test
    void numberAlignment() {
        String json = "[{\"a\":1,\"b\":\"x\"},{\"a\":22,\"b\":\"yy\"}]";

        FracturedJsonOptions left = new FracturedJsonOptions();
        left.setMaxTotalLineLength(30);
        left.setNumberAlignment(NumberListAlignment.LEFT);
        assertEquals(
                "[\n"
                        + "    {\"a\": 1 , \"b\": \"x\" },\n"
                        + "    {\"a\": 22, \"b\": \"yy\"}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), left));

        FracturedJsonOptions right = new FracturedJsonOptions();
        right.setMaxTotalLineLength(30);
        right.setNumberAlignment(NumberListAlignment.RIGHT);
        assertEquals(
                "[\n"
                        + "    {\"a\":  1, \"b\": \"x\" },\n"
                        + "    {\"a\": 22, \"b\": \"yy\"}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), right));

        FracturedJsonOptions scalarRight = new FracturedJsonOptions();
        scalarRight.setMaxTotalLineLength(10);
        scalarRight.setNumberAlignment(NumberListAlignment.RIGHT);
        assertEquals(
                "[\n"
                        + "      1,\n"
                        + "     22,\n"
                        + "    333\n"
                        + "]",
                FracturedJson.fracturedJson(parse("[1,22,333]"), scalarRight));
    }

    @Test
    void alwaysExpandDepth() {
        FracturedJsonOptions root = new FracturedJsonOptions();
        root.setAlwaysExpandDepth(0);
        assertEquals("{\n    \"a\": 1,\n    \"b\": 2\n}",
                FracturedJson.fracturedJson(parse("{\"a\":1,\"b\":2}"), root));

        // A uniform array at the root is still table-formatted.
        FracturedJsonOptions tableAtRoot = new FracturedJsonOptions();
        tableAtRoot.setAlwaysExpandDepth(0);
        assertEquals(
                "[\n"
                        + "    {\"id\": 1, \"name\": \"Alice\"},\n"
                        + "    {\"id\": 2, \"name\": \"Bob\"  },\n"
                        + "    {\"id\": 3, \"name\": \"Carol\"}\n"
                        + "]",
                FracturedJson.fracturedJson(
                        parse("[{\"id\":1,\"name\":\"Alice\"},{\"id\":2,\"name\":\"Bob\"},{\"id\":3,\"name\":\"Carol\"}]"),
                        tableAtRoot));

        // Depth 1 forces the root's direct children to expand too.
        FracturedJsonOptions children = new FracturedJsonOptions();
        children.setAlwaysExpandDepth(1);
        assertEquals(
                "{\n"
                        + "    \"a\": {\n"
                        + "        \"x\": 1,\n"
                        + "        \"y\": 2\n"
                        + "    }\n"
                        + "}",
                FracturedJson.fracturedJson(parse("{\"a\":{\"x\":1,\"y\":2}}"), children));
    }

    @Test
    void bracketPaddingCountedInArrayLength() {
        FracturedJsonOptions padded = new FracturedJsonOptions();
        padded.setMaxTotalLineLength(15);
        padded.setSimpleBracketPadding(true);
        assertEquals("[\n    \"0123456789\"\n]",
                FracturedJson.fracturedJson(parse("[\"0123456789\"]"), padded));

        FracturedJsonOptions tight = new FracturedJsonOptions();
        tight.setMaxTotalLineLength(14);
        tight.setSimpleBracketPadding(false);
        assertEquals("[\"0123456789\"]",
                FracturedJson.fracturedJson(parse("[\"0123456789\"]"), tight));

        FracturedJsonOptions roomy = new FracturedJsonOptions();
        roomy.setMaxTotalLineLength(16);
        roomy.setSimpleBracketPadding(true);
        assertEquals("[ \"0123456789\" ]",
                FracturedJson.fracturedJson(parse("[\"0123456789\"]"), roomy));
    }

    @Test
    void trailingCommaCountedInLength() {
        String json = "[{\"x\":\"0123456789\"},{\"y\":\"0123456789\"}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(23);
        opts.setEnableCompactMultiline(false);
        assertEquals(
                "[\n"
                        + "    {\n"
                        + "        \"x\": \"0123456789\"\n"
                        + "    },\n"
                        + "    {\"y\": \"0123456789\"}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void compactMultilineBreaksAfterExpandedItem() {
        String big = "0".repeat(40);
        String json = "[{\"a\":true,\"b\":\"" + big + "\"},{\"a\":true,\"b\":\"x\"}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(44);
        assertEquals(
                "[\n"
                        + "    {\n"
                        + "        \"a\": true,\n"
                        + "        \"b\": \"" + big + "\"\n"
                        + "    },\n"
                        + "    {\"a\": true, \"b\": \"x\"}\n"
                        + "]",
                FracturedJson.fracturedJson(parse(json), opts));
    }

    @Test
    void nestedObjectRespectsMaxTotalLineLength() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(30);
        assertEquals(
                "{\n"
                        + "    \"a\": {\n"
                        + "        \"b\": {\n"
                        + "            \"c\": {\n"
                        + "                \"d\": \"hello world\"\n"
                        + "            }\n"
                        + "        }\n"
                        + "    }\n"
                        + "}",
                FracturedJson.fracturedJson(parse("{\"a\":{\"b\":{\"c\":{\"d\":\"hello world\"}}}}"), opts));
    }

    @Test
    void emptyContainers() {
        assertEquals("[]", FracturedJson.fracturedJson(parse("[]")));
        assertEquals("{}", FracturedJson.fracturedJson(parse("{}")));
    }

    @Test
    void optionsDefaultsAndFlags() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        assertEquals(120, opts.getMaxTotalLineLength());
        assertEquals(2, opts.getMaxInlineComplexity());
        assertEquals(2, opts.getMaxCompactArrayComplexity());
        assertEquals(-1, opts.getAlwaysExpandDepth());
        assertEquals(3, opts.getMinCompactArrayRowItems());
        assertTrue(opts.isEnableTableFormat());
        assertEquals(2, opts.getMaxTableRowComplexity());
        assertTrue(opts.isNestedBracketPadding());
        assertEquals(false, opts.isSimpleBracketPadding());
        assertEquals(NumberListAlignment.LEFT, opts.getNumberAlignment());
        assertEquals(TableCommaPlacement.BEFORE_PADDING_EXCEPT_NUMBERS, opts.getCommaPlacement());

        opts.setNestedBracketPadding(false);
        opts.setSimpleBracketPadding(true);
        opts.setAlwaysExpandDepth(2);
        opts.setColonPadding(false);
        opts.setCommaPadding(false);
        assertEquals(false, opts.isNestedBracketPadding());
        assertTrue(opts.isSimpleBracketPadding());
        assertEquals(2, opts.getAlwaysExpandDepth());
        assertTrue(!opts.isColonPadding());
        assertTrue(!opts.isCommaPadding());
        assertNotNull(opts.toString());
    }

    @Test
    void fracturedJsonStringParsesAndReformats() {
        String out = FracturedJson.fracturedJsonString("{\"a\":1}");
        assertEquals("{\"a\": 1}", out);
    }

    @Test
    void fracturedJsonStringReturnsInputOnParseFailure() {
        String bad = "not json";
        assertEquals(bad, FracturedJson.fracturedJsonString(bad));
    }

    @Test
    void defaultOptionsEntryPoint() {
        String out = FracturedJson.fracturedJson(parse("[1,2,3]"));
        assertEquals("[1, 2, 3]", out);
    }
}