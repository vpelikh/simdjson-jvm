package org.simdjson.dom;

import org.junit.jupiter.api.Test;
import org.simdjson.SimdjsonError;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Port of the {@code jsoncheck.cpp} / {@code minefieldcheck.cpp} harness semantics.
 *
 * <p>Those C++ harnesses walk a directory of {@code .json} files and decide pass/fail from the
 * file name: a {@code pass*} file must parse, a {@code fail*} file must be rejected, and any file
 * with {@code EXCLUDE} in its name is skipped. The upstream data directories
 * ({@code jsonchecker/}, {@code jsonchecker/minefield}) ship with the simdjson-data repository,
 * not this port, so this test embeds an equivalent curated corpus of well-known tricky cases
 * (from the JSONTestSuite {@code y_}/{@code n_} families and simdjson's own minefield) with the
 * same naming convention.
 */
class JsonCheckerTest {

    /** name → document. {@code pass_*}/{@code fail_*}/{@code EXCLUDE*} follow the C++ convention. */
    private static final Map<String, String> CASES = cases();

    private static Map<String, String> cases() {
        Map<String, String> m = new LinkedHashMap<>();

        // ---- pass: valid JSON that historically tripped naive parsers (JSONTestSuite y_*) ----
        m.put("pass_array_with_1_and_2", "[1,2]");
        m.put("pass_simple_object", "{\"a\":1}");
        m.put("pass_empty_array", "[]");
        m.put("pass_empty_object", "{}");
        m.put("pass_null", "null");
        m.put("pass_true", "true");
        m.put("pass_false", "false");
        m.put("pass_zero", "0");
        m.put("pass_negative_zero", "-0");
        m.put("pass_zero_point_zero", "0.0");
        m.put("pass_exponent", "1e0");
        m.put("pass_exponent_capital", "1E0");
        m.put("pass_plus_exponent", "1e+2");
        m.put("pass_minus_exponent", "1e-2");
        m.put("pass_huge_exponent", "123e65");
        m.put("pass_small_exponent", "1e-2");
        m.put("pass_integer_after_leading_space", " 4");
        m.put("pass_nested", "[[[[[[[[[[[[[[[[[[[1]]]]]]]]]]]]]]]]]]]");
        m.put("pass_object_with_space", "{\"a\" : 1}");
        m.put("pass_array_ws", "[ 1 , 2 , 3 ]");
        m.put("pass_unicode_escape", "\"\\u0060\\u012a\\u12AB\"");
        m.put("pass_surrogate_pair", "\"\\uD801\\udc37\"");
        m.put("pass_escaped_quote", "\"a\\\"b\"");
        m.put("pass_escaped_backslash", "\"a\\\\b\"");
        m.put("pass_escaped_solidus", "\"a\\/b\"");
        m.put("pass_escaped_controls", "\"\\b\\f\\n\\r\\t\"");
        m.put("pass_utf8_two_byte", "\"\u00e9\"");
        m.put("pass_utf8_three_byte", "\"\u4e2d\"");
        m.put("pass_utf8_four_byte", "\"\uD83D\uDE00\"");
        m.put("pass_bom_leading", "\uFEFF{\"a\":1}");
        m.put("pass_nested_object", "{\"a\":{\"b\":{\"c\":{\"d\":1}}}}");
        m.put("pass_short_escape_before_surrogate", "\"\\uD83D\\uDE00\"");
        m.put("pass_leading_zero_fraction", "0.0e1");
        m.put("pass_max_int64", "9223372036854775807");
        m.put("pass_max_uint64", "18446744073709551615");

        // ---- fail: invalid JSON (JSONTestSuite n_* family and simdjson minefield) ----
        m.put("fail_lone_open_bracket", "[");
        m.put("fail_lone_open_brace", "{");
        m.put("fail_lone_close_bracket", "]");
        m.put("fail_lone_close_brace", "}");
        m.put("fail_comma_only", ",");
        m.put("fail_empty", "");
        m.put("fail_whitespace_only", "   ");
        m.put("fail_array_comma_only", "[,]");
        m.put("fail_object_comma_only", "{,}");
        m.put("fail_array_extra_comma", "[1,]");
        m.put("fail_object_extra_comma", "{\"a\":1,}");
        m.put("fail_array_double_comma", "[1,,2]");
        m.put("fail_object_missing_value", "{\"a\"}");
        m.put("fail_object_missing_colon", "{\"a\" 1}");
        m.put("fail_object_missing_key", "{:1}");
        m.put("fail_object_no_comma", "{\"a\":1 \"b\":2}");
        m.put("fail_array_no_comma", "[1 2]");
        m.put("fail_single_quotes", "{'a':1}");
        m.put("fail_unquoted_key", "{a:1}");
        m.put("fail_trailing_content", "{\"a\":1}x");
        m.put("fail_two_values", "1 2");
        m.put("fail_array_trailing_garbage", "[1,2,3,]");
        m.put("fail_unterminated_string", "\"abc");
        m.put("fail_unterminated_array", "[1,2");
        m.put("fail_unterminated_object", "{\"a\":1");
        m.put("fail_bare_word_true", "tru");
        m.put("fail_bare_word_false", "fals");
        m.put("fail_bare_word_null", "nul");
        m.put("fail_leading_zero", "01");
        m.put("fail_leading_zero_negative", "-01");
        m.put("fail_plus_number", "+1");
        m.put("fail_leading_dot", ".1");
        m.put("fail_trailing_dot", "1.");
        m.put("fail_lone_exponent", "1e");
        m.put("fail_exponent_plus_only", "1e+");
        m.put("fail_double_dot", "1.2.3");
        m.put("fail_double_minus", "--1");
        m.put("fail_hex", "0x1");
        // simdjson builds with SIMDJSON_ENABLE_NAN_INF=0, so every non-standard literal is
        // rejected (the C++ nan_inf_tests only run when that macro is enabled).
        m.put("fail_nan", "NaN");
        m.put("fail_nan_lower", "nan");
        m.put("fail_nan_upper", "NAN");
        m.put("fail_nan_negative", "-NaN");
        m.put("fail_infinity", "Infinity");
        m.put("fail_infinity_lower", "infinity");
        m.put("fail_infinity_upper", "INFINITY");
        m.put("fail_inf_short", "inf");
        m.put("fail_inf_short_upper", "INF");
        m.put("fail_negative_infinity", "-Infinity");
        m.put("fail_negative_inf_short", "-inf");
        m.put("fail_nan_in_array", "[5,NaN,1.25]");
        m.put("fail_infinity_in_object", "{\"x\":Infinity}");
        m.put("fail_overflow_to_infinity", "1e999");
        m.put("fail_negative_overflow_to_infinity", "-1e999");
        m.put("fail_lone_backslash", "\"\\\"");
        m.put("fail_bad_escape", "\"\\q\"");
        m.put("fail_bad_unicode_escape", "\"\\u12\"");
        m.put("fail_bad_unicode_hex", "\"\\uXYZW\"");
        m.put("fail_unescaped_control", "\"a\u0001b\"");
        m.put("fail_unescaped_newline_in_string", "\"a\nb\"");
        m.put("fail_bad_utf8_truncated", "\"\u00e9");
        m.put("fail_comment", "[1]//x");
        m.put("fail_nan_underscore", "[0e+-1]");

        // ---- EXCLUDE: skipped by the harness (C++ uses EXCLUDE in the file name) ----
        m.put("EXCLUDE_not_ported_shell_artifact", "{}");

        return m;
    }

    @Test
    void everyCaseParsesAsItsNameRequires() {
        int checked = 0;
        for (Map.Entry<String, String> entry : CASES.entrySet()) {
            String name = entry.getKey();
            if (name.contains("EXCLUDE")) {
                continue;
            }
            byte[] bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
            boolean parsed;
            try (DomParser parser = new DomParser()) {
                parser.parse(bytes);
                parsed = true;
            } catch (SimdjsonError rejected) {
                parsed = false;
            }

            if (name.startsWith("pass")) {
                assertTrue(parsed, () -> name + " should PASS but was rejected");
            } else if (name.startsWith("fail")) {
                assertTrue(!parsed, () -> name + " should FAIL but parsed: " + entry.getValue());
            } else {
                throw new AssertionError("case must be named pass*/fail*/EXCLUDE*: " + name);
            }
            checked++;
        }
        assertTrue(checked > 60, "expected a substantial corpus, checked " + checked);
    }

    @Test
    void bothBackendsAgreeOnEveryCase() {
        for (Map.Entry<String, String> entry : CASES.entrySet()) {
            String name = entry.getKey();
            if (name.contains("EXCLUDE")) {
                continue;
            }
            byte[] bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);

            boolean domAccepted;
            try (DomParser parser = new DomParser()) {
                parser.parse(bytes);
                domAccepted = true;
            } catch (SimdjsonError rejected) {
                domAccepted = false;
            }

            boolean odAccepted;
            try (org.simdjson.ondemand.OnDemandParser parser = new org.simdjson.ondemand.OnDemandParser()) {
                var doc = parser.iterate(bytes);
                // On-demand is lazy and reports UNKNOWN for a bad token without throwing (the
                // documented C++ behaviour), so a fully-traversed document counts as accepted
                // only if it has a real type.
                odAccepted = doc.type() != org.simdjson.ondemand.JsonType.UNKNOWN && validateFully(doc);
            } catch (SimdjsonError | java.util.NoSuchElementException rejected) {
                // SimdjsonError: the documented rejection. NoSuchElementException: the iterator
                // signals an exhausted/errored traversal (documented), e.g. a truncated
                // container. Any other RuntimeException (NPE, IndexOutOfBounds) is a bug and
                // must not be mistaken for "rejected".
                odAccepted = false;
            }

            assertEquals(domAccepted, odAccepted,
                    "DOM and on-demand disagree on " + name + " (" + entry.getValue() + ")");
        }
    }

    /** Fully walks the on-demand document; returns false if any accessor reports an error. */
    private static boolean validateFully(org.simdjson.ondemand.OnDemandDocument doc) {
        try {
            // Dispatch on the document's own type: for a scalar root, getValue() reports
            // SCALAR_DOCUMENT_AS_VALUE, and the typed document getters must be used instead.
            return switch (doc.type()) {
                case ARRAY -> {
                    boolean ok = true;
                    for (var element : doc.getArray()) {
                        ok &= walk(element);
                    }
                    yield ok;
                }
                case OBJECT -> {
                    boolean ok = true;
                    for (var field : doc.getObject()) {
                        ok &= walk(field.value());
                    }
                    yield ok;
                }
                case STRING -> {
                    doc.getString(); // reading validates the string
                    yield true;
                }
                case NUMBER -> {
                    doc.getNumber(); // reading validates the number
                    yield true;
                }
                case BOOLEAN -> {
                    doc.getBool();
                    yield true;
                }
                case NULL -> {
                    doc.isNull();
                    yield true;
                }
                default -> false; // UNKNOWN is a rejection
            };
        } catch (SimdjsonError | java.util.NoSuchElementException rejected) {
            return false;
        }
    }

    /** Walks one on-demand value; returns false if it is (or contains) an invalid token. */
    private static boolean walk(org.simdjson.ondemand.OnDemandValue value) {
        if (value.type() == org.simdjson.ondemand.JsonType.UNKNOWN) {
            // On-demand reports a bad token as UNKNOWN rather than throwing; for a validity
            // comparison that is a rejection.
            return false;
        }
        switch (value.type()) {
            case ARRAY -> {
                boolean ok = true;
                for (var element : value.getArray()) {
                    ok &= walk(element);
                }
                return ok;
            }
            case OBJECT -> {
                boolean ok = true;
                for (var field : value.getObject()) {
                    ok &= walk(field.value());
                }
                return ok;
            }
            case STRING -> {
                value.getRawJsonString();
                value.getString(); // reading validates the string
                return true;
            }
            case NUMBER -> {
                try {
                    value.getInt64();
                } catch (SimdjsonError notInteger) {
                    value.getDouble();
                }
                return true;
            }
            case BOOLEAN -> {
                value.getBool();
                return true;
            }
            case NULL -> {
                value.isNull();
                return true;
            }
            default -> {
                return false;
            }
        }
    }
}