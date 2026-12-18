package org.framefork.database.test.image.postgres.testing;

/** Image builds on PostgreSQL 18. */
class Postgres18ImageBuildTest extends PostgresImageBuildSuite
{

    @Override
    String image()
    {
        return "postgres:18.7";
    }
}
