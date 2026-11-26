package org.simdjson.generic.stage1;

import org.junit.jupiter.api.Test;
import org.simdjson.vector.Simd8x64;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Differential test: the scalar {@link ScalarUtf8} validator must agree with the SIMD
 * {@link Utf8Validator} (lookup4) on every input, since stage 1 now uses the scalar form for
 * non-ASCII blocks.
 */
class ScalarUtf8DifferentialTest {

    private static boolean scalar(byte[] d, int len) {
        ScalarUtf8 v = new ScalarUtf8();
        for (int i = 0; i < len; i++) {
            v.next(d[i] & 0xff);
        }
        return !v.hasError() && !v.incomplete();
    }

    /** Pure-SIMD (lookup4) reference: the kernel the scalar validator replaced. */
    private static boolean simd(byte[] d, int len) {
        Utf8Lookup4 checker = new Utf8Lookup4();
        BufBlockReader reader = new BufBlockReader(MemorySegment.ofArray(d), len, 64);
        Simd8x64 block = Simd8x64.allocate();
        while (reader.hasFullBlock()) {
            block.loadInto(reader.buf(), reader.blockOffset());
            checker.checkNextInput(block);
            reader.advance();
        }
        MemorySegment tail = MemorySegment.ofArray(new byte[64]);
        reader.getRemainder(tail);
        block.loadInto(tail, 0);
        checker.checkNextInput(block);
        checker.checkEof();
        return !checker.hasErrors();
    }

    @Test
    void agreesOnRandomBytes() {
        Random r = new Random(12345);
        for (int t = 0; t < 50000; t++) {
            int n = r.nextInt(200);
            byte[] d = new byte[n];
            for (int i = 0; i < n; i++) {
                int mode = r.nextInt(4);
                if (mode == 0) {
                    d[i] = (byte) r.nextInt(256);
                } else if (mode == 1) {
                    d[i] = (byte) r.nextInt(128);
                } else if (mode == 2) {
                    d[i] = (byte) (0x80 + r.nextInt(0x50));
                } else {
                    d[i] = (byte) (0xC0 + r.nextInt(0x40));
                }
            }
            boolean simd = simd(d, n);
            assertEquals(simd, scalar(d, n), "t=" + t + " n=" + n);
        }
    }

    @Test
    void agreesOnValidUtf8() {
        Random r = new Random(999);
        for (int t = 0; t < 20000; t++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 40; i++) {
                int cp;
                do {
                    cp = r.nextInt(0x110000);
                } while (cp >= 0xD800 && cp <= 0xDFFF);
                sb.appendCodePoint(cp);
            }
            byte[] full = sb.toString().getBytes(StandardCharsets.UTF_8);
            int n = r.nextInt(full.length + 1);
            byte[] d = new byte[n];
            System.arraycopy(full, 0, d, 0, n);
            // A truncated multi-byte sequence at the end may legitimately be invalid; both
            // validators must still agree.
            boolean simd = simd(d, n);
            assertEquals(simd, scalar(d, n), "t=" + t + " n=" + n);
        }
    }

    /**
     * Multi-byte sequences that straddle a 64-byte SIMD block edge: the SIMD kernel carries
     * continuation state across blocks via its {@code prev} shift, while the scalar scanner
     * carries it in its own state machine. Both must classify identically at every alignment.
     */
    @Test
    void agreesOnSequencesCrossingBlockBoundaries() {
        byte[][] seqs = {
                {(byte) 0xC3, (byte) 0xA9},                         // é (2-byte, valid)
                {(byte) 0xE2, (byte) 0x82, (byte) 0xAC},            // € (3-byte, valid)
                {(byte) 0xF0, (byte) 0x9F, (byte) 0x98, (byte) 0x80}, // 😀 (4-byte, valid)
                {(byte) 0xE2, (byte) 0x82, (byte) 0x41},            // bad continuation
                {(byte) 0xF0, (byte) 0x9F, (byte) 0x98},            // truncated 4-byte
                {(byte) 0x80},                                      // lone continuation
                {(byte) 0xE0, (byte) 0x80, (byte) 0x80},            // overlong 3-byte
        };
        for (byte[] seq : seqs) {
            for (int base = 0; base < 200; base++) {
                byte[] d = new byte[base + seq.length];
                java.util.Arrays.fill(d, (byte) 'a');
                System.arraycopy(seq, 0, d, base, seq.length);
                int n = d.length;
                boolean simd = simd(d, n);
                assertEquals(simd, scalar(d, n),
                        "seq=" + java.util.Arrays.toString(seq) + " base=" + base + " n=" + n);
            }
        }
    }
}