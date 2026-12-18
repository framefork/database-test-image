package org.framefork.database.test.image.internal.schema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.Extension;
import org.framefork.schema.dump.ForeignDataWrapper;
import org.framefork.schema.dump.ForeignServer;
import org.framefork.schema.dump.Schema;
import org.framefork.schema.dump.SchemaModel;
import org.jspecify.annotations.Nullable;

/**
 * Merges the models of every load of an image into one, so that the render orders all objects together and the dependency check sees every edge.
 *
 * <p>A schema, extension, foreign server or foreign-data wrapper that two loads hold alike is kept once: two connections to one PostgreSQL database
 * both see {@code public}. Two of them that differ, and any other object that two loads hold, fail, because the image could hold only one of them. So
 * two PostgreSQL entries may name the same schema on two connections, as long as no table, view, routine or type of it comes from both. One extension in
 * two schemas fails too.
 */
final class ModelMerger
{

    private ModelMerger()
    {
    }

    /** A loaded model and the {@link DatabaseSelection#ref()} it was loaded for. */
    record SourcedModel(String ref, SchemaModel model)
    {
    }

    static SchemaModel merge(Dialect dialect, List<SourcedModel> models)
    {
        List<String> problems = new ArrayList<>();
        Set<String> schemas = new LinkedHashSet<>();
        Map<ObjectKey, Sourced> objects = new LinkedHashMap<>();
        String searchPath = null;
        boolean first = true;

        for (SourcedModel sourced : models) {
            SchemaModel model = sourced.model();
            if (model.dialect() != dialect) {
                problems.add(sourced.ref() + " is a " + model.dialect() + " database, but the image is " + dialect);
                continue;
            }
            if (first) {
                searchPath = model.searchPath();
                first = false;
            } else if (!Objects.equals(searchPath, model.searchPath())) {
                problems.add(sourced.ref() + " was loaded with the search_path " + model.searchPath() + ", the other databases with " + searchPath);
            }
            schemas.addAll(model.schemas());
            for (DatabaseObject object : model.objects()) {
                ObjectKey key = ObjectKey.of(dialect, object);
                Sourced existing = objects.get(key);
                if (existing == null) {
                    objects.put(key, new Sourced(sourced.ref(), object));
                } else if (alike(existing.object(), object)) {
                    if (existing.object().dependency() && !object.dependency()) {
                        objects.put(key, new Sourced(sourced.ref(), object));
                    }
                } else {
                    String kind = SelectionResolver.kindName(object.kind());
                    problems.add(existing.ref().equals(sourced.ref())
                        ? "The " + kind + " " + object.name() + " comes twice from " + sourced.ref()
                        : "The " + kind + " " + object.name() + " comes from both " + existing.ref() + " and " + sourced.ref() + "; an image can hold only one of them");
                }
            }
        }
        // CREATE EXTENSION IF NOT EXISTS does nothing for an extension that another schema already holds.
        Map<String, Set<String>> extensionSchemas = new TreeMap<>();
        objects.values().stream().map(Sourced::object).filter(object -> object instanceof Extension)
            .forEach(object -> extensionSchemas.computeIfAbsent(object.name().name(), name -> new TreeSet<>()).add(object.name().schema()));
        extensionSchemas.forEach((name, inSchemas) -> {
            if (inSchemas.size() > 1) {
                problems.add("The extension " + name + " is installed in the schemas " + String.join(" and ", inSchemas) + "; an image can install it in only one");
            }
        });
        if (!problems.isEmpty()) {
            throw new SchemaScriptException(problems);
        }
        return new SchemaModel(dialect, List.copyOf(schemas), objects.values().stream().map(Sourced::object).toList(), searchPath);
    }

    private record Sourced(String ref, DatabaseObject object)
    {
    }

    /** Whether the two are one shared object, compared without what differs between two loads of it. */
    private static boolean alike(DatabaseObject a, DatabaseObject b)
    {
        Object normalA = normal(a);
        return normalA != null && normalA.equals(normal(b));
    }

    private static @Nullable Object normal(DatabaseObject object)
    {
        return switch (object) {
            case Schema schema -> new Schema(schema.name(), schema.comment(), schema.defaultCollation(), false, List.of(), null, schema.defaultCharacterSet());
            case Extension extension -> new Extension(extension.name(), "", extension.comment(), false, List.of());
            case ForeignServer server -> new ForeignServer(server.name(), server.wrapper(), server.type(), null, server.options(), server.comment(), false, List.of(), null);
            case ForeignDataWrapper wrapper -> new ForeignDataWrapper(wrapper.name(), wrapper.handler(), wrapper.validator(), wrapper.options(), wrapper.comment(), false,
                List.of(), null);
            default -> null;
        };
    }
}
