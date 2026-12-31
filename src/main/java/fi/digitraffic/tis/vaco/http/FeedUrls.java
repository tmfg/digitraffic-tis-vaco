package fi.digitraffic.tis.vaco.http;

import fi.digitraffic.http.HttpClient;
import fi.digitraffic.http.HttpClientConfiguration;

import java.net.URI;

/**
 * Decides which feed URLs VACO can download.
 */
public final class FeedUrls {

    private FeedUrls() {
    }

    /**
     * Parses a feed URL with the same code that the download uses.
     * The URL must have the scheme {@code http} or {@code https} and a host.
     * A URL in the form {@code //host/path} gets the default scheme.
     *
     * @param url the feed URL, which is not trimmed
     * @return the parsed URI
     * @throws IllegalArgumentException when VACO cannot download the URL. The message does not contain the URL.
     */
    public static URI toDownloadableUri(String url) {
        URI uri;
        try {
            uri = HttpClient.toUri(url, HttpClientConfiguration.DEFAULT_SCHEME);
        } catch (RuntimeException _) {
            throw new IllegalArgumentException("URL is not a valid URI");
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("URL scheme must be http or https");
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("URL must have a host");
        }
        return uri;
    }
}
