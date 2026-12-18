package org.framefork.database.test.image.mysql.testing;

/** The TRIGGER check under partial revokes on MySQL 8.4 LTS. */
class MySql84PartialRevokesTest extends MySqlPartialRevokesSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
