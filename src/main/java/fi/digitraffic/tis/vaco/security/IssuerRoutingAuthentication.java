package fi.digitraffic.tis.vaco.security;

import fi.digitraffic.tis.vaco.configuration.Trivore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Selects the token validation by the issuer of the token. Only the issuers of this map are trusted, and keys of any
 * other issuer are never fetched.
 */
public final class IssuerRoutingAuthentication {

    private static final Duration DISCOVERY_TIMEOUT = Duration.ofSeconds(5);

    private IssuerRoutingAuthentication() {
    }

    /**
     * @param entraIssuer Issuer of the Entra ID tokens
     * @param entraConverter Existing Entra ID converter, which maps the {@code roles} claim to authorities
     * @param entraDecoder Existing Entra ID decoder, reused as is
     * @param trivore Trivore settings. VACO trusts the Trivore issuer only when it has an issuer URI. The roles of a Trivore
     *                client come from the VACO client scopes in its token. A token whose audience holds the UI client id
     *                is a user token, and the user needs membership of the admin group.
     * @param membership Group membership lookup for the user tokens, or null when the Trivore user path is off
     */
    public static AuthenticationManagerResolver<HttpServletRequest> create(String entraIssuer,
                                                                          JwtDecoder entraDecoder,
                                                                          JwtAuthenticationConverter entraConverter,
                                                                          Trivore trivore,
                                                                          TrivoreGroupMembership membership) {
        return create(entraIssuer, entraDecoder, entraConverter, trivore, membership, Clock.systemUTC(), DISCOVERY_TIMEOUT);
    }

    static AuthenticationManagerResolver<HttpServletRequest> create(String entraIssuer,
                                                                    JwtDecoder entraDecoder,
                                                                    JwtAuthenticationConverter entraConverter,
                                                                    Trivore trivore,
                                                                    TrivoreGroupMembership membership,
                                                                    Clock clock,
                                                                    Duration discoveryTimeout) {
        Map<String, AuthenticationManager> managers = new HashMap<>();
        managers.put(entraIssuer, manager(entraDecoder, entraConverter));
        if (trivore != null && trivore.enabled()) {
            TrivoreUserTokenValidator userValidator = userValidator(trivore, membership);
            managers.put(trivore.issuerUri(),
                manager(trivoreDecoder(trivore, userValidator, clock, discoveryTimeout), trivoreConverter(userValidator)));
        }
        return new JwtIssuerAuthenticationManagerResolver(managers::get);
    }

    /**
     * @return the user token validator, or null when the settings or the membership lookup switch the user path off
     */
    private static TrivoreUserTokenValidator userValidator(Trivore trivore, TrivoreGroupMembership membership) {
        if (trivore.userLoginEnabled() && membership != null) {
            return new TrivoreUserTokenValidator(trivore.uiClientId(), trivore.adminGroupId(), membership);
        }
        return null;
    }

    private static AuthenticationManager manager(JwtDecoder decoder, JwtAuthenticationConverter converter) {
        JwtAuthenticationProvider provider = new JwtAuthenticationProvider(decoder);
        provider.setJwtAuthenticationConverter(converter);
        return new ProviderManager(provider);
    }

    /**
     * Lazy, so that an unreachable Trivore ID does not prevent VACO from starting.
     */
    private static JwtDecoder trivoreDecoder(Trivore trivore,
                                             TrivoreUserTokenValidator userValidator,
                                             Clock clock,
                                             Duration discoveryTimeout) {
        return new LazyTrivoreDecoder(trivore.issuerUri(), () -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(trivore.issuerUri())
                .restOperations(discoveryRestOperations(discoveryTimeout))
                .build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<Jwt>(
                JwtValidators.createDefaultWithIssuer(trivore.issuerUri()),
                tokenKindValidator(userValidator)));
            return decoder;
        }, clock);
    }

    /**
     * Routes by the audience, never by the authorized party, because a user token has no {@code azp} claim.
     */
    private static OAuth2TokenValidator<Jwt> tokenKindValidator(TrivoreUserTokenValidator userValidator) {
        TrivoreTokenValidator clientValidator = new TrivoreTokenValidator();
        return token -> userValidator != null && userValidator.isUserToken(token)
            ? userValidator.validate(token)
            : clientValidator.validate(token);
    }

    /**
     * Used for the discovery document and for the key set. The connect timeout and the read timeout are both the
     * given timeout. The JWT decoder builder accepts only {@code RestOperations}: replace it when Spring Security
     * offers a {@code RestClient} option, before Spring Framework 8.
     */
    private static RestOperations discoveryRestOperations(Duration timeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) timeout.toMillis());
        factory.setReadTimeout((int) timeout.toMillis());
        return new RestTemplate(factory);
    }

    private static JwtAuthenticationConverter trivoreConverter(TrivoreUserTokenValidator userValidator) {
        Function<Jwt, Collection<GrantedAuthority>> authorities = jwt -> trivoreRoles(userValidator, jwt)
            .stream()
            .<GrantedAuthority>map(SimpleGrantedAuthority::new)
            .toList();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities::apply);
        return converter;
    }

    /**
     * A user token that passed the validator belongs to a member of the admin group, so it gets the admin roles. The
     * scope of a user token never gives a role.
     */
    private static Collection<String> trivoreRoles(TrivoreUserTokenValidator userValidator, Jwt jwt) {
        if (userValidator != null && userValidator.isUserToken(jwt)) {
            return TrivoreUserTokenValidator.ADMIN_ROLES;
        }
        return TrivoreTokenValidator.vacoRoles(jwt);
    }
}
