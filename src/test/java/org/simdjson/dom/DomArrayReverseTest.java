package org.simdjson.dom;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression tests for allocation-free reverse iteration over DOM arrays
 * (upstream {@code array::rbegin()}/{@code array::rend()}).
 */
class DomArrayReverseTest {

    private static List<String> forward(DomArray array) {
        List<String> out = new ArrayList<>();
        for (DomElement element : array) {
            out.add(element.toJsonString());
        }
        return out;
    }

    private static List<String> reversed(DomArray array) {
        List<String> out = new ArrayList<>();
        for (DomElement element : array.reversed()) {
            out.add(element.toJsonString());
        }
        return out;
    }

    private static void checkBothWays(DomParser parser, String json) {
        DomArray array = parser.parse(json).getArray();
        List<String> fwd = forward(array);
        List<String> rev = reversed(array);
        List<String> expected = new ArrayList<>(fwd);
        java.util.Collections.reverse(expected);
        assertEquals(expected, rev, "reverse of " + json);
        // Reverse traversal must not disturb a subsequent forward traversal.
        assertEquals(fwd, forward(array), "forward after reverse of " + json);
    }

    @Test
    void mixedValuesReverse() {
        try (DomParser parser = new DomParser()) {
            for (String json : new String[] {
                    "[]", "[null]", "[true]", "[false]", "[1]", "[1.5]", "[\"\"]",
                    "[[]]", "[{}]", "[[[],{}],{\"x\":[1,2]}]",
                    "[null,true,false,\"hello\",1,-1,1.5,-0.0,18446744073709551615,"
                            + "-9223372036854775808,[],{},[2,3],{\"a\":4}]"
            }) {
                checkBothWays(parser, json);
            }
        }
    }

    @Test
    void nestedArraysReverse() {
        try (DomParser parser = new DomParser()) {
            for (String json : new String[] {
                    "[[1,2],[3,4],[5,6]]",
                    "[{\"a\":[1,2,3]},{\"b\":{\"c\":[4,5]}},7]",
                    "[[[[[1]]]]]"
            }) {
                checkBothWays(parser, json);
            }
        }
    }

    @Test
    void nestedArrayInsideObjectReverse() {
        try (DomParser parser = new DomParser()) {
            DomArray array = parser.parse("{\"before\":1,\"arrays\":[[],[1],[[2],3]]}")
                    .getObject().get("arrays").getArray();
            List<String> fwd = forward(array);
            List<String> expected = new ArrayList<>(fwd);
            java.util.Collections.reverse(expected);
            assertEquals(expected, reversed(array));
        }
    }

    @Test
    void numericPayloadAmbiguityReverse() {
        // An 8-byte number payload can have any bit pattern, including a valid type tag. Build
        // values whose printed digits encode fake container tags and confirm reverse iteration
        // still walks the real elements.
        try (DomParser parser = new DomParser()) {
            for (String json : new String[] {
                    "[4611686018427387904,2305843009213693952,-2305843009213693952]",
                    "[81985529216486895,81985529216486910,1]",
                    "[18446744073709551615,9223372036854775807,1,2,3]",
                    "[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19]"
            }) {
                checkBothWays(parser, json);
            }
        }
    }
}