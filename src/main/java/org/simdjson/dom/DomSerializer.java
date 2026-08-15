package org.simdjson.dom;

import org.simdjson.internal.JsonFormatUtils;
import org.simdjson.internal.TapeRef;
import org.simdjson.internal.TapeType;

/**
 * Re-serializes DOM tape entries back to their JSON text form.
 *
 * <p>Port of the C++ {@code simdjson::internal::string_builder} and its two formatters
 * ({@code mini_formatter} and {@code pretty_formatter}) from {@code dom/serialization.h} and
 * {@code dom/serialization-inl.h}. In C++ that builder is a {@code friend} of {@code dom::element}
 * and walks {@code element.tape} (an {@code internal::tape_ref}) directly; this class plays the
 * same role and lives next to the DOM types so it can read their package-private
 * {@link DomElement#tape()} handle without exposing it.
 *
 * <p>{@link #append(StringBuilder, TapeRef, boolean, int)} walks the tape iteratively with the
 * upstream {@code is_object[]} stack and {@code MAX_DEPTH = 16} recursion guard. The {@code pretty}
 * flag selects the formatter, exactly like the C++ template parameter: {@code mini_formatter}
 * produces compact (minified) JSON, while {@code pretty_formatter} inserts newlines, indentation
 * and a space after object keys. {@link #append(StringBuilder, DomArray, boolean, int)} and
 * {@link #append(StringBuilder, DomObject, boolean, int)} mirror the recursive C++
 * {@code append(array)} / {@code append(object)} overloads.
 */
final class DomSerializer {

    /** Maximum depth before the iterative walk recurses (upstream {@code MAX_DEPTH}). */
    private static final int MAX_DEPTH = 16;

    /** Default indentation width for {@code pretty_formatter} (upstream {@code indent_step}). */
    private static final int DEFAULT_INDENT_STEP = 4;

    private DomSerializer() {
        // static utility
    }

    // ------------------------------------------------------------------
    // Public entry points (mirror to_string / minify and prettify)
    // ------------------------------------------------------------------

    /**
     * Serialize an element to a compact (minified) JSON string. Mirrors C++ {@code to_string} /
     * {@code minify} with the {@code mini_formatter}.
     *
     * @param value the element
     * @return the JSON text
     */
    static String toJsonString(DomElement value) {
        return render(value, false, DEFAULT_INDENT_STEP);
    }

    /**
     * Serialize an array to a compact (minified) JSON string.
     *
     * @param value the array
     * @return the JSON text
     */
    static String toJsonString(DomArray value) {
        return render(value, false, DEFAULT_INDENT_STEP);
    }

    /**
     * Serialize an object to a compact (minified) JSON string, preserving duplicate keys.
     *
     * @param value the object
     * @return the JSON text
     */
    static String toJsonString(DomObject value) {
        return render(value, false, DEFAULT_INDENT_STEP);
    }

    /**
     * Pretty-print an element with indentation. Mirrors C++ {@code prettify} with the
     * {@code pretty_formatter} (indent step 4).
     *
     * @param value the element
     * @return the indented JSON text
     */
    static String prettify(DomElement value) {
        return render(value, true, DEFAULT_INDENT_STEP);
    }

    /**
     * Pretty-print an array with indentation.
     *
     * @param value the array
     * @return the indented JSON text
     */
    static String prettify(DomArray value) {
        return render(value, true, DEFAULT_INDENT_STEP);
    }

    /**
     * Pretty-print an object with indentation.
     *
     * @param value the object
     * @return the indented JSON text
     */
    static String prettify(DomObject value) {
        return render(value, true, DEFAULT_INDENT_STEP);
    }

    private static String render(DomElement value, boolean pretty, int indentStep) {
        StringBuilder sb = new StringBuilder(64);
        append(sb, value.tape(), pretty, indentStep);
        return sb.toString();
    }

    private static String render(DomArray value, boolean pretty, int indentStep) {
        StringBuilder sb = new StringBuilder(64);
        append(sb, value, pretty, indentStep);
        return sb.toString();
    }

    private static String render(DomObject value, boolean pretty, int indentStep) {
        StringBuilder sb = new StringBuilder(64);
        append(sb, value, pretty, indentStep);
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Iterative tape walk (string_builder::append(element))
    // ------------------------------------------------------------------

    /**
     * Append the JSON text of the element rooted at {@code root} to {@code sb}.
     *
     * <p>1:1 port of the C++ {@code string_builder::append(element)}: it walks the tape with an
     * explicit depth stack, calls the formatter hooks ({@code print_newline}, {@code print_indents},
     * {@code print_space}) and only recurses through {@link #append(StringBuilder, DomArray, boolean, int)}
     * / {@link #append(StringBuilder, DomObject, boolean, int)} once {@link #MAX_DEPTH} is exceeded.
     *
     * @param sb the destination
     * @param root the tape reference of the element's first entry
     * @param pretty {@code true} for {@code pretty_formatter}, {@code false} for {@code mini_formatter}
     * @param indentStep spaces per indentation level (used only when {@code pretty})
     */
    static void append(StringBuilder sb, TapeRef root, boolean pretty, int indentStep) {
        Document doc = root.doc();
        long idx = root.jsonIndex();
        int depth = 0;
        boolean[] isObject = new boolean[MAX_DEPTH];
        isObject[0] = false;
        boolean afterValue = false;

        for (;;) {
            TapeRef iter = new TapeRef(doc, idx);
            if (afterValue) {
                // print commas after each value
                sb.append(pretty ? ",\n" : ",");
            }
            if (pretty) {
                printIndents(sb, depth, indentStep);
            }
            if (isObject[depth]) {
                // The object key is a STRING tape entry; print escaped key + ':' (+ ' ').
                JsonFormatUtils.writeStringEscaped(sb, iter.getString());
                sb.append(pretty ? ": " : ":");
                idx = iter.jsonIndex() + 1;
                iter = new TapeRef(doc, idx);
            }
            switch (iter.tapeRefType()) {
                case START_ARRAY: {
                    int startIndex = (int) idx;
                    depth++;
                    if (depth >= MAX_DEPTH) {
                        // Too deep: recurse and jump to just before the ']'.
                        append(sb, new DomArray(new TapeRef(doc, startIndex)), pretty, indentStep);
                        idx = iter.matchingBraceIndex() - 1;
                        depth--;
                        break;
                    }
                    sb.append('[');
                    idx = idx + 1;
                    if (new TapeRef(doc, idx).tapeRefType() == TapeType.END_ARRAY) {
                        // empty [] (avoid coming back around and printing a comma)
                        sb.append(']');
                        depth--;
                        break;
                    }
                    isObject[depth] = false;
                    afterValue = false;
                    if (pretty) {
                        sb.append('\n');
                    }
                    continue;
                }
                case START_OBJECT: {
                    int startIndex = (int) idx;
                    depth++;
                    if (depth >= MAX_DEPTH) {
                        append(sb, new DomObject(new TapeRef(doc, startIndex)), pretty, indentStep);
                        idx = iter.matchingBraceIndex() - 1;
                        depth--;
                        break;
                    }
                    sb.append('{');
                    idx = idx + 1;
                    if (new TapeRef(doc, idx).tapeRefType() == TapeType.END_OBJECT) {
                        sb.append('}');
                        depth--;
                        break;
                    }
                    isObject[depth] = true;
                    afterValue = false;
                    if (pretty) {
                        sb.append('\n');
                    }
                    continue;
                }
                case STRING:
                    JsonFormatUtils.writeStringEscaped(sb, iter.getString());
                    break;
                case BIGINT:
                    // Big integer stored as a string: output raw digits, no quotes.
                    sb.append(iter.getString());
                    break;
                case INT64:
                    JsonFormatUtils.appendNumber(sb, iter.nextLong());
                    idx++; // numbers take two tape slots
                    break;
                case UINT64:
                    JsonFormatUtils.appendNumberUnsigned(sb, iter.nextLong());
                    idx++; // numbers take two tape slots
                    break;
                case DOUBLE:
                    JsonFormatUtils.appendNumber(sb, iter.nextDouble());
                    idx++; // numbers take two tape slots
                    break;
                case TRUE_VALUE:
                    sb.append("true");
                    break;
                case FALSE_VALUE:
                    sb.append("false");
                    break;
                case NULL_VALUE:
                    sb.append("null");
                    break;
                case END_ARRAY:
                case END_OBJECT:
                case ROOT:
                default:
                    throw new IllegalStateException("unreachable tape type " + iter.tapeRefType());
            }
            idx++;
            afterValue = true;

            // Handle multiple ends in a row.
            while (depth != 0) {
                TapeRef e = new TapeRef(doc, idx);
                TapeType t = e.tapeRefType();
                if (t != TapeType.END_ARRAY && t != TapeType.END_OBJECT) {
                    break;
                }
                if (pretty) {
                    sb.append('\n');
                   
                }
                depth--;
                if (pretty) {
                    printIndents(sb, depth, indentStep);
                }
                if (t == TapeType.END_ARRAY) {
                    sb.append(']');
                } else {
                    sb.append('}');
                }
                idx++;
            }

            if (depth == 0) {
                if (pretty) {
                    sb.append('\n');
                }
                return; // done (upstream exits the do-while)
            }
        }
    }

    /** {@code pretty_formatter::print_indents}: indent step times depth spaces. */
    private static void printIndents(StringBuilder sb, int depth, int indentStep) {
        if (indentStep <= 0) {
            return;
        }
        for (long i = 0; i < (long) indentStep * depth; i++) {
            sb.append(' ');
        }
    }

    /**
     * Append a whole array using its public iteration API. Mirrors C++ {@code append(array)}.
     *
     * @param sb the destination
     * @param value the array
     * @param pretty whether to pretty-print
     * @param indentStep spaces per indentation level
     */
    static void append(StringBuilder sb, DomArray value, boolean pretty, int indentStep) {
        sb.append('[');
        boolean first = true;
        for (DomElement e : value) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            append(sb, e.tape(), pretty, indentStep);
        }
        sb.append(']');
    }

    /**
     * Append a whole object using its public iteration API, preserving duplicate keys and field
     * order. Mirrors C++ {@code append(object)}.
     *
     * @param sb the destination
     * @param value the object
     * @param pretty whether to pretty-print
     * @param indentStep spaces per indentation level
     */
    static void append(StringBuilder sb, DomObject value, boolean pretty, int indentStep) {
        sb.append('{');
        boolean first = true;
        for (KeyValuePair pair : value) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            JsonFormatUtils.writeStringEscaped(sb, pair.key());
            // C++ append(object) uses format.key() only (no print_space), so even in pretty mode
            // this rarely-taken recursion path prints "key:value" without a space, and without
            // newlines/indents.
            sb.append(':');
            append(sb, pair.value().tape(), pretty, indentStep);
        }
        sb.append('}');
    }
}