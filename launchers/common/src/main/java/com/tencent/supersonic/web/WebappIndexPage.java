package com.tencent.supersonic.web;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Single owner of the web UI entry page ({@code index.html} under {@value #DEFAULT_LOCATION}).
 *
 * <p>
 * This is a REST-only web layer: the entry page reaches the client as resource bytes, nothing
 * routes to {@code /webapp/index.html} through the MVC view mechanism. The former three entry
 * points were view-based and all forwarded to that URL, so once {@code index.html} itself was
 * missing the forward re-entered the {@code /webapp/**} resource handler and Spring's
 * {@code InternalResourceView} loop guard answered "Circular view path" with a 500 (issue #54); the
 * guard compares {@code request.getRequestURI()} with the target, so it only fires at the root
 * context and the same forward would recurse into a {@code StackOverflowError} behind a
 * {@code server.servlet.context-path}. They are replaced by {@link SpaIndexResourceResolver} (SPA
 * routes), {@link WebappController} (the two mount-root URLs, which the AntPathMatcher configured
 * for this application resolves to an empty path the resource handler rejects) and Spring Boot's
 * default REST error handling (real 404s).
 */
@Component
public class WebappIndexPage {

    /**
     * Classpath directory that holds the built web UI; also mapped at {@code /webapp/**} by
     * {@link WebConfig}.
     */
    public static final String DEFAULT_LOCATION = "classpath:/webapp/";

    /** URL the web UI is mounted at. */
    public static final String MOUNT_PATH = "/webapp";

    static final String INDEX_FILE = "index.html";

    private static final Logger log = LoggerFactory.getLogger(WebappIndexPage.class);

    private final String location;
    private final Resource index;
    private byte[] content;

    @Autowired
    public WebappIndexPage(ResourceLoader resourceLoader) {
        this(resourceLoader, DEFAULT_LOCATION);
    }

    public WebappIndexPage(ResourceLoader resourceLoader, String location) {
        this.location = location.endsWith("/") ? location : location + "/";
        this.index = resourceLoader.getResource(this.location + INDEX_FILE);
    }

    /**
     * Loads the page once at startup and reports its absence loudly instead of failing per request.
     */
    @PostConstruct
    void load() {
        try {
            if (index.exists() && index.isReadable()) {
                content = index.getContentAsByteArray();
            }
        } catch (IOException e) {
            log.error("Failed to read the web UI entry page {}: {}", index.getDescription(),
                    e.getMessage());
        }
        if (content == null) {
            log.error(
                    "The web UI entry page {} is not on the classpath of this Java process, so /webapp "
                            + "page requests answered here will be 404. The standard release only puts conf/ and "
                            + "lib/*.jar on the classpath (see supersonic-daemon.sh): webapp/ must be inside a jar "
                            + "or under conf/ when the Java process is expected to serve the web UI itself. When a "
                            + "reverse proxy serves the web UI instead (for example the docker compose nginx form), "
                            + "this is expected.",
                    index.getDescription());
        } else {
            log.info("Web UI entry page loaded from {} ({} bytes)", index.getDescription(),
                    content.length);
        }
    }

    /** @return the location the web UI is served from, ending with {@code /}. */
    public String getLocation() {
        return location;
    }

    public boolean isAvailable() {
        return content != null;
    }

    /**
     * Writes the entry page to the response as {@code 200 text/html;charset=UTF-8}.
     *
     * @return false, leaving the response untouched, when the page is not available
     */
    public boolean serve(HttpServletResponse response) throws IOException {
        if (content == null) {
            return false;
        }
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("text/html");
        response.setContentLength(content.length);
        response.getOutputStream().write(content);
        return true;
    }

    /**
     * Whether a request path is a web UI route that should get the entry page, i.e. nothing that
     * looks like a file. Mirrors the former view controller rule for paths below {@code /webapp}:
     * the last path segment must not contain a dot (the {@code [^\\.]*} of the old pattern).
     */
    public static boolean isSpaRoute(String path) {
        if (path == null) {
            return false;
        }
        String p = path;
        int query = p.indexOf('?');
        if (query >= 0) {
            p = p.substring(0, query);
        }
        return p.substring(p.lastIndexOf('/') + 1).indexOf('.') < 0;
    }
}
