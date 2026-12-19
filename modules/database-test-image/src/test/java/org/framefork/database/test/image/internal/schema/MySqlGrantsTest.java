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
            "GRANT `reader_role`@`%` TO `reader`@`%`"), false);

        assertThat(grants.hasGlobal("SELECT")).isFalse();
        assertThat(grants.hasOn("SELECT", "shop")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "a_b")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "axb")).isFalse();
    }

    @Test
    void allPrivilegesCoverEveryPrivilege()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT ALL PRIVILEGES ON *.* TO `root`@`%` WITH GRANT OPTION"), false);

        assertThat(grants.hasGlobal("SELECT")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isTrue();
    }

    @Test
    void aWildcardDatabaseGrantCoversTheDatabasesItMatches()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT SELECT, TRIGGER ON `shop%`.* TO `reader`@`%`", "GRANT SELECT ON `odd``name`.* TO `reader`@`%`"), false);

        assertThat(grants.hasOn("TRIGGER", "shop_sk")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "other")).isFalse();
        assertThat(grants.hasOn("SELECT", "odd`name")).isTrue();
    }

    @Test
    void ignoresTableAndProxyGrants()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT (id), TRIGGER ON `shop`.`orders` TO `reader`@`%`",
            "GRANT PROXY ON ``@`` TO `reader`@`%`"), false);

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasGlobal("PROXY")).isFalse();
    }

    /** The shape of an account whose privileges come from a default role, on a server with partial revokes. */
    @Test
    void aPartialRevokeTakesAGlobalPrivilegeAwayOnItsDatabaseOnly()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT, SHOW VIEW, TRIGGER ON *.* TO `reader`@`%`",
            "REVOKE SELECT, TRIGGER ON `shop`.* FROM `reader`@`%`",
            "GRANT `app_reader_role`@`%` TO `reader`@`%`"), true);

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "other")).isTrue();
        assertThat(grants.hasOn("SHOW VIEW", "shop")).isTrue();
        assertThat(grants.hasGlobalOn("SELECT", "shop")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "other")).isTrue();
        assertThat(grants.hasGlobal("SELECT")).isFalse();
        assertThat(grants.hasGlobal("SHOW VIEW")).isTrue();
    }

    /** MySQL lists every revoked privilege of a partial revoke, never ALL PRIVILEGES. */
    @Test
    void aPartialRevokeOfAGlobalAllTakesTheListedPrivileges()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT ALL PRIVILEGES ON *.* TO `admin`@`%`",
            "REVOKE SELECT, INSERT, SHOW VIEW, TRIGGER ON `shop`.* FROM `admin`@`%`"), true);

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("EVENT", "shop")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "other")).isTrue();
    }
    /** With partial revokes, MySQL compares a grant's database name byte for byte: {@code _}, {@code %} and {@code \} are plain characters. */
    @Test
    void withPartialRevokesADatabaseGrantNamesExactlyOneDatabase()
    {
        List<String> statements = List.of("GRANT TRIGGER ON `shop%`.* TO `reader`@`%`", "GRANT TRIGGER ON `a\\_b`.* TO `reader`@`%`", "GRANT TRIGGER ON `c_d`.* TO `reader`@`%`");
        MySqlGrants literal = MySqlGrants.parse(statements, true);
        MySqlGrants patterns = MySqlGrants.parse(statements, false);

        assertThat(literal.hasOn("TRIGGER", "shop_sk")).isFalse();
        assertThat(literal.hasOn("TRIGGER", "shop%")).isTrue();
        assertThat(literal.hasOn("TRIGGER", "a_b")).isFalse();
        assertThat(literal.hasOn("TRIGGER", "a\\_b")).isTrue();
        assertThat(literal.hasOn("TRIGGER", "cxd")).isFalse();
        assertThat(literal.hasOn("TRIGGER", "c_d")).isTrue();
        assertThat(patterns.hasOn("TRIGGER", "shop_sk")).isTrue();
        assertThat(patterns.hasOn("TRIGGER", "a_b")).isTrue();
        assertThat(patterns.hasOn("TRIGGER", "cxd")).isTrue();
    }

    @Test
    void withPartialRevokesARevokeNamesExactlyOneDatabase()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT TRIGGER ON *.* TO `reader`@`%`", "REVOKE TRIGGER ON `a\\_b`.* FROM `reader`@`%`"), true);

        assertThat(grants.hasOn("TRIGGER", "a\\_b")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "a_b")).isTrue();
    }

    /** One role revokes on a database what another role grants there: MySQL applies the revoke. */
    @Test
    void aPartialRevokeWinsOverADatabaseGrant()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT, TRIGGER ON *.* TO `reader`@`%`",
            "GRANT TRIGGER ON `shop`.* TO `reader`@`%`",
            "REVOKE TRIGGER ON `shop`.* FROM `reader`@`%`",
            "GRANT `global_role`@`%`,`shop_role`@`%` TO `reader`@`%`"), true);

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
    }

    /** MySQL uses the first database grant that matches; one that names the database exactly comes first. */
    @Test
    void anExactDatabaseGrantHidesAPatternThatAlsoMatches()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT SELECT ON `shop`.* TO `reader`@`%`", "GRANT SELECT, TRIGGER ON `sho%`.* TO `reader`@`%`"), false);

        assertThat(grants.hasOn("SELECT", "shop")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "shoes")).isTrue();
    }

    /** With an active role, MySQL may use a pattern before a grant whose name escapes its wildcards, so an escaped name does not decide alone. */
    @Test
    void anEscapedDatabaseNameIsOneMorePattern()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT SELECT, TRIGGER ON `my\\_db`.* TO `reader`@`%`", "GRANT SELECT ON `my%`.* TO `reader`@`%`"), false);
        MySqlGrants alone = MySqlGrants.parse(List.of("GRANT SELECT, TRIGGER ON `my\\_db`.* TO `reader`@`%`"), false);

        assertThat(grants.hasOn("SELECT", "my_db")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "my_db")).isFalse();
        assertThat(alone.hasOn("TRIGGER", "my_db")).isTrue();
    }

    /** Which of two matching patterns MySQL uses depends on its sort order, so both must hold the privilege. */
    @Test
    void everyMatchingPatternMustHoldThePrivilege()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT ON `shop%`.* TO `reader`@`%`",
            "GRANT SELECT, TRIGGER ON `sh%`.* TO `reader`@`%`",
            "GRANT SELECT, TRIGGER ON `sh_p`.* TO `reader`@`%`"), false);

        assertThat(grants.hasOn("SELECT", "shop")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "ship")).isTrue();
        assertThat(grants.hasOn("TRIGGER", "shelf")).isTrue();
    }

    /** With {@code ANSI_QUOTES}, {@code SHOW GRANTS} quotes names in double quotes; with {@code sql_quote_show_create=0}, it does not quote them. */
    @Test
    void readsDatabaseNamesInDoubleQuotesAndWithoutQuotes()
    {
        MySqlGrants doubleQuotes = MySqlGrants.parse(List.of("GRANT TRIGGER ON *.* TO \"reader\"@\"%\"", "REVOKE TRIGGER ON \"shop\".* FROM \"reader\"@\"%\"",
            "GRANT TRIGGER ON \"odd\"\"name\".* TO \"other\"@\"%\""), true);
        MySqlGrants bare = MySqlGrants.parse(List.of("GRANT SELECT ON *.* TO reader@%", "GRANT TRIGGER ON shop.* TO reader@%", "REVOKE SELECT ON other.* FROM reader@%"),
            true);

        assertThat(doubleQuotes.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(doubleQuotes.hasOn("TRIGGER", "other")).isTrue();
        assertThat(bare.hasOn("TRIGGER", "shop")).isTrue();
        assertThat(bare.hasGlobalOn("SELECT", "other")).isFalse();
        assertThat(bare.hasGlobalOn("SELECT", "shop")).isTrue();
    }

    /** A revoke that cannot be read may name any database, so neither a global nor a database grant confirms anything. */
    @Test
    void anUnreadableRevokeConfirmsNothing()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of(
            "GRANT SELECT, TRIGGER ON *.* TO `reader`@`%`",
            "GRANT TRIGGER ON `shop`.* TO `reader`@`%`",
            "REVOKE TRIGGER ON my shop.* FROM `reader`@`%`"), true);

        assertThat(grants.hasOn("TRIGGER", "shop")).isFalse();
        assertThat(grants.hasOn("TRIGGER", "other")).isFalse();
        assertThat(grants.hasGlobal("SELECT")).isFalse();
        assertThat(grants.hasGlobalOn("SELECT", "other")).isFalse();
        // The global grant still lists its privileges, which the SHOW_ROUTINE check reads: MySQL cannot revoke SHOW_ROUTINE partially.
        assertThat(grants.hasGlobalGrant("SELECT")).isTrue();
    }

    /** A partial revoke exists only when the server has partial revokes on, even when reading the setting failed. */
    @Test
    void aPartialRevokeTurnsTheWildcardsOff()
    {
        MySqlGrants grants = MySqlGrants.parse(List.of("GRANT TRIGGER ON `shop%`.* TO `reader`@`%`", "GRANT SELECT ON *.* TO `reader`@`%`",
            "REVOKE SELECT ON `other`.* FROM `reader`@`%`"), false);

        assertThat(grants.hasOn("TRIGGER", "shop_sk")).isFalse();
    }
}
