package org.framefork.database.test.image.internal.schema;

/** Where the schema scripts report what they selected and what the user should look at. */
public interface BuildLog
{

    void info(String message);

    /** Something that builds, but that the user should check, such as a foreign key to a table that the image does not hold. */
    void warn(String message);
}
