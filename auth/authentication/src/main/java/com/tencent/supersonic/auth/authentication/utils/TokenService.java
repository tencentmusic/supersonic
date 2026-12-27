package com.tencent.supersonic.auth.authentication.utils;



import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.tencent.supersonic.auth.api.authentication.config.AuthenticationConfig;
import com.tencent.supersonic.auth.api.authentication.pojo.UserWithPassword;
import com.tencent.supersonic.auth.authentication.persistence.dataobject.UserTokenDO;
import com.tencent.supersonic.auth.authentication.persistence.repository.UserRepository;
import com.tencent.supersonic.common.pojo.exception.AccessException;
import com.tencent.supersonic.common.util.ContextUtils;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.tencent.supersonic.auth.api.authentication.constant.UserConstants.TOKEN_PREFIX;
import static com.tencent.supersonic.auth.api.authentication.constant.UserConstants.TOKEN_USER_NAME;

@Slf4j
@Component
public class TokenService {

    private static final String SYS_DB_TOKEN_PREFIX = "SysDbToken:";

    private static final String TOKEN_KEY_ID_HEADER = "kid";

    private AuthenticationConfig authenticationConfig;

    public TokenService(AuthenticationConfig authenticationConfig) {
        this.authenticationConfig = authenticationConfig;
    }

    public String generateToken(Map<String, Object> claims, HttpServletRequest request) {
        String appKey = getAppKey(request);
        long expiration = System.currentTimeMillis() + authenticationConfig.getTokenTimeout();
        return generateToken(claims, appKey, expiration);
    }

    public String generateToken(Map<String, Object> claims, long expiration) {
        String appKey = authenticationConfig.getTokenDefaultAppKey();
        long exp = System.currentTimeMillis() + expiration;
        return generateToken(claims, appKey, exp);
    }

    public String generateToken(Map<String, Object> claims, String appKey) {
        long expiration = System.currentTimeMillis() + authenticationConfig.getTokenTimeout();
        return toTokenString(claims, appKey, expiration);
    }

    public String generateToken(Map<String, Object> claims, String appKey, long expiration) {
        return toTokenString(claims, appKey, expiration);
    }

    public String generateAppUserToken(HttpServletRequest request) {
        String appName = request.getHeader("AppId");
        if (StringUtils.isBlank(appName)) {
            String message = "AppId is blank, get app_user failed";
            log.warn("{}, uri: {}", message, request.getServletPath());
            throw new AccessException(message);
        }

        UserWithPassword appUser = new UserWithPassword(appName);
        appUser.setId(1L);
        appUser.setName(appName);
        appUser.setDisplayName(appName);
        appUser.setIsAdmin(0);
        return generateToken(UserWithPassword.convert(appUser), request);
    }


    public Optional<Claims> getClaims(HttpServletRequest request) {
        String token = request.getHeader(authenticationConfig.getTokenHttpHeaderKey());
        String appKey = getAppKey(request);
        return getClaims(token, appKey);
    }

    private Optional<Claims> getClaims(String token, HttpServletRequest request) {
        Optional<Claims> claims;
        try {
            String appKey = getAppKey(request);
            claims = getClaims(token, appKey);
        } catch (Exception e) {
            throw new AccessException("parse user info from token failed :" + token);
        }
        return claims;
    }

    public Optional<Claims> getClaims(String token, String appKey) {
        try {
            if (isSysDbToken(appKey)) {
                verifySysDbToken(appKey, token);
            }
            for (String tokenSecret : getCandidateTokenSecrets(appKey)) {
                try {
                    Claims claims = Jwts.parser()
                            .setSigningKey(tokenSecret.getBytes(StandardCharsets.UTF_8)).build()
                            .parseClaimsJws(getTokenString(token)).getBody();
                    return Optional.of(claims);
                } catch (Exception ignored) {
                    // try the next key version, if any
                }
            }
        } catch (Exception e) {
            log.info("can not getClaims from appKey:{} token:{}, please login", appKey, token);
        }
        return Optional.empty();
    }

    private void verifySysDbToken(String appKey, String token) {
        UserRepository userRepository = ContextUtils.getBean(UserRepository.class);
        UserTokenDO dbToken =
                userRepository.getUserTokenByName(appKey.substring(SYS_DB_TOKEN_PREFIX.length()));
        String presentedToken = getTokenString(token);
        if (dbToken == null || dbToken.getToken() == null
                || !MessageDigest.isEqual(dbToken.getToken().getBytes(StandardCharsets.UTF_8),
                        presentedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new AccessException("Token does not exist :" + appKey);
        }
        if (dbToken.getExpireDateTime() != null && dbToken.getExpireDateTime().before(new Date())) {
            throw new AccessException("Token is expired :" + appKey);
        }
    }

    private List<String> getCandidateTokenSecrets(String appKey) {
        List<String> secrets = new ArrayList<>();
        secrets.add(getTokenSecret(appKey));
        if (isSysDbToken(appKey)) {
            String previousDefaultSecret = authenticationConfig.getPreviousDefaultTokenSecret();
            if (StringUtils.isNotBlank(previousDefaultSecret)) {
                secrets.add(deriveSysDbTokenSecret(appKey.substring(SYS_DB_TOKEN_PREFIX.length()),
                        previousDefaultSecret));
            }
        } else {
            String previousSecret = authenticationConfig.getPreviousAppKeyToSecretMap().get(appKey);
            if (StringUtils.isNotBlank(previousSecret)) {
                secrets.add(previousSecret);
            }
        }
        return secrets;
    }

    private static String getTokenString(String token) {
        if (token == null) {
            return "";
        }
        return token.startsWith(TOKEN_PREFIX)
                ? token.substring(token.indexOf(TOKEN_PREFIX) + TOKEN_PREFIX.length()).trim()
                : token.trim();
    }

    private String toTokenString(Map<String, Object> claims, String appKey, long expiration) {
        Date expirationDate = new Date(expiration);
        String tokenSecret = getTokenSecret(appKey);

        return Jwts.builder()
                .setHeaderParam(TOKEN_KEY_ID_HEADER, authenticationConfig.getEffectiveTokenKeyId())
                .setClaims(claims).setSubject(claims.get(TOKEN_USER_NAME).toString())
                .setExpiration(expirationDate)
                .signWith(new SecretKeySpec(tokenSecret.getBytes(StandardCharsets.UTF_8),
                        SignatureAlgorithm.HS512.getJcaName()), SignatureAlgorithm.HS512)
                .compact();
    }

    private String getTokenSecret(String appKey) {
        Map<String, String> appKeyToSecretMap = authenticationConfig.getAppKeyToSecretMap();
        String secret = appKeyToSecretMap.get(appKey);
        if (StringUtils.isNotBlank(secret)) {
            return secret;
        }
        if (isSysDbToken(appKey)) {
            String baseSecret = authenticationConfig.getDefaultTokenSecret();
            if (StringUtils.isBlank(baseSecret)) {
                throw new AccessException("get default secret from appKey failed :" + appKey);
            }
            return deriveSysDbTokenSecret(appKey.substring(SYS_DB_TOKEN_PREFIX.length()),
                    baseSecret);
        }
        throw new AccessException("get secret from appKey failed :" + appKey);
    }

    private static String deriveSysDbTokenSecret(String tokenName, String baseSecret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(baseSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            byte[] derived =
                    mac.doFinal((SYS_DB_TOKEN_PREFIX + tokenName).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(derived);
        } catch (Exception e) {
            throw new AccessException("derive token secret failed :" + tokenName);
        }
    }

    private static boolean isSysDbToken(String appKey) {
        return StringUtils.isNotBlank(appKey) && appKey.startsWith(SYS_DB_TOKEN_PREFIX);
    }

    public String getAppKey(HttpServletRequest request) {
        String appKey = request.getHeader(authenticationConfig.getTokenHttpHeaderAppKey());
        if (StringUtils.isNotBlank(appKey)) {
            return appKey;
        }
        // Only fall back to the default appKey when it is explicitly mapped to a secret.
        if (authenticationConfig.isDefaultAppKeyConfigured()) {
            return authenticationConfig.getTokenDefaultAppKey();
        }
        return null;
    }

    public String getDefaultAppKey() {
        return authenticationConfig.getTokenDefaultAppKey();
    }
}
