package org.framefork.database.test.image.mysql.testing;

/** Schema scripts on MySQL 8.4 LTS. */
class MySql84SchemaScriptTest extends MySqlSchemaScriptSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
