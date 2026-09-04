/**
 * JSON binding annotations for reflected (de)serialization, the Java analogue of the C++
 * {@code simdjson/annotations.h} compile-time annotations (issue #6).
 *
 * <p>The C++ header introduces annotations modelled after Rust's serde attributes and applied with
 * C++26 static reflection. Java has no compile-time code execution, so each C++ annotation maps to a
 * runtime-retained Java annotation consumed by {@link org.simdjson.ondemand.StdDeserializer} and
 * {@code org.simdjson.builder.JsonSerializer}.
 *
 * <h2>Mapping</h2>
 * <table>
 *   <caption>C++ annotation to Java annotation</caption>
 *   <tr><th>C++ ({@code annotations.h})</th><th>Java</th><th>Applies to</th></tr>
 *   <tr><td>{@code rename<"name">}</td><td>{@link JsonName}</td><td>member</td></tr>
 *   <tr><td>{@code alias<"a","b">}</td><td>{@link JsonAlias}</td><td>member</td></tr>
 *   <tr><td>{@code skip}</td><td>{@link JsonIgnore} (defaults)</td><td>member</td></tr>
 *   <tr><td>{@code skip_serializing}</td><td>{@code @JsonIgnore(deserialize=false)}</td><td>member</td></tr>
 *   <tr><td>{@code skip_deserializing}</td><td>{@code @JsonIgnore(serialize=false)}</td><td>member</td></tr>
 *   <tr><td>{@code skip_serializing_if<pred>}</td><td>{@link JsonInclude}</td><td>member</td></tr>
 *   <tr><td>{@code default_value}</td><td>{@link JsonDefaultValue}</td><td>member or type</td></tr>
 *   <tr><td>{@code default_from<factory>}</td><td>{@link JsonDefaultValue} for the natural
 *       zero/empty default, or a custom {@link org.simdjson.ondemand.Deserializer} for a non-default
 *       factory (Java cannot reference a factory method from an annotation)</td><td>member</td></tr>
 *   <tr><td>{@code rename_all<style>}</td><td>{@link JsonNaming}</td><td>type / enum</td></tr>
 *   <tr><td>{@code deny_unknown_fields}</td><td>{@link JsonDenyUnknownFields}</td><td>type</td></tr>
 *   <tr><td>{@code transparent}</td><td>{@link JsonTransparent}</td><td>type</td></tr>
 *   <tr><td>{@code flatten}</td><td>{@link JsonFlatten}</td><td>member</td></tr>
 *   <tr><td>{@code is_none} / {@code is_empty} (predicates for
 *       {@code skip_serializing_if})</td><td>{@code JsonInclude.NON_NULL} /
 *       {@code JsonInclude.NON_EMPTY}</td><td>value</td></tr>
 * </table>
 *
 * <p>The C++ {@code with<Adapter>} custom (de)serialization hook has no dedicated annotation: the
 * Java equivalent is a custom {@link org.simdjson.ondemand.Deserializer} or a hand-written
 * serializer, since Java cannot discover {@code static serialize}/{@code static deserialize}
 * members the way C++ reflection can.
 *
 * <p>The case conventions for {@link JsonNaming} mirror the C++ {@code simdjson::case_style} enum;
 * see {@link CaseStyle}.
 *
 * <p><b>Experimental:</b> like the C++ originals, these annotations are subject to change.
 */
package org.simdjson.annotation;