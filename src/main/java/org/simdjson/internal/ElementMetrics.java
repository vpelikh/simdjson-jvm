package org.simdjson.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * Metrics computed for a JSON element during structure analysis.
 *
 * <p>1:1 port of the C++ {@code struct element_metrics}
 * ({@code internal/json_structure_analyzer.h}). These metrics drive layout
 * decisions and contain child metrics for recursive formatting.
 */
public final class ElementMetrics {

    /** Nesting depth score (0 = scalar, 1 = flat container, etc.). */
    public long complexity;

    /** Estimated character length if rendered inline (minified + spaces). */
    public long estimatedInlineLen;

    /** Number of direct children (0 for scalars). */
    public long childCount;

    /** Pre-computed: can this element be rendered inline? */
    public boolean canInline;

    /** Is this an array where all elements have similar structure? */
    public boolean isUniformArray;

    /** For uniform arrays: this array's columns for alignment. */
    public List<TableColumn> tableColumns = new ArrayList<>();

    /** Widest table row after pruning recursive columns that don't fit into line budget. */
    public long tableRowWidth;

    /** Widest table row without pruning recursive columns that don't fit into line budget. */
    public long tableRowWidthFull;

    /** Child metrics for arrays and objects (in order of iteration). */
    public List<ElementMetrics> children = new ArrayList<>();

    /** For scalar uniform arrays ({@link #tableColumns} empty): the rows' common type. */
    public TableColumnType scalarColumnType = TableColumnType.UNKNOWN;

    /**
     * The metrics for the child at {@code index}, or a fresh empty metrics when out
     * of range. Mirrors C++ {@code child_idx < metrics.children.size() ? metrics.children[child_idx] : element_metrics{}}.
     */
    public ElementMetrics childAt(int index) {
        if (index >= 0 && index < children.size()) {
            return children.get(index);
        }
        return new ElementMetrics();
    }

    /**
     * The metrics referenced by {@code ptr}, or a fresh empty metrics when it is null.
     * Mirrors C++ {@code child_metrics_at(const element_metrics*)}.
     */
    public static ElementMetrics of(ElementMetrics metrics) {
        return metrics != null ? metrics : new ElementMetrics();
    }

    @Override
    public String toString() {
        return "ElementMetrics{" +
                "complexity=" + complexity +
                ", estimatedInlineLen=" + estimatedInlineLen +
                ", childCount=" + childCount +
                ", canInline=" + canInline +
                ", isUniformArray=" + isUniformArray +
                ", tableColumns=" + tableColumns +
                ", tableRowWidth=" + tableRowWidth +
                ", tableRowWidthFull=" + tableRowWidthFull +
                ", children=" + children +
                ", scalarColumnType=" + scalarColumnType +
                '}';
    }
}