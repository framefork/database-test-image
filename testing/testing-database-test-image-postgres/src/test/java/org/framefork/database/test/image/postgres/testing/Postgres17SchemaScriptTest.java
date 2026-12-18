package org.framefork.database.test.image.postgres.testing;

/** Schema scripts on PostgreSQL 17. */
class Postgres17SchemaScriptTest extends PostgresSchemaScriptSuite
{

    @Override
    String image()
    {
        return "postgres:17.12";
    }
}
