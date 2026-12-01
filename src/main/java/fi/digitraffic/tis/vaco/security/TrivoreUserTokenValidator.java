package fi.digitraffic.tis.vaco.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

/**
 * VACO accepts a Trivore ID user token only when the token is for the VACO UI client and the user is a member of the
 * admin group. A token for the UI client has the client id in {@code aud} and the user id in {@code sub}.
 * <p>
 * The check fails closed. A user who is not a member, and a Management API request that fails, both reject the token.
 * <p>
 * This is deliberately not a Spring bean, for the reason that {@link TrivoreTokenValidator} gives.
 */
final class TrivoreUserTokenValidator implements OAuth2TokenValidator<Jwt> {

    /**
     * The roles of a member of the admin group.
     */
    static final List<String> ADMIN_ROLES = List.of("vaco.admin", "vaco.apiuser");

    private static final Logger LOGGER = LoggerFactory.getLogger(TrivoreUserTokenValidator.class);
    private static final OAuth2Error NOT_ADMIN = new OAuth2Error("invalid_token", "User is not a VACO admin", null);
    private static final OAuth2Error NO_SUBJECT = new OAuth2Error("invalid_token", "Token has no subject", null);
    private static final OAuth2Error MEMBERSHIP_UNKNOWN =
        new OAuth2Error("invalid_token", "Group membership of the user is not available", null);

    private final String uiClientId;
    private final String adminGroupId;
    private final TrivoreGroupMembership membership;

    TrivoreUserTokenValidator(String uiClientId, String adminGroupId, TrivoreGroupMembership membership) {
        this.uiClientId = uiClientId;
        this.adminGroupId = adminGroupId;
        this.membership = membership;
    }

    /**
     * @return true when the audience of the token holds the UI client id
     */
    boolean isUserToken(Jwt token) {
        List<String> audience = token.getAudience();
        return audience != null && audience.contains(uiClientId);
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        String userId = token.getSubject();
        if (userId == null || userId.isBlank()) {
            return OAuth2TokenValidatorResult.failure(NO_SUBJECT);
        }
        try {
            if (membership.isMember(userId, adminGroupId)) {
                return OAuth2TokenValidatorResult.success();
            }
        } catch (RuntimeException e) {
            LOGGER.error("Group membership of Trivore ID user {} is not available, rejecting the token", userId, e);
            return OAuth2TokenValidatorResult.failure(MEMBERSHIP_UNKNOWN);
        }
        LOGGER.info("Trivore ID user {} is not a VACO admin", userId);
        return OAuth2TokenValidatorResult.failure(NOT_ADMIN);
    }
}
