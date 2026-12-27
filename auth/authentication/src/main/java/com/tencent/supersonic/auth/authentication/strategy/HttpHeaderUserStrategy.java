package com.tencent.supersonic.auth.authentication.strategy;

import com.tencent.supersonic.auth.api.authentication.constant.UserConstants;
import com.tencent.supersonic.auth.api.authentication.service.UserStrategy;
import com.tencent.supersonic.auth.authentication.persistence.dataobject.UserDO;
import com.tencent.supersonic.auth.authentication.utils.TokenService;
import com.tencent.supersonic.auth.authentication.utils.UserClaimResolver;
import com.tencent.supersonic.common.pojo.User;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class HttpHeaderUserStrategy implements UserStrategy {

    public static final String STRATEGY_NAME = "http";
    private final TokenService tokenService;

    public HttpHeaderUserStrategy(TokenService tokenService) {
        this.tokenService = tokenService;
    }

    @Override
    public String getStrategyName() {
        return STRATEGY_NAME;
    }

    @Override
    public boolean accept(boolean isEnableAuthentication) {
        return isEnableAuthentication;
    }

    @Override
    public User findUser(HttpServletRequest request, HttpServletResponse response) {
        return getUser(request);
    }

    @Override
    public User findUser(String token, String appKey) {
        return getUser(token, appKey);
    }

    public User getUser(HttpServletRequest request) {
        final Optional<Claims> claimsOptional = tokenService.getClaims(request);
        return claimsOptional.map(this::getUser).orElse(User.getVisitUser());
    }

    public User getUser(String token, String appKey) {
        final Optional<Claims> claimsOptional = tokenService.getClaims(token, appKey);
        return claimsOptional.map(this::getUser).orElse(User.getVisitUser());
    }

    private User getUser(Claims claims) {
        Long userId =
                Long.parseLong(claims.getOrDefault(UserConstants.TOKEN_USER_ID, 0).toString());
        String userName = String.valueOf(claims.get(UserConstants.TOKEN_USER_NAME));
        String email = String.valueOf(claims.get(UserConstants.TOKEN_USER_EMAIL));
        String displayName = String.valueOf(claims.get(UserConstants.TOKEN_USER_DISPLAY_NAME));
        UserDO userDO = UserClaimResolver.findUserFromRepository(userName);
        Integer isAdmin = userDO == null || userDO.getIsAdmin() == null ? 0 : userDO.getIsAdmin();
        if (userDO != null) {
            if (userDO.getId() != null) {
                userId = userDO.getId();
            }
            if (StringUtils.isNotBlank(userDO.getDisplayName())) {
                displayName = userDO.getDisplayName();
            }
            if (StringUtils.isNotBlank(userDO.getEmail())) {
                email = userDO.getEmail();
            }
        }
        return User.get(userId, userName, displayName, email, isAdmin);
    }

}
