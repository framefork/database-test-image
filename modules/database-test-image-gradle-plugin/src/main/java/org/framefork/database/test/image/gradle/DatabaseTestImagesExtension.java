package org.framefork.database.test.image.gradle;

import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.tasks.Nested;

/** {@code databaseTestImages { }}: the production connections and the images built from them. */
public abstract class DatabaseTestImagesExtension
{

    public static final String NAME = "databaseTestImages";

    @Nested
    public abstract ConnectionsSpec getConnections();

    public void connections(Action<? super ConnectionsSpec> action)
    {
        action.execute(getConnections());
    }

    public abstract NamedDomainObjectContainer<ImageSpec> getImages();

    public void images(Action<? super NamedDomainObjectContainer<ImageSpec>> action)
    {
        action.execute(getImages());
    }
}
