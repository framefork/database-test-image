package org.framefork.database.test.image.internal.schema;

import java.util.List;
import org.framefork.database.test.image.internal.connection.Engine;

/**
 * The databases of one image and how their objects go into its scripts.
 *
 * @param engine the engine of every connection of the image
 * @param databases the databases in configuration order, which the header follows
 * @param credentialsUser the user the tests connect as, which gets every privilege on the image's databases
 * @param definers which account MySQL views, routines and triggers run as; ignored on PostgreSQL
 */
public record SchemaScriptRequest(Engine engine, List<DatabaseSelection> databases, String credentialsUser, Definers definers)
{

    public SchemaScriptRequest
    {
        databases = List.copyOf(databases);
        if (databases.isEmpty()) {
            throw new IllegalArgumentException("An image needs at least one database");
        }
    }
}
