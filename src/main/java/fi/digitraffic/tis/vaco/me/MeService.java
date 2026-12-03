package fi.digitraffic.tis.vaco.me;

import fi.digitraffic.tis.utilities.Streams;
import fi.digitraffic.tis.vaco.VacoException;
import fi.digitraffic.tis.vaco.company.model.Company;
import fi.digitraffic.tis.vaco.company.service.CompanyHierarchyService;
import fi.digitraffic.tis.vaco.fintrafficid.FintrafficIdService;
import fi.digitraffic.tis.vaco.fintrafficid.model.FintrafficIdGroup;
import fi.digitraffic.tis.vaco.fintrafficid.model.OrganizationData;
import fi.digitraffic.tis.vaco.queuehandler.model.Entry;
import fi.digitraffic.tis.vaco.security.TrivoreGroupMembership;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
public class MeService {

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final FintrafficIdService fintrafficIdService;

    private final CompanyHierarchyService companyHierarchyService;

    private final ObjectProvider<TrivoreGroupMembership> trivoreGroupMembership;

    private final String trivoreUiClientId;

    public MeService(CompanyHierarchyService companyHierarchyService,
                     FintrafficIdService fintrafficIdService,
                     ObjectProvider<TrivoreGroupMembership> trivoreGroupMembership,
                     @Value("${vaco.trivore.ui-client-id:}") String trivoreUiClientId) {
        this.companyHierarchyService = Objects.requireNonNull(companyHierarchyService);
        this.fintrafficIdService = Objects.requireNonNull(fintrafficIdService);
        this.trivoreGroupMembership = Objects.requireNonNull(trivoreGroupMembership);
        this.trivoreUiClientId = trivoreUiClientId;
    }

    /**
     * @return the companies of the current user. An Entra user gets them from MS Graph. A Trivore ID user token gets
     *         them from the {@code businessId} of the user's Trivore ID groups. Any other token gets none.
     */
    public Set<Company> findCompanies() {
        return currentToken().map(token -> {
            String oid = token.getToken().getClaimAsString("oid");
            if (oid != null) {
                return findCompanies(oid);
            }
            if (isTrivoreUserToken(token)) {
                return findTrivoreCompanies(token.getToken().getSubject());
            }
            return Set.<Company>of();
        }).orElse(Set.of());
    }

    private boolean isTrivoreUserToken(JwtAuthenticationToken token) {
        List<String> audience = token.getToken().getAudience();
        return trivoreUiClientId != null
            && !trivoreUiClientId.isBlank()
            && audience != null
            && audience.contains(trivoreUiClientId);
    }

    private Set<Company> findTrivoreCompanies(String userId) {
        TrivoreGroupMembership membership = trivoreGroupMembership.getIfAvailable();
        if (membership == null || userId == null || userId.isBlank()) {
            return Set.of();
        }
        Set<Company> companies = new HashSet<>();
        try {
            membership.businessIds(userId).forEach(
                businessId -> companyHierarchyService.findByBusinessId(businessId).ifPresent(companies::add));
        } catch (VacoException e) {
            logger.error("Failed to read the groups of Trivore ID user {}, treating the user as a member of public-validation-test", userId, e);
            return Set.of(companyHierarchyService.getPublicTestCompany());
        }
        if (companies.isEmpty()) {
            logger.info("Trivore ID user {} has no group that matches a VACO company, treating the user as a member of public-validation-test", userId);
            return Set.of(companyHierarchyService.getPublicTestCompany());
        }
        return companies;
    }

    /**
     * Resolve user's {@link Company Companies} access from MS Graph.
     *
     * @return set of company metadata the current user has access to
     */
    public Set<Company> findCompanies(String userId) {
        return currentToken().map(token -> {
            Set<Company> companies = new HashSet<>();
            List<FintrafficIdGroup> groups = fintrafficIdService.getGroups(userId);
            if (logger.isDebugEnabled()) {
                logger.debug(
                    "User {} is member of {} Fintraffic ID groups ({})",
                    userId,
                    groups.size(),
                    Streams.collect(groups, fidGroup -> fidGroup.organizationData()
                        .map(OrganizationData::name)
                        .orElse(fidGroup.displayName())));
            }

            groups.forEach(g -> g.organizationData().ifPresent(od -> {
                String groupId = g.id();
                String businessId = od.businessId();

                companyHierarchyService.findByAdGroupId(groupId)
                    .or(() -> updateKnownCompany(businessId, groupId))
                    .ifPresent(companies::add);
            }));

            if (logger.isDebugEnabled()) {
                logger.debug(
                    "User {} is a member of {} VACO companies ({})",
                    userId,
                    companies.size(),
                    Streams.collect(companies, Company::name)
                );
            }
            if (companies.isEmpty()) {
                logger.info("User {} is not a member of any VACO company, treating the user as a member of public-validation-test", userId);
                return Set.of(companyHierarchyService.getPublicTestCompany());
            }
            return companies;
        }).orElseThrow(() -> new UnauthenticatedException("User not authorized in this context"));
    }

    private @NotNull Optional<Company> updateKnownCompany(String businessId, String groupId) {
        return companyHierarchyService
            .findByBusinessId(businessId)
            .flatMap(mc -> companyHierarchyService.updateAdGroupId(mc, groupId));
    }

    /**
     * Print this string in WARN level logging every time user tries to access anything they do not have access to.
     * @return String with user details to track who's trying to access things they shouldn't.
     */
    public String alertText() {
        return currentToken()
            .map(token -> Optional.ofNullable(token.getToken().getClaimAsString("oid")).orElse(token.getName()))
            .orElse("unauthenticated");
    }

    public boolean isAllowedToAccess(Entry entry) {
        if (isAllowedToAccess(entry.businessId())) {
            return true;
        } else {
            logger.warn("User [{}] tried to access entry {} belonging to {}", alertText(), entry.publicId(), entry.businessId());
            return false;
        }
    }

    public boolean isAllowedToAccess(Company company) {
        if (isAllowedToAccess(company.businessId())) {
            return true;
        } else {
            logger.warn("User [{}] tried to access company {} without having rights for that", alertText(), company.businessId());
            return false;
        }
    }

    public boolean isAllowedToAccess(String businessId) {
        Set<Company> directMemberCompanies = findCompanies();

        return isAdmin()
            || isApiUser()
            || hasDirectAccess(directMemberCompanies, businessId)
            || companyHierarchyService.isChildOfAny(directMemberCompanies, businessId);
    }

    public boolean isAdmin() {
        return hasRole("vaco.admin");
    }

    public boolean isApiUser() {
        return hasRole("vaco.apiuser");
    }

    /**
     * @return the authorities of the current token, which VACO uses as roles, in alphabetical order. VACO excludes
     *         Spring Security factor authorities. Empty without a token.
     */
    public Set<String> currentRoles() {
        return currentToken()
            .map(t -> t.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> !a.startsWith("FACTOR_"))
                .collect(Collectors.toCollection(TreeSet::new)))
            .<Set<String>>map(roles -> roles)
            .orElse(Set.of());
    }

    private boolean hasRole(String role) {
        return currentToken()
            .map(t -> t.getAuthorities().stream().anyMatch(a -> role.equals(a.getAuthority())))
            .orElse(false);
    }

    private static boolean hasDirectAccess(Set<Company> directMemberCompanies, String businessId) {
        for (Company c : directMemberCompanies) {
            if (c.businessId().equals(businessId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Use this method to gain access to current user's JWT token. Remember to handle missing tokens in case the user
     * hasn't authenticated!
     * <p>
     * There are other ways of accessing the token, e.g. through controller handler parameter injection, but doing so
     * blocks link generation. Also considering the current state of Spring Security's on-going migration/refactoring
     * and the amount of legacy documentation online it is really hard to quantify what is the least insane approach for
     * accessing the token itself.
     * <p>
     * For the reasons above, this service exists mainly to isolate the insanity, not for providing true authorization
     * related actions. Lean on Spring Security where available.
     *
     * @return Current user's {@link JwtAuthenticationToken}
     */
    public Optional<JwtAuthenticationToken> currentToken() {
        return Optional.ofNullable(SecurityContextHolder.getContext().getAuthentication())
            .filter(JwtAuthenticationToken.class::isInstance)
            .map(JwtAuthenticationToken.class::cast);
    }
}
