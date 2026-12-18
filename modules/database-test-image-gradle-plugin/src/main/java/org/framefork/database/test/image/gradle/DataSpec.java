package org.framefork.database.test.image.gradle;

import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.model.ObjectFactory;

/** {@code data { }} of a database: the tables whose rows the image holds. The scripts list them sorted by name. */
public class DataSpec
{

    private final NamedDomainObjectContainer<DataTableSpec> tables;

    @Inject
    public DataSpec(ObjectFactory objects)
    {
        this.tables = objects.domainObjectContainer(DataTableSpec.class);
    }

    /** Copies every row of the table, at most {@link DataTableSpec#getMaxRows()}. */
    public DataTableSpec table(String name)
    {
        return table(name, table -> { });
    }

    public DataTableSpec table(String name, Action<? super DataTableSpec> action)
    {
        return tables.maybeCreate(name).configure(action);
    }

    public NamedDomainObjectContainer<DataTableSpec> getTables()
    {
        return tables;
    }
}
