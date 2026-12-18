package org.framefork.database.test.image.gradle;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.file.ProjectLayout;

/** {@code references { }}: the files that pin the image's tag, rewritten after every build. Each must match exactly once. */
public class ReferencesSpec
{

    private final ProjectLayout layout;
    private final List<Reference> references = new ArrayList<>();

    @Inject
    public ReferencesSpec(ProjectLayout layout)
    {
        this.layout = layout;
    }

    /** {@code <constant> = "<tag>"}, as in a Java, Kotlin or Python constant. The file is relative to the project directory. */
    public void constant(Object file, String constant)
    {
        references.add(new Reference(resolve(file), constant, false));
    }

    /** A regular expression in multi-line mode whose one group holds the tag. The file is relative to the project directory. */
    public void regex(Object file, String regex)
    {
        references.add(new Reference(resolve(file), regex, true));
    }

    List<Reference> references()
    {
        return List.copyOf(references);
    }

    private File resolve(Object file)
    {
        return layout.files(file).getSingleFile();
    }

    record Reference(File file, String value, boolean regex)
    {
    }
}
