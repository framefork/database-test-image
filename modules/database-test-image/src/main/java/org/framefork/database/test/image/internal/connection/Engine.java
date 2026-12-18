package org.framefork.database.test.image.internal.connection;

/** The database a connection reads from, with what it takes to load its JDBC driver by name. */
public enum Engine
{

    MYSQL("MySQL", "com.mysql.cj.jdbc.Driver", "jdbc:mysql:", "com.mysql:mysql-connector-j", "com.google.cloud.sql.mysql.SocketFactory"),

    POSTGRESQL("PostgreSQL", "org.postgresql.Driver", "jdbc:postgresql:", "org.postgresql:postgresql", "com.google.cloud.sql.postgres.SocketFactory"),
    ;

    private final String displayName;
    private final String driverClass;
    private final String urlPrefix;
    private final String driverArtifact;
    private final String cloudSqlSocketFactory;

    Engine(String displayName, String driverClass, String urlPrefix, String driverArtifact, String cloudSqlSocketFactory)
    {
        this.displayName = displayName;
        this.driverClass = driverClass;
        this.urlPrefix = urlPrefix;
        this.driverArtifact = driverArtifact;
        this.cloudSqlSocketFactory = cloudSqlSocketFactory;
    }

    public String displayName()
    {
        return displayName;
    }

    public String driverClass()
    {
        return driverClass;
    }

    /** What every JDBC URL of this engine starts with. */
    public String urlPrefix()
    {
        return urlPrefix;
    }

    /** The Maven coordinates of the driver, for the message when it is missing. */
    public String driverArtifact()
    {
        return driverArtifact;
    }

    public String cloudSqlSocketFactory()
    {
        return cloudSqlSocketFactory;
    }
}
