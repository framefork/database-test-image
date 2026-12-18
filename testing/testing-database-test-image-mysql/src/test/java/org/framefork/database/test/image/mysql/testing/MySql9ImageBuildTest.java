package org.framefork.database.test.image.mysql.testing;

/** Image builds on MySQL 9.7 LTS. */
class MySql9ImageBuildTest extends MySqlImageBuildSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
