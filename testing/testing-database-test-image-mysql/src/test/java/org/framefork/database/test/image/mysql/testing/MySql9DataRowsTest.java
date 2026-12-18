package org.framefork.database.test.image.mysql.testing;

/** Data rows on MySQL 9.7 LTS. */
class MySql9DataRowsTest extends MySqlDataRowsSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
