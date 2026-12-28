package editwar;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.common.serialization.Deserializer;
import org.apache.kafka.common.serialization.Serde;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.common.serialization.Serializer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Shared Jackson mapper and a JSON Kafka serde. */
public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    private Json() {}

    /** The parsed text, or null if it is not JSON. */
    public static JsonNode tree(String s) {
        try {
            return MAPPER.readTree(s);
        } catch (IOException e) {
            return null;
        }
    }

    public static String write(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static <T> T read(String s, Class<T> cls) {
        try {
            return MAPPER.readValue(s, cls);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static <T> Serde<T> serde(Class<T> cls) {
        Serializer<T> ser = (topic, v) -> {
            if (v == null) return null;
            try {
                return MAPPER.writeValueAsBytes(v);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        Deserializer<T> de = (topic, b) -> {
            if (b == null) return null;
            try {
                return MAPPER.readValue(b, cls);
            } catch (IOException e) {
                throw new UncheckedIOException("bad " + cls.getSimpleName() + ": "
                        + new String(b, StandardCharsets.UTF_8), e);
            }
        };
        return Serdes.serdeFrom(ser, de);
    }

    /** Text of a nested field, or null. */
    public static String text(JsonNode n, String... path) {
        JsonNode cur = n;
        for (String p : path) {
            if (cur == null) return null;
            cur = cur.get(p);
        }
        return cur == null || cur.isNull() ? null : cur.asText();
    }
}
