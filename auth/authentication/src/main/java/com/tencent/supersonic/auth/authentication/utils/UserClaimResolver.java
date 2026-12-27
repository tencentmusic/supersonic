package com.tencent.supersonic.auth.authentication.utils;

import com.tencent.supersonic.auth.authentication.persistence.dataobject.UserDO;
import com.tencent.supersonic.auth.authentication.persistence.repository.UserRepository;
import com.tencent.supersonic.common.util.ContextUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

@Slf4j
public class UserClaimResolver {

    private UserClaimResolver() {}

    public static UserDO findUserFromRepository(String userName) {
        if (StringUtils.isBlank(userName)) {
            return null;
        }
        try {
            UserRepository userRepository = ContextUtils.getBean(UserRepository.class);
            return userRepository == null ? null : userRepository.getUser(userName);
        } catch (Exception e) {
            log.warn("failed to load user {} from repository", userName, e);
            return null;
        }
    }

    /**
     * Resolve the admin flag from the server-side user store instead of trusting the JWT claim.
     * Unknown users never get admin privileges.
     */
    public static Integer resolveIsAdmin(String userName) {
        UserDO userDO = findUserFromRepository(userName);
        if (userDO == null || userDO.getIsAdmin() == null) {
            return 0;
        }
        return userDO.getIsAdmin();
    }
}
