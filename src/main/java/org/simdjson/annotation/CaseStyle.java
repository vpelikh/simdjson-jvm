package org.simdjson.annotation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The Java analogue of the C++ {@code simdjson::case_style} enum ({@code annotations.h}),
 * used with {@link JsonNaming} to rewrite member identifiers before they become JSON keys.
 *
 * <p>Except for {@link #LOWERCASE} and {@link #UPPERCASE}, the Java identifier is first split into
 * words at underscores and at case transitions ("userId", "user_id" and "UserId" all yield the words
 * "user" and "id"; "HTTPServer" yields "HTTP" and "Server"), then the words are joined according to
 * the convention. This mirrors {@code split_identifier} / {@code apply_case_style} in the C++
 * header, including the acronym rule.
 */
public enum CaseStyle {

    /** Every letter lowercased, nothing else changes: {@code userId -> userid}. */
    LOWERCASE,
    /** Every letter uppercased, nothing else changes: {@code user_id -> USER_ID}. */
    UPPERCASE,
    /** {@code UserId}. */
    PASCAL_CASE,
    /** {@code userId}. */
    CAMEL_CASE,
    /** {@code user_id}. */
    SNAKE_CASE,
    /** {@code USER_ID}. */
    SCREAMING_SNAKE_CASE,
    /** {@code user-id}. */
    KEBAB_CASE,
    /** {@code USER-ID}. */
    SCREAMING_KEBAB_CASE;

    /**
     * Apply this convention to a Java identifier.
     *
     * @param identifier the Java member identifier
     * @return the JSON key
     */
    public String apply(String identifier) {
        Objects.requireNonNull(identifier, "identifier");
        if (this == LOWERCASE || this == UPPERCASE) {
            StringBuilder result = new StringBuilder(identifier.length());
            for (int i = 0; i < identifier.length(); i++) {
                char c = identifier.charAt(i);
                result.append(this == LOWERCASE ? toLower(c) : toUpper(c));
            }
            return result.toString();
        }
        List<String> words = splitIdentifier(identifier);
        StringBuilder result = new StringBuilder(identifier.length());
        for (int w = 0; w < words.size(); w++) {
            String word = words.get(w);
            if (this == PASCAL_CASE || this == CAMEL_CASE) {
                for (int i = 0; i < word.length(); i++) {
                    boolean capital = (i == 0) && (this == PASCAL_CASE || w > 0);
                    result.append(capital ? toUpper(word.charAt(i)) : toLower(word.charAt(i)));
                }
            } else {
                boolean upper = this == SCREAMING_SNAKE_CASE || this == SCREAMING_KEBAB_CASE;
                boolean kebab = this == KEBAB_CASE || this == SCREAMING_KEBAB_CASE;
                if (w > 0) {
                    result.append(kebab ? '-' : '_');
                }
                for (int i = 0; i < word.length(); i++) {
                    char c = word.charAt(i);
                    result.append(upper ? toUpper(c) : toLower(c));
                }
            }
        }
        return result.toString();
    }

    /**
     * Split an identifier into words: at underscores, at a lowercase letter or digit followed by an
     * uppercase letter ({@code userId}), and before the last capital of an acronym followed by a
     * lowercase letter ({@code HTTPServer -> HTTP, Server}). Port of the C++ {@code split_identifier}.
     */
    private static List<String> splitIdentifier(String id) {
        List<String> words = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c == '_') {
                if (current.length() > 0) {
                    words.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            if (isUpper(c) && current.length() > 0) {
                char prev = current.charAt(current.length() - 1);
                boolean nextIsLower = (i + 1 < id.length()) && isLower(id.charAt(i + 1));
                if (isLower(prev) || isDigit(prev) || (isUpper(prev) && nextIsLower)) {
                    words.add(current.toString());
                    current.setLength(0);
                }
            }
            current.append(c);
        }
        if (current.length() > 0) {
            words.add(current.toString());
        }
        return words;
    }

    private static boolean isUpper(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean isLower(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static char toUpper(char c) {
        return isLower(c) ? (char) (c - 'a' + 'A') : c;
    }

    private static char toLower(char c) {
        return isUpper(c) ? (char) (c - 'A' + 'a') : c;
    }
}