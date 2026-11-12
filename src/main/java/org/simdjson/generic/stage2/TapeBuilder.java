package org.simdjson.generic.stage2;

import org.simdjson.ErrorCode;
import org.simdjson.dom.Document;
import org.simdjson.generic.AtomParsing;
import org.simdjson.generic.NumberParsing;
import org.simdjson.vector.DomParserImpl;
import org.simdjson.internal.OpenContainer;
import org.simdjson.internal.JsonCharUtilsTables;
import org.simdjson.internal.SimdjsonConstants;
import org.simdjson.internal.TapeType;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * The stage-2 builder that produces the output tape.
 *
 * <p>1:1 port of the C++ {@code simdjson::SIMDJSON_IMPLEMENTATION::stage2::tape_builder}
 * ({@code src/generic/stage2/tape_builder.h}). Along with {@link JsonIterator} (the
 * {@code json_iterator} walker), they are two concrete classes that together produce the
 * tape. In C++ the two are connected through a template (static, fully inlined dispatch);
 * here {@link JsonIterator} drives this concrete builder's {@code visit*} methods directly
 * (no interface indirection), matching that shape.
 *
 * <p>It implements the tape-building callbacks: starting/ending containers (writing the
 * saturated count and the forward/backward tape links), keys and strings (into
 * {@code doc.stringBuf}), numbers, booleans and null, and the root value that closes the
 * document.
 *
 * <p>The class holds a {@link TapeWriter} over {@code doc.tape} and a cursor into
 * {@code doc.stringBuf}. {@link #parseDocument} is the single entry point called from
 * {@code stage2}/{@code stage2Next}.
 *
 * <p>String unescaping dispatches to {@link DomParserImpl#parseString}, the
 * SIMD (Vector API) scanner.
 */
public final class TapeBuilder {

    private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    /** The tape writer over the document's tape segment. */
    private final TapeWriter tape;

    /** The document being built. */
    private final Document doc;

    /** Whether parsing an unpadded buffer (bounds-safe string/atom parsing). */
    private final boolean unpadded;

    /** Next write location in the string buffer. */
    private long currentStringBufLoc;

    private TapeBuilder(Document doc, boolean unpadded) {
        this.doc = doc;
        this.tape = new TapeWriter(doc.tape());
        this.currentStringBufLoc = 0;
        this.unpadded = unpadded;
    }

    /**
     * Parse a document into its tape, driving {@link JsonIterator#walkDocument}.
     *
     * @param domParser the parser (holds buf, len, openContainers, isArray)
     * @param doc       the document to fill
     * @param streaming whether this is {@code stage2Next} (parse_many)
     * @return the outcome
     */
    public static ErrorCode parseDocument(DomParserImpl domParser, Document doc, boolean streaming) {
        domParser.setDoc(doc);
        JsonIterator iter = new JsonIterator(domParser, streaming ? domParser.nextStructuralIndex() : 0);
        TapeBuilder builder = new TapeBuilder(doc, domParser.unpadded());
        return iter.walkDocument(builder, streaming);
    }

    // ------------------------------------------------------------------
    // Tape-building callbacks
    // ------------------------------------------------------------------

    ErrorCode visitDocumentStart(JsonIterator iter) {
        startContainer(iter);
        return ErrorCode.SUCCESS;
    }

    ErrorCode visitDocumentEnd(JsonIterator iter) {
        // The root lives at tape index 0 (the slot visit_document_start skipped), mirroring the
        // C++ constexpr uint32_t start_tape_index = 0 in visit_document_end.
        final long startTapeIndex = 0;
        tape.append(startTapeIndex, TapeType.ROOT);
        // Overwrite the skipped entry at tape[0] so the root points past the last node.
        TapeWriter.write(doc.tape(), startTapeIndex * 8, nextTapeIndex(iter), TapeType.ROOT);
        return ErrorCode.SUCCESS;
    }

    ErrorCode visitObjectStart(JsonIterator iter) {
        startContainer(iter);
        return ErrorCode.SUCCESS;
    }

    ErrorCode visitArrayStart(JsonIterator iter) {
        startContainer(iter);
        return ErrorCode.SUCCESS;
    }

    ErrorCode visitArrayEnd(JsonIterator iter) {
        return endContainer(iter, TapeType.START_ARRAY, TapeType.END_ARRAY);
    }

    ErrorCode visitEmptyArray(JsonIterator iter) {
        return emptyContainer(iter, TapeType.START_ARRAY, TapeType.END_ARRAY);
    }

    ErrorCode visitObjectEnd(JsonIterator iter) {
        return endContainer(iter, TapeType.START_OBJECT, TapeType.END_OBJECT);
    }

    ErrorCode visitEmptyObject(JsonIterator iter) {
        return emptyContainer(iter, TapeType.START_OBJECT, TapeType.END_OBJECT);
    }

    ErrorCode visitKey(JsonIterator iter, long keyOffset) {
        return visitString(iter, keyOffset, true);
    }

    ErrorCode incrementCount(JsonIterator iter) {
        // We have a key/value pair in the current container (at depth).
        long count = OpenContainer.unsignedCount(iter.domParser().openContainers(), iter.depth());
        OpenContainer.count(iter.domParser().openContainers(), iter.depth(), (int) (count + 1));
        return ErrorCode.SUCCESS;
    }

    ErrorCode visitPrimitive(JsonIterator iter, long valueOffset, int c) {
        // `c` is the value's first byte, already read by the walk to decide it is a primitive, so
        // the FFM read is not repeated here.
        // Most scalars are strings or numbers. The digit check (`c-'0') < 10` already
        // catches '-' too (45-48 = -3 < 10), so the C++ `|| *value == '-'` is redundant.
        if (c == '"') {
            return visitString(iter, valueOffset, false);
        } else if ((c - '0') < 10) {
            return visitNumber(iter, valueOffset);
        }
        return switch (c) {
            case 't' -> visitTrueAtom(iter, valueOffset);
            case 'f' -> visitFalseAtom(iter, valueOffset);
            case 'n' -> visitNullAtom(iter, valueOffset);
            default -> ErrorCode.TAPE_ERROR;
        };
    }

    ErrorCode visitRootPrimitive(JsonIterator iter, long valueOffset) {
        int c = byteAt(iter.buf(), valueOffset);
        return switch (c) {
            case '"' -> visitRootString(iter, valueOffset);
            case 't' -> visitRootTrueAtom(iter, valueOffset);
            case 'f' -> visitRootFalseAtom(iter, valueOffset);
            case 'n' -> visitRootNullAtom(iter, valueOffset);
            case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> visitRootNumber(iter, valueOffset);
            default -> ErrorCode.TAPE_ERROR;
        };
    }

    /** Root value is a string ({@code visit_root_string}): identical to a regular string. */
    private ErrorCode visitRootString(JsonIterator iter, long valueOffset) {
        return visitString(iter, valueOffset, false);
    }

    /** Root {@code true}: validate with length-awareness (trailing byte may be padding). */
    private ErrorCode visitRootTrueAtom(JsonIterator iter, long valueOffset) {
        if (!AtomParsing.isValidTrueAtom(iter.buf(), valueOffset, iter.remainingLen())) {
            return ErrorCode.T_ATOM_ERROR;
        }
        tape.append(0, TapeType.TRUE_VALUE);
        return ErrorCode.SUCCESS;
    }

    /** Root {@code false}: validate with length-awareness. */
    private ErrorCode visitRootFalseAtom(JsonIterator iter, long valueOffset) {
        if (!AtomParsing.isValidFalseAtom(iter.buf(), valueOffset, iter.remainingLen())) {
            return ErrorCode.F_ATOM_ERROR;
        }
        tape.append(0, TapeType.FALSE_VALUE);
        return ErrorCode.SUCCESS;
    }

    /** Root {@code null}: validate with length-awareness. */
    private ErrorCode visitRootNullAtom(JsonIterator iter, long valueOffset) {
        if (!AtomParsing.isValidNullAtom(iter.buf(), valueOffset, iter.remainingLen())) {
            return ErrorCode.N_ATOM_ERROR;
        }
        tape.append(0, TapeType.NULL_VALUE);
        return ErrorCode.SUCCESS;
    }

    /**
     * A root number must be parsed from a space-padded copy, because the input buffer is
     * only guaranteed pad-able (often zero-filled) and {@code parse_number} requires that the
     * token be followed by a structural or whitespace character. This mirrors C++
     * {@code visit_root_number}.
     */
    private ErrorCode visitRootNumber(JsonIterator iter, long valueOffset) {
        long remaining = iter.remainingLen();
        // Copy [value, value+remaining) into a fresh heap segment padded with spaces so the
        // trailing byte reads as whitespace. Fill-then-copy mirrors C++ memset(copy+rl,' ',PAD)
        // followed by memcpy(copy, value, rl): the bulk ops are vectorized by the JIT, unlike a
        // per-byte loop.
        MemorySegment src = iter.buf();
        long size = remaining + SimdjsonConstants.SIMDJSON_PADDING;
        MemorySegment copySegment = MemorySegment.ofArray(new byte[(int) size]);
        copySegment.fill((byte) ' ');
        MemorySegment.copy(src, valueOffset, copySegment, 0, remaining);
        return visitNumber(iter, 0, copySegment);
    }

    // ------------------------------------------------------------------
    // Private helpers
    // ------------------------------------------------------------------

    /**
     * Write a string value (or object key) to the tape. {@code key} mirrors the C++
     * {@code tape_builder_impl::visit_string(..., bool key)} parameter, where it only feeds the
     * {@code SIMDJSON_VERBOSE_LOGGING}-gated {@code log_value(key ? "key" : "string")}; that
     * logger is compiled out by default, so {@code key} has no runtime effect here, but it is
     * kept to match the C++ signature.
     */
    private ErrorCode visitString(JsonIterator iter, long valueOffset, boolean key) {
        MemorySegment src = iter.buf();
        MemorySegment stringBuf = doc.stringBuf();
        // Tape entry: offset into the string buffer, and the dst past the 4-byte length prefix.
        long dstOffset = onStartString(iter);
        // UNPADDED reads are bounded by buf+len (parse_string_safe); the padded path uses the
        // regular parse_string. C++: parse_string_safe(value+1, dst, false, buf+len).
        long endOffset = unpadded
                ? iter.domParser().parseStringSafe(src, valueOffset + 1, stringBuf, dstOffset, false, iter.domParser().len())
                : iter.domParser().parseString(src, valueOffset + 1, stringBuf, dstOffset, false);
        if (endOffset < 0) {
            return ErrorCode.STRING_ERROR;
        }
        return onEndString(endOffset);
    }

    /**
     * Start a string: append a {@code STRING} tape entry pointing at the current string-buffer
     * offset, and return the destination (past the 4-byte length prefix). {@code iter} mirrors the
     * C++ {@code tape_builder_impl::on_start_string(json_iterator &)}, which computes
     * {@code current_string_buf_loc - iter.dom_parser.doc->string_buf.get()}; here the string-buffer
     * base is implicit (offset 0), so {@code iter} is kept only to match the C++ signature.
     */
    private long onStartString(JsonIterator iter) {
        tape.append(currentStringBufLoc, TapeType.STRING);
        return currentStringBufLoc + 4;
    }

    private ErrorCode visitNumber(JsonIterator iter, long valueOffset) {
        return visitNumber(iter, valueOffset, iter.buf());
    }

    private ErrorCode visitNumber(JsonIterator iter, long valueOffset, MemorySegment src) {
        // UNPADDED: numberparsing reads ahead in 8-byte blocks for floats
        // (is_made_of_eight_digits_fast reads up to 7 bytes past the digits), so a number whose
        // digits reach the final bytes of an unpadded buffer would read past it.
        // iter.nextStructuralOffset() *(next_structural) bounds where the digits end; when that is
        // within SIMDJSON_PADDING of the end we parse from a space-padded copy of the tail,
        // mirroring visitRootNumber. Fires only for numbers near the end.
        MemorySegment num = src;
        long remote = valueOffset;
        if (unpadded && iter.nextStructuralOffset() + SimdjsonConstants.SIMDJSON_PADDING > iter.domParser().len()) {
            long rl = iter.remainingLen(); // bytes from `value` to the end of the document
            // Space-padded tail copy, mirroring C++ memset+memcpy (vectorized bulk ops).
            long size = rl + SimdjsonConstants.SIMDJSON_PADDING;
            MemorySegment cs = MemorySegment.ofArray(new byte[(int) size]);
            cs.fill((byte) ' ');
            MemorySegment.copy(src, valueOffset, cs, 0, rl);
            num = cs;
            remote = 0;
        }
        ErrorCode err = NumberParsing.parseNumber(num, remote, tape);
        if (err == ErrorCode.BIGINT_ERROR && iter.domParser().numberAsString()) {
            // Write the big integer to the string buffer using the same format as strings.
            // Scan digits the same way parse_number does (skip optional '-', then digits).
            long p = remote;
            if (byteAt(num, p) == '-') {
                p++;
            }
            while (isDigit(byteAt(num, p))) {
                p++;
            }
            // The digit run must be terminated by a structural or whitespace character; otherwise the
            // token is malformed (e.g. "123456789123456789123x"). Mirrors the 64-bit check in
            // parse_number, which the big-integer path would otherwise skip.
            if (JsonCharUtilsTables.structural_or_whitespace_negated[byteAt(num, p)]) {
                return ErrorCode.NUMBER_ERROR;
            }
            long len = p - remote;
            tape.append(currentStringBufLoc, TapeType.BIGINT);
            long dst = currentStringBufLoc + 4; // skip the 4-byte length prefix
            // Bulk copy of the digit bytes (C++ memcpy(dst, num, len)), vectorized by the JIT.
            MemorySegment.copy(num, remote, doc.stringBuf(), dst, len);
            return onEndString(dst + len);
        }
        return err;
    }

    private ErrorCode visitTrueAtom(JsonIterator iter, long valueOffset) {
        // UNPADDED uses the length-aware validator so a malformed/truncated token at the very
        // end of an unpadded buffer does not over-read. (C++: is_valid_true_atom(value, len).)
        boolean ok = unpadded
                ? AtomParsing.isValidTrueAtom(iter.buf(), valueOffset, iter.remainingLen())
                : AtomParsing.isValidTrueAtom(iter.buf(), valueOffset);
        if (!ok) {
            return ErrorCode.T_ATOM_ERROR;
        }
        tape.append(0, TapeType.TRUE_VALUE);
        return ErrorCode.SUCCESS;
    }

    private ErrorCode visitFalseAtom(JsonIterator iter, long valueOffset) {
        boolean ok = unpadded
                ? AtomParsing.isValidFalseAtom(iter.buf(), valueOffset, iter.remainingLen())
                : AtomParsing.isValidFalseAtom(iter.buf(), valueOffset);
        if (!ok) {
            return ErrorCode.F_ATOM_ERROR;
        }
        tape.append(0, TapeType.FALSE_VALUE);
        return ErrorCode.SUCCESS;
    }

    private ErrorCode visitNullAtom(JsonIterator iter, long valueOffset) {
        boolean ok = unpadded
                ? AtomParsing.isValidNullAtom(iter.buf(), valueOffset, iter.remainingLen())
                : AtomParsing.isValidNullAtom(iter.buf(), valueOffset);
        if (!ok) {
            return ErrorCode.N_ATOM_ERROR;
        }
        tape.append(0, TapeType.NULL_VALUE);
        return ErrorCode.SUCCESS;
    }

    /**
     * The current tape index (number of 8-byte entries written). {@code iter} mirrors the C++
     * {@code tape_builder_impl::next_tape_index(json_iterator &)}, which computes
     * {@code tape.next_tape_loc - iter.dom_parser.doc->tape.get()}; here the tape base is implicit
     * because the {@link TapeWriter} is bound to {@code doc.tape()} at offset 0, so {@code iter} is
     * kept only to match the C++ signature.
     */
    private long nextTapeIndex(JsonIterator iter) {
        return tape.nextLocation() / 8;
    }

    /** Record the start of a container: remember its tape index, reset its count, skip the slot. */
    private void startContainer(JsonIterator iter) {
        long depth = iter.depth();
        OpenContainer.tapeIndex(iter.domParser().openContainers(), depth, (int) nextTapeIndex(iter));
        OpenContainer.count(iter.domParser().openContainers(), depth, 0);
        tape.skip();
    }

    /** End a container: write the end tag pointing at the start, then backpatch the start entry. */
    private ErrorCode endContainer(JsonIterator iter, TapeType start, TapeType end) {
        long startTapeIndex = OpenContainer.unsignedTapeIndex(iter.domParser().openContainers(), iter.depth());
        tape.append(startTapeIndex, end);

        long count = OpenContainer.unsignedCount(iter.domParser().openContainers(), iter.depth());
        long cntSat = count > 0xFFFFFFL ? 0xFFFFFFL : count;
        // Write the start entry: forward index (to just past the scope) and the saturated count.
        TapeWriter.write(doc.tape(), startTapeIndex * 8, nextTapeIndex(iter) | (cntSat << 32), start);
        return ErrorCode.SUCCESS;
    }

    /** Write an empty container as two entries: {@code [start][end]}. */
    private ErrorCode emptyContainer(JsonIterator iter, TapeType start, TapeType end) {
        long startIndex = nextTapeIndex(iter);
        tape.append(startIndex + 2, start);
        tape.append(startIndex, end);
        return ErrorCode.SUCCESS;
    }

    /**
     * Finish a string in the string buffer: write its 4-byte little-endian length prefix (via
     * {@code currentStringBufLoc}) and a trailing NULL, then advance the cursor.
     *
     * @param endOffset absolute offset just past the written payload
     */
    private ErrorCode onEndString(long endOffset) {
        long strLength = endOffset - (currentStringBufLoc + 4);
        // Write the 4-byte length as a single unaligned native-endian int store, replicating the
        // C++ memcpy(current_string_buf_loc, &str_length, 4). The string buffer is a byte array and
        // the offsets are not 4-byte aligned, so use the unaligned layout (native byte order, the
        // same order C++ memcpy of a uint32_t uses).
        MemorySegment sb = doc.stringBuf();
        sb.set(ValueLayout.JAVA_INT_UNALIGNED, currentStringBufLoc, (int) strLength);
        sb.set(BYTE, endOffset, (byte) 0);
        currentStringBufLoc = endOffset + 1;
        return ErrorCode.SUCCESS;
    }

    private static int byteAt(MemorySegment s, long off) {
        return s.get(BYTE, off) & 0xff;
    }

    private static boolean isDigit(int c) {
        // Cast to uint8_t like C++ is_digit so a byte below '0' is rejected.
        return (c - '0' & 0xff) <= 9;
    }
}