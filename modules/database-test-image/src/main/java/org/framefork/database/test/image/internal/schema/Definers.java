package org.framefork.database.test.image.internal.schema;

/** Which account the MySQL views, routines, triggers and events of an image run as. */
public enum Definers
{

    /**
     * Their production definers. The schema script creates each definer account that the image does not have, locked, with every privilege on the
     * image's databases and none elsewhere.
     */
    KEEP,

    /** The credentials user of the image. */
    REWRITE,
}
