package com.tencent.supersonic.headless.server.service.impl;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.tencent.supersonic.common.pojo.User;
import com.tencent.supersonic.common.pojo.enums.StatusEnum;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import com.tencent.supersonic.common.pojo.exception.InvalidPermissionException;
import com.tencent.supersonic.headless.api.pojo.request.McpTokenReq;
import com.tencent.supersonic.headless.api.pojo.response.DatabaseResp;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenDatasourceResp;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenModelResp;
import com.tencent.supersonic.headless.api.pojo.response.McpTokenResp;
import com.tencent.supersonic.headless.api.pojo.response.ModelResp;
import com.tencent.supersonic.headless.server.persistence.dataobject.McpTokenDO;
import com.tencent.supersonic.headless.server.persistence.mapper.McpTokenDOMapper;
import com.tencent.supersonic.headless.server.pojo.McpTokenContext;
import com.tencent.supersonic.headless.server.service.DatabaseService;
import com.tencent.supersonic.headless.server.service.McpTokenService;
import com.tencent.supersonic.headless.server.service.ModelService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
public class McpTokenServiceImpl implements McpTokenService {

    private static final String TOKEN_PREFIX = "mcp_";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final McpTokenDOMapper mapper;
    private final ModelService modelService;
    private final DatabaseService databaseService;

    public McpTokenServiceImpl(McpTokenDOMapper mapper, ModelService modelService,
            DatabaseService databaseService) {
        this.mapper = mapper;
        this.modelService = modelService;
        this.databaseService = databaseService;
    }

    @Override
    public List<McpTokenResp> listTokens(User user) {
        requireAdmin(user);
        List<McpTokenDO> tokens =
                mapper.selectList(new QueryWrapper<McpTokenDO>().orderByAsc("id"));
        List<McpTokenResp> result = new ArrayList<>();
        for (McpTokenDO token : tokens) {
            result.add(toResp(token, null));
        }
        return result;
    }

    @Override
    public McpTokenResp createToken(McpTokenReq req, User user) {
        requireAdmin(user);
        if (req == null || StringUtils.isBlank(req.getName())) {
            throw new InvalidArgumentException("Token 名称不能为空");
        }
        if (req.getModelIds() == null || normalizeModelIds(req.getModelIds()).isEmpty()) {
            throw new InvalidArgumentException("请至少绑定一个模型");
        }
        Date now = new Date();
        McpTokenDO entity = new McpTokenDO();
        entity.setName(req.getName().trim());
        entity.setToken(generateToken());
        entity.setModelIds(JSON.toJSONString(normalizeModelIds(req.getModelIds())));
        entity.setStatus(req.getStatus() == null ? StatusEnum.ONLINE.getCode() : req.getStatus());
        entity.setCreatedAt(now);
        entity.setCreatedBy(user.getName());
        entity.setUpdatedAt(now);
        entity.setUpdatedBy(user.getName());
        mapper.insert(entity);
        return toResp(entity, entity.getToken());
    }

    @Override
    public McpTokenResp updateToken(McpTokenReq req, User user) {
        requireAdmin(user);
        if (req == null || req.getId() == null) {
            throw new InvalidArgumentException("Token ID 不能为空");
        }
        McpTokenDO entity = requireToken(req.getId());
        if (req.getName() != null) {
            if (StringUtils.isBlank(req.getName())) {
                throw new InvalidArgumentException("Token 名称不能为空");
            }
            entity.setName(req.getName().trim());
        }
        if (req.getModelIds() != null) {
            entity.setModelIds(JSON.toJSONString(normalizeModelIds(req.getModelIds())));
        }
        if (req.getStatus() != null) {
            entity.setStatus(req.getStatus());
        }
        entity.setUpdatedAt(new Date());
        entity.setUpdatedBy(user.getName());
        mapper.updateById(entity);
        return toResp(entity, null);
    }

    @Override
    public McpTokenResp rotateToken(Long id, User user) {
        requireAdmin(user);
        McpTokenDO entity = requireToken(id);
        entity.setToken(generateToken());
        entity.setUpdatedAt(new Date());
        entity.setUpdatedBy(user.getName());
        mapper.updateById(entity);
        return toResp(entity, entity.getToken());
    }

    @Override
    public void deleteToken(Long id, User user) {
        requireAdmin(user);
        if (id == null) {
            throw new InvalidArgumentException("Token ID 不能为空");
        }
        mapper.deleteById(id);
    }

    @Override
    public McpTokenResp revealToken(Long id, User user) {
        requireAdmin(user);
        McpTokenDO entity = requireToken(id);
        return toResp(entity, entity.getToken());
    }

    @Override
    public McpTokenContext resolveContext(String rawToken) {
        if (StringUtils.isBlank(rawToken)) {
            return null;
        }
        McpTokenDO entity =
                mapper.selectOne(new QueryWrapper<McpTokenDO>().eq("token", rawToken.trim()));
        if (entity == null || !StatusEnum.ONLINE.getCode().equals(entity.getStatus())) {
            return null;
        }
        McpTokenContext context = new McpTokenContext();
        context.setTokenId(entity.getId());
        context.setName(entity.getName());
        context.setUser(entity.getCreatedBy());
        Set<Long> modelIds = new LinkedHashSet<>(parseModelIds(entity.getModelIds()));
        context.setModelIds(modelIds);
        Set<Long> databaseIds = new LinkedHashSet<>();
        for (Long modelId : modelIds) {
            ModelResp model = findModel(modelId, entity.getId());
            if (model != null && model.getDatabaseId() != null) {
                databaseIds.add(model.getDatabaseId());
            }
        }
        context.setDatabaseIds(databaseIds);
        return context;
    }

    private void requireAdmin(User user) {
        if (user == null || !user.isSuperAdmin()) {
            throw new InvalidPermissionException("仅管理员可以管理 MCP Token");
        }
    }

    private McpTokenDO requireToken(Long id) {
        McpTokenDO entity = mapper.selectById(id);
        if (entity == null) {
            throw new InvalidArgumentException("MCP Token 不存在: " + id);
        }
        return entity;
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private List<Long> normalizeModelIds(List<Long> modelIds) {
        Set<Long> result = new LinkedHashSet<>();
        if (modelIds != null) {
            for (Long modelId : modelIds) {
                if (modelId != null) {
                    result.add(modelId);
                }
            }
        }
        return new ArrayList<>(result);
    }

    private List<Long> parseModelIds(String modelIds) {
        if (StringUtils.isBlank(modelIds)) {
            return new ArrayList<>();
        }
        try {
            List<Long> parsed = JSON.parseArray(modelIds, Long.class);
            return parsed == null ? new ArrayList<>() : parsed;
        } catch (Exception e) {
            log.warn("failed to parse model ids {}", modelIds, e);
            return new ArrayList<>();
        }
    }

    private String maskToken(String token) {
        if (StringUtils.isBlank(token)) {
            return "";
        }
        if (token.length() <= 12) {
            return "****";
        }
        return token.substring(0, 8) + "****" + token.substring(token.length() - 4);
    }

    private McpTokenResp toResp(McpTokenDO entity, String plainToken) {
        McpTokenResp resp = new McpTokenResp();
        resp.setId(entity.getId());
        resp.setName(entity.getName());
        resp.setMaskedToken(maskToken(entity.getToken()));
        resp.setToken(plainToken);
        resp.setStatus(entity.getStatus());
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setCreatedBy(entity.getCreatedBy());
        resp.setUpdatedAt(entity.getUpdatedAt());
        resp.setUpdatedBy(entity.getUpdatedBy());

        List<Long> modelIds = parseModelIds(entity.getModelIds());
        resp.setModelIds(modelIds);
        Map<Long, String> databaseNames = new LinkedHashMap<>();
        for (Long modelId : modelIds) {
            ModelResp model = findModel(modelId, entity.getId());
            if (model == null) {
                continue;
            }
            McpTokenModelResp item = new McpTokenModelResp();
            item.setId(model.getId());
            item.setName(model.getName());
            item.setBizName(model.getBizName());
            item.setDatabaseId(model.getDatabaseId());
            String databaseName =
                    databaseNames.computeIfAbsent(model.getDatabaseId(), this::resolveDatabaseName);
            item.setDatabaseName(databaseName);
            resp.getModels().add(item);
        }
        for (Map.Entry<Long, String> entry : databaseNames.entrySet()) {
            McpTokenDatasourceResp database = new McpTokenDatasourceResp();
            database.setId(entry.getKey());
            database.setName(entry.getValue());
            resp.getDatabases().add(database);
            resp.getDatabaseIds().add(entry.getKey());
        }
        return resp;
    }

    private ModelResp findModel(Long modelId, Long tokenId) {
        try {
            return modelService.getModel(modelId);
        } catch (Exception e) {
            log.warn("failed to resolve model {} of mcp token {}", modelId, tokenId, e);
            return null;
        }
    }

    private String resolveDatabaseName(Long databaseId) {
        if (databaseId == null) {
            return null;
        }
        try {
            DatabaseResp database = databaseService.getDatabase(databaseId);
            return database == null ? null : database.getName();
        } catch (Exception e) {
            log.warn("failed to resolve database {} of mcp token", databaseId, e);
            return null;
        }
    }
}
