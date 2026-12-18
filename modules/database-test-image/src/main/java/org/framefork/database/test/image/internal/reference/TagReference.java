package org.framefork.database.test.image.internal.reference;

import java.nio.file.Path;

/**
 * A place in a file that pins the image tag, such as a constant in a test base class or the image line of a compose file. The configuration names every
 * file; nothing searches for them.
 */
public sealed interface TagReference
{

    /** The file that holds the tag. */
    Path file();

    /** How a message names this reference: the file and what is looked for in it. */
    String describe();

    /**
     * An assignment {@code NAME = "<tag>"}, as a Java, Kotlin or Python constant writes it, also with a type between the name and {@code =}, as in
     * {@code const val NAME: String = "<tag>"}. {@code NAME} matches only as a whole name, so a constant {@code OTHER_NAME} or a variable {@code $NAME} is
     * never touched. The value is in double quotes, on one line, without a quote in it.
     */
    record Constant(Path file, String name) implements TagReference
    {

        @Override
        public String describe()
        {
            return file + ": constant " + name;
        }
    }

    /**
     * A regular expression with exactly one capture group, which holds the tag. {@code ^} and {@code $} match at the start and the end of every line.
     */
    record Regex(Path file, String regex) implements TagReference
    {

        @Override
        public String describe()
        {
            return file + ": regex " + regex;
        }
    }
}
