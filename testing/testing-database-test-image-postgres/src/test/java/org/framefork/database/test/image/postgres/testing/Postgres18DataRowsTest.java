package org.framefork.database.test.image.postgres.testing;

/** Data rows on PostgreSQL 18. */
class Postgres18DataRowsTest extends PostgresDataRowsSuite
{

    @Override
    String image()
    {
        return "postgres:18.7";
    }
}
