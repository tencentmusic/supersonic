package com.tencent.supersonic.chat.server.service;

import com.tencent.supersonic.chat.api.pojo.request.DatasourceSemanticIntent;
import com.tencent.supersonic.common.pojo.exception.InvalidArgumentException;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds proposed datasource metadata mutations until the user explicitly confirms them. Tokens are
 * single-use and bound to the requesting user and agent.
 */
@Service
public class DatasourceSemanticConfirmationService {

    private static final long DEFAULT_TTL_MS = 30 * 60 * 1000L;

    private final Map<String, PendingChange> pendingChanges = new ConcurrentHashMap<>();

    public PendingChange propose(Integer agentId, Long databaseId, Integer chatId, Long queryId,
            Integer parseId, String userId, DatasourceSemanticIntent intent,
            Map<String, Object> proposedChange) {
        PendingChange change = new PendingChange();
        change.setToken(UUID.randomUUID().toString());
        change.setAgentId(agentId);
        change.setDatabaseId(databaseId);
        change.setChatId(chatId);
        change.setQueryId(queryId);
        change.setParseId(parseId);
        change.setUserId(userId);
        change.setAction(intent.normalizedAction());
        change.setEntity(intent.normalizedEntity());
        change.setPayload(intent.getPayload());
        change.setProposedChange(proposedChange);
        change.setCreatedAt(System.currentTimeMillis());
        change.setExpiresAt(change.getCreatedAt() + DEFAULT_TTL_MS);
        pendingChanges.put(change.getToken(), change);
        return change;
    }

    public PendingChange beginConfirm(String token, String userId, Integer agentId) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        PendingChange change = pendingChanges.get(token);
        if (change == null) {
            throw new InvalidArgumentException("确认令牌不存在或已失效");
        }
        if (change.getExpiresAt() < System.currentTimeMillis()) {
            pendingChanges.remove(token);
            throw new InvalidArgumentException("确认令牌已过期，请重新发起操作");
        }
        if (!Objects.equals(change.getUserId(), userId)
                || !Objects.equals(change.getAgentId(), agentId)) {
            throw new InvalidArgumentException("确认令牌与当前用户或智能体不匹配");
        }
        PendingChange claimed = pendingChanges.remove(token);
        if (claimed == null) {
            throw new InvalidArgumentException("确认令牌已被使用");
        }
        return claimed;
    }

    public void restore(PendingChange change) {
        if (change == null || change.getExpiresAt() < System.currentTimeMillis()) {
            return;
        }
        pendingChanges.putIfAbsent(change.getToken(), change);
    }

    public PendingChange cancel(String token, String userId, Integer agentId) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        PendingChange change = pendingChanges.get(token);
        if (change == null) {
            return null;
        }
        if (!Objects.equals(change.getUserId(), userId)
                || !Objects.equals(change.getAgentId(), agentId)) {
            throw new InvalidArgumentException("确认令牌与当前用户或智能体不匹配");
        }
        return pendingChanges.remove(token);
    }

    @Data
    public static class PendingChange {
        private String token;
        private Integer agentId;
        private Long databaseId;
        private Integer chatId;
        private Long queryId;
        private Integer parseId;
        private String userId;
        private String action;
        private String entity;
        private Map<String, Object> payload;
        private Map<String, Object> proposedChange;
        private long createdAt;
        private long expiresAt;
    }
}
