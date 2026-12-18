package org.framefork.database.test.image.internal.image;

/** How the image holds the database. */
public enum BakeMode
{

    /** The build starts the server once and keeps its data directory, so a container starts with the database ready, in under a second. */
    DATA_DIR("data-dir"),

    /** The image holds the init scripts, and every new container runs them at its start. */
    INIT_SCRIPTS("init-scripts"),
    ;

    private final String configValue;

    BakeMode(String configValue)
    {
        this.configValue = configValue;
    }

    /** The value the configuration names the mode by. */
    public String configValue()
    {
        return configValue;
    }
}
