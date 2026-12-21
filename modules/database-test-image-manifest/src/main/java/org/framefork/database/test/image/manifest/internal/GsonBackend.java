package org.framefork.database.test.image.manifest.internal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Gson, {@code com.google.code.gson:gson}, 2.11 or newer: it binds records through their canonical constructor since 2.10, and {@link Strictness} came in
 * 2.11, which {@link JsonDocuments} looks for.
 */
final class GsonBackend implements JsonBackend
{

    private final Gson gson = new GsonBuilder()
        .setStrictness(Strictness.STRICT)
        .registerTypeAdapterFactory(new CaseInsensitiveEnums())
        .create();

    @Override
    public String name()
    {
        return "gson";
    }

    @Override
    public <T> @Nullable T read(String json, Class<T> type)
    {
        try {
            return gson.fromJson(json, type);
        } catch (RuntimeException e) {
            // JsonParseException for the text, and a RuntimeException that wraps what the record's constructor threw.
            throw new JsonReadException(e instanceof JsonParseException ? String.valueOf(e.getMessage()) : e.toString(), e);
        }
    }

    /** Reads an enum constant by its name in any case, and an unknown one as {@code null}; writes it in lower case. */
    private static final class CaseInsensitiveEnums implements TypeAdapterFactory
    {

        @Override
        public <T> @Nullable TypeAdapter<T> create(Gson gson, TypeToken<T> type)
        {
            Class<? super T> raw = type.getRawType();
            if (!raw.isEnum()) {
                return null;
            }
            return new TypeAdapter<T>()
            {
                @Override
                public void write(JsonWriter out, @Nullable T value) throws IOException
                {
                    if (value == null) {
                        out.nullValue();
                    } else {
                        out.value(((Enum<?>) value).name().toLowerCase(Locale.ROOT));
                    }
                }

                @Override
                @SuppressWarnings("unchecked")
                public @Nullable T read(JsonReader in) throws IOException
                {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return null;
                    }
                    String name = in.nextString();
                    for (Object constant : raw.getEnumConstants()) {
                        if (((Enum<?>) constant).name().equalsIgnoreCase(name)) {
                            return (T) constant;
                        }
                    }
                    return null;
                }
            };
        }
    }
}
