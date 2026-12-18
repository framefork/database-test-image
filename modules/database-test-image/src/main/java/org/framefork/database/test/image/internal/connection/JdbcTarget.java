package org.framefork.database.test.image.internal.connection;

import java.util.Properties;

/** What a JDBC driver gets to open a connection: the URL, and the properties with the user and the password. */
record JdbcTarget(String url, Properties properties)
{

    @Override
    public String toString()
    {
        return "JdbcTarget[url=" + JdbcUrl.redacted(url) + "]";
    }
}
