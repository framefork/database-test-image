/**
 * Builds container images of MySQL and PostgreSQL databases that hold the production schema, its migration history and selected reference rows, for tests.
 *
 * <p>{@code org.framefork.database.test.image} holds the configuration and the operations. Every other package is internal.
 *
 * <p>The records of the configuration may gain components in any 0.x release, which changes their constructors. A build tool plugin is released together
 * with this module and needs the module of its own version.
 */
module org.framefork.database.test.image {
    requires transitive org.jspecify;
    requires java.net.http;
    requires java.sql;
    requires com.google.gson;
    requires org.framefork.schema.dump;

    exports org.framefork.database.test.image;
}
