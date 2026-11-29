package org.simdjson.internal;

import org.junit.jupiter.api.Test;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.dom.NumberListAlignment;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Exercises {@link FracturedFormatter}: the base primitives, escaping, layout
 * hooks (newline/indent/space) and line-length tracking.
 */
class FracturedFormatterTest {

    private static FracturedFormatter formatter() {
        return new FracturedFormatter(new FracturedJsonOptions());
    }

    @Test
    void basePrimitives() {
        FracturedFormatter f = formatter();
        f.startObject();
        f.key("a");
        f.printSpace();
        f.number(1L);
        f.comma();
        f.printSpace();
        f.key("b");
        f.printSpace();
        f.string("x");
        f.endObject();
        assertEquals("{\"a\": 1, \"b\": \"x\"}", f.str());
    }

    @Test
    void atoms() {
        FracturedFormatter f = formatter();
        f.trueAtom();
        f.comma();
        f.falseAtom();
        f.comma();
        f.nullAtom();
        assertEquals("true,false,null", f.str());
    }

    @Test
    void startsAndEndsContainers() {
        FracturedFormatter f = formatter();
        f.startArray();
        f.startObject();
        f.endObject();
        f.endArray();
        assertEquals("[{}]", f.str());
    }

    @Test
    void numbersFormattedSignedUnsignedDouble() {
        FracturedFormatter f = formatter();
        f.number(-42L);
        f.comma();
        f.numberUnsigned(-1L);
        f.comma();
        f.number(3.5);
        assertEquals("-42,18446744073709551615,3.5", f.str());
    }

    // Without SIMDJSON_ENABLE_NAN_INF (the default build) JSON has no NaN or
    // Infinity: like the C++ string_builder, non-finite doubles render as "null"
    // — which is also the width structure_analyzer estimates for them.
    @Test
    void nonFiniteDoublesRenderAsNull() {
        FracturedFormatter f = formatter();
        f.number(Double.NaN);
        f.comma();
        f.number(Double.POSITIVE_INFINITY);
        f.comma();
        f.number(Double.NEGATIVE_INFINITY);
        f.comma();
        f.number((double) Float.NaN);
        assertEquals("null,null,null,null", f.str());
    }

    @Test
    void stringsAreEscaped() {
        FracturedFormatter f = formatter();
        f.string("a\"b\\c\u0001");
        assertEquals("\"a\\\"b\\\\c\\u0001\"", f.str());
    }

    @Test
    void printNewlineAndIndents() {
        FracturedFormatter f = formatter();
        f.setLayoutMode(LayoutMode.EXPANDED);
        f.startArray();
        f.printNewline();
        f.printIndents(2); // 2 * 4 = 8 spaces
        f.number(1L);
        f.endArray();
        assertEquals("[\n        1]", f.str());
    }

    // Mirrors the buffer.trim_trailing_spaces() call in C++
    // fractured_formatter::print_newline: alignment padding must not be left at
    // the end of a line.
    @Test
    void newlineTrimsAlignmentPadding() {
        FracturedFormatter f = formatter();
        f.oneChar('5');
        f.printSpace();
        f.printSpace();
        f.printNewline();
        f.oneChar(']');
        assertEquals("5\n]", f.str());

        // Inline mode has no line ends: the same padding stays where it is.
        FracturedFormatter inline = formatter();
        inline.setLayoutMode(LayoutMode.SINGLE_LINE);
        inline.oneChar('5');
        inline.printSpace();
        inline.printNewline();
        inline.oneChar(']');
        assertEquals("5 ]", inline.str());
    }

    @Test
    void newlineSuppressedInSingleLineMode() {
        FracturedFormatter f = formatter();
        f.setLayoutMode(LayoutMode.SINGLE_LINE);
        f.printNewline();
        f.printIndents(3);
        f.oneChar('x');
        assertEquals("x", f.str());
    }

    @Test
    void lineLengthTracksHooksOnly() {
        FracturedFormatter f = formatter();
        // oneChar/chars (base formatter primitives) do not track length.
        f.oneChar('x');
        f.chars("yz");
        f.string("abc");
        assertEquals(0, f.getLineLength());

        f.printSpace();
        f.trackLineLength(5);
        assertEquals(6, f.getLineLength());

        f.printNewline();
        assertEquals(0, f.getLineLength());
    }

    @Test
    void shouldBreakLineUsesMaxTotalLineLength() {
        FracturedFormatter f = new FracturedFormatter(new FracturedJsonOptions());
        // default maxTotalLineLength = 120
        assertEquals(false, f.shouldBreakLine(10));
        f.trackLineLength(115);
        assertEquals(true, f.shouldBreakLine(10));
    }

    @Test
    void layoutModeAccessor() {
        FracturedFormatter f = formatter();
        f.setLayoutMode(LayoutMode.TABLE);
        assertEquals(LayoutMode.TABLE, f.getLayoutMode());
    }

    @Test
    void optionsAccessorReflectsNumberAlignment() {
        FracturedJsonOptions opts = new FracturedJsonOptions();
        opts.setNumberAlignment(NumberListAlignment.RIGHT);
        FracturedFormatter f = new FracturedFormatter(opts);
        assertEquals(NumberListAlignment.RIGHT, f.options().getNumberAlignment());
    }
}