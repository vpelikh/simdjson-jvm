package org.simdjson;

import org.simdjson.internal.SimdjsonConstants;

import java.lang.foreign.MemorySegment;

/**
 * A wrapper around either a {@link PaddedStringView} or a {@link PaddedString}.
 *
 * <p>If the input buffer already has {@link SimdjsonConstants#SIMDJSON_PADDING} spare
 * bytes past its JSON content, it is borrowed zero-copy as a non-owning
 * {@link PaddedStringView}. Otherwise the content is copied into an owning
 * {@link PaddedString} that guarantees the padded region.
 *
 * <p>Port of the C++ {@code simdjson::padded_input} ({@code padded_string_view.h},
 * {@code padded_string_view-inl.h}). This mirrors the C++ {@code std::string}
 * capacity path: free slack beyond the content is reused when present, else a padded
 * copy is made. The C++ page-boundary address heuristic has no Java equivalent (a
 * heap {@code byte[]} has no usable native address), so the decision is driven purely
 * by the spare capacity of the array.
 *
 * <p>When the input owns a {@link PaddedString} (the copy path), it is an
 * {@link AutoCloseable} owning native memory; {@link #close()} releases it. When the
 * input is a borrowed {@link PaddedStringView} over the caller's {@code byte[]},
 * there is nothing to free.
 */
public final class PaddedInput implements AutoCloseable {

    private final PaddedStringView view;
    private final PaddedString owned;

    private PaddedInput(PaddedStringView view) {
        this.view = view;
        this.owned = null;
    }

    private PaddedInput(PaddedString owned) {
        this.owned = owned;
        this.view = owned.view();
    }

    /**
     * Construct a padded input from a byte array. The whole array is treated as the
     * content (its full length).
     *
     * @param data the buffer
     */
    public static PaddedInput of(byte[] data) {
        return of(data, data.length);
    }

    /**
     * Construct a padded input from {@code length} bytes of a buffer.
     *
     * <p>Borrows a zero-copy {@link PaddedStringView} if the array has at least
     * {@link SimdjsonConstants#SIMDJSON_PADDING} bytes available past the content;
     * otherwise copies into an owning {@link PaddedString}.
     *
     * @param data the buffer
     * @param length the number of bytes of content
     */
    public static PaddedInput of(byte[] data, int length) {
        if (length < 0 || length > data.length) {
            throw new IndexOutOfBoundsException(
                    "length " + length + " out of bounds for byte[" + data.length + "]");
        }
        int spare = data.length - length;
        if (spare >= SimdjsonConstants.SIMDJSON_PADDING) {
            // Enough spare bytes past the content: borrow zero-copy.
            MemorySegment segment = MemorySegment.ofArray(data);
            return new PaddedInput(new PaddedStringView(segment, length, data.length));
        }
        // Insufficient padding: copy into an owning padded string.
        return new PaddedInput(PaddedString.of(data, length));
    }

    /**
     * Check if the input is a (non-owning) view.
     *
     * @return {@code true} if the input is a {@link PaddedStringView}, {@code false}
     *         if it owns a {@link PaddedString}
     */
    public boolean isView() {
        return owned == null;
    }

    /**
     * Convert this input to a {@link PaddedStringView}.
     *
     * @return the padded string view, whether borrowed or over the owning string
     */
    public PaddedStringView asView() {
        return view;
    }

    /**
     * The owning padded string, if this input owns one.
     *
     * @return the owning {@link PaddedString}, or {@code null} if this is a borrowed view
     */
    public PaddedString owned() {
        return owned;
    }

    /**
     * Release native memory owned by this input (if it owns a {@link PaddedString}).
     * A borrowed view over the caller's {@code byte[]} has nothing to free.
     */
    @Override
    public void close() {
        if (owned != null) {
            owned.close();
        }
    }
}