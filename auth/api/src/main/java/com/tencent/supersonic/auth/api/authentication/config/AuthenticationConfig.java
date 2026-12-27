package com.tencent.supersonic.auth.api.authentication.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Configuration
public class AuthenticationConfig {

    @Value("${s2.authentication.exclude.path:XXX}")
    private String excludePath;

    @Value("${s2.authentication.include.path:/api}")
    private String includePath;

    @Value("${s2.authentication.strategy:http}")
    private String strategy;

    @Value("${s2.authentication.enable:false}")
    private boolean enabled;

    @Value("${s2.authentication.token.default.appKey:supersonic}")
    private String tokenDefaultAppKey;

    @Value("${s2.authentication.token.appSecret}")
    private String tokenAppSecret;

    @Value("${s2.authentication.token.http.header.key:Authorization}")
    private String tokenHttpHeaderKey;

    @Value("${s2.authentication.token.http.app.key:App-Key}")
    private String tokenHttpHeaderAppKey;

    @Value("${s2.authentication.app.appId:appId}")
    private String appId;

    @Value("${s2.authentication.app.timestamp:timestamp}")
    private String timestamp;

    @Value("${s2.authentication.app.signature:signature}")
    private String signature;

    @Value("${s2.authentication.token.timeout:72000000}")
    private Long tokenTimeout;

    @Value("${s2.authentication.token.kid:}")
    private String tokenKeyId;

    @Value("${s2.authentication.token.previous.appSecret:}")
    private String previousTokenAppSecret;

    private static final String PUBLISHED_DEFAULT_SECRET_SHA256 =
            "1d2df1ab0330684b1b0e09d91c7be0c8c28215487340730a9d8c66d165fee826";

    private static final String INVALID_SECRET_MESSAGE =
            "JWT signing secrets must be unique random values of at least 64 bytes, "
                    + "not the published default; generate one with openssl rand -hex 64";

    @PostConstruct
    public void validateTokenAppSecret() {
        try {
            validateSecretMap(getAppKeyToSecretMap(), "s2.authentication.token.appSecret");
            if (this.previousTokenAppSecret != null && !this.previousTokenAppSecret.isBlank()) {
                validateSecretMap(getPreviousAppKeyToSecretMap(),
                        "s2.authentication.token.previous.appSecret");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(
                    "s2.authentication.token.appSecret must contain comma-separated appKey:secret mappings",
                    e);
        }
    }

    private void validateSecretMap(Map<String, String> secrets, String propertyName) {
        if (secrets.isEmpty()) {
            throw new IllegalArgumentException(propertyName + " must not be empty");
        }
        for (Map.Entry<String, String> entry : secrets.entrySet()) {
            String secret = entry.getValue();
            if (entry.getKey().isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 64
                    || isPublishedDefaultSecret(secret)) {
                throw new IllegalArgumentException(INVALID_SECRET_MESSAGE);
            }
        }
    }

    private static boolean isPublishedDefaultSecret(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
            return PUBLISHED_DEFAULT_SECRET_SHA256.equals(HexFormat.of().formatHex(digest));
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, String> getAppKeyToSecretMap() {
        return parseSecretMap(this.tokenAppSecret);
    }

    public Map<String, String> getPreviousAppKeyToSecretMap() {
        if (this.previousTokenAppSecret == null || this.previousTokenAppSecret.isBlank()) {
            return Collections.emptyMap();
        }
        return parseSecretMap(this.previousTokenAppSecret);
    }

    public String getEffectiveTokenKeyId() {
        if (this.tokenKeyId != null && !this.tokenKeyId.isBlank()) {
            return this.tokenKeyId.trim();
        }
        return this.tokenDefaultAppKey;
    }

    /** Secret used to derive signing keys for database-backed API tokens. */
    public String getDefaultTokenSecret() {
        return resolveDefaultSecret(getAppKeyToSecretMap());
    }

    /** Previous default secret kept during key rotation to verify legacy tokens. */
    public String getPreviousDefaultTokenSecret() {
        return resolveDefaultSecret(getPreviousAppKeyToSecretMap());
    }

    public boolean isDefaultAppKeyConfigured() {
        String defaultAppKey = this.tokenDefaultAppKey;
        return defaultAppKey != null && !defaultAppKey.isBlank()
                && getAppKeyToSecretMap().containsKey(defaultAppKey);
    }

    private String resolveDefaultSecret(Map<String, String> secrets) {
        if (secrets.isEmpty()) {
            return null;
        }
        String secret = secrets.get(this.tokenDefaultAppKey);
        if (secret != null) {
            return secret;
        }
        if (secrets.size() == 1) {
            return secrets.values().iterator().next();
        }
        return null;
    }

    private static Map<String, String> parseSecretMap(String rawSecrets) {
        if (rawSecrets == null || rawSecrets.isBlank()) {
            return Collections.emptyMap();
        }
        Map<String, String> secrets = new LinkedHashMap<>();
        for (String entry : rawSecrets.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split(":", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw new IllegalArgumentException(
                        "must contain comma-separated appKey:secret mappings");
            }
            String key = parts[0].trim();
            if (secrets.containsKey(key)) {
                throw new IllegalArgumentException("duplicate appKey: " + key);
            }
            secrets.put(key, parts[1].trim());
        }
        return secrets;
    }
}
