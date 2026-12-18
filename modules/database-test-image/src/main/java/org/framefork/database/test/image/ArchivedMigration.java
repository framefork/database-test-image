package org.framefork.database.test.image;

import java.io.File;

/** A migration file that a run moved from a rule's source folder into its target folder. */
public record ArchivedMigration(File from, File to)
{
}
