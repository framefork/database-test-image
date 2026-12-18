package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MySqlGrantsTest
{

    @Test
    void readsGlobalAndDatabasePrivileges()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT USAGE ON *.* TO `reader`@`%`",
            "GRANT SELECT, SHOW VIEW ON `shop`.* TO `reader`@`%`",
            "GRANT TRIGGER ON `a\\_b`.* TO `reader`@`%`",
            "GRANT `reader_role`@`%` TO `reader`@`%`"));

        assertThat(grants.hasGlobal("SELECT")).isFalse();
        assertThat(grants.hasOn("SELECT", "shop")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "a_b")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "axb")).isFalse();
    }

    @Test
    void allPrivilegesCoverEveryPrivilege()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT ALL PRIVILEGES ON *.* TO `root`@`%` WITH GRANT OPTION"));

        assertThat(grants.hasGlobal("SELECT")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isTrue();
    }

    @Test
    void aWildcardDatabaseGrantCoversTheDatabasesItMatches()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT SELECT, TRIGGER ON `shop%`.* TO `reader`@`%`", "GRANT SELECT ON `odd``name`.* TO `reader`@`%`"));

        assertThat(grants.hasOn("TRIGGER", "shop_sk")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "other")).isFalse();
        assertThat(grants.hasOn("SELECT", "odd`name")).isTrue();
    }

    @Test
    void ignoresTableAndProxyGrants()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT (id), TRIGGER ON `shop`.`orders` TO `reader`@`%`",
            "GRANT PROXY ON ``@`` TO `reader`@`%`"));

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasGlobal("PROXY")).isFalse();
    }
}
