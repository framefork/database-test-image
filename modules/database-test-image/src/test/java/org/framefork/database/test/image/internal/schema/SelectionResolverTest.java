package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.framefork.schema.dump.ObjectKind;
import org.junit.jupiter.api.Test;

class SelectionResolverTest
{

    private static final List<CatalogRelation> CATALOG = List.of(
        new CatalogRelation("users", ObjectKind.TABLE),
        new CatalogRelation("orders", ObjectKind.TABLE),
        new CatalogRelation("orders_tmp_1", ObjectKind.TABLE),
        new CatalogRelation("orders_backup", ObjectKind.TABLE),
        new CatalogRelation("orders_view", ObjectKind.VIEW),
        new CatalogRelation("flyway_schema_history", ObjectKind.TABLE));

    @Test
    void aGlobIncludeLosesToAnExclude()
    {
        List<String> problems = new ArrayList<>();
        ResolvedSelection selection = SelectionResolver.resolve(database(List.of("orders*", "users"), List.of("*_tmp_*")), CATALOG, problems);

        assertThat(problems).isEmpty();
        assertThat(selection.tables()).containsExactly("orders", "orders_backup", "users");
        assertThat(selection.views()).containsExactly("orders_view");
        assertThat(selection.excluded()).containsExactly("orders_tmp_1");
    }

    @Test
    void aLiteralIncludeWinsOverAnExclude()
    {
        List<String> problems = new ArrayList<>();
        ResolvedSelection selection = SelectionResolver.resolve(database(List.of("orders*", "orders_tmp_1"), List.of("*_tmp_*", "*_backup*")), CATALOG, problems);

        assertThat(problems).isEmpty();
        assertThat(selection.tables()).containsExactly("orders", "orders_tmp_1");
        assertThat(selection.excluded()).containsExactly("orders_backup");
    }

    @Test
    void everyPatternWithoutAMatchIsAProblem()
    {
        List<String> problems = new ArrayList<>();
        SelectionResolver.resolve(database(List.of("orders", "customers", "invoice_*"), List.of()), CATALOG, problems);

        assertThat(problems).containsExactly(
            "Pattern 'customers' matches no table or view in production.shop",
            "Pattern 'invoice_*' matches no table or view in production.shop");
    }

    @Test
    void namesAreCaseSensitive()
    {
        List<String> problems = new ArrayList<>();
        SelectionResolver.resolve(database(List.of("Orders"), List.of()), CATALOG, problems);

        assertThat(problems).containsExactly("Pattern 'Orders' matches no table or view in production.shop");
    }

    @Test
    void theKindsLimitWhatPatternsMatch()
    {
        List<String> problems = new ArrayList<>();
        DatabaseSelection tablesOnly = new DatabaseSelection("production", "shop", List.of("orders*"), List.of(), EnumSet.of(ObjectKind.TABLE), List.of());
        ResolvedSelection selection = SelectionResolver.resolve(tablesOnly, CATALOG, problems);

        assertThat(problems).isEmpty();
        assertThat(selection.views()).isEmpty();
        assertThat(selection.tables()).containsExactly("orders", "orders_backup", "orders_tmp_1");
    }

    @Test
    void aPatternWhoseMatchesTheKindsDropSaysSo()
    {
        List<String> problems = new ArrayList<>();
        DatabaseSelection tablesOnly = new DatabaseSelection("production", "shop", List.of("orders_view"), List.of(), EnumSet.of(ObjectKind.TABLE), List.of());
        SelectionResolver.resolve(tablesOnly, CATALOG, problems);

        assertThat(problems).containsExactly("Pattern 'orders_view' matches no table or view in production.shop, or the kinds leave it out");
    }

    @Test
    void aHistoryTableIsAlwaysSelected()
    {
        List<String> problems = new ArrayList<>();
        DatabaseSelection database = new DatabaseSelection("production", "shop", List.of("users"), List.of("flyway_*"), DatabaseSelection.DEFAULT_KINDS,
            List.of("flyway_schema_history"));
        ResolvedSelection selection = SelectionResolver.resolve(database, CATALOG, problems);

        assertThat(problems).isEmpty();
        assertThat(selection.tables()).containsExactly("flyway_schema_history", "users");
    }

    @Test
    void aMissingHistoryTableOrAViewAsHistoryIsAProblem()
    {
        List<String> problems = new ArrayList<>();
        DatabaseSelection database = new DatabaseSelection("production", "shop", List.of("users"), List.of(), DatabaseSelection.DEFAULT_KINDS,
            List.of("schema_version", "orders_view"));
        SelectionResolver.resolve(database, CATALOG, problems);

        assertThat(problems).containsExactly(
            "The history table schema_version does not exist in production.shop",
            "The history table orders_view of production.shop is a view, not a table");
    }

    private static DatabaseSelection database(List<String> includes, List<String> excludes)
    {
        return new DatabaseSelection("production", "shop", includes, excludes, Set.copyOf(DatabaseSelection.DEFAULT_KINDS), List.of());
    }
}
