package org.framefork.database.test.image.mysql.testing;

/** Pinned sessions on MySQL 9.7 LTS. */
class MySql9ConnectionTest extends MySqlConnectionSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
