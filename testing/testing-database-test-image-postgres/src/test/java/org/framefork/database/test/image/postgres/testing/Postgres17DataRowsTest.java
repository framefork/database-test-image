package org.framefork.database.test.image.postgres.testing;

/** Data rows on PostgreSQL 17. */
class Postgres17DataRowsTest extends PostgresDataRowsSuite
{

    @Override
    String image()
    {
        return "postgres:17.12";
    }
}
