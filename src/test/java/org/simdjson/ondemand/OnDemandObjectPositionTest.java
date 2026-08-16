package org.simdjson.ondemand;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests for {@link OnDemandObject#getCurrentPosition()} / {@link OnDemandObject#revertPosition},
 * the Java port of C++ {@code object::get_current_position()}/{@code revert_position()}:
 * a missed optional field can be recovered without a full rescan.
 */
class OnDemandObjectPositionTest {

    private static ErrorCode errorOf(Runnable r) {
        return assertThrows(SimdjsonError.class, r::run).error();
    }

    @Test
    void revertAfterMissingOrderedField() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate("{\"a\":0, \"b\":1, \"c\":2, \"d\":3}").getObject();
            assertEquals(0, obj.findField("a").getInt64());

            OnDemandObject.ObjectPosition position = obj.getCurrentPosition();
            assertEquals(ErrorCode.NO_SUCH_FIELD, errorOf(() -> obj.findField("x").getInt64()));

            obj.revertPosition(position);
            assertEquals(1, obj.findField("b").getInt64());
            assertEquals(2, obj.findField("c").getInt64());
            assertEquals(3, obj.findField("d").getInt64());
        }
    }

    @Test
    void revertNestedObject() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue arrValue = parser.iterate("{\"arr\":[{\"a\":0, \"b\":1, \"c\":2}]}")
                    .atKey("arr");
            OnDemandObject obj = arrValue.getArray().iterator().next().getObject();
            assertEquals(0, obj.findField("a").getInt64());

            OnDemandObject.ObjectPosition position = obj.getCurrentPosition();
            assertEquals(ErrorCode.NO_SUCH_FIELD, errorOf(() -> obj.findField("nope").getInt64()));

            obj.revertPosition(position);
            assertEquals(1, obj.findField("b").getInt64());
            assertEquals(2, obj.findField("c").getInt64());
        }
    }

    @Test
    void revertWithUnconsumedCompoundValue() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandObject obj = parser.iterate("{\"a\":[1,2,3], \"c\":4, \"d\":5}").getObject();
            // Obtain "a" as an array but do not drain it: the live iterator sits mid-value at a
            // different depth than a scalar field does.
            obj.findField("a").getArray();
            OnDemandObject.ObjectPosition position = obj.getCurrentPosition();

            assertEquals(ErrorCode.NO_SUCH_FIELD, errorOf(() -> obj.findField("x").getInt64()));

            obj.revertPosition(position);
            assertEquals(4, obj.findField("c").getInt64());
            assertEquals(5, obj.findField("d").getInt64());
        }
    }
}