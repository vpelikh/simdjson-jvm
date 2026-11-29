package org.simdjson.ondemand;

import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * A lazy iterator over the fields of an {@link OnDemandObject}.
 *
 * <p>1:1 port of the C++ {@code simdjson::ondemand::object_iterator}
 * ({@code generic/ondemand/object_iterator.h}, {@code object_iterator-inl.h}). Each
 * {@link #next()} yields an {@link OnDemandField} whose value remains valid until {@code next}
 * is called again (matching the C++ range-for semantics, where the field is dereferenced
 * before {@code operator++}).
 */
public final class OnDemandObjectIterator implements Iterator<OnDemandField> {

    private final ValueIterator iter;

    private ErrorCode error;
    private boolean finished;
    /** Whether the last-yielded field still needs to be advanced past on the next traversal. */
    private boolean needAdvance;
    /** The structural-index slot where the last-yielded field's value starts (C++
     *  object_iterator's {@code value_start}): skipping from it distinguishes an unread
     *  field value from one that was entered. */
    private int valueStart;

    OnDemandObjectIterator(ValueIterator iter) {
        this.iter = iter;
        this.valueStart = iter.position();
    }

    OnDemandObjectIterator() {
        this.iter = null;
    }

    private void advancePast() {
        if (!needAdvance) {
            return;
        }
        needAdvance = false;
        ErrorCode e = iter.skipChildFrom(valueStart);
        if (e != ErrorCode.SUCCESS) {
            error = e;
            return;
        }
        try {
            if (!iter.hasNextField()) {
                finished = true;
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
    public OnDemandField next() {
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
        OnDemandField field;
        try {
            field = OnDemandField.start(iter);
        } catch (SimdjsonError ex) {
            // A fatal walk error is recorded on the shared iterator (mirroring
            // json_iterator::report_error) so the stream stops and reports it later; the
            // iterator itself stays alive, matching this class's established iteration model.
            iter.recordWalkError(ex.error());
            error = ex.error();
            throw new NoSuchElementException();
        }
        // field::start consumed the key and colon, leaving the iterator at the value. Record
        // the value's start slot (the C++ operator*'s value_start bookkeeping), then mark the
        // field as needing advancement later: the value must remain usable.
        valueStart = iter.position();
        needAdvance = true;
        return field;
    }
}