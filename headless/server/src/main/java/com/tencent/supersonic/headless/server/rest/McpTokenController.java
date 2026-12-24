package com.tencent.supersonic.headless.server.rest;

import com.tencent.supersonic.auth.api.authentication.utils.UserHolder;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.request.McpTokenReq;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenResp;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/semantic/mcpToken")
public class McpTokenController {

    private final McpTokenService mcpTokenService;

    public McpTokenController(McpTokenService mcpTokenService) {
        this.mcpTokenService = mcpTokenService;
    }

    @GetMapping("/list")
    public List<McpTokenResp> list(HttpServletRequest request, HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return mcpTokenService.listTokens(user);
    }

    @PostMapping("/create")
    public McpTokenResp create(@RequestBody McpTokenReq req, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return mcpTokenService.createToken(req, user);
    }

    @PutMapping("/update")
    public McpTokenResp update(@RequestBody McpTokenReq req, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return mcpTokenService.updateToken(req, user);
    }

    @GetMapping("/{id}/token")
    public McpTokenResp revealToken(@PathVariable("id") Long id, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return mcpTokenService.revealToken(id, user);
    }

    @PostMapping("/{id}/rotate")
    public McpTokenResp rotate(@PathVariable("id") Long id, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        return mcpTokenService.rotateToken(id, user);
    }

    @DeleteMapping("/{id}")
    public Boolean delete(@PathVariable("id") Long id, HttpServletRequest request,
            HttpServletResponse response) {
        User user = UserHolder.findUser(request, response);
        mcpTokenService.deleteToken(id, user);
        return true;
    }
}
