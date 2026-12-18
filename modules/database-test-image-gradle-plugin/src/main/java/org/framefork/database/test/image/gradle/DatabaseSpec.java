package org.framefork.database.test.image.gradle;

import org.gradle.api.Action;
import org.gradle.api.Named;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/** One MySQL database or PostgreSQL schema of an image, in {@code databases { register("name") { } }}. Other blocks refer to it by its name. */
public abstract class DatabaseSpec implements Named
{

    @Override
    public abstract String getName();

    /** The name of its connection. */
    public abstract Property<String> getConnection();

    /** The MySQL database or the PostgreSQL schema; the entry's name by default. The image keeps the name. */
    public abstract Property<String> getSchemaName();

    @Nested
    public abstract SchemaSpec getSchema();

    /** Which tables, views and other objects the image holds. */
    public void schema(Action<? super SchemaSpec> action)
    {
        action.execute(getSchema());
    }

    @Nested
    public abstract DataSpec getData();

    /** The tables whose production rows the image holds. */
    public void data(Action<? super DataSpec> action)
    {
        action.execute(getData());
    }
}
