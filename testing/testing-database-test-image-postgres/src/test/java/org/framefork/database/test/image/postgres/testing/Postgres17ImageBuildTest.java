package org.framefork.database.test.image.postgres.testing;

/** Image builds on PostgreSQL 17. */
class Postgres17ImageBuildTest extends PostgresImageBuildSuite
{

    @Override
    String image()
    {
        return "postgres:17.12";
    }
}
