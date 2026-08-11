package org.simdjson.dom;

import org.simdjson.SimdjsonError;
import org.simdjson.builder.FracturedJsonBuilder;

import java.nio.charset.StandardCharsets;

/**
 * Entry points for FracturedJson formatting.
 *
 * <p>Port of the C++ public functions {@code simdjson::fractured_json} and
 * {@code simdjson::fractured_json_string} ({@code dom/fractured_json.h},
 * {@code dom/fractured_json-inl.h}). FracturedJson produces human-readable yet compact JSON by
 * intelligently choosing between inline, compact multiline, table and expanded layouts.
 *
 * <p>This is the single public entry point (mirroring the single C++ {@code fractured_json} set of
 * overloads). The layout engine itself lives in {@link FracturedJsonBuilder}.
 */
public final class FracturedJson {

    private FracturedJson() {
    }

    /** Format a DOM element using FracturedJson with default options. */
    public static String fracturedJson(DomElement x) {
        return fracturedJson(x, new FracturedJsonOptions());
    }

    /** Format a DOM element using FracturedJson with custom options. */
    public static String fracturedJson(DomElement x, FracturedJsonOptions options) {
        FracturedJsonBuilder sb = new FracturedJsonBuilder(options);
        sb.append(x);
        return sb.str();
    }

    /** Format a DOM array using FracturedJson with default options. */
    public static String fracturedJson(DomArray x) {
        return fracturedJson(x, new FracturedJsonOptions());
    }

    /** Format a DOM array using FracturedJson with custom options. */
    public static String fracturedJson(DomArray x, FracturedJsonOptions options) {
        FracturedJsonBuilder sb = new FracturedJsonBuilder(options);
        sb.append(x);
        return sb.str();
    }

    /** Format a DOM object using FracturedJson with default options. */
    public static String fracturedJson(DomObject x) {
        return fracturedJson(x, new FracturedJsonOptions());
    }

    /** Format a DOM object using FracturedJson with custom options. */
    public static String fracturedJson(DomObject x, FracturedJsonOptions options) {
        FracturedJsonBuilder sb = new FracturedJsonBuilder(options);
        sb.append(x);
        return sb.str();
    }

    /**
     * Format a JSON string using FracturedJson with default options.
     *
     * <p>This parses the string and reformats it. If parsing fails (the input is not valid JSON),
     * the original string is returned unchanged.
     */
    public static String fracturedJsonString(String jsonStr) {
        return fracturedJsonString(jsonStr, new FracturedJsonOptions());
    }

    /**
     * Format a JSON string using FracturedJson with custom options.
     *
     * <p>This parses the string and reformats it. If parsing fails (the input is not valid JSON),
     * the original string is returned unchanged.
     */
    public static String fracturedJsonString(String jsonStr, FracturedJsonOptions options) {
        try (DomParser parser = new DomParser()) {
            DomElement doc = parser.parse(jsonStr.getBytes(StandardCharsets.UTF_8));
            return fracturedJson(doc, options);
        } catch (SimdjsonError e) {
            // A parse failure returns the original string (mirrors C++ fractured_json_string).
            return jsonStr;
        }
    }
}