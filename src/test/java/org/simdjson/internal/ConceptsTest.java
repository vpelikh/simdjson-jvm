package org.simdjson.internal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the {@code concepts.h} port (issue #6): each C++ concept maps to a Java runtime check.
 */
class ConceptsTest {

    public static final class StringCtor {
        public StringCtor(String s) {
        }
    }

    public static final class BytesCtor {
        public BytesCtor(byte[] b) {
        }
    }

    @Test
    void appendableContainer() {
        assertTrue(Concepts.isAppendableContainer(List.class));
        assertTrue(Concepts.isAppendableContainer(Set.class));
        assertTrue(Concepts.isAppendableContainer(ArrayList.class));
        assertTrue(Concepts.isAppendableContainer(tr(List.class)));
        assertFalse(Concepts.isAppendableContainer(String.class));
        assertFalse(Concepts.isAppendableContainer(Map.class));
        assertFalse(Concepts.isAppendableContainer(int.class));
        // Java add() returns boolean, never a reference to the inserted element.
        assertFalse(Concepts.returnsReference(List.class));
    }

    @Test
    void stringKeyedMap() {
        assertTrue(Concepts.isStringKeyedMap(Map.class));
        assertTrue(Concepts.isStringKeyedMap(tr(Map.class, String.class, Integer.class)));
        assertTrue(Concepts.isStringKeyedMap(tr(Map.class, Object.class, Integer.class)));
        assertFalse(Concepts.isStringKeyedMap(tr(Map.class, Integer.class, Integer.class)));
        assertFalse(Concepts.isStringKeyedMap(List.class));
    }

    @Test
    void optionalType() {
        assertTrue(Concepts.isOptional(Optional.class));
        assertTrue(Concepts.isOptional(tr(Optional.class, String.class)));
        assertFalse(Concepts.isOptional(String.class));
    }

    @Test
    void pair() {
        assertTrue(Concepts.isPair(Map.Entry.class));
        assertFalse(Concepts.isPair(String.class));
    }

    @Test
    void stringViewLike() {
        assertTrue(Concepts.isStringViewLike(String.class));
        assertTrue(Concepts.isStringViewLike(StringBuilder.class));
        assertFalse(Concepts.isStringViewLike(char[].class));
        assertFalse(Concepts.isStringViewLike(Integer.class));
    }

    @Test
    void constructibleFromStringView() {
        assertTrue(Concepts.isConstructibleFromStringView(StringCtor.class));
        assertFalse(Concepts.isConstructibleFromStringView(String.class));
        assertFalse(Concepts.isConstructibleFromStringView(Object.class));
        assertFalse(Concepts.isConstructibleFromStringView(Runnable.class));
    }

    @Test
    void constructibleFromBytes() {
        assertTrue(Concepts.isConstructibleFromBytes(BytesCtor.class));
        assertFalse(Concepts.isConstructibleFromBytes(byte[].class));
        assertFalse(Concepts.isConstructibleFromBytes(StringCtor.class));
    }

    @Test
    void stringLike() {
        assertTrue(Concepts.isStringLike(String.class));
        assertTrue(Concepts.isStringLike(StringBuilder.class));
        assertFalse(Concepts.isStringLike(Integer.class));
    }

    @Test
    void containerButNotString() {
        assertTrue(Concepts.isContainerButNotString(List.class));
        assertTrue(Concepts.isContainerButNotString(Set.class));
        assertFalse(Concepts.isContainerButNotString(String.class));
        assertFalse(Concepts.isContainerButNotString(tr(Map.class, String.class, Integer.class)));
        assertFalse(Concepts.isContainerButNotString(Optional.class));
    }

    @Test
    void indexableContainer() {
        assertTrue(Concepts.isIndexableContainer(List.class));
        assertTrue(Concepts.isIndexableContainer(tr(List.class, String.class)));
        assertFalse(Concepts.isIndexableContainer(Set.class));
        assertFalse(Concepts.isIndexableContainer(Map.class));
        assertFalse(Concepts.isIndexableContainer(String.class));
    }

    @Test
    void tagAndSmartPointerHaveNoJavaEquivalent() {
        assertFalse(Concepts.isTagInvocable());
        assertFalse(Concepts.isSmartPointer(String.class));
    }

    /** Extracts the reified type of a {@code Class} or parameterized type. */
    private static java.lang.reflect.Type tr(Class<?> raw, Class<?>... args) {
        java.lang.reflect.Type[] actual = new java.lang.reflect.Type[args.length];
        System.arraycopy(args, 0, actual, 0, args.length);
        return new java.lang.reflect.ParameterizedType() {
            @Override
            public java.lang.reflect.Type[] getActualTypeArguments() {
                return actual.clone();
            }

            @Override
            public java.lang.reflect.Type getRawType() {
                return raw;
            }

            @Override
            public java.lang.reflect.Type getOwnerType() {
                return null;
            }
        };
    }
}
