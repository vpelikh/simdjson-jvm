package org.simdjson.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * A column of a table-formatted array.
 *
 * <p>1:1 port of the C++ {@code struct table_column}
 * ({@code internal/json_structure_analyzer.h}).
 */
public final class TableColumn {

    private String key = "";
    private boolean hasKey;
    private long keyWidth;
    private TableColumnType type = TableColumnType.UNKNOWN;
    private long width;
    private long plainWidth;
    private final List<TableColumn> children = new ArrayList<>();

    /** Column name for object rows (may be the empty string). */
    public String key() {
        return key;
    }

    /** Set the column name (see {@link #key()}). */
    public void setKey(String key) {
        this.key = key;
    }

    /** True for object rows (the column has a key), false for array rows. */
    public boolean hasKey() {
        return hasKey;
    }

    /** Set whether this column comes from object rows (see {@link #hasKey()}). */
    public void setHasKey(boolean hasKey) {
        this.hasKey = hasKey;
    }

    /** Rendered length of {@link #key()}. */
    public long keyWidth() {
        return keyWidth;
    }

    /** Set the rendered length of the key. */
    public void setKeyWidth(long keyWidth) {
        this.keyWidth = keyWidth;
    }

    /** The common kind of value in this column. */
    public TableColumnType type() {
        return type;
    }

    /** Set the common kind of value in this column. */
    public void setType(TableColumnType type) {
        this.type = type;
    }

    /** Widest rendered value in this column (when fully expanding all children). */
    public long width() {
        return width;
    }

    /** Set the widest rendered value in this column. */
    public void setWidth(long width) {
        this.width = width;
    }

    /** Widest plain value in this column. */
    public long plainWidth() {
        return plainWidth;
    }

    /** Set the widest plain value in this column. */
    public void setPlainWidth(long plainWidth) {
        this.plainWidth = plainWidth;
    }

    /** Sub-columns (only populated if every child is an array or every child is an object). */
    public List<TableColumn> children() {
        return children;
    }

    /**
     * Whether rows from this column list use nested vs. simple bracket padding. One shared
     * decision, since picking it per-row would misalign width-aligned rows.
     *
     * <p>Mirrors C++ {@code table_row_is_nested(const std::vector<table_column>&)}.
     *
     * @param columns the table columns of a row
     * @return true if any column holds an object or array
     */
    public static boolean rowIsNested(List<TableColumn> columns) {
        for (TableColumn col : columns) {
            if (col.type == TableColumnType.OBJECT || col.type == TableColumnType.ARRAY) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String toString() {
        return "TableColumn{" +
                "key='" + key + '\'' +
                ", hasKey=" + hasKey +
                ", keyWidth=" + keyWidth +
                ", type=" + type +
                ", width=" + width +
                ", plainWidth=" + plainWidth +
                ", children=" + children +
                '}';
    }
}