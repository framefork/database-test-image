package org.framefork.database.test.image.mysql.testing;

/** Image builds on MySQL 8.4 LTS. */
class MySql84ImageBuildTest extends MySqlImageBuildSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
