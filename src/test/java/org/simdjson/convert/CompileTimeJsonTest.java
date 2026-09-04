package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.ErrorCode;
import org.simdjson.SimdjsonError;
import org.simdjson.dom.DomElement;
import org.simdjson.dom.DomParser;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Exercises {@link CompileTimeJson}, the Java runtime equivalent of the C++ compile-time JSON parser
 * and path accessors (issue #6). The typed reader output is cross-validated against the untyped DOM
 * API for the same input.
 */
class CompileTimeJsonTest {

    record Point(int x, int y) {
    }

    record Person(String name, int age) {
    }

    static final String DOC = "{\"points\":[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]," + "\"person\":{\"name\":\"Alice\",\"age\":30}}";

    @Test
    void parseTypesTheWholeDocument() {
        record Config(int port, String host) {
        }
        Config c = CompileTimeJson.parse("{\"port\":8080,\"host\":\"localhost\"}", Config.class);
        assertEquals(new Config(8080, "localhost"), c);
    }

    @Test
    void parseGenericTarget() {
        List<Point> points = CompileTimeJson.parse(
                "[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]", new TypeReference<List<Point>>() {
                });
        assertEquals(List.of(new Point(1, 2), new Point(3, 4)), points);
    }

    @Test
    void typedPathAccess() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue doc = parser.iterate(DOC).getValue();
            Point first = CompileTimeJson.extract(doc, "$.points[0]", Point.class);
            // Rewind-free re-reads are not available; validate the first element only.
            assertEquals(new Point(1, 2), first);
        }
    }

    @Test
    void typedPointerAccessFromString() {
        Point first = CompileTimeJson.extractFrom(DOC, "$.points[0]", Point.class);
        assertEquals(new Point(1, 2), first);
        Person p = CompileTimeJson.extractFrom(DOC, "$.person", Person.class);
        assertEquals(new Person("Alice", 30), p);
    }

    @Test
    void typedReaderFactory() {
        CompileTimeJson.TypedReader<Person> reader = CompileTimeJson.reader("$.person", Person.class);
        try (OnDemandParser parser = new OnDemandParser()) {
            Person p = reader.read(parser.iterate(DOC).getValue());
            assertEquals(new Person("Alice", 30), p);
        }
    }

    @Test
    void crossValidateAgainstDom() {
        // Typed access must equal the untyped DOM result for the same JSON.
        try (DomParser dom = new DomParser()) {
            DomElement root = dom.parse(DOC);
            DomElement domPerson = root.atKey("person");
            Person typed = CompileTimeJson.extractFrom(DOC, "$.person", Person.class);
            assertEquals(domPerson.atKey("name").getString(), typed.name());
            assertEquals(domPerson.atKey("age").getInt64(), typed.age());
        }
    }

    static final String NESTED = "{\"address\":{\"city\":\"Springfield\",\"location\":"
            + "{\"latitude\":42.5,\"longitude\":-71.5}},\"emails\":[\"a@x\",\"b@y\"]}";

    record Location(double latitude, double longitude) {
    }

    @Test
    void nestedPath() {
        record Address(String city, Location location) {
        }
        assertEquals("Springfield",
                CompileTimeJson.extractFrom(NESTED, "$.address.city", String.class));
        assertEquals(new Location(42.5, -71.5),
                CompileTimeJson.extractFrom(NESTED, "$.address.location", Location.class));
    }

    @Test
    void indexAndNestedIndexPath() {
        assertEquals("a@x", CompileTimeJson.extractFrom(NESTED, "$.emails[0]", String.class));
        assertEquals(-71.5,
                CompileTimeJson.extractFrom(NESTED, "$.address.location.longitude", Double.class));
    }

    @Test
    void pointerAccess() {
        try (OnDemandParser parser = new OnDemandParser()) {
            OnDemandValue doc = parser.iterate(NESTED).getValue();
            String city = CompileTimeJson.extractPointer(doc, "/address/city", String.class);
            assertEquals("Springfield", city);
        }
    }

    @Test
    void bracketQuotedKeyNotation() {
        // Mirrors the C++ path_accessor bracket forms in tests/ondemand/compile_time_json_path_tests.
        assertEquals("Springfield",
                CompileTimeJson.extractFrom(NESTED, "$[\"address\"][\"city\"]", String.class));
        assertEquals("Springfield",
                CompileTimeJson.extractFrom(NESTED, "$.address[\"city\"]", String.class));
        assertEquals("a@x", CompileTimeJson.extractFrom(NESTED, "$[\"emails\"][0]", String.class));
        assertEquals(-71.5,
                CompileTimeJson.extractFrom(NESTED,
                        "$[\"address\"][\"location\"][\"longitude\"]", Double.class));
    }

    static final String DOTTED = "{\"a.b\":{\"c d\":7}}";

    @Test
    void bracketKeyMayContainDotOrSpace() {
        // A bracket-quoted key can contain characters a bare .field segment cannot.
        assertEquals(7, CompileTimeJson.extractFrom(DOTTED, "$[\"a.b\"][\"c d\"]", Integer.class));
    }

    @Test
    void oversizedArrayIndexIsReportedAsOutOfBounds() {
        // An index that does not fit a long must surface as a SimdjsonError, not a raw
        // NumberFormatException from the path parser.
        assertEquals(ErrorCode.INDEX_OUT_OF_BOUNDS,
                assertThrows(SimdjsonError.class, () -> CompileTimeJson.extractFrom(
                        NESTED, "$.emails[99999999999999999999999]", String.class)).error());
    }

    @Test
    void invalidPathThrows() {
        assertThrows(RuntimeException.class,
                () -> CompileTimeJson.extractFrom(DOC, "$.[", Point.class));
    }

    // ------------------------------------------------ parity with tests/compile_time/*.cpp

    record Config(int port, String host, boolean debug, double timeout) {
    }

    @Test
    void basicObjectParity() {
        Config c = CompileTimeJson.parse("""
                {
                    "port": 8080,
                    "host": "localhost",
                    "debug": true,
                    "timeout": 30.5
                }""", Config.class);
        assertEquals(new Config(8080, "localhost", true, 30.5), c);
    }

    record Database(String host, int port, double timeout_sec) {
    }

    record ServerConfig(int server_port, boolean enable_ssl, Database database) {
    }

    @Test
    void nestedObjectsParity() {
        ServerConfig c = CompileTimeJson.parse("""
                {
                    "server_port": 3000,
                    "enable_ssl": true,
                    "database": {"host": "db.example.com", "port": 5432, "timeout_sec": 30.0}
                }""", ServerConfig.class);
        assertEquals(new ServerConfig(3000, true, new Database("db.example.com", 5432, 30.0)), c);
    }

    record Tls(boolean enabled, String cert_path, double min_version) {
    }

    record Server(String host, int port, Tls tls) {
    }

    record DeepConfig(String app_name, double version, Server server) {
    }

    @Test
    void deeplyNestedObjectsParity() {
        DeepConfig c = CompileTimeJson.parse("""
                {
                    "app_name": "MyApp",
                    "version": 1.5,
                    "server": {"host": "api.example.com", "port": 443,
                        "tls": {"enabled": true, "cert_path": "/etc/ssl/cert.pem", "min_version": 1.3}}
                }""", DeepConfig.class);
        assertEquals(new DeepConfig("MyApp", 1.5,
                new Server("api.example.com", 443, new Tls(true, "/etc/ssl/cert.pem", 1.3))), c);
    }

    @Test
    void negativeNumbers() {
        record Neg(int low, double ratio, long big) {
        }
        Neg n = CompileTimeJson.parse("{\"low\":-2147483648,\"ratio\":-1.5,\"big\":-9007199254740993}",
                Neg.class);
        assertEquals(-2147483648, n.low());
        assertEquals(-1.5, n.ratio());
        assertEquals(-9007199254740993L, n.big());
    }

    @Test
    void whitespaceTolerant() {
        record W(String a, int b) {
        }
        assertEquals(new W("x", 1), CompileTimeJson.parse("  {\n\t\"a\" : \"x\" , \"b\" : 1 }\n ", W.class));
    }

    @Test
    void emptyObject() {
        record E() {
        }
        assertEquals(new E(), CompileTimeJson.parse("{}", E.class));
    }
}