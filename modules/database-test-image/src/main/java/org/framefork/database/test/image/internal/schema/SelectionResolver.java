package org.framefork.database.test.image.internal.schema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.framefork.schema.dump.ObjectKind;

/** Turns the includes and excludes of a database into the exact names of its tables and views, against the catalog of the source. */
final class SelectionResolver
{

    private SelectionResolver()
    {
    }

    /**
     * The tables and views that the selection names, sorted by name.
     *
     * @param catalog every table and view of the schema
     * @param problems receives a line per include that matches nothing and per history table that is missing or not a table
     */
    static ResolvedSelection resolve(DatabaseSelection database, List<CatalogRelation> catalog, List<String> problems)
    {
        List<CatalogRelation> candidates = catalog.stream().filter(relation -> database.kinds().contains(relation.kind())).toList();
        TreeMap<String, CatalogRelation> matched = new TreeMap<>(Comparator.naturalOrder());
        Set<String> literals = new LinkedHashSet<>();

        for (String include : database.includes()) {
            Glob glob = Glob.of(include);
            List<CatalogRelation> matches = candidates.stream().filter(relation -> glob.matches(relation.name())).toList();
            if (matches.isEmpty()) {
                boolean droppedByKinds = catalog.stream().anyMatch(relation -> glob.matches(relation.name()));
                problems.add("Pattern '" + include + "' matches no table or view in " + database.ref() + (droppedByKinds ? ", or the kinds leave it out" : ""));
            }
            if (glob.literal()) {
                literals.add(include);
            }
            matches.forEach(relation -> matched.put(relation.name(), relation));
        }

        for (String history : database.historyTables()) {
            Optional<CatalogRelation> table = catalog.stream().filter(relation -> relation.name().equals(history)).findFirst();
            if (table.isEmpty()) {
                problems.add("The history table " + history + " does not exist in " + database.ref());
            } else if (table.get().kind() != ObjectKind.TABLE) {
                problems.add("The history table " + history + " of " + database.ref() + " is a " + kindName(table.get().kind()) + ", not a table");
            } else {
                literals.add(history);
                matched.put(history, table.get());
            }
        }

        List<Glob> excludes = database.excludes().stream().map(Glob::of).toList();
        List<CatalogRelation> selected = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (CatalogRelation relation : matched.values()) {
            if (!literals.contains(relation.name()) && excludes.stream().anyMatch(exclude -> exclude.matches(relation.name()))) {
                excluded.add(relation.name());
            } else {
                selected.add(relation);
            }
        }
        return new ResolvedSelection(database, selected, excluded);
    }

    static String kindName(ObjectKind kind)
    {
        return kind.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
