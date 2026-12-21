package com.tencent.supersonic.headless.server.service;

import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.request.McpTokenReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.persistence.dataobject.McpTokenDO;
import com.tencent.supersonic.headless.server.persistence.mapper.McpTokenDOMapper;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.impl.McpTokenServiceImpl;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class McpTokenServiceImplTest {

    private static final User ADMIN = User.getDefaultUser();

    private static final User NON_ADMIN = User.get(5L, "alice");

    private final McpTokenDOMapper mapper = Mockito.mock(McpTokenDOMapper.class);

    private final ModelService modelService = Mockito.mock(ModelService.class);

    private final DatabaseService databaseService = Mockito.mock(DatabaseService.class);

    private final McpTokenService mcpTokenService =
            new McpTokenServiceImpl(mapper, modelService, databaseService);

    private McpTokenDO tokenDO(long id, String token, String modelIds, Integer status) {
        McpTokenDO entity = new McpTokenDO();
        entity.setId(id);
        entity.setName("token-" + id);
        entity.setToken(token);
        entity.setModelIds(modelIds);
        entity.setStatus(status);
        entity.setCreatedBy("admin");
        entity.setUpdatedBy("admin");
        return entity;
    }

    private ModelResp model(Long id, Long databaseId) {
        ModelResp model = new ModelResp();
        model.setId(id);
        model.setName("model-" + id);
        model.setBizName("model_" + id);
        model.setDatabaseId(databaseId);
        return model;
    }

    private DatabaseResp database(Long id) {
        DatabaseResp database = new DatabaseResp();
        database.setId(id);
        database.setName("datasource-" + id);
        return database;
    }

    @Test
    void listTokensMasksTokenAndDerivesDatasources() {
        String plainToken = "mcp_abcdefghijklmnopqrstuvwxyz0123456789";
        when(mapper.selectList(any())).thenReturn(List.of(tokenDO(1L, plainToken, "[7]", 1)));
        when(modelService.getModel(7L)).thenReturn(model(7L, 3L));
        when(databaseService.getDatabase(3L)).thenReturn(database(3L));

        List<McpTokenResp> tokens = mcpTokenService.listTokens(ADMIN);
        Assertions.assertEquals(1, tokens.size());
        McpTokenResp resp = tokens.get(0);
        Assertions.assertNull(resp.getToken());
        Assertions.assertTrue(resp.getMaskedToken().startsWith("mcp_abcd"));
        Assertions.assertTrue(resp.getMaskedToken().endsWith("6789"));
        Assertions.assertFalse(resp.getMaskedToken().contains("ijklmnop"));
        Assertions.assertEquals(Collections.singletonList(7L), resp.getModelIds());
        Assertions.assertEquals(1, resp.getModels().size());
        Assertions.assertEquals("datasource-3", resp.getModels().get(0).getDatabaseName());
        Assertions.assertEquals(Collections.singletonList(3L), resp.getDatabaseIds());
        Assertions.assertEquals(1, resp.getDatabases().size());
        Assertions.assertEquals("datasource-3", resp.getDatabases().get(0).getName());
    }

    @Test
    void shortTokenIsFullyMasked() {
        when(mapper.selectList(any())).thenReturn(List.of(tokenDO(2L, "short", "[]", 1)));

        McpTokenResp resp = mcpTokenService.listTokens(ADMIN).get(0);
        Assertions.assertEquals("****", resp.getMaskedToken());
    }

    @Test
    void nonAdminCannotManageTokens() {
        McpTokenReq req = new McpTokenReq();
        req.setName("forbidden");
        req.setModelIds(Collections.singletonList(7L));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.listTokens(NON_ADMIN));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.createToken(req, NON_ADMIN));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.updateToken(req, NON_ADMIN));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.rotateToken(1L, NON_ADMIN));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.deleteToken(1L, NON_ADMIN));
        Assertions.assertThrows(InvalidPermissionException.class,
                () -> mcpTokenService.revealToken(1L, NON_ADMIN));
    }

    @Test
    void createTokenRequiresNameAndBoundModels() {
        McpTokenReq blankName = new McpTokenReq();
        blankName.setModelIds(Collections.singletonList(7L));
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.createToken(blankName, ADMIN));

        McpTokenReq noModels = new McpTokenReq();
        noModels.setName("no-models");
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.createToken(noModels, ADMIN));
    }

    @Test
    void resolveContextRejectsUnknownAndDisabledTokens() {
        Assertions.assertNull(mcpTokenService.resolveContext(""));
        Assertions.assertNull(mcpTokenService.resolveContext(null));

        when(mapper.selectOne(any())).thenReturn(null);
        Assertions.assertNull(mcpTokenService.resolveContext("mcp_unknown"));

        when(mapper.selectOne(any())).thenReturn(tokenDO(5L, "mcp_disabled", "[7]", 2));
        Assertions.assertNull(mcpTokenService.resolveContext("mcp_disabled"));

        when(mapper.selectOne(any())).thenReturn(tokenDO(6L, "mcp_active", "[7,8]", 1));
        when(modelService.getModel(7L)).thenReturn(model(7L, 3L));
        when(modelService.getModel(8L)).thenReturn(model(8L, 3L));
        McpTokenContext context = mcpTokenService.resolveContext("mcp_active");
        Assertions.assertNotNull(context);
        Assertions.assertEquals(Collections.singleton(3L), context.getDatabaseIds());
        Assertions.assertTrue(context.hasModel(7L));
        Assertions.assertTrue(context.hasDatabase(3L));
    }
}
