package fi.digitraffic.tis.vaco.http;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FeedUrlsTests {

    @ParameterizedTest
    @ValueSource(strings = {
        "https://example.com/x.zip",
        "HTTPS://Example.com/x",
        "http://example.com/x.zip%22",
        "//example.com/x.zip"
    })
    void acceptsDownloadableUrls(String url) {
        assertThat(FeedUrls.toDownloadableUri(url).getHost() != null, equalTo(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "example.com/x.zip",
        "https:///x.zip",
        "https://exa_mple.com/x",
        "ftp://example.com/x.zip",
        "mailto:a@b.fi",
        "not a url",
        " https://example.com/x.zip",
        "https://",
        ""
    })
    void rejectsUrlsThatCannotBeDownloaded(String url) {
        assertThrows(IllegalArgumentException.class, () -> FeedUrls.toDownloadableUri(url));
    }

    @Test
    void addsDefaultSchemeToNetworkPathForm() {
        URI uri = FeedUrls.toDownloadableUri("//example.com/x.zip");

        assertThat(uri.getScheme(), equalTo("https"));
    }

    @Test
    void exceptionMessageDoesNotContainTheUrl() {
        String url = "ftp://example.com/x.zip?token=secret";

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FeedUrls.toDownloadableUri(url));

        assertThat(e.getMessage(), not(containsString("secret")));
    }
}
