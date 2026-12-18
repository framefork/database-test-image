package org.framefork.database.test.image.internal.schema;

import java.util.List;
import org.framefork.schema.dump.SchemaModel;
import org.jspecify.annotations.Nullable;

/**
 * The generated schema scripts of an image.
 *
 * @param schema the script that creates the databases and every object but the triggers and PostgreSQL rules
 * @param triggers the script that creates the triggers and rules after the data rows are in, so the rows fire none of them; null when there are none
 * @param model the merged model of every database, which the data rows need
 * @param selections the resolved selection of each database, in configuration order
 */
public record SchemaScripts(String schema, @Nullable String triggers, SchemaModel model, List<ResolvedSelection> selections)
{

    public SchemaScripts
    {
        selections = List.copyOf(selections);
    }
}
