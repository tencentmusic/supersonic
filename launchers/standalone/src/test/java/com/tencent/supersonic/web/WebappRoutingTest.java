package com.tencent.supersonic.web;

import com.tencent.supersonic.BaseApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.http.HttpResponse;

import static com.tencent.supersonic.web.TestHttp.CIRCULAR;
import static com.tencent.supersonic.web.TestHttp.get;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #54, scenario "entry page missing". The standard test classpath has no
 * {@code classpath:/webapp/index.html} (the web UI is only packaged by a release build), which is
 * exactly the situation in which the former {@code ModelAndView("/webapp/index.html")} forward
 * tripped Spring's "Circular view path" guard and answered 500. Every page request must now answer
 * a real 404 instead.
 *
 * <p>
 * Shares the application context of the other {@code RANDOM_PORT} tests of this module (same
 * {@code @SpringBootTest} settings, no extra configuration), so it adds no start-up time.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public class WebappRoutingTest extends BaseApplication {

    private static final String[] PAGE_PATHS = {"/webapp", "/webapp/", "/webapp/chat?agentId=5",
                    "/webapp/a/b/c", "/webapp/index.html"};

    private static final String[] FILE_PATHS =
            {"/webapp/umi.9f1c.js", "/webapp/static/css/main.css", "/favicon.ico"};

    @LocalServerPort
    private int port;

    @Autowired
    private WebappIndexPage indexPage;

    @BeforeEach
    void entryPageIsMissing() {
        assertThat(indexPage.isAvailable()).as("test classpath must not contain webapp/index.html")
                .isFalse();
    }

    @Test
    void rootStillRedirectsToTheWebapp() {
        HttpResponse<String> response = get(port, "/");

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElse("")).endsWith("/webapp/");
    }

    @Test
    void webappPagesAnswer404InsteadOfCircularViewPath() {
        for (String path : PAGE_PATHS) {
            assertReal404(path);
        }
    }

    @Test
    void fileLikePathsAnswer404() {
        for (String path : FILE_PATHS) {
            assertReal404(path);
        }
    }

    /**
     * {@code /api/*} is answered by the auth interceptor (pre-existing 200 + error body) and is not
     * in scope.
     */
    @Test
    void unknownPathsOutsideTheWebappAnswerJson404() {
        for (String path : new String[] {"/not-a-page", "/some/other/page"}) {
            HttpResponse<String> response = get(port, path);

            assertThat(response.statusCode()).as(path).isEqualTo(404);
            assertThat(response.headers().firstValue("Content-Type").orElse("")).as(path)
                    .startsWith("application/json");
            assertThat(response.body()).as(path).doesNotContain(CIRCULAR)
                    .doesNotContain(TestHttp.MARKER);
        }
    }

    private void assertReal404(String path) {
        HttpResponse<String> response = get(port, path);

        assertThat(response.statusCode()).as(path).isEqualTo(404);
        assertThat(response.body()).as(path).doesNotContain(CIRCULAR)
                .doesNotContain(TestHttp.MARKER);
    }
}
