package com.tencent.supersonic.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.io.IOException;

/**
 * Sends {@code /} to the web UI mount point, replacing the former {@code redirect:/webapp/} view
 * controller: the response is written directly, no MVC view is involved. This is deliberately not a
 * {@code @RestController}: the global {@code ResponseAdvice} wraps every {@code @RestController}
 * return value into {@code ResultData}, which cannot express a redirect.
 */
@Controller
public class RootRedirectController {

    @GetMapping("/")
    public void index(HttpServletResponse response) throws IOException {
        response.sendRedirect(WebappIndexPage.MOUNT_PATH + "/");
    }
}
