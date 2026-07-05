package org.simdjson;

import org.simdjson.internal.PaddedBufferAllocator;
import org.simdjson.internal.SimdjsonConstants;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A file whose content is loaded into a padded {@link MemorySegment} with
 * {@link SimdjsonConstants#SIMDJSON_PADDING} zero bytes after it, safe to hand
 * to the SIMD parsers.
 *
 * <p>Port of the C++ {@code simdjson::padded_memory_map}
 * ({@code padded_string.h}, {@code padded_string-inl.h}). The C++ class maps the
 * file and a contiguous zero-filled padding region in a single virtual-memory
 * range (POSIX {@code mmap} + {@code MAP_FIXED}); Java's {@link FileChannel#map}
 * cannot append anonymous padding contiguously, so the file bytes are copied into
 * a zero-padded native segment owned by a confined {@link Arena}. This preserves
 * the observable behavior: an owned, file-backed padded buffer ready for the SIMD
 * parsers. An invalid or unopenable file leaves the map invalid, and
 * {@link #isValid()} reports {@code false}. Release the native memory with
 * {@link #close()}.
 */
public final class PaddedMemoryMap implements AutoCloseable {

    private final Arena arena;
    private final MemorySegment data;
    private final int size;
    private final boolean valid;

    /**
     * Open the given file and prepare a zero-padded read-only mapping of it.
     *
     * @param path the path to the file
     */
    public PaddedMemoryMap(Path path) {
        MemorySegment loadedData = MemorySegment.NULL;
        int loadedSize = 0;
        boolean loadedOk = false;
        Arena localArena = Arena.ofConfined();

        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long sz = channel.size();
            if (sz <= Integer.MAX_VALUE) {
                int fileSize = (int) sz;
                java.nio.MappedByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, fileSize);
                MemorySegment fileSeg = MemorySegment.ofBuffer(mapped);
                MemorySegment padded = PaddedBufferAllocator.allocatePaddedBuffer(localArena, fileSize);
                if (padded.byteSize() > 0 || fileSize == 0) {
                    if (fileSize > 0) {
                        padded.copyFrom(fileSeg);
                    }
                    loadedData = padded;
                    loadedSize = fileSize;
                    loadedOk = true;
                }
            }
        } catch (IOException e) {
            // leave loadedData as empty / invalid
        }

        this.arena = localArena;
        this.data = loadedData;
        this.size = loadedSize;
        this.valid = loadedOk;
    }

    /**
     * The padded segment: the file content followed by zero-filled padding. Safe to
     * read up to {@code data().byteSize()} ({@code size + SIMDJSON_PADDING}).
     */
    public MemorySegment data() {
        return data;
    }

    /**
     * The size of the file content, not including padding.
     */
    public int size() {
        return size;
    }

    /**
     * The number of allocated bytes, including padding.
     */
    public int capacity() {
        return size + SimdjsonConstants.SIMDJSON_PADDING;
    }

    /**
     * The byte at {@code index} within the content.
     */
    public byte get(int index) {
        return data.get(ValueLayout.JAVA_BYTE, index);
    }

    /**
     * Get a padded string view over the mapped content.
     *
     * <p>Port of {@code padded_memory_map::view()}; if the mapping is invalid,
     * returns an empty padded string view.
     *
     * @return a padded string view over the mapped file content
     */
    public PaddedStringView view() {
        if (!isValid()) {
            return new PaddedStringView();
        }
        return new PaddedStringView(data, 0, size, size + SimdjsonConstants.SIMDJSON_PADDING);
    }

    /**
     * Whether the mapping is valid.
     *
     * @return {@code true} if the file was opened and mapped successfully
     */
    public boolean isValid() {
        return valid;
    }

    /**
     * Release the native buffer. After this the memory map must not be used. A
     * memory map owns native memory, so it is safe (and recommended) to close it,
     * for example via {@code try}-with-resources.
     */
    @Override
    public void close() {
        arena.close();
    }
}