package com.tencent.supersonic.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Static resources of the web UI, served REST-style: the SPA routes fall back to the entry page
 * bytes via {@link SpaIndexResourceResolver}, missing files are a real 404 and there are no MVC
 * views left (the former {@code forward:/webapp/index.html} view controllers caused the "Circular
 * view path" 500 of issue #54). {@link WebappController} serves the two mount-root URLs,
 * {@link WebappIndexPage} owns the location and validates the entry page at start-up.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final WebappIndexPage indexPage;

    public WebConfig(WebappIndexPage indexPage) {
        this.indexPage = indexPage;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(WebappIndexPage.MOUNT_PATH + "/**")
                .addResourceLocations(indexPage.getLocation()).resourceChain(false)
                .addResolver(new SpaIndexResourceResolver());

        registry.addResourceHandler("/favicon.ico").addResourceLocations(indexPage.getLocation());
    }
}
