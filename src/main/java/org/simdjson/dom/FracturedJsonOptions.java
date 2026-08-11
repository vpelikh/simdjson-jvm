package org.simdjson.dom;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration options for FracturedJson formatting.
 *
 * <p>Port of the C++ {@code struct fractured_json_options}
 * ({@code dom/fractured_json.h}). FracturedJson intelligently chooses between
 * different layout strategies (inline, compact multiline, table, expanded) based
 * on content complexity, length, and structure similarity.
 */
public class FracturedJsonOptions {

    private long maxTotalLineLength = 120;
    private long maxInlineComplexity = 2;
    private long maxCompactArrayComplexity = 2;
    private long indentSpaces = 4;
    private int alwaysExpandDepth = -1;
    private boolean enableTableFormat = true;
    private long maxTableRowComplexity = 2;
    private boolean enableCompactMultiline = true;
    private long minCompactArrayRowItems = 3;
    private boolean simpleBracketPadding = false;
    private boolean nestedBracketPadding = true;
    private boolean colonPadding = true;
    private boolean commaPadding = true;
    private TableCommaPlacement commaPlacement = TableCommaPlacement.BEFORE_PADDING_EXCEPT_NUMBERS;
    private NumberListAlignment numberAlignment = NumberListAlignment.LEFT;

    /** Create options with all defaults. */
    public FracturedJsonOptions() {
    }

    // ------------------------------------------------------------------
    // Accessors
    // ------------------------------------------------------------------

    /** Maximum total characters per line (default: 120). */
    public long getMaxTotalLineLength() {
        return maxTotalLineLength;
    }

    /** Set the maximum total characters per line (default: 120). */
    public void setMaxTotalLineLength(long value) {
        this.maxTotalLineLength = value;
    }

    /**
     * Maximum nesting depth for inline rendering (default: 2). Elements with
     * complexity exceeding this will be expanded. Complexity 0 = scalar,
     * 1 = flat array/object, 2 = one level of nesting.
     */
    public long getMaxInlineComplexity() {
        return maxInlineComplexity;
    }

    /** Set the maximum nesting depth for inline rendering (default: 2). */
    public void setMaxInlineComplexity(long value) {
        this.maxInlineComplexity = value;
    }

    /**
     * Maximum complexity for compact array formatting (default: 2). Arrays with
     * elements of this complexity or less may have multiple items per line.
     */
    public long getMaxCompactArrayComplexity() {
        return maxCompactArrayComplexity;
    }

    /** Set the maximum complexity for compact array formatting (default: 2). */
    public void setMaxCompactArrayComplexity(long value) {
        this.maxCompactArrayComplexity = value;
    }

    /** Number of spaces per indentation level (default: 4). */
    public long getIndentSpaces() {
        return indentSpaces;
    }

    /** Set the number of spaces per indentation level (default: 4). */
    public void setIndentSpaces(long value) {
        this.indentSpaces = value;
    }

    /**
     * Forces elements close to the root to always fully expand, regardless of other settings
     * (default: -1). {@code -1} = none; {@code 0} = root node only; {@code 1} = root node and
     * its children; etc.
     */
    public int getAlwaysExpandDepth() {
        return alwaysExpandDepth;
    }

    /** Set the always-expand depth (default: -1, meaning disabled). */
    public void setAlwaysExpandDepth(int value) {
        this.alwaysExpandDepth = value;
    }

    /**
     * Enable tabular formatting for arrays of similar objects or arrays (default: true). When
     * enabled, the rows of such an array are written one per line with their columns aligned.
     * Rows need not have identical keys: columns are ordered by the first occurrence of each
     * key, and a row missing a key gets blank space in that column.
     */
    public boolean isEnableTableFormat() {
        return enableTableFormat;
    }

    /** Set whether tabular formatting for arrays of similar objects is enabled. */
    public void setEnableTableFormat(boolean value) {
        this.enableTableFormat = value;
    }

    /**
     * Maximum complexity of each row of a table (default: 2). 0 = rows may only be scalars (a
     * single column); 1 = rows may be flat arrays/objects; higher values allow deeper nesting.
     */
    public long getMaxTableRowComplexity() {
        return maxTableRowComplexity;
    }

    /** Set the maximum complexity of each table row (default: 2). */
    public void setMaxTableRowComplexity(long value) {
        this.maxTableRowComplexity = value;
    }

    /**
     * Enable compact multiline arrays (default: true). When enabled, arrays of simple elements
     * may have multiple items per line.
     */
    public boolean isEnableCompactMultiline() {
        return enableCompactMultiline;
    }

    /** Set whether compact multiline arrays are enabled. */
    public void setEnableCompactMultiline(boolean value) {
        this.enableCompactMultiline = value;
    }

    /**
     * Minimum number of items per line for an array to be formatted as a compact multiline
     * array (default: 3).
     */
    public long getMinCompactArrayRowItems() {
        return minCompactArrayRowItems;
    }

    /** Set the minimum number of items per compact multiline row (default: 3). */
    public void setMinCompactArrayRowItems(long value) {
        this.minCompactArrayRowItems = value;
    }

    /**
     * Add space inside brackets for containers that hold only scalar values (default: false).
     * When true: {@code { "key": "value" }}. When false: {@code {"key": "value"}}.
     *
     * @see #isNestedBracketPadding()
     */
    public boolean isSimpleBracketPadding() {
        return simpleBracketPadding;
    }

    /** Set whether to add space inside brackets for scalar-only containers. */
    public void setSimpleBracketPadding(boolean value) {
        this.simpleBracketPadding = value;
    }

    /**
     * Add space inside brackets for containers that hold at least one nested array/object
     * (default: true). When true: {@code { "a": [1, 2] }}. When false: {@code {"a": [1, 2]}}.
     *
     * @see #isSimpleBracketPadding()
     */
    public boolean isNestedBracketPadding() {
        return nestedBracketPadding;
    }

    /** Set whether to add space inside brackets for containers holding nested values. */
    public void setNestedBracketPadding(boolean value) {
        this.nestedBracketPadding = value;
    }

    /** Add space after colons (default: true). */
    public boolean isColonPadding() {
        return colonPadding;
    }

    /** Set whether to add space after colons (default: true). */
    public void setColonPadding(boolean value) {
        this.colonPadding = value;
    }

    /** Add space after commas in inline content (default: true). */
    public boolean isCommaPadding() {
        return commaPadding;
    }

    /** Set whether to add space after commas in inline content (default: true). */
    public void setCommaPadding(boolean value) {
        this.commaPadding = value;
    }

    /**
     * Placement of commas relative to column padding in table-formatted rows and compact
     * multiline arrays (default: {@link TableCommaPlacement#BEFORE_PADDING_EXCEPT_NUMBERS}).
     */
    public TableCommaPlacement getCommaPlacement() {
        return commaPlacement;
    }

    /** Set the table comma placement. */
    public void setCommaPlacement(TableCommaPlacement value) {
        this.commaPlacement = value;
    }

    /**
     * Controls alignment of numbers in table columns or compact multiline arrays
     * (default: {@link NumberListAlignment#LEFT}). Numbers are always written exactly as in
     * the input.
     */
    public NumberListAlignment getNumberAlignment() {
        return numberAlignment;
    }

    /** Set the number alignment for table columns and compact multiline arrays. */
    public void setNumberAlignment(NumberListAlignment value) {
        this.numberAlignment = value;
    }

    @Override
    public String toString() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("maxTotalLineLength", maxTotalLineLength);
        map.put("maxInlineComplexity", maxInlineComplexity);
        map.put("maxCompactArrayComplexity", maxCompactArrayComplexity);
        map.put("indentSpaces", indentSpaces);
        map.put("alwaysExpandDepth", alwaysExpandDepth);
        map.put("enableTableFormat", enableTableFormat);
        map.put("maxTableRowComplexity", maxTableRowComplexity);
        map.put("enableCompactMultiline", enableCompactMultiline);
        map.put("minCompactArrayRowItems", minCompactArrayRowItems);
        map.put("simpleBracketPadding", simpleBracketPadding);
        map.put("nestedBracketPadding", nestedBracketPadding);
        map.put("colonPadding", colonPadding);
        map.put("commaPadding", commaPadding);
        map.put("commaPlacement", commaPlacement);
        map.put("numberAlignment", numberAlignment);
        return String.valueOf(map);
    }
}