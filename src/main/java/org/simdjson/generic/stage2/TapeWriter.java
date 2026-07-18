package org.simdjson.generic.stage2;

import org.simdjson.generic.NumberTarget;
import org.simdjson.internal.TapeType;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Writes 64-bit tape entries to a {@code dom::document}'s tape segment.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage2::tape_writer}
 * ({@code src/generic/stage2/tape_writer.h}).
 *
 * <p>Each tape entry is a {@code uint64_t} whose top 8 bits hold the {@link TapeType}
 * tag and whose low 56 bits hold the payload (usually an index into the tape or string
 * buffer). A handful of types ({@code INT64}, {@code UINT64}, {@code DOUBLE}) occupy
 * <em>two</em> consecutive tape entries: a tag entry followed by the 64-bit value.
 *
 * <p>The writer is a cursor over a {@link MemorySegment}; {@link #nextLocation()} is the
 * byte offset of the next entry to write.
 *
 * <p>Implements {@link NumberTarget} so it can be filled by the single-pass
 * {@code numberparsing::parse_number}.
 */
public final class TapeWriter implements NumberTarget {

    /** Byte offset of the next place to write to tape. */
    private long nextTapeLoc;

    /** The tape segment this writer writes to. */
    private final MemorySegment tape;

    /** Layout for reading/writing a {@code uint64_t} entry. */
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;

    /**
     * Create a tape writer for the given tape segment, beginning at its start.
     *
     * @param tape the document's tape segment
     */
    public TapeWriter(MemorySegment tape) {
        this(tape, 0);
    }

    /**
     * Create a tape writer for the given tape segment, beginning at {@code startByteOffset}.
     *
     * @param tape            the document's tape segment
     * @param startByteOffset the byte offset of the first entry to write
     */
    public TapeWriter(MemorySegment tape, long startByteOffset) {
        this.tape = tape;
        this.nextTapeLoc = startByteOffset;
    }

    /** The byte offset of the next place to write to tape. */
    public long nextLocation() {
        return nextTapeLoc;
    }

    /**
     * Write a signed 64-bit value to tape (two entries: a {@code l} tag then the value).
     *
     * @param value the value
     */
    public void appendS64(long value) {
        append2(0L, value, TapeType.INT64);
    }

    /**
     * Write an unsigned 64-bit value to tape (two entries: a {@code u} tag then the value).
     *
     * @param value the value
     */
    public void appendU64(long value) {
        append(0L, TapeType.UINT64);
        tape.set(LONG, nextTapeLoc, value);
        nextTapeLoc += 8;
    }

    /**
     * Write a double value to tape (two entries: a {@code d} tag then the value).
     *
     * @param value the value
     */
    public void appendDouble(double value) {
        append2(0L, Double.doubleToRawLongBits(value), TapeType.DOUBLE);
    }

    /**
     * Skip the current tape entry without writing. Used to skip the start of a container,
     * since we will come back later and fill it in when the container ends.
     */
    public void skip() {
        nextTapeLoc += 8;
    }

    /**
     * Skip the number of tape entries necessary to write a large {@code u64} or {@code i64}.
     */
    public void skipLargeInteger() {
        nextTapeLoc += 16;
    }

    /**
     * Skip the number of tape entries necessary to write a double.
     */
    public void skipDouble() {
        nextTapeLoc += 16;
    }

    /**
     * Append a tape entry (an 8-bit type and 56 bits worth of value).
     *
     * @param val the payload (low 56 bits used)
     * @param t   the type tag
     */
    public void append(long val, TapeType t) {
        tape.set(LONG, nextTapeLoc, val | ((long) t.tag() << 56));
        nextTapeLoc += 8;
    }

    /**
     * Append both the tape entry and a supplementary value following it. Used for types
     * that need all 64 bits, such as double and {@code int64}.
     */
    private void append2(long val, long val2, TapeType t) {
        append(val, t);
        tape.set(LONG, nextTapeLoc, val2);
        nextTapeLoc += 8;
    }

    /**
     * Write a value to a known location on tape. Used to go back and write the start of a
     * container after the container ends.
     *
     * @param tapeLoc byte offset of the entry to overwrite
     * @param val     the payload (low 56 bits used)
     * @param t       the type tag
     */
    public static void write(MemorySegment tape, long tapeLoc, long val, TapeType t) {
        tape.set(LONG, tapeLoc, val | ((long) t.tag() << 56));
    }
}