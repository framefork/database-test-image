package org.framefork.database.test.image.internal.schema;

import org.framefork.schema.dump.ObjectKind;

/**
 * A table or view as the catalog of the source lists it.
 *
 * @param kind {@link ObjectKind#TABLE}, {@link ObjectKind#VIEW} or {@link ObjectKind#MATERIALIZED_VIEW}
 */
public record CatalogRelation(String name, ObjectKind kind)
{
}
