package com.tencent.supersonic.headless.server.service;

import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.request.McpTokenReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenResp;
import com.tencent.supersonic.headless.server.persistence.dataobject.McpTokenDO;
import com.tencent.supersonic.headless.server.persistence.mapper.McpTokenDOMapper;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.impl.McpTokenServiceImpl;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class McpTokenServiceImplTest {

    private static final User ADMIN = User.getDefaultUser();

    private static final User NON_ADMIN = User.get(5L, "alice");

    private final McpTokenDOMapper mapper = Mockito.mock(McpTokenDOMapper.class);

    private final DatabaseService databaseService = Mockito.mock(DatabaseService.class);

    private final McpTokenService mcpTokenService =
            new McpTokenServiceImpl(mapper, databaseService);

    private McpTokenDO tokenDO(long id, String token, String databaseIds, Integer status) {
        McpTokenDO entity = new McpTokenDO();
        entity.setId(id);
        entity.setName("token-" + id);
        entity.setToken(token);
        entity.setDatabaseIds(databaseIds);
        entity.setStatus(status);
        entity.setCreatedBy("admin");
        entity.setUpdatedBy("admin");
        return entity;
    }

    private DatabaseResp database(Long id) {
        DatabaseResp database = new DatabaseResp();
        database.setId(id);
        database.setName("datasource-" + id);
        return database;
    }

    @Test
    void listTokensMasksTokenAndResolvesDatasources() {
        String plainToken = "mcp_abcdefghijklmnopqrstuvwxyz0123456789";
        when(mapper.selectList(any())).thenReturn(List.of(tokenDO(1L, plainToken, "[3,4]", 1)));
        when(databaseService.getDatabase(3L)).thenReturn(database(3L));
        when(databaseService.getDatabase(4L)).thenReturn(database(4L));

        List<McpTokenResp> tokens = mcpTokenService.listTokens(ADMIN);
        Assertions.assertEquals(1, tokens.size());
        McpTokenResp resp = tokens.get(0);
        Assertions.assertNull(resp.getToken());
        Assertions.assertTrue(resp.getMaskedToken().startsWith("mcp_abcd"));
        Assertions.assertTrue(resp.getMaskedToken().endsWith("6789"));
        Assertions.assertFalse(resp.getMaskedToken().contains("ijklmnop"));
        Assertions.assertEquals(Arrays.asList(3L, 4L), resp.getDatabaseIds());
        Assertions.assertEquals(2, resp.getDatabases().size());
        Assertions.assertEquals(3L, resp.getDatabases().get(0).getId());
        Assertions.assertEquals("datasource-3", resp.getDatabases().get(0).getName());
        Assertions.assertEquals("datasource-4", resp.getDatabases().get(1).getName());
    }

    @Test
    void listTokensSkipsDatasourcesThatCannotBeResolved() {
        when(mapper.selectList(any())).thenReturn(List.of(tokenDO(3L, "mcp_token", "[3,999]", 1)));
        when(databaseService.getDatabase(3L)).thenReturn(database(3L));
        when(databaseService.getDatabase(999L)).thenReturn(null);

        McpTokenResp resp = mcpTokenService.listTokens(ADMIN).get(0);
        Assertions.assertEquals(Arrays.asList(3L, 999L), resp.getDatabaseIds());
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
        req.setDatabaseIds(Collections.singletonList(3L));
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
    void createTokenRequiresNameAndAtLeastOneDatasource() {
        McpTokenReq blankName = new McpTokenReq();
        blankName.setDatabaseIds(Collections.singletonList(3L));
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.createToken(blankName, ADMIN));

        McpTokenReq noDatasource = new McpTokenReq();
        noDatasource.setName("no-datasource");
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.createToken(noDatasource, ADMIN));

        McpTokenReq emptyDatasource = new McpTokenReq();
        emptyDatasource.setName("empty-datasource");
        emptyDatasource.setDatabaseIds(Collections.emptyList());
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.createToken(emptyDatasource, ADMIN));
    }

    @Test
    void createTokenDeduplicatesDatasourceIdsKeepingOrder() {
        McpTokenReq req = new McpTokenReq();
        req.setName("dedup");
        req.setDatabaseIds(Arrays.asList(4L, 3L, 4L, null, 3L));
        when(databaseService.getDatabase(4L)).thenReturn(database(4L));
        when(databaseService.getDatabase(3L)).thenReturn(database(3L));

        McpTokenResp resp = mcpTokenService.createToken(req, ADMIN);
        ArgumentCaptor<McpTokenDO> captor = ArgumentCaptor.forClass(McpTokenDO.class);
        Mockito.verify(mapper).insert(captor.capture());
        Assertions.assertEquals("[4,3]", captor.getValue().getDatabaseIds());
        Assertions.assertEquals(Arrays.asList(4L, 3L), resp.getDatabaseIds());
        Assertions.assertEquals(2, resp.getDatabases().size());
    }

    @Test
    void updateTokenCannotClearDatasourceBinding() {
        when(mapper.selectById(1L)).thenReturn(tokenDO(1L, "mcp_token", "[3]", 1));

        McpTokenReq clear = new McpTokenReq();
        clear.setId(1L);
        clear.setDatabaseIds(Collections.emptyList());
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.updateToken(clear, ADMIN));

        McpTokenReq blankName = new McpTokenReq();
        blankName.setId(1L);
        blankName.setName("   ");
        Assertions.assertThrows(InvalidArgumentException.class,
                () -> mcpTokenService.updateToken(blankName, ADMIN));
    }

    @Test
    void updateTokenOnlyTouchesProvidedFields() {
        when(mapper.selectById(1L)).thenReturn(tokenDO(1L, "mcp_token", "[3]", 1));
        when(databaseService.getDatabase(3L)).thenReturn(database(3L));
        when(databaseService.getDatabase(4L)).thenReturn(database(4L));

        McpTokenReq statusOnly = new McpTokenReq();
        statusOnly.setId(1L);
        statusOnly.setStatus(2);
        mcpTokenService.updateToken(statusOnly, ADMIN);
        ArgumentCaptor<McpTokenDO> statusCaptor = ArgumentCaptor.forClass(McpTokenDO.class);
        Mockito.verify(mapper, Mockito.times(1)).updateById(statusCaptor.capture());
        Assertions.assertEquals("[3]", statusCaptor.getValue().getDatabaseIds());
        Assertions.assertEquals("token-1", statusCaptor.getValue().getName());
        Assertions.assertEquals(2, statusCaptor.getValue().getStatus());

        McpTokenReq rebind = new McpTokenReq();
        rebind.setId(1L);
        rebind.setName("renamed");
        rebind.setDatabaseIds(Arrays.asList(4L, 3L));
        mcpTokenService.updateToken(rebind, ADMIN);
        ArgumentCaptor<McpTokenDO> rebindCaptor = ArgumentCaptor.forClass(McpTokenDO.class);
        Mockito.verify(mapper, Mockito.times(2)).updateById(rebindCaptor.capture());
        Assertions.assertEquals("[4,3]", rebindCaptor.getValue().getDatabaseIds());
        Assertions.assertEquals("renamed", rebindCaptor.getValue().getName());
    }

    @Test
    void resolveContextRejectsUnknownAndDisabledTokens() {
        Assertions.assertNull(mcpTokenService.resolveContext(""));
        Assertions.assertNull(mcpTokenService.resolveContext(null));

        when(mapper.selectOne(any())).thenReturn(null);
        Assertions.assertNull(mcpTokenService.resolveContext("mcp_unknown"));

        when(mapper.selectOne(any())).thenReturn(tokenDO(5L, "mcp_disabled", "[3]", 2));
        Assertions.assertNull(mcpTokenService.resolveContext("mcp_disabled"));
    }

    @Test
    void resolveContextReadsDatasourceIdsFromTokenStorage() {
        when(mapper.selectOne(any())).thenReturn(tokenDO(6L, "mcp_active", "[3,4,3]", 1));

        McpTokenContext context = mcpTokenService.resolveContext("mcp_active");
        Assertions.assertNotNull(context);
        Assertions.assertEquals(6L, context.getTokenId());
        Assertions.assertEquals("token-6", context.getName());
        Assertions.assertEquals("admin", context.getUser());
        Assertions.assertEquals(2, context.getDatabaseIds().size());
        Assertions.assertTrue(context.hasDatabase(3L));
        Assertions.assertTrue(context.hasDatabase(4L));
        Assertions.assertFalse(context.hasDatabase(5L));
        Assertions.assertFalse(context.hasDatabase(null));
    }
}
