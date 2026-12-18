package org.framefork.database.test.image.gradle;

import org.gradle.api.Action;
import org.gradle.api.Named;
import org.gradle.api.provider.Property;

/** One table of {@code data { }}. */
public abstract class DataTableSpec implements Named
{

    @Override
    public abstract String getName();

    /** A condition on the rows, which the library checks for anything but a plain filter. */
    public abstract Property<String> getWhere();

    /** The most rows to copy, from 1 to 10,000; 1,000 by default. The build fails when the table has more. */
    public abstract Property<Integer> getMaxRows();

    /** Off by default. A Flyway history: copied whole, never empty, and the history that archive rules check by default. */
    public abstract Property<Boolean> getMigrationHistory();

    DataTableSpec configure(Action<? super DataTableSpec> action)
    {
        action.execute(this);
        return this;
    }
}
