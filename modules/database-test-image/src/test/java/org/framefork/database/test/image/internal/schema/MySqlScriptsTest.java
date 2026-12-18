package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.framefork.database.test.image.internal.schema.Models.function;
import static org.framefork.database.test.image.internal.schema.Models.table;
import static org.framefork.database.test.image.internal.schema.Models.trigger;
import static org.framefork.database.test.image.internal.schema.Models.view;

import java.util.List;
import org.framefork.schema.dump.Dialect;
import org.framefork.schema.dump.SchemaModel;
import org.junit.jupiter.api.Test;

class MySqlScriptsTest
{

    private static final SchemaModel MODEL = new SchemaModel(Dialect.MYSQL, List.of("shop", "other_db"), List.of(
        table("shop", "orders"),
        view("shop", "v_orders", "report@localhost"),
        view("shop", "v_mine", "test@%"),
        view("shop", "v_root", "root@localhost"),
        function("shop", "fmt", "app@%"),
        trigger("shop", "orders_ai", "orders", "app@%")), null);

    private static final List<DatabaseSelection> DATABASES = List.of(
        new DatabaseSelection("a", "shop", List.of("*"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of()),
        new DatabaseSelection("b", "other_db", List.of("*"), List.of(), DatabaseSelection.DEFAULT_KINDS, List.of()));

    @Test
    void keepCreatesEachMissingDefinerLockedWithPrivilegesOnTheImageDatabasesOnly()
    {
        assertThat(MySqlScripts.preparation(MODEL, DATABASES, "test", Definers.KEEP)).isEqualTo("""
            SET NAMES utf8mb4;
            SET GLOBAL log_bin_trust_function_creators = 1;
            CREATE USER IF NOT EXISTS `app`@`%` ACCOUNT LOCK;
            GRANT ALL PRIVILEGES ON `other\\_db`.* TO `app`@`%`;
            GRANT ALL PRIVILEGES ON `shop`.* TO `app`@`%`;
            CREATE USER IF NOT EXISTS `report`@`localhost` ACCOUNT LOCK;
            GRANT ALL PRIVILEGES ON `other\\_db`.* TO `report`@`localhost`;
            GRANT ALL PRIVILEGES ON `shop`.* TO `report`@`localhost`;
            GRANT ALL PRIVILEGES ON `other\\_db`.* TO `test`@`%`;
            GRANT ALL PRIVILEGES ON `shop`.* TO `test`@`%`;

            """);
    }

    @Test
    void rewriteCreatesNoAccount()
    {
        assertThat(MySqlScripts.preparation(MODEL, DATABASES, "test", Definers.REWRITE)).isEqualTo("""
            SET NAMES utf8mb4;
            SET GLOBAL log_bin_trust_function_creators = 1;
            GRANT ALL PRIVILEGES ON `other\\_db`.* TO `test`@`%`;
            GRANT ALL PRIVILEGES ON `shop`.* TO `test`@`%`;

            """);
    }

    @Test
    void quotesAccountsAndEscapesTheWildcardsOfAGrant()
    {
        assertThat(MySqlScripts.account("we`ird@user@10.0.0.%")).isEqualTo("`we``ird@user`@`10.0.0.%`");
        assertThat(MySqlScripts.grantDatabase("a_b%c\\d")).isEqualTo("`a\\_b\\%c\\\\d`");
    }
}
