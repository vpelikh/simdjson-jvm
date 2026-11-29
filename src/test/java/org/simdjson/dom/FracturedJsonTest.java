package org.simdjson.dom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
                        + "    null\n"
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

    // Formatting must not change the content: re-parsing the output and
    // minifying it must give the same JSON as minifying the input. Table rows
    // order their keys by first occurrence across rows, so only use this with
    // inputs whose rows already have their keys in a consistent order.
    private void assertSameContent(String input, String formatted) {
        assertEquals(DomSerialization.serialize(parse(input)),
                DomSerialization.serialize(parse(formatted)),
                "Formatted output changed content:\n" + formatted);
    }

    // An empty key is a valid key. Table rows used to drop it, together with the
    // colon, which produced invalid JSON such as [ [ {1} ] ].
    // Mirrors C++ table_format_empty_key_test.
    @Test
    void tableFormatEmptyKey() {
        String json = "[[{\"\":1}]]";
        String formatted = FracturedJson.fracturedJson(parse(json));
        assertEquals(
                "[\n"
                        + "    [ {\"\": 1} ]\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);

        // Table with an empty-key column, including blank padding for a row.
        String table = "{\"t\":[{\"\":1,\"b\":2},{\"\":10}]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(30);
        String formattedTable = FracturedJson.fracturedJson(parse(table), opts);
        assertEquals(
                "{\n"
                        + "    \"t\": [\n"
                        + "        {\"\": 1 , \"b\": 2},\n"
                        + "        {\"\": 10        }\n"
                        + "    ]\n"
                        + "}",
                formattedTable);
        assertSameContent(table, formattedTable);
    }

    // Duplicate keys are valid JSON (RFC 8259 only says names SHOULD be unique)
    // and the DOM keeps them. A table column holds one value per row, so table
    // rows used to lose every duplicate after the first one.
    // Mirrors C++ table_format_duplicate_key_test.
    @Test
    void tableFormatDuplicateKey() {
        String json = "[[{\"a\":1,\"a\":2}]]";
        String formatted = FracturedJson.fracturedJson(parse(json));
        assertEquals(
                "[\n"
                        + "    [ {\"a\": 1, \"a\": 2} ]\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);

        String table = "{\"t\":[{\"a\":1,\"a\":2},{\"a\":3}]}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(30);
        String formattedTable = FracturedJson.fracturedJson(parse(table), opts);
        assertEquals(
                "{\n"
                        + "    \"t\": [\n"
                        + "        {\"a\": 1, \"a\": 2},\n"
                        + "        {\"a\": 3}\n"
                        + "    ]\n"
                        + "}",
                formattedTable);
        assertSameContent(table, formattedTable);

        // Keys are compared after unescaping: "\u0061" is a duplicate of "a".
        String escaped = "[[{\"a\":1,\"\\u0061\":2}]]";
        String formattedEscaped = FracturedJson.fracturedJson(parse(escaped));
        assertEquals(
                "[\n"
                        + "    [ {\"a\": 1, \"a\": 2} ]\n"
                        + "]",
                formattedEscaped);
        assertSameContent(escaped, formattedEscaped);
    }

    // Null is a value, not a missing row or cell. It must survive formatting
    // alongside objects or arrays, including recursively aligned columns.
    // Mirrors C++ table_format_null_container_test.
    @Test
    void tableFormatNullContainer() {
        String[] inputs = {
                "[{\"a\":{\"x\":1}},{\"a\":null}]",
                "[{\"a\":[1]},{\"a\":null}]",
                "[[[1]],[null]]",
                "[[{\"x\":1}],[null]]",
                "[null,{\"a\":1},{\"a\":22},null]",
                "[null,[1],[22],null]",
                "[{\"a\":{\"x\":1}},{\"a\":null},{\"a\":{\"x\":2}}]",
                "[[[{\"x\":1}],[null]]]",
        };
        FracturedJsonOptions[] options = new FracturedJsonOptions[3];
        // Exercise defaults, table layout, and aligned compact multiline layout.
        options[0] = new FracturedJsonOptions();
        options[1] = new FracturedJsonOptions();
        options[1].setMaxInlineComplexity(0);
        options[1].setEnableCompactMultiline(false);
        options[2] = new FracturedJsonOptions();
        options[2].setMaxInlineComplexity(0);
        options[2].setEnableTableFormat(false);
        options[2].setMinCompactArrayRowItems(1);
        for (FracturedJsonOptions opts : options) {
            for (String json : inputs) {
                assertSameContent(json, FracturedJson.fracturedJson(parse(json), opts));
            }
        }
    }

    // Regression test: table column padding with strings containing control
    // characters. The old estimate counted every control character as a
    // two-character escape, but the writer emits most of them as six-character
    // numeric escapes, so the column came out too narrow and the next column
    // no longer lined up. Forces table formatting with a tight line budget and
    // checks the escaped cells keep the "\"b\"" column at the same index in
    // both rows. Mirrors C++ table_format_tab_control_char_test.
    @Test
    void tableFormatEscapedControlCharAlignment() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(40);

        // A NUL character is emitted as the six-character escape \u0000.
        String nul = "[{\"a\":\"\\u0000\",\"b\":\"x\"},{\"a\":\"hello\",\"b\":\"y\"}]";
        String formattedNul = FracturedJson.fracturedJson(parse(nul), opts);
        assertEquals(
                "[\n"
                        + "    {\"a\": \"\\u0000\", \"b\": \"x\"},\n"
                        + "    {\"a\": \"hello\",  \"b\": \"y\"}\n"
                        + "]",
                formattedNul);
        assertSameContent(nul, formattedNul);

        // A tab is emitted as the two-character escape \t.
        String tab = "[{\"a\":\"p\\u0009q\",\"b\":\"x\"},{\"a\":\"hello\",\"b\":\"y\"}]";
        String formattedTab = FracturedJson.fracturedJson(parse(tab), opts);
        assertEquals(
                "[\n"
                        + "    {\"a\": \"p\\tq\",  \"b\": \"x\"},\n"
                        + "    {\"a\": \"hello\", \"b\": \"y\"}\n"
                        + "]",
                formattedTab);
        assertSameContent(tab, formattedTab);
    }

    // Regression test: a double column in a table must align like any other.
    // The estimate counted a snprintf("%.17g") width, which over-counts against
    // the shortest form written with to_chars ("0.1" became 19 chars via
    // "0.10000000000000001"), so one row padded to 19 and the other did not,
    // and the next column no longer lined up.
    // Mirrors C++ table_format_double_column_alignment_test.
    @Test
    void tableFormatDoubleColumnAlignment() {
        String json = "[{\"x\":0.5,\"y\":1},{\"x\":0.1,\"y\":2}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(40);
        String formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    {\"x\": 0.5, \"y\": 1},\n"
                        + "    {\"x\": 0.1, \"y\": 2}\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);
    }

    // With numberAsString(true), integers that do not fit in 64 bits are kept as
    // BIGINT elements. The analyzer measured them as zero-length scalars and the
    // scalar writer dropped them entirely, producing invalid JSON such as [1, , 2]
    // and unaligned table columns. They must be written as their raw digits and
    // measured and aligned like any other number.
    // Mirrors C++ bigint_test.
    @Test
    void bigIntegersAreWrittenNotDropped() {
        parser.numberAsString(true);

        String array = "[1,123456789012345678901234567890,-98765432109876543210]";
        String formattedArray = FracturedJson.fracturedJson(parse(array));
        assertEquals("[1, 123456789012345678901234567890, -98765432109876543210]", formattedArray);
        assertSameContent(array, formattedArray);

        String object = "{\"id\":123456789012345678901234567890,\"n\":1}";
        String formattedObject = FracturedJson.fracturedJson(parse(object));
        assertEquals("{\"id\": 123456789012345678901234567890, \"n\": 1}", formattedObject);
        assertSameContent(object, formattedObject);

        String root = "123456789012345678901234567890";
        assertEquals(root, FracturedJson.fracturedJson(parse(root)));

        // A big integer is a number: it is measured and aligned like one.
        String table = "[{\"a\":1,\"b\":\"x\"},{\"a\":123456789012345678901234567890,\"b\":\"y\"}]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(60);
        opts.setNumberAlignment(NumberListAlignment.RIGHT);
        String formattedTable = FracturedJson.fracturedJson(parse(table), opts);
        assertEquals(
                "[\n"
                        + "    {\"a\":                              1, \"b\": \"x\"},\n"
                        + "    {\"a\": 123456789012345678901234567890, \"b\": \"y\"}\n"
                        + "]",
                formattedTable);
        assertSameContent(table, formattedTable);
    }

    // The padding that aligns a value in a column must not be left at the end of
    // a line. The last value of a uniform scalar array used to be padded to the
    // column width, which left trailing white space before the closing bracket.
    // Mirrors C++ no_trailing_whitespace_test.
    @Test
    void noTrailingWhitespace() {
        // Table of scalars.
        String json = "[1,22222222222222,3,4444]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(20);
        opts.setEnableCompactMultiline(false);
        String formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    1             ,\n"
                        + "    22222222222222,\n"
                        + "    3             ,\n"
                        + "    4444\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);
        // Reformatting the result is stable.
        assertEquals(formatted, FracturedJson.fracturedJson(parse(formatted), opts));

        // Aligned compact multiline array of scalars.
        String packed = "[1,2222222,3,444444,5]";
        FracturedJsonOptions compact = new FracturedJsonOptions();
        compact.setMaxTotalLineLength(24);
        compact.setMinCompactArrayRowItems(2);
        String formattedCompact = FracturedJson.fracturedJson(parse(packed), compact);
        assertEquals(
                "[\n"
                        + "    1      , 2222222,\n"
                        + "    3      , 444444 ,\n"
                        + "    5\n"
                        + "]",
                formattedCompact);
        assertSameContent(packed, formattedCompact);
        assertEquals(formattedCompact,
                FracturedJson.fracturedJson(parse(formattedCompact), compact));

        assertFalse(formatted.matches("(?s).* \\n.*"), "lines must not end with alignment padding");
        assertFalse(formattedCompact.matches("(?s).* \\n.*"), "lines must not end with alignment padding");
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

    // always_expand_depth applies to the depth a value is rendered at, not to the
    // children of a value written inline: once a container is chosen for the inline
    // layout its nested arrays and objects must be written inline too, with the
    // usual comma padding and no table padding. Routing them back through
    // formatElement() let decideLayout pick an expanded/table layout at depth 0 that
    // a single line cannot show.
    // Mirrors C++ always_expand_depth_inline_children_test.
    @Test
    void alwaysExpandDepthInlineChildren() {
        String json = "{\"b\":[[1,2],[4,555]],\"c\":{\"d\":{\"e\":1,\"f\":2}}}";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setAlwaysExpandDepth(0);
        String formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "{\n"
                        + "    \"b\": [ [1, 2], [4, 555] ],\n"
                        + "    \"c\": { \"d\": {\"e\": 1, \"f\": 2} }\n"
                        + "}",
                formatted);
        assertSameContent(json, formatted);
    }

    // A table cell is written on the row's line, so a container in a cell must be
    // written inline, like the children of an inline value. It used to go
    // through decide_layout(), which picks another layout for a container more
    // complex than max_inline_complexity: on a single line, that added the
    // padding of a compact multiline array or dropped the comma padding, so the
    // cell no longer had its measured width and the columns after it were
    // misaligned.
    // Mirrors C++ table_cell_containers_inline_test.
    @Test
    void tableCellContainersInline() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxInlineComplexity(0);

        String arrays = "[{\"a\":[1,22,333],\"b\":1},{\"a\":\"x\",\"b\":2}]";
        String formattedArrays = FracturedJson.fracturedJson(parse(arrays), opts);
        assertEquals(
                "[\n"
                        + "    {\"a\": [1, 22, 333], \"b\": 1},\n"
                        + "    {\"a\": \"x\",          \"b\": 2}\n"
                        + "]",
                formattedArrays);
        assertSameContent(arrays, formattedArrays);

        String objects = "[{\"a\":{\"x\":1,\"y\":2},\"b\":1},{\"a\":\"x\",\"b\":2}]";
        String formattedObjects = FracturedJson.fracturedJson(parse(objects), opts);
        assertEquals(
                "[\n"
                        + "    {\"a\": {\"x\": 1, \"y\": 2}, \"b\": 1},\n"
                        + "    {\"a\": \"x\",              \"b\": 2}\n"
                        + "]",
                formattedObjects);
        assertSameContent(objects, formattedObjects);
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

    // A compact multiline row of mixed (non-uniform) items must count the padding
    // space before an item and the comma after it when deciding whether the item
    // still fits on the current line; checking only the item's own width let rows
    // run up to two characters past max_total_line_length.
    // Mirrors C++ compact_multiline_mixed_row_counts_separators_test.
    @Test
    void compactMultilineMixedRowCountsSeparators() {
        String json = "[true,\"abc\",12345,false,\"de\",null,678]";

        // "    true, \"abc\", 12345," is 23 wide; " false," would make it 30.
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(29);
        String formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    true, \"abc\", 12345,\n"
                        + "    false, \"de\", null, 678\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);

        // "    false, \"de\", null," is 22 wide; " 678" (the last item, so no
        // comma) would make it 26.
        opts.setMaxTotalLineLength(25);
        formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    true, \"abc\", 12345,\n"
                        + "    false, \"de\", null,\n"
                        + "    678\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);

        // Without comma padding only the trailing comma is added:
        // "    true,\"abc\",12345," is 21 wide; "false," would make it 27.
        opts.setCommaPadding(false);
        opts.setMaxTotalLineLength(26);
        formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "[\n"
                        + "    true,\"abc\",12345,\n"
                        + "    false,\"de\",null,678\n"
                        + "]",
                formatted);
        assertSameContent(json, formatted);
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

    // An inline value in an expanded object shares its line with the key, so the
    // key, the colon and the colon padding must count toward max_total_line_length;
    // decideLayout only reserved the indentation and the trailing comma, so a value
    // with a long key could stay inline on a line past the limit.
    // Mirrors C++ object_key_counted_in_length_test.
    @Test
    void objectKeyCountedInLength() {
        String json = "{\"a_long_key\":[1,2,3],\"another_key\":{\"c\":true}}";

        // "    \"a_long_key\": [1, 2, 3]," is exactly 28 wide.
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(28);
        String formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "{\n"
                        + "    \"a_long_key\": [1, 2, 3],\n"
                        + "    \"another_key\": {\n"
                        + "        \"c\": true\n"
                        + "    }\n"
                        + "}",
                formatted);
        assertSameContent(json, formatted);

        // One character narrower and the array no longer fits next to its key.
        opts.setMaxTotalLineLength(27);
        formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "{\n"
                        + "    \"a_long_key\": [\n"
                        + "        1, 2, 3\n"
                        + "    ],\n"
                        + "    \"another_key\": {\n"
                        + "        \"c\": true\n"
                        + "    }\n"
                        + "}",
                formatted);
        assertSameContent(json, formatted);

        // Without colon padding the key takes one character less.
        opts.setColonPadding(false);
        formatted = FracturedJson.fracturedJson(parse(json), opts);
        assertEquals(
                "{\n"
                        + "    \"a_long_key\":[1, 2, 3],\n"
                        + "    \"another_key\":{\n"
                        + "        \"c\":true\n"
                        + "    }\n"
                        + "}",
                formatted);
        assertSameContent(json, formatted);
    }

    // Without comma or colon padding, an inline container takes one column less
    // per separator. The analyzer used to count ", " and ": " regardless, so a
    // container that fit on a line was expanded, and table cells holding inline
    // containers were padded to the wrong width.
    // Mirrors C++ no_padding_counted_in_length_test.
    @Test
    void noPaddingCountedInLength() {
        // 17 columns wide.
        String numbers = "[1,2,3,4,5,6,7,8]";
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setMaxTotalLineLength(17);
        opts.setCommaPadding(false);
        assertEquals("[1,2,3,4,5,6,7,8]", FracturedJson.fracturedJson(parse(numbers), opts));

        String json = "{\"a\":1,\"b\":2,\"c\":3}";
        // 21 columns wide.
        FracturedJsonOptions colonless = new FracturedJsonOptions();
        colonless.setMaxTotalLineLength(21);
        colonless.setColonPadding(false);
        assertEquals("{\"a\":1, \"b\":2, \"c\":3}", FracturedJson.fracturedJson(parse(json), colonless));

        // 22 columns wide.
        FracturedJsonOptions commasless = new FracturedJsonOptions();
        commasless.setMaxTotalLineLength(22);
        commasless.setCommaPadding(false);
        assertEquals("{\"a\": 1,\"b\": 2,\"c\": 3}", FracturedJson.fracturedJson(parse(json), commasless));

        // Rows whose inline-container cells must be padded to the width they really have.
        String arrays = "[{\"a\":[1,2,3],\"b\":1},{\"a\":\"xxxxxxx\",\"b\":2},{\"a\":null,\"b\":3}]";
        FracturedJsonOptions arrayCells = new FracturedJsonOptions();
        arrayCells.setMaxTotalLineLength(30);
        arrayCells.setCommaPadding(false);
        String formattedArrays = FracturedJson.fracturedJson(parse(arrays), arrayCells);
        assertEquals(
                "[\n"
                        + "    {\"a\": [1,2,3],  \"b\": 1},\n"
                        + "    {\"a\": \"xxxxxxx\",\"b\": 2},\n"
                        + "    {\"a\": null,     \"b\": 3}\n"
                        + "]",
                formattedArrays);
        assertSameContent(arrays, formattedArrays);

        String objects = "[{\"a\":{\"x\":1},\"b\":1},{\"a\":\"xxxxxxx\",\"b\":2},{\"a\":null,\"b\":3}]";
        FracturedJsonOptions objectCells = new FracturedJsonOptions();
        objectCells.setMaxTotalLineLength(30);
        objectCells.setColonPadding(false);
        String formattedObjects = FracturedJson.fracturedJson(parse(objects), objectCells);
        assertEquals(
                "[\n"
                        + "    {\"a\":{\"x\":1},   \"b\":1},\n"
                        + "    {\"a\":\"xxxxxxx\", \"b\":2},\n"
                        + "    {\"a\":null,      \"b\":3}\n"
                        + "]",
                formattedObjects);
        assertSameContent(objects, formattedObjects);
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