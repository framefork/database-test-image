package org.framefork.database.test.image.postgres.testing;

/** Pinned sessions on PostgreSQL 17. */
class Postgres17ConnectionTest extends PostgresConnectionSuite
{

    @Override
    String image()
    {
        return "postgres:17.12";
    }
}
