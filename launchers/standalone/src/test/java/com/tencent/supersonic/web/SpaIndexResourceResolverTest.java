package com.tencent.supersonic.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link SpaIndexResourceResolver}: extension-less web UI routes fall back to the
 * entry page, file-like paths (and a missing entry page) stay unresolved so the request ends in a
 * real 404.
 */
class SpaIndexResourceResolverTest {

    private final Resource fixtureLocation = new ClassPathResource("webapp-fixture/");
    private final Resource missingLocation = new ClassPathResource("webapp-fixture-missing/");
    private final SpaIndexResourceResolver resolver = new SpaIndexResourceResolver();

    @Test
    void existingFilesAreReturnedUnchanged() throws Exception {
        assertThat(resolver.getResource("index.html", fixtureLocation).getFilename())
                .isEqualTo("index.html");
    }

    @Test
    void extensionlessRoutesFallBackToTheEntryPage() throws Exception {
        for (String path : new String[] {"chat", "a/b/c", "a/b/c/"}) {
            Resource resource = resolver.getResource(path, fixtureLocation);
            assertThat(resource).as(path).isNotNull();
            assertThat(resource.getFilename()).as(path).isEqualTo("index.html");
        }
    }

    @Test
    void fileLikePathsStayUnresolved() throws Exception {
        for (String path : new String[] {"umi.9f1c.js", "static/css/main.css", "missing.png",
                        "index.html.bak"}) {
            assertThat(resolver.getResource(path, fixtureLocation)).as(path).isNull();
        }
    }

    @Test
    void missingEntryPageKeepsRoutesUnresolved() throws Exception {
        assertThat(resolver.getResource("chat", missingLocation)).isNull();
        assertThat(resolver.getResource("index.html", missingLocation)).isNull();
    }

}
