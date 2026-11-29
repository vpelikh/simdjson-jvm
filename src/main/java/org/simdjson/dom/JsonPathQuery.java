package org.simdjson.dom;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.internal.JsonPathUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A small, public JSONPath query helper for the DOM backend.
 *
 * <p>Covers the basic JSONPath subset simdjson supports: a leading {@code $},
 * {@code .key} member access, {@code ['quoted key']} / {@code ["quoted key"]} member access,
 * numeric {@code [index]} access and the {@code [*]} / {@code .*} wildcards, e.g.
 * {@code $.store.book[0].title}. The lone root selector {@code $} names the element it is
 * applied to, as {@code at_path_with_wildcard("$")} does upstream. Recursive descent
 * ({@code ..}), filters, slices and unions are not supported and are reported as an invalid
 * path.
 *
 * <p>The whole expression is validated before any value is walked, so a malformed path (for
 * example an unterminated bracket-quoted key) throws regardless of whether a wildcard traversal
 * would have visited any child.
 */
public final class JsonPathQuery {

    private JsonPathQuery() {
    }

    /**
     * Evaluate a JSONPath against a parsed root element.
     *
     * @param root the root element to query
     * @param jsonPath the JSONPath expression (may start with {@code $})
     * @return the matching elements, in document order (possibly empty)
     * @throws SimdjsonError with {@link ErrorCode#INVALID_JSON_POINTER} if the path is malformed
     */
    public static List<DomElement> query(DomElement root, String jsonPath) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(jsonPath, "jsonPath");
        if ("$".equals(jsonPath)) {
            return List.of(root); // the root selector names the element it is applied to
        }
        if (!JsonPathUtil.isValidJsonPath(jsonPath)) {
            throw new SimdjsonError(ErrorCode.INVALID_JSON_POINTER);
        }
        List<DomElement> out = new ArrayList<>();
        walk(root, jsonPath, startIndex(jsonPath), out);
        return out;
    }

    /**
     * Whether a JSONPath expression is structurally well formed. The lone root selector
     * {@code $} counts as well formed: it names the root itself.
     *
     * @param jsonPath the JSONPath expression
     * @return {@code true} if the expression can be evaluated by this class
     */
    public static boolean isValid(String jsonPath) {
        return "$".equals(jsonPath) || JsonPathUtil.isValidJsonPath(jsonPath);
    }

    // ------------------------------------------------------------------
    // Stepwise resolution
    // ------------------------------------------------------------------

    private static int startIndex(String jsonPath) {
        return jsonPath.charAt(0) == '$' ? 1 : 0;
    }

    private static void walk(DomElement current, String path, int pos, List<DomElement> out) {
        if (pos >= path.length()) {
            out.add(current);
            return;
        }
        char c = path.charAt(pos);
        if (c == '.') {
            pos++;
            if (pos < path.length() && path.charAt(pos) == '*') {
                // .* wildcard
                List<DomElement> children = children(current);
                if (pos + 1 >= path.length()) {
                    out.addAll(children);
                } else {
                    for (DomElement child : children) {
                        walk(child, path, pos + 1, out);
                    }
                }
                return;
            }
            int start = pos;
            while (pos < path.length() && path.charAt(pos) != '.' && path.charAt(pos) != '[') {
                pos++;
            }
            descendByKey(current, path.substring(start, pos), path, pos, out);
        } else if (c == '[') {
            pos++;
            char next = path.charAt(pos);
            if (next == '*' ) {
                // [*] wildcard
                pos += 2; // skip * and ]
                List<DomElement> children = children(current);
                if (pos >= path.length()) {
                    out.addAll(children);
                } else {
                    for (DomElement child : children) {
                        walk(child, path, pos, out);
                    }
                }
                return;
            }
            if (next == '\'' || next == '"') {
                char quote = next;
                pos++;
                int start = pos;
                while (path.charAt(pos) != quote) {
                    pos++;
                }
                String key = path.substring(start, pos);
                pos += 2; // past quote and ]
                descendByKey(current, key, path, pos, out);
                return;
            }
            // Numeric index [n]
            int start = pos;
            while (path.charAt(pos) != ']') {
                pos++;
            }
            long index = Long.parseLong(path.substring(start, pos));
            pos++; // past ]
            descendByIndex(current, index, path, pos, out);
        }
    }

    private static void descendByKey(DomElement current, String key, String path, int pos,
                                     List<DomElement> out) {
        if (!current.isObject()) {
            return; // no match
        }
        DomElement child;
        try {
            child = current.atKey(key);
        } catch (SimdjsonError e) {
            return; // key absent: empty contribution
        }
        walk(child, path, pos, out);
    }

    private static void descendByIndex(DomElement current, long index, String path, int pos,
                                       List<DomElement> out) {
        if (!current.isArray()) {
            return;
        }
        DomElement child;
        try {
            child = current.getArray().at(index);
        } catch (SimdjsonError e) {
            return; // out of range: empty contribution
        }
        walk(child, path, pos, out);
    }

    private static List<DomElement> children(DomElement element) {
        List<DomElement> out = new ArrayList<>();
        if (element.isArray()) {
            for (DomElement child : element.getArray()) {
                out.add(child);
            }
        } else if (element.isObject()) {
            for (KeyValuePair field : element.getObject()) {
                out.add(field.value());
            }
        }
        return out;
    }
}