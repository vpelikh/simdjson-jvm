package org.simdjson.builder;

import org.simdjson.dom.DomArray;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomObject;
import org.simdjson.dom.ElementType;
import org.simdjson.dom.FracturedJsonOptions;
import org.simdjson.dom.KeyValuePair;
import org.simdjson.dom.NumberListAlignment;
import org.simdjson.internal.ElementMetrics;
import org.simdjson.internal.FracturedFormatter;
import org.simdjson.internal.JsonStructureAnalyzer;
import org.simdjson.internal.LayoutMode;
import org.simdjson.internal.TableColumn;
import org.simdjson.internal.TableColumnType;

import java.util.ArrayList;
import java.util.List;

/**
 * A builder that formats a parsed DOM element into "fractured" JSON.
 *
 * <p>Port of the C++ {@code fractured_string_builder}
 * ({@code dom/fractured_json-inl.h}). FracturedJson produces human-readable yet
 * compact JSON output by intelligently choosing between different layout
 * strategies (inline, compact multiline, table, expanded) based on content
 * complexity, length, and structure similarity.
 *
 * <p>Formatting happens in two passes: analyze the structure to compute
 * {@link ElementMetrics}, then format using those metrics to drive layout
 * decisions.
 */
public final class FracturedJsonBuilder {

    private final FracturedFormatter format;
    private final JsonStructureAnalyzer analyzer;
    private final FracturedJsonOptions options;

    /**
     * Create a builder with default fractured JSON options.
     */
    public FracturedJsonBuilder() {
        this(new FracturedJsonOptions());
    }

    /**
     * Create a builder with the given options.
     */
    public FracturedJsonBuilder(FracturedJsonOptions opts) {
        this.format = new FracturedFormatter(opts);
        this.analyzer = new JsonStructureAnalyzer();
        this.options = opts;
    }

    /** Append a DOM element with fractured formatting. */
    public void append(DomElement value) {
        ElementMetrics rootMetrics = analyzer.analyze(value, options);
        formatElement(value, rootMetrics, 0, false, 0);
    }

    /** Append a DOM array with fractured formatting. */
    public void append(DomArray value) {
        ElementMetrics metrics = analyzer.analyzeArray(value, options);
        formatArray(value, metrics, 0, false, 0);
    }

    /** Append a DOM object with fractured formatting. */
    public void append(DomObject value) {
        ElementMetrics metrics = analyzer.analyzeObject(value, options);
        formatObject(value, metrics, 0, false, 0);
    }

    /** Clear the builder. */
    public void clear() {
        format.clear();
        analyzer.clear();
    }

    /** The formatted string. */
    public String str() {
        return format.str();
    }

    @Override
    public String toString() {
        return str();
    }

    // ------------------------------------------------------------------
    // Element formatting
    // ------------------------------------------------------------------

    private void formatElement(DomElement elem, ElementMetrics metrics, long depth,
                               boolean hasTrailingComma, long keyWidth) {
        switch (elem.type()) {
            case ARRAY -> formatArray(elem.getArray(), metrics, depth, hasTrailingComma, keyWidth);
            case OBJECT -> formatObject(elem.getObject(), metrics, depth, hasTrailingComma, keyWidth);
            default -> formatScalar(elem);
        }
    }

    /**
     * Write an element on a single line, whatever its depth. Mirrors C++
     * {@code fractured_string_builder::format_element_inline}: the children of an
     * inline value are written inline as well. Going through formatElement() would
     * let decideLayout() pick another layout for them (e.g. at a depth not past
     * alwaysExpandDepth), which a single line cannot show: it would only add table
     * padding and drop the comma padding.
     */
    private void formatElementInline(DomElement elem, ElementMetrics metrics) {
        switch (elem.type()) {
            case ARRAY -> formatArrayInline(elem.getArray(), metrics);
            case OBJECT -> formatObjectInline(elem.getObject(), metrics);
            default -> formatScalar(elem);
        }
    }

    // ------------------------------------------------------------------
    // Arrays
    // ------------------------------------------------------------------

    private void formatArray(DomArray arr, ElementMetrics metrics, long depth,
                             boolean hasTrailingComma, long keyWidth) {
        LayoutMode layout = JsonStructureAnalyzer.decideLayout(metrics, depth, options,
                hasTrailingComma, keyWidth);
        switch (layout) {
            case SINGLE_LINE -> formatArrayInline(arr, metrics);
            case COMPACT_MULTILINE -> formatArrayCompactMultiline(arr, metrics, depth);
            case TABLE -> formatArrayAsTable(arr, metrics, depth);
            default -> formatArrayExpanded(arr, metrics, depth);
        }
    }

    /** Format an array inline: {@code [1, 2, 3]}. */
    private void formatArrayInline(DomArray arr, ElementMetrics metrics) {
        LayoutMode prev = format.getLayoutMode();
        format.setLayoutMode(LayoutMode.SINGLE_LINE);

        format.startArray();

        boolean first = true;
        boolean empty = true;
        int childIdx = 0;
        for (DomElement elem : arr) {
            empty = false;
            if (!first) {
                format.comma();
                if (options.isCommaPadding()) {
                    format.printSpace();
                }
            } else if (bracketPaddingFor(metrics)) {
                format.printSpace();
            }
            first = false;
            formatElementInline(elem, metrics.childAt(childIdx));
            childIdx++;
        }

        if (bracketPaddingFor(metrics) && !empty) {
            format.printSpace();
        }
        format.endArray();

        format.setLayoutMode(prev);
    }

    /** Format an array with compact multiline: multiple items per line. */
    private void formatArrayCompactMultiline(DomArray arr, ElementMetrics metrics, long depth) {
        if (metrics.isUniformArray) {
            formatArrayCompactMultilineAligned(arr, metrics, depth);
            return;
        }

        format.startArray();
        format.printNewline();
        format.printIndents(depth + 1);

        boolean first = true;
        boolean prevItemWasExpanded = false;
        int childIdx = 0;

        for (DomElement elem : arr) {
            ElementMetrics childMetrics = metrics.childAt(childIdx);
            boolean isLast = (childIdx + 1 == metrics.childCount);

            if (!first) {
                format.comma();
                format.trackLineLength(1);

                // Check if we should break to new line. Staying on this line also
                // takes the padding space before the item and the comma after it.
                long upcomingLength = childMetrics.estimatedInlineLen
                        + (options.isCommaPadding() ? 1 : 0)
                        + (isLast ? 0 : 1);
                if (prevItemWasExpanded
                        || format.shouldBreakLine(upcomingLength)) {
                    format.printNewline();
                    format.printIndents(depth + 1);
                } else if (options.isCommaPadding()) {
                    format.printSpace();
                }
            }
            first = false;

            LayoutMode itemLayout =
                    JsonStructureAnalyzer.decideLayout(childMetrics, depth + 1, options, !isLast);
            boolean itemFits = itemLayout == LayoutMode.SINGLE_LINE;
            if (itemFits) {
                LayoutMode prev = format.getLayoutMode();
                format.setLayoutMode(LayoutMode.SINGLE_LINE);
                formatElement(elem, childMetrics, depth + 1, !isLast, 0);
                format.setLayoutMode(prev);
                format.trackLineLength(childMetrics.estimatedInlineLen);
            } else {
                formatElement(elem, childMetrics, depth + 1, !isLast, 0);
            }
            prevItemWasExpanded = !itemFits;

            childIdx++;
        }

        format.printNewline();
        format.printIndents(depth);
        format.endArray();
    }

    /**
     * Like {@link #formatArrayCompactMultiline}, but rows are cross-row aligned and
     * packed using a fixed per-row slot width.
     */
    private void formatArrayCompactMultilineAligned(DomArray arr, ElementMetrics metrics, long depth) {
        List<TableColumn> columns = metrics.tableColumns;

        format.startArray();
        format.printNewline();
        format.printIndents(depth + 1);

        long indentWidth = (depth + 1) * options.getIndentSpaces();
        long availableLineSpace = (indentWidth >= options.getMaxTotalLineLength())
                ? 0 : options.getMaxTotalLineLength() - indentWidth;
        long commaWidth = options.isCommaPadding() ? 2 : 1;
        long remainingLineSpace = availableLineSpace;

        boolean first = true;
        int childIdx = 0;

        for (DomElement elem : arr) {
            boolean needsComma = (childIdx + 1 < metrics.childCount);
            long spaceNeeded = metrics.tableRowWidthFull + (needsComma ? commaWidth : 0);

            if (!first) {
                if (remainingLineSpace < spaceNeeded) {
                    format.printNewline();
                    format.printIndents(depth + 1);
                    remainingLineSpace = availableLineSpace;
                } else if (options.isCommaPadding()) {
                    format.printSpace();
                }
            }
            first = false;

            ElementMetrics rowMetrics = metrics.childAt(childIdx);
            if (columns.isEmpty()) {
                formatTableScalarRow(elem, rowMetrics, metrics.tableRowWidthFull,
                        metrics.scalarColumnType);
            } else {
                formatTableRow(elem, rowMetrics, columns, depth + 1);
            }
            if (needsComma) {
                format.comma();
            }
            remainingLineSpace -= Math.min(remainingLineSpace, spaceNeeded);
            childIdx++;
        }

        format.printNewline();
        format.printIndents(depth);
        format.endArray();
    }

    /** Format an array as a table. */
    private void formatArrayAsTable(DomArray arr, ElementMetrics metrics, long depth) {
        if (!metrics.isUniformArray) {
            formatArrayExpanded(arr, metrics, depth);
            return;
        }
        List<TableColumn> columns = metrics.tableColumns;

        format.startArray();
        format.printNewline();

        boolean firstRow = true;
        int childIdx = 0;
        for (DomElement elem : arr) {
            if (!firstRow) {
                format.comma();
                format.printNewline();
            }
            firstRow = false;

            format.printIndents(depth + 1);

            ElementMetrics rowMetrics = metrics.childAt(childIdx);
            if (columns.isEmpty()) {
                formatTableScalarRow(elem, rowMetrics, metrics.tableRowWidth,
                        metrics.scalarColumnType);
            } else {
                formatTableRow(elem, rowMetrics, columns, depth + 1);
            }
            childIdx++;
        }

        format.printNewline();
        format.printIndents(depth);
        format.endArray();
    }

    /** Write one table row (dispatch by row kind). */
    private void formatTableRow(DomElement elem, ElementMetrics rowMetrics,
                                List<TableColumn> columns, long depth) {
        // Mirrors C++ format_table_row: a row whose type doesn't match simply prints nothing.
        if (elem.type() == ElementType.ARRAY) {
            formatTableArrayRow(elem.getArray(), rowMetrics, columns, depth);
        } else if (elem.type() == ElementType.OBJECT) {
            formatTableObjectRow(elem.getObject(), rowMetrics, columns, depth);
        }
    }

    /** Write one object row's columns. */
    private void formatTableObjectRow(DomObject obj, ElementMetrics rowMetrics,
                                      List<TableColumn> columns, long depth) {
        int numColumns = columns.size();
        boolean[] found = new boolean[numColumns];
        DomElement[] values = new DomElement[numColumns];
        ElementMetrics[] valueMetrics = new ElementMetrics[numColumns];

        for (int colIdx = 0; colIdx < numColumns; colIdx++) {
            int fieldIdx = 0;
            for (KeyValuePair field : obj) {
                if (field.key().equals(columns.get(colIdx).key())) {
                    found[colIdx] = true;
                    values[colIdx] = field.value();
                    valueMetrics[colIdx] = (fieldIdx < rowMetrics.children.size())
                            ? rowMetrics.children.get(fieldIdx) : null;
                    break;
                }
                fieldIdx++;
            }
        }

        boolean nested = TableColumn.rowIsNested(columns);
        boolean pad = nested ? options.isNestedBracketPadding() : options.isSimpleBracketPadding();
        format.startObject();
        if (pad) {
            format.printSpace();
        }
        formatTableRowColumns(columns, found, values, valueMetrics, depth);
        if (pad) {
            format.printSpace();
        }
        format.endObject();
    }

    /** Write one array row's columns. */
    private void formatTableArrayRow(DomArray arr, ElementMetrics rowMetrics,
                                     List<TableColumn> columns, long depth) {
        int numColumns = columns.size();
        boolean[] found = new boolean[numColumns];
        DomElement[] values = new DomElement[numColumns];
        ElementMetrics[] valueMetrics = new ElementMetrics[numColumns];

        int idx = 0;
        for (DomElement item : arr) {
            if (idx >= numColumns) {
                break;
            }
            found[idx] = true;
            values[idx] = item;
            valueMetrics[idx] = (idx < rowMetrics.children.size())
                    ? rowMetrics.children.get(idx) : null;
            idx++;
        }

        boolean nested = TableColumn.rowIsNested(columns);
        boolean pad = nested ? options.isNestedBracketPadding() : options.isSimpleBracketPadding();
        format.startArray();
        if (pad) {
            format.printSpace();
        }
        formatTableRowColumns(columns, found, values, valueMetrics, depth);
        if (pad) {
            format.printSpace();
        }
        format.endArray();
    }

    /** Write the columns of one table row, blank-padding absent values. */
    private void formatTableRowColumns(List<TableColumn> columns, boolean[] found,
                                       DomElement[] values, ElementMetrics[] valueMetrics,
                                       long depth) {
        int numColumns = columns.size();
        int lastPresentIdx = numColumns;
        for (int i = 0; i < numColumns; i++) {
            if (found[i]) {
                lastPresentIdx = i;
            }
        }

        long commaWidth = options.isCommaPadding() ? 2 : 1;

        for (int colIdx = 0; colIdx < numColumns; colIdx++) {
            TableColumn column = columns.get(colIdx);
            boolean isLastCol = (colIdx == numColumns - 1);

            if (found[colIdx]) {
                if (column.hasKey()) {
                    format.key(column.key());
                    if (options.isColonPadding()) {
                        format.printSpace();
                    }
                }

                boolean needsComma = !isLastCol && (colIdx < lastPresentIdx);

                if (!column.children().isEmpty()) {
                    // Recurses into this cell's own columns instead of a plain value; every
                    // row aligns those the same way (blank-padding missing ones), so the
                    // result is always exactly column.width wide with no padding needed
                    // afterward, unlike the leaf case below.
                    if (column.type() == TableColumnType.OBJECT) {
                        if (values[colIdx].type() == ElementType.OBJECT) {
                            formatTableObjectRow(values[colIdx].getObject(),
                                    ElementMetrics.of(valueMetrics[colIdx]), column.children(), depth);
                        }
                    } else {
                        if (values[colIdx].type() == ElementType.ARRAY) {
                            formatTableArrayRow(values[colIdx].getArray(),
                                    ElementMetrics.of(valueMetrics[colIdx]), column.children(), depth);
                        }
                    }
                    // value is already padded
                    if (needsComma) {
                        format.comma();
                        if (options.isCommaPadding()) {
                            format.printSpace();
                        }
                    }
                } else {
                    ElementMetrics vm = ElementMetrics.of(valueMetrics[colIdx]);
                    formatTableLeafValue(values[colIdx], vm, column.width(), column.type(), needsComma,
                            true);
                }

                if (!isLastCol && !needsComma) {
                    // Found, but no more real values follow: blank space where a comma would go.
                    for (long i = 0; i < commaWidth; i++) {
                        format.oneChar(' ');
                    }
                }
            } else {
                long slotWidth = column.width();
                if (column.hasKey()) {
                    slotWidth += column.keyWidth() + (options.isColonPadding() ? 2 : 1);
                }
                for (long i = 0; i < slotWidth; i++) {
                    format.oneChar(' ');
                }

                if (!isLastCol) {
                    for (long i = 0; i < commaWidth; i++) {
                        format.oneChar(' ');
                    }
                }
            }
        }
    }

    /** Whether commas for this column type go before the padding. */
    private boolean commaGoesBeforePadding(TableColumnType columnType) {
        return switch (options.getCommaPlacement()) {
            case BEFORE_PADDING -> true;
            case AFTER_PADDING -> false;
            case BEFORE_PADDING_EXCEPT_NUMBERS -> columnType != TableColumnType.NUMBER;
        };
    }

    /** Write a padded, width-aligned table leaf value. */
    private void formatTableLeafValue(DomElement elem, ElementMetrics vm, long width,
                                      TableColumnType columnType, boolean needsComma,
                                      boolean addCommaSpace) {
        boolean commaBeforePad = needsComma && commaGoesBeforePadding(columnType);
        boolean commaAfterPad = needsComma && !commaBeforePad;

        boolean rightAlign = columnType == TableColumnType.NUMBER
                && options.getNumberAlignment() == NumberListAlignment.RIGHT;

        long valueLen = vm.estimatedInlineLen;
        long leftPad = 0;
        long rightPad = 0;
        if (rightAlign) {
            leftPad = (width > valueLen) ? width - valueLen : 0;
            commaBeforePad = needsComma;
            commaAfterPad = false;
        } else {
            rightPad = (width > valueLen) ? width - valueLen : 0;
        }

        for (long i = 0; i < leftPad; i++) {
            format.oneChar(' ');
        }

        // The cell shares its line with the rest of the row: like the children of an
        // inline value, a container in a cell must be written inline, whatever its
        // complexity. Routing it through formatElement() let decideLayout pick another
        // layout that a single line cannot show, so the cell came out wider or narrower
        // than measured. Mirrors C++ format_table_leaf_value.
        formatElementInline(elem, vm);

        if (commaBeforePad) {
            format.comma();
        }
        for (long i = 0; i < rightPad; i++) {
            format.oneChar(' ');
        }
        if (commaAfterPad) {
            format.comma();
        }
        if (needsComma && addCommaSpace && options.isCommaPadding()) {
            format.printSpace();
        }
    }

    /** Write a single-column (scalar) table row. */
    private void formatTableScalarRow(DomElement elem, ElementMetrics rowMetrics, long width,
                                      TableColumnType columnType) {
        formatTableLeafValue(elem, rowMetrics, width, columnType,
                false, false);
    }

    /** Format an array expanded: one element per line. */
    private void formatArrayExpanded(DomArray arr, ElementMetrics metrics, long depth) {
        format.startArray();

        boolean empty = true;
        boolean first = true;
        int childIdx = 0;

        for (DomElement elem : arr) {
            empty = false;
            if (!first) {
                format.comma();
            }
            first = false;

            format.printNewline();
            format.printIndents(depth + 1);
            ElementMetrics childMetrics = metrics.childAt(childIdx);
            boolean isLast = (childIdx + 1 == metrics.childCount);
            formatElement(elem, childMetrics, depth + 1, !isLast, 0);
            childIdx++;
        }

        if (!empty) {
            format.printNewline();
            format.printIndents(depth);
        }
        format.endArray();
    }

    // ------------------------------------------------------------------
    // Objects
    // ------------------------------------------------------------------

    private void formatObject(DomObject obj, ElementMetrics metrics, long depth,
                              boolean hasTrailingComma, long keyWidth) {
        LayoutMode layout = JsonStructureAnalyzer.decideLayout(metrics, depth, options,
                hasTrailingComma, keyWidth);
        if (layout == LayoutMode.SINGLE_LINE) {
            formatObjectInline(obj, metrics);
        } else {
            formatObjectExpanded(obj, metrics, depth);
        }
    }

    /** Format an object inline: {@code {"a": 1, "b": 2}}. */
    private void formatObjectInline(DomObject obj, ElementMetrics metrics) {
        LayoutMode prev = format.getLayoutMode();
        format.setLayoutMode(LayoutMode.SINGLE_LINE);

        format.startObject();

        boolean empty = true;
        boolean first = true;
        int childIdx = 0;

        for (KeyValuePair field : obj) {
            empty = false;
            if (!first) {
                format.comma();
                if (options.isCommaPadding()) {
                    format.printSpace();
                }
            } else if (bracketPaddingFor(metrics)) {
                format.printSpace();
            }
            first = false;

            format.key(field.key());
            if (options.isColonPadding()) {
                format.printSpace();
            }
            formatElementInline(field.value(), metrics.childAt(childIdx));
            childIdx++;
        }

        if (bracketPaddingFor(metrics) && !empty) {
            format.printSpace();
        }
        format.endObject();

        format.setLayoutMode(prev);
    }

    /** Format an object expanded: one key per line. */
    private void formatObjectExpanded(DomObject obj, ElementMetrics metrics, long depth) {
        format.startObject();

        boolean empty = true;
        boolean first = true;
        int childIdx = 0;

        for (KeyValuePair field : obj) {
            empty = false;
            if (!first) {
                format.comma();
            }
            first = false;

            format.printNewline();
            format.printIndents(depth + 1);
            format.key(field.key());
            if (options.isColonPadding()) {
                format.printSpace();
            }
            boolean isLast = (childIdx + 1 == metrics.childCount);
            // An inline value shares its line with the key, the colon and its padding.
            long keyWidth = analyzer.estimateStringLength(field.key()) + 1
                    + (options.isColonPadding() ? 1 : 0);
            formatElement(field.value(), metrics.childAt(childIdx), depth + 1, !isLast, keyWidth);
            childIdx++;
        }

        if (!empty) {
            format.printNewline();
            format.printIndents(depth);
        }
        format.endObject();
    }

    // ------------------------------------------------------------------
    // Scalars
    // ------------------------------------------------------------------

    private void formatScalar(DomElement elem) {
        switch (elem.type()) {
            case STRING -> format.string(elem.getString());
            case INT64 -> format.number(elem.getInt64());
            case UINT64 -> format.numberUnsigned(elem.getUint64());
            case DOUBLE -> format.number(elem.getDouble());
            case BIGINT ->
                // Big integer stored as a string: output the raw digits (no quotes).
                format.chars(elem.getBigint());
            case BOOL -> {
                if (elem.getBool()) {
                    format.trueAtom();
                } else {
                    format.falseAtom();
                }
            }
            case NULL_VALUE -> format.nullAtom();
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Whether to pad this container's own brackets. */
    private boolean bracketPaddingFor(ElementMetrics metrics) {
        return metrics.complexity >= 2 ? options.isNestedBracketPadding() : options.isSimpleBracketPadding();
    }
}