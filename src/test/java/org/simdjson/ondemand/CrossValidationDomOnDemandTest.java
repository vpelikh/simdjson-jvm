package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.DomParser;
import org.simdjson.dom.ElementType;
import org.simdjson.dom.KeyValuePair;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Cross-validation between the DOM ({@link DomParser}) and On-Demand ({@link OnDemandParser})
 * backends (issue #10 test requirement). Both parse the same JSON and must produce equivalent
 * values. Each document is reduced to a canonical {@link String} form and the two are compared.
 */
class CrossValidationDomOnDemandTest {

    private static final List<String> DOCUMENTS = List.of(
            // scalars
            "5",
            "-42",
            "3.5",
            "\"hello\"",
            "true",
            "false",
            "null",
            // empty containers
            "[]",
            "{}",
            // arrays
            "[1,2,3]",
            "[1,2,{\"b\":true}]",
            "[[1,2],[3],[4,[5]]]",
            "[null,true,false,\"s\",5,5.0]",
            // objects
            "{\"a\":1,\"b\":2}",
            "{\"x\":1,\"y\":2,\"z\":3}",
            "{\"a\":[1,2,{\"b\":true}],\"c\":\"hello\",\"d\":3.5,\"e\":null,\"f\":-42,\"g\":false}",
            "{\"nested\":{\"deep\":{\"deeper\":[1,2,3]}}}",
            "{\"escaped\":\"a\\n\\\"b\\\\c\\u00e9\"}",
            // boundary 64-bit numbers (bigint beyond 64-bit requires numberAsString=true, out of scope here)
            "{\"whole\":3.0,\"half\":0.5,\"neg\":-0.5}",
            "{\"boundary\":{\"maxUint\":18446744073709551615,\"minInt\":-9223372036854775808,\"maxInt\":9223372036854775807}}",
            // mixed / nested
            "{\"arr\":[[1],[2,[3,[4]]]],\"obj\":{\"k\":\"v\"},\"flag\":true,\"num\":-0.5}",
            "[{\"id\":1,\"name\":\"x\"},{\"id\":2,\"name\":\"y\"}]"
    );

    // ------------------------------------------------------------------ helpers

    private static String canonicalDom(DomElement el) {
        switch (el.type()) {
            case OBJECT:
                DomObject obj = el.getObject();
                List<String> fields = new ArrayList<>();
                for (KeyValuePair field : obj) {
                    fields.add("\"" + escape(field.key()) + "\":" + canonicalDom(field.value()));
                }
                return "{" + String.join(",", fields) + "}";
            case ARRAY:
                DomArray arr = el.getArray();
                List<String> items = new ArrayList<>();
                for (DomElement e : arr) {
                    items.add(canonicalDom(e));
                }
                return "[" + String.join(",", items) + "]";
            case STRING:
                return "\"" + escape(el.getString()) + "\"";
            case INT64:
                return Long.toString(el.getInt64());
            case UINT64:
                return Long.toUnsignedString(el.getUint64());
            case DOUBLE:
                return normalizeDouble(el.getDouble());
            case BOOL:
                return Boolean.toString(el.getBool());
            case NULL_VALUE:
                return "null";
            case BIGINT:
                return el.getBigint();
            default:
                throw new IllegalStateException("Unexpected DOM type " + el.type());
        }
    }

    private static String canonicalOd(OnDemandDocument doc) {
        return switch (doc.type()) {
            case OBJECT -> canonicalOdObject(doc.getObject());
            case ARRAY -> canonicalOdArray(doc.getArray());
            case STRING -> "\"" + escape(doc.getString()) + "\"";
            case NUMBER -> canonicalOdNumber(doc.getNumber(), () -> "");
            case BOOLEAN -> Boolean.toString(doc.getBool());
            case NULL -> "null";
            default -> throw new IllegalStateException("Unexpected OD root type " + doc.type());
        };
    }

    private static String canonicalOdObject(OnDemandObject obj) {
        List<String> fields = new ArrayList<>();
        for (OnDemandField field : obj) {
            fields.add("\"" + escape(field.unescapedKey()) + "\":" + canonicalOdValue(field.value()));
        }
        return "{" + String.join(",", fields) + "}";
    }

    private static String canonicalOdArray(OnDemandArray arr) {
        List<String> items = new ArrayList<>();
        for (OnDemandValue e : arr) {
            items.add(canonicalOdValue(e));
        }
        return "[" + String.join(",", items) + "]";
    }

    private static String canonicalOdValue(OnDemandValue v) {
        switch (v.type()) {
            case OBJECT:
                OnDemandObject obj = v.getObject();
                List<String> fields = new ArrayList<>();
                for (OnDemandField field : obj) {
                    fields.add("\"" + escape(field.unescapedKey()) + "\":" + canonicalOdValue(field.value()));
                }
                return "{" + String.join(",", fields) + "}";
            case ARRAY:
                OnDemandArray arr = v.getArray();
                List<String> items = new ArrayList<>();
                for (OnDemandValue e : arr) {
                    items.add(canonicalOdValue(e));
                }
                return "[" + String.join(",", items) + "]";
            case STRING:
                return "\"" + escape(v.getString()) + "\"";
            case NUMBER:
                return canonicalOdNumber(v.getNumber(), () -> v.rawJsonToken().trim());
            case BOOLEAN:
                return Boolean.toString(v.getBool());
            case NULL:
                return "null";
            default:
                throw new IllegalStateException("Unexpected OD type " + v.type());
        }
    }

    private static String canonicalOdNumber(OnDemandNumber n, java.util.function.Supplier<String> bigintRaw) {
        switch (n.getNumberType()) {
            case SIGNED_INTEGER:
                return Long.toString(n.getInt64());
            case UNSIGNED_INTEGER:
                return Long.toUnsignedString(n.getUint64());
            case FLOATING_POINT_NUMBER:
                return normalizeDouble(n.getDouble());
            case BIG_INTEGER:
                // On-demand treats big integers as numbers; re-serialize raw json token.
                return bigintRaw.get();
            default:
                throw new IllegalStateException("Unexpected OD number type " + n.getNumberType());
        }
    }

    /** Normalize a double so DOM and On-Demand produce identical textual forms. */
    private static String normalizeDouble(double d) {
        if (d == Math.floor(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) {
            // Represent integral-valued doubles like the JSON parser would for a whole number.
            return Long.toString((long) d);
        }
        // German/scientific notation must match; use a compact representation.
        return Double.toString(d);
    }

    /** Escape a string the way JSON would (for our canonical comparison). */
    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void domAndOnDemandProduceEquivalentTrees() {
        for (String json : DOCUMENTS) {
            String dom;
            try (DomParser parser = new DomParser()) {
                dom = canonicalDom(parser.parse(json));
            }
            String od;
            try (OnDemandParser parser = new OnDemandParser()) {
                od = canonicalOd(parser.iterate(json));
            }
            assertEquals(dom, od, "DOM/On-Demand divergence for: " + json);
        }
    }
}