package org.framefork.database.test.image.postgres.testing;

/** Schema scripts on PostgreSQL 18. */
class Postgres18SchemaScriptTest extends PostgresSchemaScriptSuite
{

    @Override
    String image()
    {
        return "postgres:18.7";
    }
}
