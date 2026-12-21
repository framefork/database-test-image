package org.framefork.database.test.image.manifest.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.Version;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.PackageVersion;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Jackson 2, {@code com.fasterxml.jackson.core:jackson-databind}, 2.12 or newer, which binds records through their canonical constructor. */
final class Jackson2Backend implements JsonBackend
{

    private final ObjectMapper mapper;

    Jackson2Backend()
    {
        if (PackageVersion.VERSION.compareTo(new Version(2, 12, 0, null, null, null)) < 0) {
            throw new IllegalStateException("Jackson " + PackageVersion.VERSION + " cannot bind records");
        }
        mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
            .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
            .build();
    }

    @Override
    public String name()
    {
        return "jackson2";
    }

    @Override
    public <T> @Nullable T read(String json, Class<T> type)
    {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new JsonReadException(message(e), e);
        }
    }

    private static String message(JsonProcessingException e)
    {
        String message = Objects.requireNonNullElse(e.getOriginalMessage(), String.valueOf(e.getMessage()));
        if (!(e instanceof JsonMappingException mapping) || mapping.getPath().isEmpty()) {
            return message;
        }
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference reference : mapping.getPath()) {
            if (reference.getFieldName() != null) {
                path.append(path.isEmpty() ? "" : ".").append(reference.getFieldName());
            } else if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            }
        }
        return message + " (at " + path + ")";
    }
}
