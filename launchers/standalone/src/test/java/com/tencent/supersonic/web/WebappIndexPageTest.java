package com.tencent.supersonic.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link WebappIndexPage}: start-up check, direct serving and the SPA route rule.
 */
@ExtendWith(OutputCaptureExtension.class)
class WebappIndexPageTest {

    static final String FIXTURE_LOCATION = "classpath:/webapp-fixture/";
    static final String MISSING_LOCATION = "classpath:/webapp-fixture-missing/";
    static final String MARKER = "supersonic-webapp-fixture-index";

    @Test
    void defaultLocationIsTheWebappDirectory() {
        WebappIndexPage page = new WebappIndexPage(new DefaultResourceLoader());

        assertThat(page.getLocation()).isEqualTo("classpath:/webapp/");
    }

    @Test
    void locationAlwaysEndsWithSlash() {
        assertThat(new WebappIndexPage(new DefaultResourceLoader(), "classpath:/x").getLocation())
                .isEqualTo("classpath:/x/");
        assertThat(new WebappIndexPage(new DefaultResourceLoader(), "classpath:/x/").getLocation())
                .isEqualTo("classpath:/x/");
    }

    @Test
    void loadsTheEntryPageOnceAndServesItDirectly(CapturedOutput output) throws Exception {
        WebappIndexPage page = new WebappIndexPage(new DefaultResourceLoader(), FIXTURE_LOCATION);
        page.load();

        assertThat(page.isAvailable()).isTrue();
        assertThat(output).contains(
                "Web UI entry page loaded from class path resource [webapp-fixture/index.html]");

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(page.serve(response)).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/html;charset=UTF-8");
        assertThat(response.getContentLength()).isGreaterThan(0);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains(MARKER);
    }

    @Test
    void missingEntryPageIsReportedOnceAndNeverServed(CapturedOutput output) throws Exception {
        WebappIndexPage page = new WebappIndexPage(new DefaultResourceLoader(), MISSING_LOCATION);
        page.load();

        assertThat(page.isAvailable()).isFalse();
        assertThat(output).contains("is not on the classpath of this Java process")
                .contains("reverse proxy");

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(page.serve(response)).isFalse();
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    void spaRouteMeansNoFileLikeLastSegment() {
        assertThat(WebappIndexPage.isSpaRoute("/webapp/chat")).isTrue();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/")).isTrue();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/a/b/c")).isTrue();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/v1.0/settings")).isTrue();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/chat?agentId=5")).isTrue();

        assertThat(WebappIndexPage.isSpaRoute("/webapp/index.html")).isFalse();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/umi.9f1c.js")).isFalse();
        assertThat(WebappIndexPage.isSpaRoute("/webapp/static/css/main.css")).isFalse();
        assertThat(WebappIndexPage.isSpaRoute("/favicon.ico")).isFalse();
        assertThat(WebappIndexPage.isSpaRoute(null)).isFalse();
    }
}
