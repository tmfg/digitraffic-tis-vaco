package fi.digitraffic.tis.vaco.me;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import fi.digitraffic.tis.vaco.VacoException;
import fi.digitraffic.tis.vaco.company.model.Company;
import fi.digitraffic.tis.vaco.company.model.ImmutableCompany;
import fi.digitraffic.tis.vaco.company.service.CompanyHierarchyService;
import fi.digitraffic.tis.vaco.fintrafficid.FintrafficIdService;
import fi.digitraffic.tis.vaco.security.TrivoreGroupMembership;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MeServiceTrivoreCompaniesTests {

    private static final String UI_CLIENT_ID = "4825901912012767";
    private static final String USER = "5f1e2d3c4b5a69788796a5b4";
    private static final String KNOWN = "2942108-7";
    private static final String UNKNOWN = "0000000-0";

    private final Company fintraffic = ImmutableCompany.of(KNOWN, "Fintraffic", true);
    private final Company publicTest = ImmutableCompany.of("0000000-1", "Public validation test", true);

    private CompanyHierarchyService companyHierarchyService;
    private FintrafficIdService fintrafficIdService;
    private TrivoreGroupMembership membership;
    private ListAppender<ILoggingEvent> logAppender;
    private Logger meServiceLogger;

    @BeforeEach
    void setUp() {
        companyHierarchyService = mock(CompanyHierarchyService.class);
        fintrafficIdService = mock(FintrafficIdService.class);
        membership = mock(TrivoreGroupMembership.class);
        when(companyHierarchyService.getPublicTestCompany()).thenReturn(publicTest);
        when(companyHierarchyService.findByBusinessId(KNOWN)).thenReturn(Optional.of(fintraffic));
        when(companyHierarchyService.findByBusinessId(UNKNOWN)).thenReturn(Optional.empty());

        meServiceLogger = (Logger) LoggerFactory.getLogger(MeService.class);
        logAppender = new ListAppender<>();
        logAppender.start();
        meServiceLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        meServiceLogger.detachAppender(logAppender);
        SecurityContextHolder.clearContext();
    }

    private MeService service(TrivoreGroupMembership... beans) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        for (TrivoreGroupMembership bean : beans) {
            factory.addBean("membership", bean);
        }
        return new MeService(companyHierarchyService, fintrafficIdService,
            factory.getBeanProvider(TrivoreGroupMembership.class), UI_CLIENT_ID);
    }

    private static void authenticate(Map<String, Object> claims) {
        Instant issuedAt = Instant.parse("2026-12-03T08:00:00Z");
        Jwt jwt = new Jwt("token", issuedAt, issuedAt.plus(1, ChronoUnit.HOURS),
            Map.of("alg", "RS256"), claims);
        SecurityContextHolder.getContext().setAuthentication(
            new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList("vaco.admin", "vaco.apiuser")));
    }

    private static void authenticateTrivoreUser() {
        authenticate(Map.of("sub", USER, "aud", List.of(UI_CLIENT_ID)));
    }

    @Test
    void trivoreUserGetsTheCompanyOfItsGroupBusinessId() {
        authenticateTrivoreUser();
        when(membership.businessIds(USER)).thenReturn(List.of(KNOWN));

        assertThat(service(membership).findCompanies(), equalTo(Set.of(fintraffic)));
        verifyNoInteractions(fintrafficIdService);
        verify(companyHierarchyService, never()).updateAdGroupId(any(), anyString());
    }

    @Test
    void unknownBusinessIdGivesThePublicTestCompany() {
        authenticateTrivoreUser();
        when(membership.businessIds(USER)).thenReturn(List.of(UNKNOWN));

        assertThat(service(membership).findCompanies(), equalTo(Set.of(publicTest)));
    }

    @Test
    void noBusinessIdsGivesThePublicTestCompany() {
        authenticateTrivoreUser();
        when(membership.businessIds(USER)).thenReturn(List.of());

        assertThat(service(membership).findCompanies(), equalTo(Set.of(publicTest)));
    }

    @Test
    void knownAndUnknownBusinessIdsGiveOnlyTheKnownCompany() {
        authenticateTrivoreUser();
        when(membership.businessIds(USER)).thenReturn(List.of(KNOWN, UNKNOWN));

        assertThat(service(membership).findCompanies(), equalTo(Set.of(fintraffic)));
    }

    @Test
    void failedLookupGivesThePublicTestCompanyAndAnErrorLog() {
        authenticateTrivoreUser();
        when(membership.businessIds(USER)).thenThrow(new VacoException("Management API is down"));

        assertThat(service(membership).findCompanies(), equalTo(Set.of(publicTest)));
        assertThat(logAppender.list.stream().map(ILoggingEvent::getLevel).toList(), hasItem(Level.ERROR));
    }

    @Test
    void clientCredentialsTokenGetsNoCompanies() {
        authenticate(Map.of("sub", "client-1", "aud", List.of("client-1")));

        assertThat(service(membership).findCompanies(), equalTo(Set.of()));
        verifyNoInteractions(membership);
        verifyNoInteractions(fintrafficIdService);
    }

    @Test
    void withoutTheMembershipBeanATrivoreUserGetsNoCompanies() {
        authenticateTrivoreUser();

        assertThat(service().findCompanies(), equalTo(Set.of()));
    }

    @Test
    void entraTokenStillGoesToFintrafficIdAndNotToTheMembership() {
        authenticate(Map.of("sub", "subject", "oid", "the-oid"));
        when(fintrafficIdService.getGroups("the-oid")).thenReturn(List.of());

        assertThat(service(membership).findCompanies(), equalTo(Set.of(publicTest)));
        verify(fintrafficIdService).getGroups("the-oid");
        verifyNoInteractions(membership);
    }
}
