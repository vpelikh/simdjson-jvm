package org.simdjson.internal;

/**
 * Internal helpers for JSONPath navigation, mirroring the C++ helpers in the shared
 * {@code jsonpathutil.h} (a top-level header included by both the DOM and on-demand layers).
 *
 * <p>{@link #toPointer} is a 1:1 port of {@code internal::json_path_to_pointer_conversion};
 * {@link #getNextKeyAndJsonPath} ports {@code internal::get_next_key_and_json_path}.
 */
public final class JsonPathUtil {

    private JsonPathUtil() {
        // no instantiation
    }

    /**
     * Port of {@code internal::json_path_to_pointer_conversion}. Converts a JSONPath
     * expression (optionally starting with {@code $}) into the equivalent RFC 6901 JSON
     * pointer. {@code ~}, {@code /} and {@code .}/{@code []} separators are escaped per RFC
     * 6901. A bracket-quoted key ({@code ['key']}, {@code ["key"]}) is the key without its
     * quotes, as {@link #getNextKeyAndJsonPath} already read it for the wildcard lane
     * (upstream PR #3038); the closing quote must be followed directly by {@code ]}, and a
     * quoted key missing either stays invalid. The lone root selector {@code $} converts to
     * the empty pointer, which {@code at_pointer} resolves to the node itself (upstream
     * commit recognizing {@code $} as the JSONPath root selector).
     *
     * @param jsonPath the JSONPath expression
     * @return the equivalent JSON pointer, or {@code null} if the path is not a valid
     *         JSONPath (mirrors the C++ {@code "-1"} sentinel)
     */
    public static String toPointer(String jsonPath) {
        if ("$".equals(jsonPath)) {
            return ""; // the root selector names the whole node: empty pointer
        }
        int i = 0;
        if (!jsonPath.isEmpty() && jsonPath.charAt(0) == '$') {
            i = 1;
        }
        if (i >= jsonPath.length() || (jsonPath.charAt(i) != '.' && jsonPath.charAt(i) != '[')) {
            return null; // sentinel "-1"
        }
        StringBuilder result = new StringBuilder(jsonPath.length() * 2);
        while (i < jsonPath.length()) {
            char c = jsonPath.charAt(i);
            if (c == '.') {
                result.append('/');
            } else if (c == '[') {
                i++; // move past the '['
                // A bracket-quoted key (['key'] or ["key"]) is the key without its quotes,
                // as in getNextKeyAndJsonPath(). It runs up to the matching quote, which the
                // ']' must follow directly; a quoted key missing its closing quote or ] is
                // invalid rather than a literal spelling with quotes (upstream PR #3038).
                char quote = 0;
                if (i < jsonPath.length()
                        && (jsonPath.charAt(i) == '\'' || jsonPath.charAt(i) == '"')) {
                    quote = jsonPath.charAt(i);
                    i++;
                }
                final char keyEnd = quote != 0 ? quote : ']';
                result.append('/');
                while (i < jsonPath.length() && jsonPath.charAt(i) != keyEnd) {
                    char inner = jsonPath.charAt(i);
                    if (inner == '~') {
                        result.append("~0");
                    } else if (inner == '/') {
                        result.append("~1");
                    } else {
                        result.append(inner);
                    }
                    i++;
                }
                if (quote != 0) {
                    if (i == jsonPath.length()) {
                        return null; // missing closing quote
                    }
                    i++; // move past the closing quote
                }
                if (i == jsonPath.length() || jsonPath.charAt(i) != ']') {
                    return null; // unmatched '['
                }
            } else {
                if (c == '~') {
                    result.append("~0");
                } else if (c == '/') {
                    result.append("~1");
                } else {
                    result.append(c);
                }
            }
            i++;
        }
        return result.toString();
    }

    /**
     * The next key and the remaining JSONPath after it (including its leading separator),
     * mirroring {@code internal::get_next_key_and_json_path}.
     *
     * @param key the next key segment ({@code "*"} for a {@code [*]} wildcard, possibly empty
     *        when the path is malformed)
     * @param rest the remaining path from after the key
     */
    public record PathStep(String key, String rest) {
    }

    /**
     * Validate a complete JSONPath expression without walking any value.
     *
     * <p>{@link #getNextKeyAndJsonPath} reports a malformed step by returning an empty key, but
     * callers that walk lazily (wildcard expansion) only observe that error if a child is
     * actually visited. This whole-path scan makes the failure eager: every bracket group must
     * be terminated, and every bracket-quoted key must have a closing quote and {@code ]}.
     *
     * @param jsonPath the JSONPath expression
     * @return {@code true} if the path is structurally well formed
     */
    public static boolean isValidJsonPath(String jsonPath) {
        if (jsonPath == null || jsonPath.isEmpty()) {
            return false;
        }
        int i = 0;
        if (jsonPath.charAt(0) == '$') {
            i = 1;
        }
        if (i >= jsonPath.length() || (jsonPath.charAt(i) != '.' && jsonPath.charAt(i) != '[')) {
            return false;
        }
        while (i < jsonPath.length()) {
            char c = jsonPath.charAt(i);
            if (c == '.') {
                i++;
                // .* is a wildcard; otherwise a bare key/token up to the next . or [.
                if (i < jsonPath.length() && jsonPath.charAt(i) == '*') {
                    i++;
                } else {
                    int start = i;
                    while (i < jsonPath.length() && jsonPath.charAt(i) != '.' && jsonPath.charAt(i) != '[') {
                        i++;
                    }
                    if (i == start) {
                        return false; // trailing '.' with no key
                    }
                }
            } else if (c == '[') {
                i++;
                if (i < jsonPath.length() && (jsonPath.charAt(i) == '\'' || jsonPath.charAt(i) == '"')) {
                    char quote = jsonPath.charAt(i);
                    i++;
                    int keyStart = i;
                    while (i < jsonPath.length() && jsonPath.charAt(i) != quote) {
                        i++;
                    }
                    if (i >= jsonPath.length() || i + 1 >= jsonPath.length()
                            || jsonPath.charAt(i + 1) != ']') {
                        return false; // unterminated bracket-quoted key
                    }
                    if (i == keyStart) {
                        return false; // empty quoted key
                    }
                    i += 2;
                } else {
                    // [*] or [index] or [n] style: scan to the closing ']'.
                    int start = i;
                    while (i < jsonPath.length() && jsonPath.charAt(i) != ']') {
                        i++;
                    }
                    if (i >= jsonPath.length()) {
                        return false; // unmatched '['
                    }
                    if (i == start) {
                        return false; // empty brackets
                    }
                    i++;
                }
            } else {
                return false; // unexpected character between segments
            }
        }
        return true;
    }

    /**
     * Escape one leading segment of a wildcard JSONPath for use as a JSON pointer step,
     * porting the step construction of {@code internal::parse_wildcard_json_path}. The step
     * is consumed by {@code at_pointer}, which unescapes {@code ~0}/{@code ~1}, so {@code '~'}
     * and {@code '/'} in the key must be escaped: a raw {@code '/'} splits the step into two
     * pointer tokens and a raw {@code '~'} invalidates it, either way addressing the wrong
     * element.
     *
     * @param key the parsed path segment key
     * @return the key with RFC 6901 escapes applied ({@code ~} becomes {@code ~0}, {@code /}
     *         becomes {@code ~1})
     */
    public static String escapeStepKey(String key) {
        if (key.indexOf('~') < 0 && key.indexOf('/') < 0) {
            return key;
        }
        StringBuilder escaped = new StringBuilder(key.length() + 2);
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '~') {
                escaped.append("~0");
            } else if (c == '/') {
                escaped.append("~1");
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    /**
     * Port of {@code internal::get_next_key_and_json_path}. Parses the leading key segment
     * of a JSONPath.
     *
     * @param jsonPath the JSONPath (may start with {@code $})
     * @return the key and the remaining path ({@code "*"} for a {@code [*]} wildcard, the digits
     *         of a bracketed array index such as {@code [12]}, or an empty {@code key} with a
     *         non-empty path indicating a malformed expression)
     */
    public static PathStep getNextKeyAndJsonPath(String jsonPath) {
        if (jsonPath.isEmpty()) {
            return new PathStep("", jsonPath);
        }
        int i = 0;
        if (jsonPath.charAt(0) == '$') {
            i = 1;
        }

        if (i < jsonPath.length() && jsonPath.charAt(i) == '.') {
            i += 1;
            int keyStart = i;
            while (i < jsonPath.length() && jsonPath.charAt(i) != '[' && jsonPath.charAt(i) != '.') {
                i++;
            }
            return new PathStep(jsonPath.substring(keyStart, i), jsonPath.substring(i));
        } else if (i + 1 < jsonPath.length() && jsonPath.charAt(i) == '['
                && (jsonPath.charAt(i + 1) == '\'' || jsonPath.charAt(i + 1) == '"')) {
            // Bracket-quoted key: ['key'] or ["key"].
            char quote = jsonPath.charAt(i + 1);
            i += 2;
            int keyStart = i;
            while (i < jsonPath.length() && jsonPath.charAt(i) != quote) {
                i++;
            }
            if (i >= jsonPath.length()          // missing closing quote
                    || i + 1 >= jsonPath.length() // missing ]
                    || jsonPath.charAt(i + 1) != ']') {
                // Return the original path so callers treat this as a parse failure.
                return new PathStep("", jsonPath);
            }
            String key = jsonPath.substring(keyStart, i);
            i += 2; // past quote and ]
            return new PathStep(key, jsonPath.substring(i));
        } else if (i + 2 < jsonPath.length() && jsonPath.charAt(i) == '['
                && jsonPath.charAt(i + 1) == '*' && jsonPath.charAt(i + 2) == ']') {
            return new PathStep("*", jsonPath.substring(i + 3));
        } else if (i < jsonPath.length() && jsonPath.charAt(i) == '[') {
            // Bracketed array index: [0] or [123]. Only a run of one or more digits closed by
            // ']' parses; anything else leaves the key empty (malformed) without advancing,
            // mirroring the upstream branch order in get_next_key_and_json_path. Without this
            // segment shape ($[*][0], $.a[0][*]) parsed as a malformed step instead of an index.
            int j = i + 1;
            while (j < jsonPath.length() && jsonPath.charAt(j) >= '0' && jsonPath.charAt(j) <= '9') {
                j++;
            }
            if (j > i + 1 && j < jsonPath.length() && jsonPath.charAt(j) == ']') {
                return new PathStep(jsonPath.substring(i + 1, j), jsonPath.substring(j + 1));
            }
        }
        return new PathStep("", jsonPath.substring(i));
    }

    /**
     * Split a whole JSONPath into steps like {@code parse_wildcard_json_path} does and join them
     * into one JSON pointer, mirroring upstream PR #2968: a bracket-quoted key ({@code ['b']},
     * {@code ["b"]}) is the key {@code b}, not {@code 'b'} with its quotes. Converting the path
     * as a whole with {@link #toPointer} keeps the quotes verbatim, so a tail such as the
     * {@code ['b']} in {@code $.d[*]['b']} looked for a key literally spelled {@code 'b'} and
     * silently matched nothing. Each step is escaped like the wildcard steps are (a raw
     * {@code '/'} would split one key into two pointer tokens, a raw {@code '~'} would
     * invalidate it); what does not split into a step (e.g. {@code [b]}, the key {@code b}) is
     * converted as at_path does.
     *
     * @param jsonPath the JSONPath expression (may start with {@code $})
     * @return the equivalent JSON pointer, or {@code null} if some non-splittable remainder is
     *         not a valid path (mirrors the C++ {@code "-1"} sentinel turning the tail invalid)
     */
    public static String toSplitPointer(String jsonPath) {
        StringBuilder pointer = new StringBuilder(jsonPath.length() * 2);
        String rest = jsonPath;
        while (!rest.isEmpty()) {
            PathStep step = getNextKeyAndJsonPath(rest);
            if (step.key().isEmpty()) {
                // A malformed step leaves the whole remainder to be converted as one piece.
                String tail = toPointer(rest);
                if (tail == null) {
                    return null; // sentinel "-1": the tail (and the path) is invalid
                }
                pointer.append(tail);
                break;
            }
            appendEscapedKey(pointer, step.key());
            rest = step.rest();
        }
        return pointer.toString();
    }

    /**
     * The {@code append_key} lambda of {@code parse_wildcard_json_path}: each key is consumed by
     * {@code at_pointer}, which unescapes {@code ~0}/{@code ~1}, so {@code '~'} and {@code '/'}
     * in the key must be escaped before appending it as a pointer token.
     */
    private static void appendEscapedKey(StringBuilder pointer, String key) {
        pointer.append('/');
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '~') {
                pointer.append("~0");
            } else if (c == '/') {
                pointer.append("~1");
            } else {
                pointer.append(c);
            }
        }
    }
}