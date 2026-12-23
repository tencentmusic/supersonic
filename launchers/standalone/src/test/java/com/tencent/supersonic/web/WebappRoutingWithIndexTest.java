package com.tencent.supersonic.web;

import com.tencent.supersonic.BaseApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ResourceLoader;

import java.net.http.HttpResponse;

import static com.tencent.supersonic.web.TestHttp.CIRCULAR;
import static com.tencent.supersonic.web.TestHttp.MARKER;
import static com.tencent.supersonic.web.TestHttp.get;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #54, scenario "entry page present". A fixture directory stands in for the packaged web UI
 * (the test classpath has no {@code webapp/index.html}), which also re-points the
 * {@code /webapp/**} resource handler: the location is owned by {@link WebappIndexPage} alone, so
 * both the resource handler and the page agree on it. Web UI routes must serve the entry page,
 * missing assets must stay a real 404, and the former forward chain must not reappear.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class WebappRoutingWithIndexTest extends BaseApplication {

    private static final String[] SPA_ROUTES = {"/webapp", "/webapp/", "/webapp/chat?agentId=5",
                    "/webapp/a/b/c", "/webapp/v1.0/settings"};

    @LocalServerPort
    private int port;

    @Autowired
    private WebappIndexPage indexPage;

    @BeforeEach
    void fixtureEntryPageIsInCharge() {
        assertThat(indexPage.isAvailable()).isTrue();
        assertThat(indexPage.getLocation()).isEqualTo(WebappIndexPageTest.FIXTURE_LOCATION);
    }

    @Test
    void rootRedirectsToTheWebapp() {
        HttpResponse<String> response = get(port, "/");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElse("")).endsWith("/webapp/");
    }

    @Test
    void spaRoutesServeTheEntryPage() {
        for (String path : SPA_ROUTES) {
            assertEntryPage(path);
        }
    }

    @Test
    void entryPageIsServedByTheResourceHandler() {
        assertEntryPage("/webapp/index.html");
    }

    @Test
    void missingAssetsStayAReal404() {
        assertReal404("/webapp/umi.fixture.js");
        assertReal404("/webapp/missing.png");
        assertReal404("/favicon.ico");
    }

    /**
     * {@code /api/*} is answered by the auth interceptor (pre-existing 200 + error body) and is not
     * in scope.
     */
    @Test
    void unknownPathsOutsideTheWebappStayAReal404() {
        assertReal404("/not-a-page");
        assertReal404("/some/other/page");
    }

    private void assertEntryPage(String path) {
        HttpResponse<String> response = get(port, path);

        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).as(path)
                .startsWith("text/html");
        assertThat(response.body()).as(path).contains(MARKER).doesNotContain(CIRCULAR);
    }

    private void assertReal404(String path) {
        HttpResponse<String> response = get(port, path);

        assertThat(response.statusCode()).as(path).isEqualTo(404);
        assertThat(response.body()).as(path).doesNotContain(CIRCULAR).doesNotContain(MARKER);
    }

    /** The fixture web UI: an entry page plus nothing else, so every asset request misses. */
    @TestConfiguration
    static class WebappFixture {

        @Bean
        @Primary
        WebappIndexPage fixtureWebappIndexPage(ResourceLoader resourceLoader) {
            return new WebappIndexPage(resourceLoader, WebappIndexPageTest.FIXTURE_LOCATION);
        }
    }
}
