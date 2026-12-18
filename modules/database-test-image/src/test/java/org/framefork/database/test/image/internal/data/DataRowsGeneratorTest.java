package org.framefork.database.test.image.internal.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.framefork.database.test.image.internal.connection.Engine;
import org.framefork.database.test.image.internal.schema.DatabaseSelection;
import org.junit.jupiter.api.Test;

class DataRowsGeneratorTest
{

    @Test
    void reportsEveryConfigurationProblemTogether()
    {
        List<DataTable> tables = List.of(
            new DataTable("countries", "code = 'CZ'; DELETE FROM countries", null, false),
            new DataTable("currencies", null, 0, false),
            new DataTable("big", null, 10_001, false),
            DataTable.rows("currencies"),
            new DataTable("flyway_schema_history", "version > '1'", 10, true));
        DataSelection selection = new DataSelection(database(List.of("flyway_schema_history")), tables);

        assertThat(DataRowsGenerator.configurationProblems(Engine.MYSQL, List.of(selection))).containsExactly(
            "source.shop: the where of the data table countries holds a semicolon; it must be one condition",
            "source.shop: maxRows of the data table currencies is 0; it must be from 1 to 10000",
            "source.shop: maxRows of the data table big is 10001; it must be from 1 to 10000",
            "source.shop: the data table currencies is configured twice",
            "source.shop: the history table flyway_schema_history has a where; a history is always copied whole",
            "source.shop: the history table flyway_schema_history has maxRows; a history is always copied whole");
    }

    @Test
    void theHistoryTablesOfTheSchemaSelectionMatchTheMarkedDataTables()
    {
        assertThatThrownBy(() -> new DataSelection(database(List.of()), List.of(DataTable.history("flyway_schema_history"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The history tables of source.shop are [], but its data tables mark [flyway_schema_history]");
        assertThat(DataSelection.historyTables(List.of(DataTable.rows("a"), DataTable.history("b")))).containsExactly("b");
    }

    @Test
    void mySqlStringsEscapeWhatTheClientWouldChange()
    {
        assertThat(MySqlRows.string("a'b\\c\r\nd\0e")).isEqualTo("'a''b\\\\c\\r\\nd\\0e'");
        assertThat(PostgresRows.string("a'b\\c\r\n")).isEqualTo("'a''b\\c\r\n'");
    }

    private static DatabaseSelection database(List<String> historyTables)
    {
        return new DatabaseSelection("source", "shop", List.of("*"), List.of(), DatabaseSelection.DEFAULT_KINDS, historyTables);
    }
}
