package org.framefork.database.test.image.internal.schema;

import java.util.List;
import org.framefork.schema.dump.ObjectKind;

/**
 * The exact tables and views that a {@link DatabaseSelection} names in the source.
 *
 * @param selected the selected tables and views, sorted by name
 * @param excluded the names that an include matched and an exclude removed, sorted
 */
public record ResolvedSelection(DatabaseSelection database, List<CatalogRelation> selected, List<String> excluded)
{

    public ResolvedSelection
    {
        selected = List.copyOf(selected);
        excluded = List.copyOf(excluded);
    }

    public List<String> tables()
    {
        return selected.stream().filter(relation -> relation.kind() == ObjectKind.TABLE).map(CatalogRelation::name).toList();
    }

    public List<String> views()
    {
        return selected.stream().filter(relation -> relation.kind() != ObjectKind.TABLE).map(CatalogRelation::name).toList();
    }
}
