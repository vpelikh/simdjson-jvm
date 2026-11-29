package org.simdjson;

import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.simdjson.internal.SimdjsonConstants.SIMDJSON_PADDING;

/**
 * A user-provided string that promises it has extra padded bytes at the end for
 * use with the SIMD parsers.
 *
 * <p>This is a non-owning view over a {@link MemorySegment} that must have at
 * least {@link SimdjsonConstants#SIMDJSON_PADDING} bytes allocated past its end.
 * It does not copy the data: the backing segment must outlive the view.
 *
 * <p>Port of the C++ {@code simdjson::padded_string_view}
 * ({@code padded_string_view.h}, {@code padded_string_view-inl.h}).
 */
public final class PaddedStringView {

    private final MemorySegment data;
    private int origin; // start of the content within data
    private int length; // length of the content, not including padding
    private int capacity; // allocated bytes available past origin

    /**
     * Create an empty padded string view.
     */
    public PaddedStringView() {
        this(MemorySegment.NULL, 0, 0);
    }

    /**
     * Promise the given segment has at least {@link SimdjsonConstants#SIMDJSON_PADDING}
     * extra bytes allocated to it.
     *
     * @param segment the buffer
     * @param length the length of the string (not including padding)
     * @param capacity the allocated length of the string, including padding. If the
     *        capacity is less than the length, the capacity is set to the length.
     */
    public PaddedStringView(MemorySegment segment, int length, int capacity) {
        if (length < 0 || length > segment.byteSize()) {
            throw new IndexOutOfBoundsException("length " + length + " out of bounds for segment of " + segment.byteSize());
        }
        this.data = segment;
        this.length = length;
        this.capacity = Math.max(capacity, length);
    }

    PaddedStringView(MemorySegment segment, int origin, int length, int capacity) {
        this.data = segment;
        this.origin = origin;
        this.length = length;
        this.capacity = capacity;
    }

    /**
     * The backing segment. Readable up to {@link #capacity()} bytes, i.e.
     * {@link #length()} + SIMDJSON_PADDING. The content starts at index
     * {@link #origin()}.
     */
    public MemorySegment data() {
        return data;
    }

    /**
     * The index within {@link #data()} where the content begins.
     */
    public int origin() {
        return origin;
    }

    /**
     * The length of the string, not including padding.
     */
    public int length() {
        return length;
    }

    /**
     * The number of allocated bytes at {@link #origin()}, including padding.
     */
    public int capacity() {
        return capacity;
    }

    /**
     * The amount of padding on the string ({@code capacity() - length()}).
     */
    public int padding() {
        return capacity - length;
    }

    /**
     * The byte at content {@code index} (indexes {@code 0..length()}, excluding
     * padding).
     */
    public byte get(int index) {
        return data.get(ValueLayout.JAVA_BYTE, origin + index);
    }

    /**
     * Check that the view has sufficient padding ({@link SimdjsonConstants#SIMDJSON_PADDING}
     * bytes or more, counting trailing whitespace). Port of
     * {@code padded_string_view::has_sufficient_padding()}.
     */
    public boolean hasSufficientPadding() {
        if (padding() >= SimdjsonConstants.SIMDJSON_PADDING) {
            return true;
        }
        int missingPadding = SimdjsonConstants.SIMDJSON_PADDING - padding();
        if (length < missingPadding) {
            return false;
        }
        for (int i = origin + length - missingPadding; i < origin + length; i++) {
            byte c = data.get(ValueLayout.JAVA_BYTE, i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return false;
            }
        }
        return true;
    }

    /**
     * The parser may read up to {@link SimdjsonConstants#SIMDJSON_PADDING} bytes past the
     * end of the document. When the capacity falls short of that but the document ends
     * with enough white space to stand in for the missing bytes (see
     * {@link #hasSufficientPadding()}), this moves that white space out of the document
     * and into the padding, so that {@link #padding()} is at least
     * {@link SimdjsonConstants#SIMDJSON_PADDING}. It does nothing otherwise. Without it,
     * the parsers would read the trailing white space as document content and then run
     * past the end of the buffer looking for the padding they were promised.
     *
     * <p>Port of {@code padded_string_view::use_trailing_whitespace_as_padding()}
     * ({@code padded_string_view.h}); like the C++ {@code remove_suffix()} it only
     * shortens {@link #length()}, leaving {@link #capacity()} (and the still-readable
     * white-space bytes) as padding.
     *
     * @return whether the document was shortened
     */
    public boolean useTrailingWhitespaceAsPadding() {
        int missingPadding = SimdjsonConstants.SIMDJSON_PADDING - padding();
        if (missingPadding <= 0 || !hasSufficientPadding()) {
            return false;
        }
        length -= missingPadding; // C++ remove_suffix(SIMDJSON_PADDING - padding())
        return true;
    }

    /**
     * Remove the UTF-8 Byte Order Mark (BOM) if it exists, advancing the view past
     * the three BOM bytes.
     *
     * @return whether a BOM was found and removed
     */
    public boolean removeUtf8Bom() {
        if (length < 3) {
            return false;
        }
        int i = origin;
        if (data.get(ValueLayout.JAVA_BYTE, i) == (byte) 0xEF
                && data.get(ValueLayout.JAVA_BYTE, i + 1) == (byte) 0xBB
                && data.get(ValueLayout.JAVA_BYTE, i + 2) == (byte) 0xBF) {
            origin += 3;
            length -= 3;
            capacity -= 3;
            return true;
        }
        return false;
    }

    /**
     * A copy of the JSON content only, without padding.
     */
    public byte[] toByteArray() {
        byte[] out = new byte[length];
        MemorySegment.copy(data, ValueLayout.JAVA_BYTE, origin, out, 0, length);
        return out;
    }

    /**
     * Strip the leading/trailing JSON whitespace and the outer {@code [} / {@code ]} of a JSON
     * array, returning a zero-copy view of the array contents (for
     * {@link StreamFormat#COMMA_DELIMITED_ARRAY}).
     *
     * <p>Port of the bracket/whitespace stripping in C++
     * {@code dom::parser::parse_many(...)} and {@code ondemand::parser::iterate_many(...)}: the
     * pointer and length are adjusted in place rather than copying the buffer.
     *
     * @return a view over the array contents, or an empty view if the outer brackets are absent
     * @throws SimdjsonError if the content is not a valid {@code [ ... ]} array
     */
    public PaddedStringView stripOuterArray() {
        int start = origin;
        int end = origin + length;
        while (start < end && isJsonWhitespace(data.get(ValueLayout.JAVA_BYTE, start))) {
            start++;
        }
        if (start >= end || data.get(ValueLayout.JAVA_BYTE, start) != '[') {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
        start++;
        while (end > start && isJsonWhitespace(data.get(ValueLayout.JAVA_BYTE, end - 1))) {
            end--;
        }
        if (end <= start || data.get(ValueLayout.JAVA_BYTE, end - 1) != ']') {
            throw new SimdjsonError(ErrorCode.TAPE_ERROR);
        }
        end--;
        return new PaddedStringView(data, start, end - start, capacity - (start - origin));
    }

    /**
     * Whether the given byte is JSON whitespace (space, tab, line feed or carriage return).
     *
     * <p>Port of the whitespace checks in C++ {@code dom::parser::parse_many}: the four JSON
     * whitespace characters are excluded explicitly, matching upstream.
     *
     * @param c the byte value (0..255)
     * @return {@code true} for {@code ' '}, {@code '\t'}, {@code '\n'} and {@code '\r'}
     */
    private static boolean isJsonWhitespace(byte c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /**
     * The JSON content as a UTF-8 string.
     */
    public String asString() {
        return new String(toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return asString();
    }

    /**
     * Return the {@code index}-th document-aligned slice of a delimited stream.
     *
     * <p>Port of {@code simdjson::slice_at(padded_string_view, char, size_t, size_t)}.
     *
     * @param delimiter the byte that separates documents
     * @param blockSize the nominal slice size, before snapping
     * @param index which slice to return, counting from zero
     * @return the requested slice (possibly empty), or an empty view when {@code index}
     *         is out of range or {@code blockSize} is zero
     */
    public PaddedStringView sliceAt(byte delimiter, int blockSize, int index) {
        if (blockSize <= 0 || index < 0 || index > length / blockSize) {
            return new PaddedStringView();
        }
        int rawBegin = index * blockSize;
        if (rawBegin >= length) {
            return new PaddedStringView();
        }
        int begin = rawBegin == 0 ? origin : snap(origin + rawBegin, delimiter);
        int end = snap(origin + rawBegin + blockSize, delimiter);
        if (begin >= end) {
            return new PaddedStringView();
        }
        return new PaddedStringView(data, begin, end - begin, capacity - (begin - origin));
    }

    /**
     * Move a boundary forward past the next delimiter, or to the end of the content.
     *
     * @param from the absolute index within {@link #data()} to start searching
     * @param delimiter the byte that separates documents
     * @return the position just past the next delimiter, or {@code origin() +
     *         length()} if no delimiter is found
     */
    private int snap(int from, byte delimiter) {
        int end = origin + length;
        if (from >= end) {
            return end;
        }
        for (int i = from; i < end; i++) {
            if (data.get(ValueLayout.JAVA_BYTE, i) == delimiter) {
                return i + 1;
            }
        }
        return end;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PaddedStringView that)) {
            return false;
        }
        if (length != that.length) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            if (this.get(i) != that.get(i)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 1;
        for (int i = 0; i < length; i++) {
            result = 31 * result + get(i);
        }
        return result;
    }
}