package org.simdjson.internal;

import java.util.Objects;

/**
 * Java analogue of the C++ {@code constevalutil.h} helpers (issue #6).
 *
 * <p>Upstream simdjson uses these in {@code consteval} contexts to escape JSON strings and to
 * carry string literals as non-type template parameters. Java has no compile-time code execution,
 * so the Java port keeps the same plain data tables and helpers and uses ordinary runtime methods.
 * The tables are exactly the values from {@code constevalutil.h}, which lets the Java escaping
 * logic and the C++ one be cross-checked.
 *
 * <ul>
 *   <li>{@link #JSON_QUOTABLE_CHARACTER} — the {@code json_quotable_character} table: a
 *       {@code boolean} per byte value, true for control characters ({@code 0x00}..{@code 0x1F}),
 *       the double quote ({@code 0x22}) and the backslash ({@code 0x5C}).</li>
 *   <li>{@link #CONTROL_CHARS} — the {@code control_chars} table: the {@code \b}, {@code \t},
 *       {@code \n}, {@code \f}, {@code \r} short escapes and {@code \\u00XX} for the rest.</li>
 *   <li>{@link #FixedString} — the Java analogue of {@code constevalutil::fixed_string}, a
 *       structural wrapper around a string constant used where the C++ code relies on a
 *       non-type template parameter.</li>
 * </ul>
 *
 * <p>The escape helper {@link #toQuotedEscaped(String)} is the Java port of the C++
 * {@code consteval_to_quoted_escaped}, which is deliberately the unoptimized, scalar version
 * meant for compile-time execution. Runtime hot paths should use the SIMD-capable
 * {@link JsonFormatUtils#writeStringEscaped} / {@link JsonFormatUtils#escapeString} instead; the
 * two produce identical output.
 */
public final class ConstevalUtils {

    /**
     * Port of the C++ {@code json_quotable_character} table: for every byte value, whether it must
     * be escaped inside a JSON string. True for {@code 0x00}..{@code 0x1F}, {@code '"'} and
     * {@code '\\'}.
     */
    public static final boolean[] JSON_QUOTABLE_CHARACTER = buildQuotableCharacterTable();

    /**
     * Port of the C++ {@code control_chars} table: the escape sequence for each byte value
     * {@code 0x00}..{@code 0x1F}. The common control characters use their short escapes
     * ({@code \b}, {@code \t}, {@code \n}, {@code \f}, {@code \r}); the rest use {@code \\u00XX}.
     */
    public static final String[] CONTROL_CHARS = buildControlCharsTable();

    private ConstevalUtils() {
    }

    /**
     * Whether {@code c} must be escaped inside a JSON string, following the C++
     * {@code json_quotable_character} table. Only characters in {@code 0x00..0xFF} can be quotable
     * there; Java is UTF-16, so surrogates and other code units above {@code 0xFF} are never escaped
     * (they are part of a multi-byte/literal sequence).
     *
     * @param c the character to test
     * @return true when the character requires escaping
     */
    public static boolean stringNeedsQuoting(char c) {
        return c <= 0xFF && JSON_QUOTABLE_CHARACTER[c];
    }

    /**
     * Whether any character of {@code s} needs escaping, the Java analogue of scanning a string
     * against {@code json_quotable_character}.
     *
     * @param s the string to test
     * @return true when at least one character requires escaping
     */
    public static boolean stringNeedsQuoting(String s) {
        Objects.requireNonNull(s, "s");
        for (int i = 0; i < s.length(); i++) {
            if (stringNeedsQuoting(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Port of the C++ {@code consteval_to_quoted_escaped}: return {@code input} wrapped in double
     * quotes with {@code "}, {@code \} and the control characters escaped.
     *
     * <p>This is the unoptimized scalar version intended for compile-time execution upstream; it is
     * provided here as the reference implementation. Its output equals
     * {@link JsonFormatUtils#escapeString(String)}.
     *
     * @param input the unescaped string
     * @return the quoted and escaped JSON string
     */
    public static String toQuotedEscaped(String input) {
        Objects.requireNonNull(input, "input");
        StringBuilder out = new StringBuilder(input.length() + 2);
        out.append('"');
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (stringNeedsQuoting(c)) {
                if (c == '"') {
                    out.append("\\\"");
                } else if (c == '\\') {
                    out.append("\\\\");
                } else {
                    out.append(CONTROL_CHARS[c & 0xFF]);
                }
            } else {
                out.append(c);
            }
        }
        out.append('"');
        return out.toString();
    }

    private static boolean[] buildQuotableCharacterTable() {
        boolean[] table = new boolean[256];
        for (int i = 0; i < 0x20; i++) {
            table[i] = true;
        }
        table['"'] = true;   // 0x22
        table['\\'] = true;  // 0x5C
        return table;
    }

    private static String[] buildControlCharsTable() {
        String[] table = new String[32];
        for (int i = 0; i < 32; i++) {
            table[i] = String.format("\\u%04x", i);
        }
        table[0x08] = "\\b";
        table[0x09] = "\\t";
        table[0x0A] = "\\n";
        table[0x0C] = "\\f";
        table[0x0D] = "\\r";
        return table;
    }

    /**
     * Java analogue of the C++ {@code constevalutil::fixed_string}: a structural, immutable wrapper
     * around a string constant.
     *
     * <p>C++ needs this type so a string literal can be a non-type template parameter with
     * structural equality. Java's closest equivalent is an ordinary {@link String} constant, so
     * this record exists for parity and as a value carrier when porting C++ code that passes string
     * constants around. Equality and hashing include the trailing sentinel semantics of the C++
     * type only in that {@link #size()} reports {@code value().length() + 1}, mirroring the C++
     * {@code data[N]} including the terminating null.
     */
    public record FixedString(String value) implements Comparable<FixedString> {

        /**
         * Create a fixed string from a Java string literal.
         *
         * @param value the constant value; must not be {@code null}
         */
        public FixedString {
            Objects.requireNonNull(value, "value");
        }

        /**
         * The C++ {@code view()}: a view over the string without the terminating null. In Java this
         * is simply the wrapped string.
         *
         * @return the constant value
         */
        public String view() {
            return value;
        }

        /**
         * The C++ {@code size()}, which counts the terminating null byte: {@code view().length() + 1}.
         *
         * @return the C++ style size
         */
        public int size() {
            return value.length() + 1;
        }

        /**
         * The character at {@code index}, mirroring {@code fixed_string::operator[]}.
         *
         * @param index the index
         * @return the character
         */
        public char charAt(int index) {
            return value.charAt(index);
        }

        @Override
        public int compareTo(FixedString other) {
            return value.compareTo(other.value);
        }
    }
}