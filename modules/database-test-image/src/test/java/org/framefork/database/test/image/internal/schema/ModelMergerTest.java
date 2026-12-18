package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.framefork.database.test.image.internal.schema.Models.schema;
import static org.framefork.database.test.image.internal.schema.Models.table;
import static org.framefork.database.test.image.internal.schema.Models.view;

import java.util.List;
import org.framefork.schema.dump.DatabaseObject;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.Schema;
import org.framefork.schema.dump.SchemaModel;
import org.junit.jupiter.api.Test;

class ModelMergerTest
{

    @Test
    void mergesTheObjectsAndSchemasOfEveryModel()
    {
        SchemaModel merged = ModelMerger.merge(Dialect.MYSQL, List.of(
            sourced("a.shop", List.of("shop"), table("shop", "orders")),
            sourced("a.shop", List.of("shop"), schema("shop", "utf8mb4_0900_ai_ci", false)),
            sourced("b.other", List.of("other"), schema("other", "utf8mb4_0900_ai_ci", false), view("other", "regions", null))));

        assertThat(merged.schemas()).containsExactly("shop", "other");
        assertThat(merged.objects()).extracting(object -> object.name().toString()).containsExactly("shop.orders", "shop.shop", "other.other", "other.regions");
    }

    @Test
    void aSchemaThatTwoLoadsHoldAlikeIsKeptOnceAsTheSelectedOne()
    {
        SchemaModel merged = ModelMerger.merge(Dialect.MYSQL, List.of(
            sourced("a.shop", List.of("shop"), schema("shop", "utf8mb4_0900_ai_ci", true)),
            sourced("a.shop", List.of("shop"), schema("shop", "utf8mb4_0900_ai_ci", false))));

        assertThat(merged.objects(Schema.class)).singleElement().satisfies(schema -> assertThat(schema.dependency()).isFalse());
    }

    @Test
    void aSchemaThatDiffersBetweenTwoConnectionsFails()
    {
        assertThatThrownBy(() -> ModelMerger.merge(Dialect.MYSQL, List.of(
            sourced("a.shop", List.of("shop"), schema("shop", "utf8mb4_0900_ai_ci", false)),
            sourced("b.shop", List.of("shop"), schema("shop", "utf8mb4_czech_ci", false)))))
            .isInstanceOf(SchemaScriptException.class)
            .hasMessage("The schema shop.shop comes from both a.shop and b.shop; an image can hold only one of them");
    }

    @Test
    void aTableAndAViewOfOneNameFromTwoConnectionsFail()
    {
        assertThatThrownBy(() -> ModelMerger.merge(Dialect.MYSQL, List.of(
            sourced("a.shop", List.of("shop"), table("shop", "orders")),
            sourced("b.shop", List.of("shop"), view("shop", "orders", null)))))
            .isInstanceOf(SchemaScriptException.class)
            .hasMessage("The view shop.orders comes from both a.shop and b.shop; an image can hold only one of them");
    }

    private static ModelMerger.SourcedModel sourced(String ref, List<String> schemas, DatabaseObject... objects)
    {
        return new ModelMerger.SourcedModel(ref, new SchemaModel(Dialect.MYSQL, schemas, List.of(objects), null));
    }
}
