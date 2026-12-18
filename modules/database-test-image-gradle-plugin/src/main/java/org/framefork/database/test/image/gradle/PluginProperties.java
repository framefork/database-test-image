package org.framefork.database.test.image.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/** The versions written into the plugin jar at build time: the plugin's own, for the core module, and those of the drivers the plugin is tested with. */
record PluginProperties(String version, String mysqlConnectorVersion, String postgresqlVersion, String cloudSqlConnectorVersion)
{

    private static final String RESOURCE = "database-test-image-plugin.properties";

    static PluginProperties load()
    {
        Properties properties = new Properties();
        try (InputStream in = PluginProperties.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("The plugin jar misses its resource " + RESOURCE);
            }
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new PluginProperties(
            required(properties, "version"),
            required(properties, "mysqlConnectorVersion"),
            required(properties, "postgresqlVersion"),
            required(properties, "cloudSqlConnectorVersion"));
    }

    private static String required(Properties properties, String key)
    {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalStateException("The plugin's " + RESOURCE + " misses " + key);
        }
        return value;
    }
}
