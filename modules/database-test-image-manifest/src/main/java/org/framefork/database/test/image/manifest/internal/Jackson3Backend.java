package org.framefork.database.test.image.manifest.internal;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

/** Jackson 3, {@code tools.jackson.core:jackson-databind}, which binds records through their canonical constructor. */
final class Jackson3Backend implements JsonBackend
{

    private final JsonMapper mapper = JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
        .build();

    @Override
    public String name()
    {
        return "jackson3";
    }

    @Override
    public <T> @Nullable T read(String json, Class<T> type)
    {
        try {
            return mapper.readValue(json, type);
        } catch (JacksonException e) {
            throw new JsonReadException(message(e), e);
        }
    }

    private static String message(JacksonException e)
    {
        String message = Objects.requireNonNullElse(e.getOriginalMessage(), String.valueOf(e.getMessage()));
        if (e.getPath().isEmpty()) {
            return message;
        }
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference reference : e.getPath()) {
            if (reference.getPropertyName() != null) {
                path.append(path.isEmpty() ? "" : ".").append(reference.getPropertyName());
            } else if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            }
        }
        return message + " (at " + path + ")";
    }
}
