package org.framefork.database.test.image.mysql.testing;

/** Pinned sessions on MySQL 8.4 LTS. */
class MySql84ConnectionTest extends MySqlConnectionSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
