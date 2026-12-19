package org.framefork.database.test.image.internal.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MySqlGrantsTest
{

    @Test
    void readsGlobalPrivilegesOnly()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT USAGE, SHOW_ROUTINE ON *.* TO `reader`@`%`",
            "GRANT SELECT, SHOW VIEW ON `shop`.* TO `reader`@`%`",
            "GRANT `reader_role`@`%` TO `reader`@`%`"));

        assertThat(grants.hasGlobalGrant("SHOW_ROUTINE")).isTrue();
        assertThat(grants.hasGlobalGrant("SELECT")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "shop")).isFalse();
    }

    @Test
    void allPrivilegesCoverEveryPrivilege()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT ALL PRIVILEGES ON *.* TO `root`@`%` WITH GRANT OPTION"));

        assertThat(grants.hasGlobalGrant("SHOW_ROUTINE")).isTrue();
        assertThat(grants.hasGlobalOn("SELECT", "shop")).isTrue();
    }

    @Test
    void ignoresTableAndProxyGrants()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT (id), TRIGGER ON `shop`.`orders` TO `reader`@`%`",
            "GRANT PROXY ON ``@`` TO `reader`@`%`"));

        assertThat(grants.hasGlobalGrant("SELECT")).isFalse();
        assertThat(grants.hasGlobalGrant("PROXY")).isFalse();
    }

    /** The shape of an account whose privileges come from a default role, on a server with partial revokes. */
    @Test
    void aPartialRevokeTakesAGlobalPrivilegeAwayOnItsDatabaseOnly()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT, SHOW VIEW, SHOW_ROUTINE ON *.* TO `reader`@`%`",
            "REVOKE SELECT ON `shop`.* FROM `reader`@`%`",
            "GRANT `app_reader_role`@`%` TO `reader`@`%`"));

        assertThat(grants.hasGlobalOn("SELECT", "shop")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "other")).isTrue();
        assertThat(grants.hasGlobalOn("SHOW VIEW", "shop")).isTrue();
        assertThat(grants.hasGlobalGrant("SELECT")).isTrue();
    }

    /** MySQL lists every revoked privilege of a partial revoke, never ALL PRIVILEGES. */
    @Test
    void aPartialRevokeOfAGlobalAllTakesTheListedPrivileges()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT ALL PRIVILEGES ON *.* TO `admin`@`%`",
            "REVOKE SELECT, INSERT, SHOW VIEW, TRIGGER ON `shop`.* FROM `admin`@`%`"));

        assertThat(grants.hasGlobalOn("SELECT", "shop")).isFalse();
        assertThat(grants.hasGlobalOn("EVENT", "shop")).isTrue();
        assertThat(grants.hasGlobalOn("SELECT", "other")).isTrue();
    }

    /** With partial revokes, MySQL compares a revoke's database name byte for byte: {@code _}, {@code %} and {@code \} are plain characters. */
    @Test
    void aPartialRevokeNamesExactlyOneDatabase()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT SELECT ON *.* TO `reader`@`%`", "REVOKE SELECT ON `a\\_b`.* FROM `reader`@`%`",
            "REVOKE SELECT ON `sho%`.* FROM `reader`@`%`"));

        assertThat(grants.hasGlobalOn("SELECT", "a\\_b")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "a_b")).isTrue();
        assertThat(grants.hasGlobalOn("SELECT", "sho%")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "shop")).isTrue();
    }

    /** With {@code ANSI_QUOTES}, {@code SHOW GRANTS} quotes names in double quotes; with {@code sql_quote_show_create=0}, it does not quote them. */
    @Test
    void readsDatabaseNamesInDoubleQuotesAndWithoutQuotes()
    {
        MySqlGrants doubleQuotes = MySqlGrants.parse(List.of("GRANT SELECT ON *.* TO \"reader\"@\"%\"", "REVOKE SELECT ON \"shop\".* FROM \"reader\"@\"%\"",
            "REVOKE SELECT ON \"odd\"\"name\".* FROM \"reader\"@\"%\""));
        MySqlGrants bare = MySqlGrants.parse(List.of("GRANT SELECT ON *.* TO reader@%", "REVOKE SELECT ON other.* FROM reader@%"));

        assertThat(doubleQuotes.hasGlobalOn("SELECT", "shop")).isFalse();
        assertThat(doubleQuotes.hasGlobalOn("SELECT", "odd\"name")).isFalse();
        assertThat(doubleQuotes.hasGlobalOn("SELECT", "other")).isTrue();
        assertThat(bare.hasGlobalOn("SELECT", "other")).isFalse();
        assertThat(bare.hasGlobalOn("SELECT", "shop")).isTrue();
    }

    /** A revoke that cannot be read may name any database, so the global SELECT is confirmed on none. */
    @Test
    void anUnreadableRevokeConfirmsNothing()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT, TRIGGER ON *.* TO `reader`@`%`",
            "REVOKE TRIGGER ON my shop.* FROM `reader`@`%`"));

        assertThat(grants.hasGlobalOn("SELECT", "other")).isFalse();
        // The global grant still lists its privileges, which the SHOW_ROUTINE check reads: MySQL cannot revoke SHOW_ROUTINE partially.
        assertThat(grants.hasGlobalGrant("SELECT")).isTrue();
    }
}
