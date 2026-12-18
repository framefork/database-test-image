package org.framefork.database.test.image.internal.connection;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Checks that the build gives the test JVM a home of its own, so no test can reach a Google service, such as the Cloud SQL Admin API, with the credentials
 * of the machine.
 */
class IsolatedTestHomeTest
{

    @Test
    void theTestJvmHasAnIsolatedHomeAndNoGoogleCredentials()
    {
        Path home = Path.of(System.getProperty("user.home"));
        assertThat(home.toString()).contains("/build/test-home/");
        assertThat(System.getenv("HOME")).isEqualTo(home.toString());
        assertThat(home.resolve(".config/gcloud")).doesNotExist();

        assertThat(Path.of(System.getenv("GOOGLE_APPLICATION_CREDENTIALS"))).startsWithRaw(home).doesNotExist();
        assertThat(Path.of(System.getenv("CLOUDSDK_CONFIG"))).startsWithRaw(home).isEmptyDirectory();
    }
}
