package com.tencent.supersonic.web;

import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;

/**
 * Serves the web UI entry page for every extension-less path below {@code /webapp} (the SPA routes)
 * that matches no file, as plain resource bytes without any MVC view or forward. Everything else
 * (the entry page itself, file-like paths such as a stale {@code umi.*.js} chunk) stays a real 404,
 * so the entry page can never be served by forwarding into the resource handler again — the former
 * view controller fallback did exactly that and answered 500 "Circular view path" whenever
 * {@code index.html} was missing (issue #54).
 *
 * <p>
 * The two mount-root URLs ({@code /webapp}, {@code /webapp/}) cannot go through here: with the
 * AntPathMatcher configured for this application they resolve to an empty path within the
 * {@code /webapp/**} pattern, which {@code ResourceHttpRequestHandler} rejects before any resolver
 * runs; they are served by {@link WebappController} instead.
 */
public class SpaIndexResourceResolver extends PathResourceResolver {

    @Override
    protected Resource getResource(String resourcePath, Resource location) throws IOException {
        Resource resource = super.getResource(resourcePath, location);
        if (resource != null || !WebappIndexPage.isSpaRoute(resourcePath)) {
            return resource;
        }
        return super.getResource(WebappIndexPage.INDEX_FILE, location);
    }
}
