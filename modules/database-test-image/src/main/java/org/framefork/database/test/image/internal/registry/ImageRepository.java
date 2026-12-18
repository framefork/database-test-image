package org.framefork.database.test.image.internal.registry;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * An image repository without a tag, such as {@code registry.example.com/team/shop-mysql}, split the way Docker reads it.
 *
 * <p>A first component without a dot or a colon, other than {@code localhost}, is a path on Docker Hub, as in {@code mysql} or {@code team/shop-mysql}.
 * Docker Hub answers its API on {@code registry-1.docker.io}, and Docker keeps its credentials under {@code https://index.docker.io/v1/}. A registry on a
 * loopback address is spoken to over plain HTTP, as Docker does; every other one over HTTPS.
 *
 * @param name the repository as configured, which also names the local images
 * @param host the host of the registry's API, with its port when it has one
 * @param path the repository on that host, such as {@code team/shop-mysql} or {@code library/mysql}
 * @param credentialKey the key of the registry in Docker's credential store
 */
public record ImageRepository(String name, String host, String path, String credentialKey)
{

    static final String DOCKER_HUB_HOST = "registry-1.docker.io";

    static final String DOCKER_HUB_CREDENTIAL_KEY = "https://index.docker.io/v1/";

    /** A path component of a repository, from the OCI distribution spec. */
    private static final Pattern PATH_COMPONENT = Pattern.compile("[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*");

    private static final Pattern HOST = Pattern.compile("(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*|\\[[0-9A-Fa-f:]+])(?::[0-9]+)?");

    /**
     * @throws IllegalArgumentException with a sentence about the repository, for a tag, a digest, upper case or an empty component
     */
    public static ImageRepository parse(String name)
    {
        int slash = name.indexOf('/');
        String first = slash < 0 ? name : name.substring(0, slash);
        boolean explicitHost = slash >= 0 && (first.contains(".") || first.contains(":") || first.equals("localhost"));
        String host;
        String path;
        if (explicitHost) {
            host = first;
            path = name.substring(slash + 1);
            if (!HOST.matcher(host).matches()) {
                throw new IllegalArgumentException("The repository " + name + " names the registry " + host + ", which is not a host name with an optional port");
            }
            if (host.equals("docker.io") || host.equals("index.docker.io")) {
                host = DOCKER_HUB_HOST;
                path = path.contains("/") ? path : "library/" + path;
            }
        } else {
            host = DOCKER_HUB_HOST;
            path = name;
            if (!path.contains("/")) {
                path = "library/" + path;
            }
        }
        if (name.contains("@")) {
            throw new IllegalArgumentException("The repository " + name + " holds a digest; name the repository alone, the build adds the tag");
        }
        for (String component : path.split("/", -1)) {
            if (component.contains(":")) {
                throw new IllegalArgumentException("The repository " + name + " holds a tag; name the repository alone, the build adds the tag");
            }
            if (!PATH_COMPONENT.matcher(component).matches()) {
                throw new IllegalArgumentException("The repository " + name + " has the path component '" + component
                    + "'; a component is lower-case letters and digits, separated by '.', '_', '__' or dashes");
            }
        }
        boolean hub = host.equals(DOCKER_HUB_HOST);
        return new ImageRepository(name, host, path, hub ? DOCKER_HUB_CREDENTIAL_KEY : host);
    }

    /** Whether the registry is on this machine, where Docker allows plain HTTP. */
    public boolean loopback()
    {
        return loopbackHost(host.startsWith("[") ? host.substring(0, host.indexOf(']') + 1) : host.contains(":") ? host.substring(0, host.lastIndexOf(':')) : host);
    }

    /** Whether a host name without its port is this machine: {@code localhost}, {@code 127.x.x.x} or {@code [::1]}. */
    static boolean loopbackHost(String host)
    {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("localhost") || lower.matches("127\\.\\d+\\.\\d+\\.\\d+") || lower.equals("[::1]");
    }

    /** The URL of the first page of the repository's tags, asking for 1000 tags per page; a registry may give fewer and link the next page. */
    URI tagsUri()
    {
        return URI.create((loopback() ? "http" : "https") + "://" + host + "/v2/" + path + "/tags/list?n=1000");
    }
}
