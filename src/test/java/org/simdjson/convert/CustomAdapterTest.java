package org.simdjson.convert;

import org.junit.jupiter.api.Test;
import org.simdjson.builder.JsonBuilder;
import org.simdjson.ondemand.Deserializer;
import org.simdjson.ondemand.OnDemandParser;
import org.simdjson.ondemand.OnDemandValue;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Java analogue of the C++ {@code simdjson::with<Adapter>} custom (de)serialization hook
 * (issue #6). Java cannot discover {@code tag_invoke}/{@code static serialize} members the way C++
 * reflection can, so a custom adapter is written as a {@link Deserializer} (for reading) plus an
 * explicit serializer (for writing).
 */
class CustomAdapterTest {

    /** A value whose JSON year is a string, mirroring the C++ {@code Car} adapter example. */
    record Car(String make, String model, long year, List<Float> tirePressure) {
    }

    /** The custom deserializer: reads {@code year} from a JSON string. */
    static final Deserializer<Car> CAR_ADAPTER = v -> {
        var obj = v.getObject();
        String make = obj.atKey("make").getString(false);
        String model = obj.atKey("model").getString(false);
        long year = Long.parseLong(obj.atKey("year").getString(false));
        List<Float> pressure = new ArrayList<>();
        for (OnDemandValue e : obj.atKey("tire_pressure").getArray()) {
            pressure.add(e.getFloat());
        }
        return new Car(make, model, year, pressure);
    };

    /** The custom serializer: writes {@code year} as a JSON string. */
    static String serializeCar(Car car) {
        JsonBuilder b = new JsonBuilder();
        b.beginObject();
        b.addField("make", car.make());
        b.addField("model", car.model());
        b.addField("year", String.valueOf(car.year())); // string, not number
        b.addFieldArray("tire_pressure");
        for (float p : car.tirePressure()) {
            b.addRawValue(Float.toString(p));
        }
        b.endArray();
        return b.endObject().toString();
    }

    @Test
    void customAdapterRoundTrip() {
        String json = "{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":\"2018\","
                + "\"tire_pressure\":[30.5,30.6,30.7,30.8]}";
        try (OnDemandParser parser = new OnDemandParser()) {
            Car car = parser.iterate(json).deserialize(CAR_ADAPTER);
            assertEquals(new Car("Toyota", "Camry", 2018, List.of(30.5f, 30.6f, 30.7f, 30.8f)), car);
            assertEquals("{\"make\":\"Toyota\",\"model\":\"Camry\",\"year\":\"2018\","
                    + "\"tire_pressure\":[30.5,30.6,30.7,30.8]}", serializeCar(car));
        }
    }
}