package org.simdjson.internal;

import org.simdjson.dom.FracturedJsonOptions;

/**
 * Fractured JSON formatter (port of the C++ {@code fractured_formatter} CRTP
 * helper from {@code internal/fractured_formatter.h}).
 *
 * <p>The formatter holds the output buffer and the layout state (current
 * {@link LayoutMode} and line length) that drive how newlines, indents and spaces
 * are printed.
 *
 * <p>The base-formatter primitives (comma, start/end container, atoms, keys,
 * strings) mirror {@code simdjson::internal::base_formatter}; they write into a
 * {@link StringBuilder} and escape strings. Only the CRTP hooks
 * ({@link #printNewline()}, {@link #printIndents(long)}, {@link #printSpace()})
 * update {@link #currentLineLength}.
 */
public final class FracturedFormatter {

    private final StringBuilder buffer = new StringBuilder();
    /** Layout buffer reused for every number written: rendering one costs no allocation. */
    private final ToChars.Scratch numberScratch = ToChars.scratch();
    private final FracturedJsonOptions options;

    private LayoutMode currentLayout = LayoutMode.EXPANDED;
    private long currentLineLength;

    /**
     * Create a formatter with the given options.
     */
    public FracturedFormatter(FracturedJsonOptions opts) {
        this.options = opts;
    }

    // ------------------------------------------------------------------
    // Buffer access
    // ------------------------------------------------------------------

    /** Write a single character (does not affect line-length tracking). */
    public void oneChar(char c) {
        buffer.append(c);
    }

    /** Write a range of characters (does not affect line-length tracking). */
    public void chars(CharSequence s) {
        buffer.append(s);
    }

    /** Clear the output buffer and layout state. */
    public void clear() {
        buffer.setLength(0);
        currentLayout = LayoutMode.EXPANDED;
        currentLineLength = 0;
    }

    /** The current output as a string. */
    public String str() {
        return buffer.toString();
    }

    // ------------------------------------------------------------------
    // Layout hooks
    // ------------------------------------------------------------------

    /**
     * CRTP hook: print a newline (context-aware).
     *
     * <p>Mirrors C++ {@code fractured_formatter::print_newline}
     * ({@code dom/fractured_json-inl.h}): like the reference FracturedJson
     * implementation, a line never ends with white space, so the alignment
     * padding is trimmed before the newline is written.
     */
    public void printNewline() {
        if (currentLayout == LayoutMode.SINGLE_LINE) {
            return; // No newlines in inline mode
        }
        // The padding that aligns a value in a column is only needed when
        // something follows it on the same line.
        trimTrailingSpaces();
        oneChar('\n');
        currentLineLength = 0;
    }

    /** Drops the space characters at the end of the buffer, if any. */
    private void trimTrailingSpaces() {
        while (buffer.length() > 0 && buffer.charAt(buffer.length() - 1) == ' ') {
            buffer.setLength(buffer.length() - 1);
        }
    }

    /** CRTP hook: print indentation. */
    public void printIndents(long depth) {
        if (currentLayout == LayoutMode.SINGLE_LINE) {
            return; // No indentation in inline mode
        }
        for (long i = 0; i < depth * options.getIndentSpaces(); i++) {
            oneChar(' ');
            currentLineLength++;
        }
    }

    /** CRTP hook: print a space (context-aware). */
    public void printSpace() {
        oneChar(' ');
        currentLineLength++;
    }

    // ------------------------------------------------------------------
    // Layout state
    // ------------------------------------------------------------------

    /** Set the current layout mode. */
    public void setLayoutMode(LayoutMode mode) {
        this.currentLayout = mode;
    }

    /** Get the current layout mode. */
    public LayoutMode getLayoutMode() {
        return currentLayout;
    }

    // ------------------------------------------------------------------
    // Line-length tracking
    // ------------------------------------------------------------------

    /** Track additional characters on the current line. */
    public void trackLineLength(long chars) {
        currentLineLength += chars;
    }

    /** Get the current line length. */
    public long getLineLength() {
        return currentLineLength;
    }

    /** Check if we should break to a new line in compact mode. */
    public boolean shouldBreakLine(long upcomingLength) {
        return (currentLineLength + upcomingLength) > options.getMaxTotalLineLength();
    }

    /** Get the options. */
    public FracturedJsonOptions options() {
        return options;
    }

    // ------------------------------------------------------------------
    // Base formatter primitives
    // ------------------------------------------------------------------

    /** Write a comma. */
    public void comma() {
        oneChar(',');
    }

    /** Write {@code [}. */
    public void startArray() {
        oneChar('[');
    }

    /** Write {@code ]}. */
    public void endArray() {
        oneChar(']');
    }

    /** Write {@code {}. */
    public void startObject() {
        oneChar('{');
    }

    /** Write {@code }}. */
    public void endObject() {
        oneChar('}');
    }

    /** Write the atom {@code true}. */
    public void trueAtom() {
        chars("true");
    }

    /** Write the atom {@code false}. */
    public void falseAtom() {
        chars("false");
    }

    /** Write the atom {@code null}. */
    public void nullAtom() {
        chars("null");
    }

    /** Write a signed 64-bit integer. */
    public void number(long x) {
        chars(ToChars.toChars(x));
    }

    /** Write an unsigned 64-bit value (raw {@code long} bit pattern). */
    public void numberUnsigned(long x) {
        chars(Long.toUnsignedString(x));
    }

    /**
     * Write a double. JSON has no NaN or Infinity: unless {@code SIMDJSON_ENABLE_NAN_INF}
     * is compiled in (off by default), non-finite values are written as {@code null},
     * matching both the C++ {@code string_builder} policy and the width the structure
     * analyzer estimates for them. With the extension on they keep their
     * {@code NaN}/{@code Infinity} text.
     */
    public void number(double x) {
        if (!Double.isFinite(x)) {
            if (!SimdjsonConstants.SIMDJSON_ENABLE_NAN_INF) {
                // JSON has no NaN or Infinity: write null, as JSON.stringify does.
                chars("null");
                return;
            }
            if (Double.isNaN(x)) {
                chars("NaN");
            } else {
                if (x < 0) {
                    oneChar('-');
                }
                chars("Infinity");
            }
            return;
        }
        // Same text as before, laid out straight into the buffer through the shared scratch
        // instead of through a String that was only ever appended and then discarded.
        ToChars.appendTo(buffer, x, numberScratch);
    }

    /**
     * Write a key: the escaped, quoted string followed immediately by a colon.
     */
    public void key(String unescaped) {
        string(unescaped);
        oneChar(':');
    }

    /** Write an escaped, quoted string (does not affect line-length tracking). */
    public void string(String unescaped) {
        JsonFormatUtils.writeStringEscaped(buffer, unescaped);
    }
}