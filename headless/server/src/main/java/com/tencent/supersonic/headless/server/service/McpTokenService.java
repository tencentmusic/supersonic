package com.tencent.supersonic.headless.server.service;

import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.headless.api.pojo.request.McpTokenReq;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenResp;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;

import java.util.List;

public interface McpTokenService {

    List<McpTokenResp> listTokens(User user);

    McpTokenResp createToken(McpTokenReq req, User user);

    McpTokenResp updateToken(McpTokenReq req, User user);

    McpTokenResp rotateToken(Long id, User user);

    void deleteToken(Long id, User user);

    /** Return the plaintext token so an admin can copy it. */
    McpTokenResp revealToken(Long id, User user);

    /** Resolve an MCP bearer token to its scope; returns null when missing, unknown or disabled. */
    McpTokenContext resolveContext(String rawToken);
}
