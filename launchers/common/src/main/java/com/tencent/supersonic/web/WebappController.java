package com.tencent.supersonic.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;

/**
 * Serves the web UI entry page for the two mount-root URLs ({@code /webapp}, {@code /webapp/}) as
 * plain bytes, without any MVC view or forward. They cannot be served by the {@code /webapp/**}
 * resource handler with its {@link SpaIndexResourceResolver} fallback: with the AntPathMatcher
 * configured for this application ({@code spring.mvc.pathmatch.matching-strategy}) both URLs
 * resolve to an empty path within the pattern, which {@code ResourceHttpRequestHandler} rejects
 * before any resolver runs. Every other path below {@code /webapp} goes through the resource
 * handler; {@code /} redirects here via {@link RootRedirectController}.
 *
 * <p>
 * This is deliberately not a {@code @RestController}: the global {@code ResponseAdvice} wraps every
 * {@code @RestController} return value into {@code ResultData}, which cannot carry the raw page
 * bytes.
 */
@Controller
public class WebappController {

    private final WebappIndexPage indexPage;

    public WebappController(WebappIndexPage indexPage) {
        this.indexPage = indexPage;
    }

    @GetMapping({WebappIndexPage.MOUNT_PATH, WebappIndexPage.MOUNT_PATH + "/"})
    public void index(HttpServletResponse response) throws IOException {
        if (!indexPage.serve(response)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
        }
    }
}
