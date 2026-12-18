package org.framefork.database.test.image.mysql.testing;

/** Data rows on MySQL 8.4 LTS. */
class MySql84DataRowsTest extends MySqlDataRowsSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
