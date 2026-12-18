package org.framefork.database.test.image.postgres.testing;

/** Pinned sessions on PostgreSQL 18. */
class Postgres18ConnectionTest extends PostgresConnectionSuite
{

    @Override
    String image()
    {
        return "postgres:18.7";
    }
}
