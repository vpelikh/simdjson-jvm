package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * A lazy iterator over the elements of an {@link OnDemandArray}.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::array_iterator}
 * ({@code generic/ondemand/array_iterator.h}, {@code array_iterator-inl.h}). Each
 * {@link #next()} yields an {@link OnDemandValue} whose container (if any) remains valid until
 * {@code next} is called again (matching the C++ range-for semantics).
 */
public final class OnDemandArrayIterator implements Iterator<OnDemandValue> {

    private final ValueIterator iter;

    private ErrorCode error;
    private boolean finished;
    private boolean needAdvance;
    /** The structural-index slot where the last-yielded element started (C++ array_iterator's
     *  {@code element_start}): skipping from it distinguishes an unread element from one
     *  that was entered. */
    private int elementStart;

    OnDemandArrayIterator(ValueIterator iter) {
        this.iter = iter;
        this.elementStart = iter.position();
    }

    /** Create an invalid iterator (the sentinel). */
    OnDemandArrayIterator() {
        this.iter = null;
    }

    private void advancePast() {
        if (!needAdvance) {
            return;
        }
        needAdvance = false;
        ErrorCode e = iter.skipChildFrom(elementStart);
        if (e != ErrorCode.SUCCESS) {
            error = e;
            return;
        }
        try {
            if (!iter.hasNextElement()) {
                finished = true;
            } else {
                // Stepped onto the next element: remember where it starts.
                elementStart = iter.position();
            }
        } catch (SimdjsonError ex) {
            // A fatal walk error is recorded on the shared iterator (mirroring
            // json_iterator::report_error) so the stream stops and reports it later; the
            // iterator itself stays alive, matching this class's established iteration model.
            iter.recordWalkError(ex.error());
            error = ex.error();
        }
    }

    @Override
    public boolean hasNext() {
        if (error != null) {
            return false;
        }
        if (finished) {
            return false;
        }
        advancePast();
        return !finished && iter.isOpen();
    }

    @Override
    public OnDemandValue next() {
        if (finished) {
            throw new NoSuchElementException();
        }
        advancePast();
        if (finished) {
            throw new NoSuchElementException();
        }
        if (error != null) {
            throw new NoSuchElementException();
        }
        OnDemandValue v = new OnDemandValue(iter.child());
        needAdvance = true;
        return v;
    }
}