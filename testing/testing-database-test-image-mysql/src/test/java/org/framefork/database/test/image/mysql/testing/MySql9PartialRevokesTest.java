package org.framefork.database.test.image.mysql.testing;

/** The TRIGGER check under partial revokes on MySQL 9.7 LTS. */
class MySql9PartialRevokesTest extends MySqlPartialRevokesSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
