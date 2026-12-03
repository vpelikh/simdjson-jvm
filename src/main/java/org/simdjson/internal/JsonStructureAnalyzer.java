package org.simdjson.internal;

import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.ElementType;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.dom.KeyValuePair;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Analyzes JSON structure to compute metrics for formatting decisions.
 *
 * <p>1:1 port of the C++ {@code simdjson::internal::structure_analyzer}
 * ({@code internal/json_structure_analyzer.h} and its implementation in
 * {@code dom/fractured_json-inl.h}).
 *
 * <p>The analyzer performs a single pass over the DOM to compute:
 * <ul>
 *   <li>Complexity (nesting depth)</li>
 *   <li>Estimated inline length</li>
 *   <li>Array uniformity / table columns for table detection</li>
 * </ul>
 * Metrics are stored hierarchically with child metrics embedded in parent metrics,
 * enabling efficient lookup during formatting without address-based caching.
 */
public final class JsonStructureAnalyzer {

    private FracturedJsonOptions currentOpts;

    /** Workspace reused while sizing numbers, so measuring a column allocates nothing. */
    private final ToChars.Scratch sizeScratch = ToChars.scratch();

    /** Default constructor. */
    public JsonStructureAnalyzer() {
    }

    /**
     * Analyze a DOM element and compute metrics.
     *
     * @param elem the element to analyze
     * @param opts formatting options that affect metric computation
     * @return metrics for the root element (with child metrics embedded)
     */
    public ElementMetrics analyze(DomElement elem, FracturedJsonOptions opts) {
        this.currentOpts = opts;
        return analyzeElement(elem, 0);
    }

    /** Clear state. */
    public void clear() {
        this.currentOpts = null;
    }

    /**
     * Analyze an array element directly (for standalone array formatting).
     */
    public ElementMetrics analyzeArray(DomArray arr, FracturedJsonOptions opts) {
        this.currentOpts = opts;
        return analyzeArray(arr, 0);
    }

    /**
     * Analyze an object element directly (for standalone object formatting).
     */
    public ElementMetrics analyzeObject(DomObject obj, FracturedJsonOptions opts) {
        this.currentOpts = opts;
        return analyzeObject(obj, 0);
    }

    /**
     * Decide the layout for a value that starts its own line. Mirrors the C++
     * default {@code key_width = 0} of {@code structure_analyzer::decide_layout}.
     */
    public static LayoutMode decideLayout(ElementMetrics metrics, long depth,
                                          FracturedJsonOptions opts, boolean hasTrailingComma) {
        return decideLayout(metrics, depth, opts, hasTrailingComma, 0);
    }

    /**
     * Decide the layout at the given render depth. Kept out of analysis since the
     * same metrics can render inline or expanded at different depths.
     *
     * <p>{@code keyWidth} is the width of the key, the colon and its padding
     * written before the value on its first line (0 if the value has no key).
     *
     * <p>Mirrors C++ {@code structure_analyzer::decide_layout}.
     */
    public static LayoutMode decideLayout(ElementMetrics metrics, long depth,
                                          FracturedJsonOptions opts, boolean hasTrailingComma,
                                          long keyWidth) {
        if (metrics.childCount == 0) {
            return LayoutMode.SINGLE_LINE;
        }

        boolean depthAllowsInlineOrCompact = depth > opts.getAlwaysExpandDepth();
        boolean depthAllowsTable = depth >= opts.getAlwaysExpandDepth();

        // Check inline feasibility
        long reservedWidth = depth * opts.getIndentSpaces() + keyWidth
                + (hasTrailingComma ? 1 : 0);
        if (depthAllowsInlineOrCompact && metrics.canInline
                && metrics.estimatedInlineLen + reservedWidth <= opts.getMaxTotalLineLength()) {
            return LayoutMode.SINGLE_LINE;
        }

        // Rows (table's or compact multiline's) render one level deeper than the
        // array itself.
        long rowIndentWidth = (depth + 1) * opts.getIndentSpaces();

        // Check compact multiline.
        // For uniform arrays fall back to table if we would have to flatten any formatting.
        boolean compactMultilineEnabled = opts.isEnableCompactMultiline()
                && metrics.complexity <= opts.getMaxCompactArrayComplexity() + 1
                && metrics.childCount >= opts.getMinCompactArrayRowItems();
        if (depthAllowsInlineOrCompact && compactMultilineEnabled) {
            boolean aligned = metrics.isUniformArray;
            long commaWidth = opts.isCommaPadding() ? 2 : 1;
            long avgItemWidth;
            if (aligned) {
                avgItemWidth = metrics.tableRowWidthFull + commaWidth;
            } else {
                long sum = 0;
                for (ElementMetrics child : metrics.children) {
                    sum += child.estimatedInlineLen;
                }
                avgItemWidth = commaWidth + sum / metrics.childCount;
            }

            long rowPackSpace = (rowIndentWidth >= opts.getMaxTotalLineLength())
                    ? 0 : opts.getMaxTotalLineLength() - rowIndentWidth;
            if (avgItemWidth * opts.getMinCompactArrayRowItems() <= rowPackSpace) {
                return LayoutMode.COMPACT_MULTILINE;
            }
        }

        // Check Table mode
        if (depthAllowsTable && opts.isEnableTableFormat()
                && metrics.isUniformArray
                && metrics.tableRowWidth + 1 + rowIndentWidth <= opts.getMaxTotalLineLength()) {
            return LayoutMode.TABLE;
        }

        return LayoutMode.EXPANDED;
    }

    // ------------------------------------------------------------------
    // Recursive analysis
    // ------------------------------------------------------------------

    private ElementMetrics analyzeElement(DomElement elem, long depth) {
        switch (elem.type()) {
            case ARRAY:
                return analyzeArray(elem.getArray(), depth);
            case OBJECT:
                return analyzeObject(elem.getObject(), depth);
            default:
                return analyzeScalar(elem);
        }
    }

    private ElementMetrics analyzeScalar(DomElement elem) {
        ElementMetrics metrics = new ElementMetrics();
        metrics.complexity = 0;
        metrics.childCount = 0;
        metrics.canInline = true;

        switch (elem.type()) {
            case STRING:
                metrics.estimatedInlineLen = estimateStringLength(elem.getString());
                break;
            case INT64:
                metrics.estimatedInlineLen = estimateNumberLength(elem.getInt64());
                break;
            case UINT64:
                metrics.estimatedInlineLen = estimateNumberLengthUnsigned(elem.getUint64());
                break;
            case DOUBLE:
                metrics.estimatedInlineLen = estimateNumberLength(elem.getDouble());
                break;
            case BIGINT:
                // Big integer stored as a raw token: its digits render verbatim.
                metrics.estimatedInlineLen = elem.getBigint().length();
                break;
            case BOOL:
                metrics.estimatedInlineLen = elem.getBool() ? 4 : 5; // "true" or "false"
                break;
            case NULL_VALUE:
                metrics.estimatedInlineLen = 4; // "null"
                break;
            default:
                break;
        }
        return metrics;
    }

    private ElementMetrics analyzeArray(DomArray arr, long depth) {
        ElementMetrics metrics = new ElementMetrics();
        metrics.complexity = 1; // At least 1 for being an array
        metrics.estimatedInlineLen = 2; // "[]"
        metrics.childCount = 0;

        long maxChildComplexity = 0;
        boolean first = true;

        for (DomElement child : arr) {
            if (!first) {
                // ", " or "," depending on comma_padding; always counting the
                // space expanded inline containers that really fit (C++
                // structure_analyzer::analyze_array).
                metrics.estimatedInlineLen += currentOpts.isCommaPadding() ? 2 : 1;
            }
            first = false;

            ElementMetrics childMetrics = analyzeElement(child, depth + 1);
            metrics.estimatedInlineLen += childMetrics.estimatedInlineLen;
            maxChildComplexity = Math.max(maxChildComplexity, childMetrics.complexity);
            metrics.childCount++;
            metrics.children.add(childMetrics);
        }

        // Complexity is 1 + max child complexity
        metrics.complexity = 1 + maxChildComplexity;

        // Bracket padding "[ 1, 2 ]" vs "[1, 2]"
        boolean useBracketPadding = (maxChildComplexity >= 1)
                ? currentOpts.isNestedBracketPadding() : currentOpts.isSimpleBracketPadding();
        if (useBracketPadding && metrics.childCount > 0) {
            metrics.estimatedInlineLen += 2;
        }

        // Check if can inline
        metrics.canInline = metrics.complexity <= currentOpts.getMaxInlineComplexity();

        // Check for uniform array (table formatting, or aligned compact multiline).
        boolean wantsTableColumns =
                (currentOpts.isEnableTableFormat()
                        && maxChildComplexity <= currentOpts.getMaxTableRowComplexity())
                        || (currentOpts.isEnableCompactMultiline()
                        && maxChildComplexity <= currentOpts.getMaxCompactArrayComplexity());
        if (wantsTableColumns) {
            metrics.isUniformArray = checkArrayUniformity(arr, metrics, depth);
        }

        return metrics;
    }

    private ElementMetrics analyzeObject(DomObject obj, long depth) {
        ElementMetrics metrics = new ElementMetrics();
        metrics.complexity = 1;
        metrics.estimatedInlineLen = 2; // "{}"
        metrics.childCount = 0;

        long maxChildComplexity = 0;
        boolean first = true;

        for (KeyValuePair field : obj) {
            if (!first) {
                // ", " or "," depending on comma_padding (C++
                // structure_analyzer::analyze_object).
                metrics.estimatedInlineLen += currentOpts.isCommaPadding() ? 2 : 1;
            }
            first = false;

            // Key length: quotes + key + colon (+ space when colon padding is on)
            metrics.estimatedInlineLen += estimateStringLength(field.key())
                    + (currentOpts.isColonPadding() ? 2 : 1);

            ElementMetrics childMetrics = analyzeElement(field.value(), depth + 1);
            metrics.estimatedInlineLen += childMetrics.estimatedInlineLen;
            maxChildComplexity = Math.max(maxChildComplexity, childMetrics.complexity);
            metrics.childCount++;
            metrics.children.add(childMetrics);
        }

        metrics.complexity = 1 + maxChildComplexity;

        // Bracket padding '{ "a": 1 }' vs '{"a": 1}'
        boolean useBracketPadding = (maxChildComplexity >= 1)
                ? currentOpts.isNestedBracketPadding() : currentOpts.isSimpleBracketPadding();
        if (useBracketPadding && metrics.childCount > 0) {
            metrics.estimatedInlineLen += 2;
        }

        metrics.canInline = metrics.complexity <= currentOpts.getMaxInlineComplexity();

        return metrics;
    }

    // ------------------------------------------------------------------
    // Length estimation
    // ------------------------------------------------------------------

    /**
     * Estimate the inline length of a string, including its quotes and escaping.
     * Mirrors C++ {@code structure_analyzer::estimate_string_length}; public like
     * in C++ so the formatter can measure the key an inline object value shares
     * its line with.
     */
    public long estimateStringLength(String s) {
        // C++ walks raw UTF-8 bytes: a multi-byte character counts its encoded byte
        // length. Escapes must match JsonFormatUtils.appendEscape: '"' and '\\' and
        // the short control escapes take two characters, other control characters
        // render as six-character numeric unicode escapes.
        long len = 2; // quotes
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c < 0x80) {
                if (c == '"' || c == '\\') {
                    len += 2; // \" and \\ are two-character escapes
                } else if (c < 0x20) {
                    len += switch (c) {
                        case '\b', '\f', '\n', '\r', '\t' -> 2; // \b \f \n \r \t
                        default -> 6; // six-character numeric escape for other control chars
                    };
                } else {
                    len += 1;
                }
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < n
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                len += 4; // one code point encoded as 4 UTF-8 bytes
                i += 2;
            } else if (c < 0x800) {
                len += 2;
                i++;
            } else {
                len += 3;
                i++;
            }
        }
        return len;
    }

    /**
     * Estimate the rendered length of a double. Must match
     * {@link org.simdjson.builder.FracturedJsonBuilder}'s scalar writer, which
     * serializes finite values with {@link ToChars#toChars(double)} (shortest
     * round-trip); a {@code %.17g}-style estimate over-counted (0.1 becomes
     * "0.10000000000000001", 19 chars, vs the emitted "0.1"), which misaligned
     * double columns in table formatting the same way escaped control
     * characters did before the {@code estimate_string_length} fix.
     *
     * <p>The width comes from {@link ToChars#canonicalLength(double)}, which sizes the same
     * canonical text without building it: this runs once per number while a document is being
     * measured, long before any of those numbers are known to need text at all.
     */
    long estimateNumberLength(double d) {
        if (!Double.isFinite(d)) {
            // SIMDJSON_ENABLE_NAN_INF defaults to 0, so invalid numbers render as "null".
            return 4; // "null" for invalid numbers
        }
        return ToChars.canonicalLength(d, sizeScratch);
    }

    long estimateNumberLength(long i) {
        if (i == 0) {
            return 1;
        }
        if (i == Long.MIN_VALUE) {
            return 20; // "-9223372036854775808" is 20 characters
        }
        long len = i < 0 ? 1 : 0; // negative sign
        long absVal = i < 0 ? -i : i;
        while (absVal > 0) {
            len++;
            absVal /= 10;
        }
        return len;
    }

    long estimateNumberLengthUnsigned(long u) {
        // u holds the raw 64-bit pattern of an unsigned value.
        return Long.toUnsignedString(u).length();
    }

    // ------------------------------------------------------------------
    // Uniformity / table columns
    // ------------------------------------------------------------------

    /**
     * Check if an array contains uniformly-shaped rows suitable for table formatting,
     * filling in {@code metrics.tableColumns} and the related widths.
     *
     * <p>Mirrors C++ {@code structure_analyzer::check_array_uniformity}.
     */
    private boolean checkArrayUniformity(DomArray arr, ElementMetrics metrics, long depth) {
        List<TableValue> values = new ArrayList<>();
        int rowIdx = 0;
        for (DomElement elem : arr) {
            ElementMetrics rowMetrics = (rowIdx < metrics.children.size())
                    ? metrics.children.get(rowIdx) : null;
            values.add(new TableValue(elem, rowMetrics));
            rowIdx++;
        }

        buildTableColumns(values, metrics.tableColumns);
        if (metrics.tableColumns.isEmpty()) {
            // Not uniformly object or array. Check for uniform scalar
            TypeAndWidth cw = classifyAndMeasure(values);
            if (cw.type != TableColumnType.NUMBER && cw.type != TableColumnType.SIMPLE) {
                return false;
            }
            metrics.scalarColumnType = cw.type;
            metrics.tableRowWidth = cw.maxWidth;
            metrics.tableRowWidthFull = cw.maxWidth;
            return true;
        }

        metrics.tableRowWidthFull = computeColumnsWidth(metrics.tableColumns);

        long rowIndentWidth = (depth + 1) * currentOpts.getIndentSpaces();
        long budget = (rowIndentWidth + 1 >= currentOpts.getMaxTotalLineLength())
                ? 0 : currentOpts.getMaxTotalLineLength() - rowIndentWidth - 1;

        long width = metrics.tableRowWidthFull;
        while (width > budget && flattenDeepestColumns(metrics.tableColumns)) {
            recomputeColumnWidths(metrics.tableColumns);
            width = computeColumnsWidth(metrics.tableColumns);
        }

        metrics.tableRowWidth = width;
        return true;
    }

    private static TableColumnType classifyTableValue(ElementType type) {
        return switch (type) {
            case OBJECT -> TableColumnType.OBJECT;
            case ARRAY -> TableColumnType.ARRAY;
            case INT64, UINT64, DOUBLE, BIGINT -> TableColumnType.NUMBER;
            case NULL_VALUE -> TableColumnType.UNKNOWN;
            default -> TableColumnType.SIMPLE; // string, bool
        };
    }

    /** Find the common type across a set of sibling values and the widest of their rendered lengths. */
    private static TypeAndWidth classifyAndMeasure(List<TableValue> values) {
        TableColumnType common = TableColumnType.UNKNOWN;
        long maxWidth = 0;
        for (TableValue v : values) {
            TableColumnType t = classifyTableValue(v.elem.type());
            if (t != TableColumnType.UNKNOWN) {
                if (common == TableColumnType.UNKNOWN) {
                    common = t;
                } else if (t != common) {
                    common = TableColumnType.MIXED;
                }
            }
            if (v.metrics != null) {
                maxWidth = Math.max(maxWidth, v.metrics.estimatedInlineLen);
            }
        }
        return new TypeAndWidth(common, maxWidth);
    }

    /** Recursively build table columns for a set of rows (object fields or array positions). */
    private void buildTableColumns(List<TableValue> values, List<TableColumn> outColumns) {
        outColumns.clear();
        if (values.isEmpty()) {
            return;
        }

        TableColumnType common = TableColumnType.UNKNOWN;
        for (TableValue v : values) {
            TableColumnType t = classifyTableValue(v.elem.type());
            // Null cannot be projected into object or array columns. Keep these
            // values intact by falling back to ordinary value formatting.
            if (t == TableColumnType.UNKNOWN) {
                return;
            }
            if (common == TableColumnType.UNKNOWN) {
                common = t;
            } else if (t != common) {
                common = TableColumnType.MIXED;
                break;
            }
        }
        if (common != TableColumnType.OBJECT && common != TableColumnType.ARRAY) {
            return;
        }

        List<List<TableValue>> perColumnValues = new ArrayList<>();

        if (common == TableColumnType.OBJECT) {
            Map<String, Integer> columnIndex = new LinkedHashMap<>();
            // Last row (1-based) that filled each column, to detect duplicate keys.
            List<Integer> columnLastRow = new ArrayList<>();
            int row = 0;
            for (TableValue v : values) {
                if (v.elem.type() != ElementType.OBJECT) {
                    continue;
                }
                DomObject obj = v.elem.getObject();
                row++;

                int fieldIdx = 0;
                for (KeyValuePair field : obj) {
                    Integer existing = columnIndex.get(field.key());
                    int colIdx;
                    if (existing == null) {
                        colIdx = outColumns.size();
                        columnIndex.put(field.key(), colIdx);
                        TableColumn column = new TableColumn();
                        column.setKey(field.key());
                        column.setHasKey(true);
                        column.setKeyWidth(estimateStringLength(field.key()));
                        outColumns.add(column);
                        perColumnValues.add(new ArrayList<>());
                        columnLastRow.add(0);
                    } else {
                        colIdx = existing;
                    }
                    // A row with a duplicate key cannot be laid out as a table: each
                    // column holds one value per row, so the later duplicates would be
                    // lost. Returning no columns also disables the aligned compact
                    // multiline layout for this array, which needs the same columns.
                    if (columnLastRow.get(colIdx) == row) {
                        outColumns.clear();
                        return;
                    }
                    columnLastRow.set(colIdx, row);
                    ElementMetrics fieldMetrics = (v.metrics != null
                            && fieldIdx < v.metrics.children.size())
                            ? v.metrics.children.get(fieldIdx) : null;
                    perColumnValues.get(colIdx).add(new TableValue(field.value(), fieldMetrics));
                    fieldIdx++;
                }
            }
        } else { // array: columns by position
            for (TableValue v : values) {
                if (v.elem.type() != ElementType.ARRAY) {
                    continue;
                }
                DomArray subArr = v.elem.getArray();

                int idx = 0;
                for (DomElement item : subArr) {
                    if (outColumns.size() <= idx) {
                        outColumns.add(new TableColumn());
                        perColumnValues.add(new ArrayList<>());
                    }
                    ElementMetrics itemMetrics = (v.metrics != null && idx < v.metrics.children.size())
                            ? v.metrics.children.get(idx) : null;
                    perColumnValues.get(idx).add(new TableValue(item, itemMetrics));
                    idx++;
                }
            }
        }

        for (int i = 0; i < outColumns.size(); i++) {
            TableColumn column = outColumns.get(i);
            TypeAndWidth cw = classifyAndMeasure(perColumnValues.get(i));
            column.setType(cw.type);
            column.setPlainWidth(cw.maxWidth);

            if (cw.type == TableColumnType.OBJECT || cw.type == TableColumnType.ARRAY) {
                buildTableColumns(perColumnValues.get(i), column.children());
            }

            column.setWidth(column.children().isEmpty()
                    ? cw.maxWidth : computeColumnsWidth(column.children()));
        }
    }

    /** Rendered width of a row, given each column's current width. */
    private long computeColumnsWidth(List<TableColumn> columns) {
        long width = 2; // "{}" or "[]"
        boolean pad = TableColumn.rowIsNested(columns)
                ? currentOpts.isNestedBracketPadding() : currentOpts.isSimpleBracketPadding();
        if (pad) {
            width += 2;
        }

        for (TableColumn col : columns) {
            if (col.hasKey()) {
                width += col.keyWidth();
                width += currentOpts.isColonPadding() ? 2 : 1;
            }
            width += col.width();
        }
        if (columns.size() > 1) {
            width += (long) (columns.size() - 1) * (currentOpts.isCommaPadding() ? 2 : 1);
        }
        return width;
    }

    /** Height of a column's recursion (0 = leaf). */
    private static long columnHeight(TableColumn column) {
        long height = 0;
        for (TableColumn child : column.children()) {
            height = Math.max(height, columnHeight(child));
        }
        return column.children().isEmpty() ? 0 : height + 1;
    }

    /** Flatten the deepest columns of the table. */
    private static boolean flattenDeepestColumns(List<TableColumn> columns) {
        long maxHeight = 0;
        for (TableColumn col : columns) {
            maxHeight = Math.max(maxHeight, columnHeight(col));
        }

        boolean changed = false;
        for (TableColumn col : columns) {
            if (columnHeight(col) != maxHeight || maxHeight == 0) {
                continue;
            }
            if (maxHeight == 1) {
                col.children().clear();
                col.setWidth(col.plainWidth());
                changed = true;
            } else {
                changed |= flattenDeepestColumns(col.children());
            }
        }
        return changed;
    }

    /** Bottom-up refresh of column widths after {@link #flattenDeepestColumns}. */
    private void recomputeColumnWidths(List<TableColumn> columns) {
        for (TableColumn col : columns) {
            if (!col.children().isEmpty()) {
                recomputeColumnWidths(col.children());
                col.setWidth(computeColumnsWidth(col.children()));
            }
        }
    }

    /** A DOM value paired with its (possibly null) metrics, mirroring C++ value/metrics pairs. */
    private record TableValue(DomElement elem, ElementMetrics metrics) {
    }

    /** Result of {@link #classifyAndMeasure}: the common type and widest rendered length. */
    private record TypeAndWidth(TableColumnType type, long maxWidth) {
    }
}
