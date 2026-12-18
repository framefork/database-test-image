package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.framefork.database.test.image.internal.schema.Models.foreignKey;
import static org.framefork.database.test.image.internal.schema.Models.function;
import static org.framefork.database.test.image.internal.schema.Models.table;
import static org.framefork.database.test.image.internal.schema.Models.trigger;
import static org.framefork.database.test.image.internal.schema.Models.uses;
import static org.framefork.database.test.image.internal.schema.Models.view;

import java.util.List;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.SchemaModel;
import org.junit.jupiter.api.Test;

class DependencyCheckTest
{

    @Test
    void reportsOneLinePerMissingEdgeSorted()
    {
        DependencyCheck.Report report = DependencyCheck.check(model(
            table("shop", "orders"),
            view("shop", "v_orders", null, uses(ObjectKind.TABLE, "shop", "orders"), uses(ObjectKind.TABLE, "shop", "customers"), uses(ObjectKind.FUNCTION, "shop", "fmt")),
            view("shop", "v_regions", null, uses(ObjectKind.TABLE, "other", "regions"), uses(ObjectKind.TABLE, "other", "regions"))));

        assertThat(report.missing()).containsExactly(
            "shop.v_orders -> shop.customers",
            "shop.v_orders -> shop.fmt",
            "shop.v_regions -> other.regions");
        assertThat(report.warnings()).isEmpty();
    }

    @Test
    void aReferenceToATableFindsAViewOfThatName()
    {
        DependencyCheck.Report report = DependencyCheck.check(model(
            view("shop", "base", null),
            view("shop", "top", null, uses(ObjectKind.TABLE, "shop", "base")),
            function("shop", "fmt", null),
            view("shop", "calls", null, uses(ObjectKind.FUNCTION, "shop", "fmt"))));

        assertThat(report.missing()).isEmpty();
    }

    @Test
    void aMySqlForeignKeyToATableOutsideTheImageIsAWarning()
    {
        DependencyCheck.Report report = DependencyCheck.check(model(
            table("shop", "customers"),
            table("shop", "orders", foreignKey("fk_orders_customer", "shop", "customers"), foreignKey("fk_orders_region", "other", "regions"))));

        assertThat(report.missing()).isEmpty();
        assertThat(report.warnings()).containsExactly("shop.orders: the foreign key fk_orders_region references other.regions, which the image does not hold. The image builds,"
            + " but inserting a row whose key columns are not null fails");
    }

    @Test
    void objectsOfSystemSchemasAndTriggerTablesAreNeverMissing()
    {
        DependencyCheck.Report report = DependencyCheck.check(model(
            table("shop", "orders"),
            trigger("shop", "orders_ai", "orders", null),
            view("shop", "v_users", null, uses(ObjectKind.TABLE, "mysql", "user"), uses(ObjectKind.TABLE, "performance_schema", "threads"))));

        assertThat(report.missing()).isEmpty();
    }

    private static SchemaModel model(DatabaseObject... objects)
    {
        return new SchemaModel(Dialect.MYSQL, List.of("shop"), List.of(objects), null);
    }
}
