package org.framefork.database.test.image.gradle;

import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.model.ObjectFactory;

/**
 * {@code connections { }}: the production databases, each made by a function that states its engine, because {@code validate} needs the engine without the
 * database's URL.
 */
public class ConnectionsSpec
{

    private final NamedDomainObjectContainer<ConnectionSpec> connections;

    @Inject
    public ConnectionsSpec(ObjectFactory objects)
    {
        this.connections = objects.domainObjectContainer(ConnectionSpec.class);
    }

    /** A MySQL server; one connection can serve several databases. */
    public ConnectionSpec mysql(String name, Action<? super ConnectionSpec> action)
    {
        return connection(name, "mysql", action);
    }

    /** A PostgreSQL database. */
    public ConnectionSpec postgres(String name, Action<? super ConnectionSpec> action)
    {
        return connection(name, "postgres", action);
    }

    /** Every connection, by name. */
    public NamedDomainObjectContainer<ConnectionSpec> getAll()
    {
        return connections;
    }

    // Created at once, not registered, so a block that fails fails in the build script line that wrote it.
    private ConnectionSpec connection(String name, String engine, Action<? super ConnectionSpec> action)
    {
        return connections.create(name, connection -> {
            connection.getEngine().set(engine);
            connection.getEngine().disallowChanges();
            action.execute(connection);
        });
    }
}
