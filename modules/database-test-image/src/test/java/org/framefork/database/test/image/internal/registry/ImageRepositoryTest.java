package org.framefork.database.test.image.internal.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ImageRepositoryTest
{

    @Test
    void aRepositoryWithAHostKeepsItsHostAndPath()
    {
        ImageRepository repository = ImageRepository.parse("registry.example.com/team/shop-mysql");
        assertThat(repository.host()).isEqualTo("registry.example.com");
        assertThat(repository.path()).isEqualTo("team/shop-mysql");
        assertThat(repository.credentialKey()).isEqualTo("registry.example.com");
        assertThat(repository.tagsUri()).hasToString("https://registry.example.com/v2/team/shop-mysql/tags/list?n=1000");
    }

    @Test
    void aRepositoryWithoutAHostIsOnDockerHub()
    {
        for (String name : new String[] {"team/shop-mysql", "docker.io/team/shop-mysql", "index.docker.io/team/shop-mysql"}) {
            ImageRepository repository = ImageRepository.parse(name);
            assertThat(repository.host()).as(name).isEqualTo("registry-1.docker.io");
            assertThat(repository.path()).as(name).isEqualTo("team/shop-mysql");
            assertThat(repository.credentialKey()).as(name).isEqualTo("https://index.docker.io/v1/");
        }
        assertThat(ImageRepository.parse("mysql").path()).isEqualTo("library/mysql");
        assertThat(ImageRepository.parse("docker.io/mysql").path()).isEqualTo("library/mysql");
    }

    @Test
    void aLoopbackRegistryIsSpokenToOverHttp()
    {
        assertThat(ImageRepository.parse("localhost:5000/shop").tagsUri()).hasToString("http://localhost:5000/v2/shop/tags/list?n=1000");
        assertThat(ImageRepository.parse("localhost/shop").loopback()).isTrue();
        assertThat(ImageRepository.parse("127.0.0.1:5000/shop").loopback()).isTrue();
        assertThat(ImageRepository.parse("[::1]:5000/shop").loopback()).isTrue();
        assertThat(ImageRepository.parse("127.example.com/shop").loopback()).isFalse();
        assertThat(ImageRepository.parse("registry.example.com:5000/shop").tagsUri()).hasToString("https://registry.example.com:5000/v2/shop/tags/list?n=1000");
    }

    @Test
    void aTagADigestOrUpperCaseIsRefused()
    {
        assertThatThrownBy(() -> ImageRepository.parse("registry.example.com/shop:1.0")).hasMessage(
            "The repository registry.example.com/shop:1.0 holds a tag; name the repository alone, the build adds the tag");
        assertThatThrownBy(() -> ImageRepository.parse("shop@sha256:abc")).hasMessageContaining("holds a digest");
        assertThatThrownBy(() -> ImageRepository.parse("registry.example.com/Shop")).hasMessageContaining("has the path component 'Shop'");
        assertThatThrownBy(() -> ImageRepository.parse("registry.example.com//shop")).hasMessageContaining("has the path component ''");
    }
}
