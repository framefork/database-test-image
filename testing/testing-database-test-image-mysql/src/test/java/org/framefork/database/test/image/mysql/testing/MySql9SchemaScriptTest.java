package org.framefork.database.test.image.mysql.testing;

/** Schema scripts on MySQL 9.7 LTS. */
class MySql9SchemaScriptTest extends MySqlSchemaScriptSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
