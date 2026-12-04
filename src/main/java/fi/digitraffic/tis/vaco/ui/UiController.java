package fi.digitraffic.tis.vaco.ui;

import com.fasterxml.jackson.annotation.JsonView;
import fi.digitraffic.tis.Constants;
import fi.digitraffic.tis.utilities.Responses;
import fi.digitraffic.tis.utilities.Streams;
import fi.digitraffic.tis.vaco.DataVisibility;
import fi.digitraffic.tis.vaco.api.model.Link;
import fi.digitraffic.tis.vaco.api.model.Resource;
import fi.digitraffic.tis.vaco.api.model.queue.CreateEntryRequest;
import fi.digitraffic.tis.vaco.badges.BadgeController;
import fi.digitraffic.tis.vaco.company.dto.CompanyDeletionResult;
import fi.digitraffic.tis.vaco.company.dto.CreateCompanyRequest;
import fi.digitraffic.tis.vaco.company.dto.PartnershipRequest;
import fi.digitraffic.tis.vaco.company.model.Company;
import fi.digitraffic.tis.vaco.company.model.Hierarchy;
import fi.digitraffic.tis.vaco.company.model.Partnership;
import fi.digitraffic.tis.vaco.company.model.PartnershipType;
import fi.digitraffic.tis.vaco.company.service.CompanyHierarchyService;
import fi.digitraffic.tis.vaco.configuration.Trivore;
import fi.digitraffic.tis.vaco.configuration.VacoProperties;
import fi.digitraffic.tis.vaco.credentials.CredentialsService;
import fi.digitraffic.tis.vaco.entries.EntryService;
import fi.digitraffic.tis.vaco.me.MeService;
import fi.digitraffic.tis.vaco.packages.PackagesController;
import fi.digitraffic.tis.vaco.packages.PackagesService;
import fi.digitraffic.tis.vaco.process.TaskService;
import fi.digitraffic.tis.vaco.queuehandler.QueueController;
import fi.digitraffic.tis.vaco.queuehandler.QueueHandlerService;
import fi.digitraffic.tis.vaco.queuehandler.mapper.EntryRequestMapper;
import fi.digitraffic.tis.vaco.queuehandler.model.Entry;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableConversionInput;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableEntry;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableValidationInput;
import fi.digitraffic.tis.vaco.rules.internal.DownloadRule;
import fi.digitraffic.tis.vaco.ruleset.RulesetService;
import fi.digitraffic.tis.vaco.ruleset.model.Ruleset;
import fi.digitraffic.tis.vaco.ruleset.model.RulesetType;
import fi.digitraffic.tis.vaco.statistics.StatisticsService;
import fi.digitraffic.tis.vaco.statistics.model.Statistics;
import fi.digitraffic.tis.vaco.summary.model.Summary;
import fi.digitraffic.tis.vaco.ui.model.CompanyLatestEntry;
import fi.digitraffic.tis.vaco.ui.model.CompanyWithFormatSummary;
import fi.digitraffic.tis.vaco.ui.model.Context;
import fi.digitraffic.tis.vaco.ui.model.ImmutableBootstrap;
import fi.digitraffic.tis.vaco.ui.model.ImmutableCompanyInfo;
import fi.digitraffic.tis.vaco.ui.model.ImmutableCompanyLatestEntry;
import fi.digitraffic.tis.vaco.ui.model.ImmutableEntryState;
import fi.digitraffic.tis.vaco.ui.model.ImmutableResultsPageCredentials;
import fi.digitraffic.tis.vaco.ui.model.ImmutableTaskReport;
import fi.digitraffic.tis.vaco.ui.model.ResultsPageCredentials;
import fi.digitraffic.tis.vaco.ui.model.MyDataEntrySummary;
import fi.digitraffic.tis.vaco.ui.model.SwapPartnershipRequest;
import fi.digitraffic.tis.vaco.ui.model.TaskReport;
import fi.digitraffic.tis.vaco.ui.model.pages.CompanyEntriesPage;
import fi.digitraffic.tis.vaco.ui.model.pages.ImmutableCompanyEntriesPage;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;

import static org.springframework.web.servlet.mvc.method.annotation.MvcUriComponentsBuilder.fromMethodCall;
import static org.springframework.web.servlet.mvc.method.annotation.MvcUriComponentsBuilder.on;

@RestController
@RequestMapping("/ui")
@Hidden
public class UiController {

    private final Logger logger = LoggerFactory.getLogger(getClass());

    private final UiService uiService;

    private final VacoProperties vacoProperties;
    private final EntryService entryService;
    private final TaskService taskService;
    private final EntryStateService entryStateService;
    private final QueueHandlerService queueHandlerService;
    private final RulesetService rulesetService;
    private final MeService meService;
    private final CompanyHierarchyService companyHierarchyService;
    private final PackagesService packagesService;
    private final AdminToolsService adminToolsService;
    private final EntryRequestMapper entryRequestMapper;
    private final ContextService contextService;
    private final CredentialsService credentialsService;
    private final StatisticsService statisticsService;

    public UiController(VacoProperties vacoProperties,
                        EntryService entryService,
                        TaskService taskService,
                        EntryStateService entryStateService,
                        QueueHandlerService queueHandlerService,
                        RulesetService rulesetService,
                        MeService meService,
                        CompanyHierarchyService companyHierarchyService,
                        PackagesService packagesService,
                        AdminToolsService adminToolsService,
                        EntryRequestMapper entryRequestMapper,
                        UiService uiService,
                        ContextService contextService,
                        CredentialsService credentialsService,
                        StatisticsService statisticsService) {
        this.vacoProperties = Objects.requireNonNull(vacoProperties);
        this.entryService = Objects.requireNonNull(entryService);
        this.taskService = Objects.requireNonNull(taskService);
        this.entryStateService = Objects.requireNonNull(entryStateService);
        this.queueHandlerService = Objects.requireNonNull(queueHandlerService);
        this.rulesetService = Objects.requireNonNull(rulesetService);
        this.meService = Objects.requireNonNull(meService);
        this.companyHierarchyService = Objects.requireNonNull(companyHierarchyService);
        this.packagesService = Objects.requireNonNull(packagesService);
        this.adminToolsService = Objects.requireNonNull(adminToolsService);
        this.entryRequestMapper = Objects.requireNonNull(entryRequestMapper);
        this.uiService = Objects.requireNonNull(uiService);
        this.contextService = Objects.requireNonNull(contextService);
        this.credentialsService = credentialsService;
        this.statisticsService = statisticsService;
    }

    @GetMapping(path = "/bootstrap")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<ImmutableBootstrap> bootstrap() {
        Trivore trivore = vacoProperties.trivore();
        return ResponseEntity.ok()
            .body(ImmutableBootstrap.of(
                vacoProperties.environment(),
                vacoProperties.baseUrl(),
                vacoProperties.azureAd().tenantId(),
                vacoProperties.azureAd().clientId(),
                bootstrapBuildInfo(),
                authProvider,
                trivore != null && trivore.enabled() ? trivore.issuerUri() : "",
                trivore != null && trivore.uiClientId() != null ? trivore.uiClientId() : ""));
    }

    private @Value("${vaco.ui.auth-provider:entra}") String authProvider;
    private @Value("${git.build.version:#{'latest'}}") String buildVersion;
    private @Value("${git.commit.id.full:#{'HEAD'}}") String commitId;

    private String bootstrapBuildInfo() {
        return buildVersion + " (" + commitId + ")";
    }


    /**
     * Creates a validation test from the test data form. The caller needs no authentication. The server clears every
     * field that the form does not offer. It keeps the business id only when the caller is authenticated and may
     * access that company. Otherwise it files the entry under the public test company.
     */
    @PostMapping(path = "/queue")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<Resource<Entry>> createQueueEntry(@Valid @RequestBody CreateEntryRequest createEntryRequest) {
        Entry requested = entryRequestMapper.toEntry(createEntryRequest);
        boolean ownCompany = meService.currentToken().isPresent() && meService.isAllowedToAccess(requested.businessId());
        Entry converted = ImmutableEntry.copyOf(requested)
            .withBusinessId(ownCompany ? requested.businessId() : Constants.PUBLIC_VALIDATION_TEST_ID)
            .withMetadata(null)
            .withContext(null)
            .withCredentials(null)
            .withNotifications(List.of())
            .withSendNotifications(false);
        return queueHandlerService.processQueueEntry(converted)
            .map(e -> ResponseEntity.ok(asQueueHandlerResource(e)))
            .orElse(Responses.badRequest("Failed to create entry from request"));
    }

    @GetMapping(path = "/rules")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<Set<Resource<Ruleset>>> listRulesets(@RequestParam(name = "businessId") String businessId) {
        if (Constants.PUBLIC_VALIDATION_TEST_ID.equals(businessId) || meService.isAllowedToAccess(businessId)) {
            return ResponseEntity.ok(
                Streams.collect(rulesetService.findCompanyRulesets(businessId), Resource::resource));
        } else {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    @GetMapping(path = "/contexts")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<List<Resource<Context>>> listContexts(@RequestParam(name = "businessId") String businessId) {
        if (meService.isAllowedToAccess(businessId)) {
            return ResponseEntity.ok(Streams.map(contextService.findByBusinessId(businessId), Resource::resource).toList());
        } else {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    private void validateContext(Context context) {
        Optional<Company> companyRecord = companyHierarchyService.findByBusinessId(context.businessId());
        if (companyRecord.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                String.format("Provided company' business ID (%s) does not exist", context.businessId()));
        }
        Optional<Context> contextRecord = contextService.find(context.context().trim().toLowerCase(), context.businessId());
        if (contextRecord.isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                String.format("Context (%s) with company' business ID (%s) already exists", context.context(), context.businessId()));
        }
    }

    @PostMapping(path = "/admin/contexts")
    @JsonView(DataVisibility.Public.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Context>>> createContext(@RequestBody @Valid Context context) {
        if (meService.isAdmin() || meService.isAllowedToAccess(context.businessId())) {
            validateContext(context);
            return ResponseEntity.ok(new Resource<>(contextService.create(context), null, null));
        } else {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    @PutMapping(path = "/admin/contexts/{contextIdentifier}")
    @JsonView(DataVisibility.Public.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Context>>> editContext(@PathVariable("contextIdentifier") String contextIdentifier,
                                                               @RequestBody @Valid Context context) {
        if (meService.isAdmin() || meService.isAllowedToAccess(context.businessId())) {
            validateContext(context);
            return ResponseEntity.ok(new Resource<>(contextService.update(contextIdentifier, context), null, null));
        } else {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
    }

    @GetMapping(path = "/entries/{publicId}/state")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<Resource<ImmutableEntryState>> fetchEntryState(@PathVariable("publicId") String publicId) {
        boolean visitor = !meService.isAdmin();
        return entryService.findEntry(publicId)
            .map(entry -> {
                Map<String, Ruleset> rulesets = Streams.collect(rulesetService.findCompanyRulesets(entry.businessId()), Ruleset::identifyingName, Function.identity());
                List<TaskReport> reports =  new ArrayList<>();
                entry.tasks().forEach(task -> {
                    TaskReport report = entryStateService.getTaskReport(task, entry, rulesets, visitor);
                    if (report != null) {
                        reports.add(visitor && isHiddenFromVisitor(entry, task.name())
                            ? ImmutableTaskReport.copyOf(report).withPackages(List.of())
                            : report);
                    }
                });
                List<Summary> summaries = entryStateService.getTaskSummaries(entry);
                logger.debug("Found {} summaries for entry {}", summaries.size(), entry.publicId());

                Optional<Company> company = companyHierarchyService.findByBusinessId(entry.businessId());
                logger.debug("Found company {} for entry {}", company.map(Company::businessId).orElse(null), entry.publicId());


                return ResponseEntity.ok(Resource.resource(
                    ImmutableEntryState.builder()
                        .entry(asEntryStateResource(entryStateService.toResultsPageEntry(entry, visitor), entry.publicId()))
                        .reports(reports)
                        .addAllSummaries(summaries)
                        .company(company.map(c -> c.name() + " (" +c.businessId() + ")").orElse(entry.businessId()))
                        .credentials(credentialsService.findByPublicId(entry.credentials())
                            .map(c -> (ResultsPageCredentials) ImmutableResultsPageCredentials.builder().name(c.name()).build())
                            .orElse(null))
                        .build()));
            }).orElseGet(() -> Responses.notFound((String.format("Entry with public id %s does not exist", publicId))));
    }

    /**
     * Tells whether the package of a task must stay hidden from a visitor. A package of an entry that uses stored
     * credentials can hold the data that the credentials protect. The download task and the conversion tasks create
     * such packages.
     */
    private boolean isHiddenFromVisitor(Entry entry, String taskName) {
        if (entry.credentials() == null) {
            return false;
        }
        if (DownloadRule.PREPARE_DOWNLOAD_TASK.equals(taskName)) {
            return true;
        }
        return rulesetService.findByName(taskName)
            .map(r -> r.type() == RulesetType.CONVERSION_SYNTAX || r.type() == RulesetType.CONVERSION_LOGIC)
            .orElse(false);
    }

    @GetMapping(path = "/entries")
    @JsonView(DataVisibility.Public.class)
    public ResponseEntity<List<Resource<MyDataEntrySummary>>> listEntries(@RequestParam(name = "full") boolean full) {
        List<MyDataEntrySummary> entries = uiService.getAllEntriesVisibleForCurrentUser();
        return ResponseEntity.ok(Streams.collect(entries, e -> asEntryStateResource(e, e.publicId())));
    }

    @GetMapping(path = "/packages/{entryPublicId}/{taskName}/{packageName}", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public FileSystemResource fetchPackage(
        @PathVariable("entryPublicId") String entryPublicId,
        @PathVariable("taskName") String taskName,
        @PathVariable("packageName") String packageName,
        HttpServletResponse response) {
        return entryService.findEntry(entryPublicId)
            .filter(e -> meService.isAdmin() || !isHiddenFromVisitor(e, taskName))
            .flatMap(e ->
                taskService.findTask(entryPublicId, taskName)
                    .flatMap(t -> packagesService.downloadPackage(e, t, packageName)))
            .map(filePath -> {
                ContentDisposition contentDisposition = ContentDisposition.builder("inline")
                    .filename(packageName + ".zip")
                    .build();
                response.addHeader(HttpHeaders.CONTENT_DISPOSITION, contentDisposition.toString());
                return new FileSystemResource(filePath);
            })
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                String.format("Unknown package '%s' for entry '%s'", packageName, entryPublicId)));
    }

    /**
     * Returns the data delivery overview for every company except the public validation test company. No caller sees
     * that company here. A visitor sees the source URLs without query string, fragment and user information.
     */
    @GetMapping(path = "/data-delivery")
    @JsonView(DataVisibility.AdminRestricted.class)
    public ResponseEntity<List<Resource<CompanyLatestEntry>>> publicDataDelivery() {
        boolean visitor = !meService.isAdmin();
        List<CompanyLatestEntry> entries = adminToolsService.getDataDeliveryOverview(null).stream()
            .filter(e -> !Constants.PUBLIC_VALIDATION_TEST_ID.equals(e.businessId()))
            .map(e -> visitor ? ImmutableCompanyLatestEntry.copyOf(e).withUrl(SourceUrls.forVisitor(e.url())) : e)
            .toList();
        return ResponseEntity.ok(Streams.collect(entries, this::asCompanyLatestEntryResource));
    }

    @GetMapping(path = "/data-delivery/test-results")
    @JsonView(DataVisibility.AdminRestricted.class)
    public ResponseEntity<List<Resource<CompanyLatestEntry>>> testResultsDataDelivery() {
        boolean visitor = !meService.isAdmin();
        Set<Company> companies = meService.findCompanies();
        Set<Company> shown = companies.isEmpty()
            ? Set.of(companyHierarchyService.getPublicTestCompany())
            : companies;
        List<CompanyLatestEntry> entries = adminToolsService.getDataDeliveryOverview(shown).stream()
            .map(e -> visitor ? ImmutableCompanyLatestEntry.copyOf(e).withUrl(SourceUrls.forVisitor(e.url())) : e)
            .toList();
        return ResponseEntity.ok(Streams.collect(entries, this::asCompanyLatestEntryResource));
    }

    @GetMapping(path = "/pages/company-entries/{businessId}")
    @JsonView(DataVisibility.AdminRestricted.class)
    public ResponseEntity<Resource<CompanyEntriesPage>> publicCompanyEntriesPage(@PathVariable("businessId") String businessId) {
        return uiService.companyEntriesPage(businessId)
            .map(page -> ResponseEntity.ok(Resource.resource(page)))
            .orElseGet(() -> Responses.notFound(String.format("Company with business id %s does not exist", businessId)));
    }

    @GetMapping(path = "/admin/data-delivery")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<List<Resource<CompanyLatestEntry>>> fetchLatestEntriesPerCompany() {
        List<CompanyLatestEntry> companyLatestEntries = adminToolsService
            .getDataDeliveryOverview(
                meService.isAdmin()
                    ? null
                    : meService.findCompanies());
        return ResponseEntity.ok(Streams.collect(companyLatestEntries, this::asCompanyLatestEntryResource));
    }

    @GetMapping(path = "/admin/data-delivery/export", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAuthority('vaco.admin')")
    public ResponseEntity<StreamingResponseBody> exportDataDeliveryOverview(@RequestParam(name = "language") String language) {
        return csvResponse(language);
    }

    private ResponseEntity<StreamingResponseBody> csvResponse(String language) {
        StreamingResponseBody stream = outputStream -> adminToolsService.exportDataDeliveryToCsv(outputStream, language);

        String filename = "dataDelivery_"+ LocalDateTime.now() +".csv";
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .header(HttpHeaders.CONTENT_DISPOSITION, String.format("attachment; filename=%s", filename))
            .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION)
            .body(stream);
    }

    /**
     * Creates a new entry from a stored entry. The new entry copies only the fields that the user can submit.
     * It does not copy the metadata or the notification e-mails.
     */
    @PostMapping(path = "/admin/entries/{publicId}/rerun")
    @JsonView(DataVisibility.Public.class)
    @PreAuthorize("hasAuthority('vaco.admin')")
    public ResponseEntity<Resource<Entry>> rerunEntry(@PathVariable("publicId") String publicId) {
        return entryService.findEntry(publicId)
            .map(stored -> queueHandlerService.processQueueEntry(copyForRerun(stored))
                .map(e -> ResponseEntity.ok(asQueueHandlerResource(e)))
                .orElseGet(() -> Responses.badRequest("Failed to create entry from entry " + publicId)))
            .orElseGet(() -> Responses.notFound(String.format("Entry with public id %s does not exist", publicId)));
    }

    private static Entry copyForRerun(Entry stored) {
        ImmutableEntry.Builder builder = ImmutableEntry.builder()
            .publicId(Entry.NON_PERSISTED_PUBLIC_ID)
            .name(stored.name())
            .businessId(stored.businessId())
            .credentials(stored.credentials())
            .url(stored.url())
            .context(stored.context())
            .etag(stored.etag())
            .format(stored.format().toLowerCase(Locale.ROOT))
            .sendNotifications(stored.sendNotifications());
        if (stored.validations() != null) {
            stored.validations().forEach(v -> builder.addValidations(
                ImmutableValidationInput.builder().name(v.name()).config(v.config()).build()));
        }
        if (stored.conversions() != null) {
            stored.conversions().forEach(c -> builder.addConversions(
                ImmutableConversionInput.builder().name(c.name()).config(c.config()).build()));
        }
        return builder.build();
    }

    @GetMapping(path = "/pages/admin-company-entries/{businessId}")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<CompanyEntriesPage>> companyEntriesPage(@PathVariable(name = "businessId") String businessId) {
        if (meService.isAllowedToAccess(businessId)) {
            return ResponseEntity.ok(Resource.resource(uiService.companyEntriesPage(businessId)
                .orElseGet(() -> ImmutableCompanyEntriesPage.builder().build())));
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    @GetMapping(path = "/admin/companies/{businessId}/info")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<ImmutableCompanyInfo>> getCompanyInfo(@PathVariable("businessId") String businessId) {
        return companyHierarchyService.findByBusinessId(businessId)
            .filter(meService::isAllowedToAccess)
            .map(company -> ResponseEntity.ok(new Resource<>(ImmutableCompanyInfo.builder()
                .company(company)
                .contexts(contextService.findByBusinessId(businessId))
                .hierarchies(companyHierarchyService.getHierarchiesContainingCompany(businessId))
                .rulesets(rulesetService.findCompanyRulesets(businessId))
                .build(), null, Map.of()))
            ).orElseGet(() ->
                Responses.notFound((String.format("Company with business id %s either does not exist or not authorized to be accessed", businessId))));
    }

    @GetMapping(path = "/admin/companies/hierarchy")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Hierarchy>>> getHierarchies(@RequestParam("businessId") String businessId) {
        return ResponseEntity.ok(new Resource<>(companyHierarchyService.getHierarchies(businessId), null, null));
    }

    @PutMapping(path = "/admin/companies/{businessId}")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<ImmutableCompanyInfo>> editCompany(
        @PathVariable("businessId") String businessId,
        @Valid @RequestBody Company company) {
        return companyHierarchyService.findByBusinessId(businessId)
            .filter(meService::isAllowedToAccess)
            .map(c -> {
                Company updatedCompany = companyHierarchyService.editCompany(businessId, company);
                return ResponseEntity.ok(
                    new Resource<>(
                        ImmutableCompanyInfo.builder()
                            .company(updatedCompany)
                            .hierarchies(companyHierarchyService.getHierarchiesContainingCompany(updatedCompany.businessId()))
                            .rulesets(rulesetService.findCompanyRulesets(updatedCompany.businessId()))
                            .build(),
                        null, Map.of())); })
            .orElseGet(() ->
                Responses.notFound((String.format("Company with business id %s either does not exist or not authorized to be accessed", businessId))));
    }

    @PostMapping(path = "/admin/companies")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAuthority('vaco.admin')")
    public ResponseEntity<Resource<Company>> createCompany(@Valid @RequestBody CreateCompanyRequest request) {
        Company company = request.toCompany();
        try {
            return companyHierarchyService.createCompany(company)
                .map(created -> ResponseEntity.ok(Resource.resource(created)))
                .orElseGet(() -> Responses.conflict(String.format("Company with business id %s already exists", company.businessId())));
        } catch (DuplicateKeyException _) {
            return Responses.conflict(String.format("Company with business id %s already exists", company.businessId()));
        }
    }

    @GetMapping(path = "/admin/companies/{businessId}/references")
    @PreAuthorize("hasAuthority('vaco.admin')")
    public ResponseEntity<Resource<Map<String, Long>>> getCompanyReferences(@PathVariable("businessId") String businessId) {
        return companyHierarchyService.countLinkedData(businessId)
            .map(Responses::ok)
            .orElseGet(() -> Responses.notFound(String.format("Company with business id %s does not exist", businessId)));
    }

    /**
     * Removes the company and all its linked data. A refusal returns {@code 409} with the reason code
     * {@code PROTECTED} or {@code IN_PROGRESS} as data.
     */
    @DeleteMapping(path = "/admin/companies/{businessId}")
    @PreAuthorize("hasAuthority('vaco.admin')")
    public ResponseEntity<Resource<String>> deleteCompany(@PathVariable("businessId") String businessId) {
        CompanyDeletionResult result = companyHierarchyService.deleteCompany(businessId);
        return switch (result.status()) {
            case DELETED -> ResponseEntity.noContent().build();
            case NOT_FOUND -> Responses.notFound(String.format("Company with business id %s does not exist", businessId));
            case PROTECTED -> new ResponseEntity<>(
                new Resource<>(result.status().name(), String.format("Company with business id %s cannot be deleted", businessId), null),
                HttpStatus.CONFLICT);
            case IN_PROGRESS -> new ResponseEntity<>(
                new Resource<>(result.status().name(), String.format("Company with business id %s has entries in processing", businessId), null),
                HttpStatus.CONFLICT);
        };
    }

    @PostMapping(path = "/admin/partnership")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Hierarchy>>> createPartnership(
        @RequestBody @Valid PartnershipRequest partnershipRequest) {
        String partnerABusinessId = partnershipRequest.partnerABusinessId();
        String partnerBBusinessId = partnershipRequest.partnerBBusinessId();

        Optional<Company> partnerA = companyHierarchyService.findByBusinessId(partnerABusinessId);
        Optional<Company> partnerB = companyHierarchyService.findByBusinessId(partnerBBusinessId);

        if (partnerA.isEmpty() || partnerB.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Either of the provided company' business ID (%s, %s) does not exist",
                    partnerABusinessId, partnerBBusinessId));
        }

        if (!(meService.isAdmin() || meService.findCompanies().contains(partnerB.get()))) {
            // Let's check that company admin has right to edit anything for partnerB
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("User does not have rights to create partnership for company %s (%s)",
                    partnerB.get().name(), partnerB.get().businessId()));
        }

        if (companyHierarchyService.findPartnership(PartnershipType.AUTHORITY_PROVIDER, partnerA.get(), partnerB.get()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Cannot create partnership between companies %s and %s because it already exists",
                    partnerA.get().businessId(), partnerB.get().businessId()));
        }

        if (companyHierarchyService.findPartnership(PartnershipType.AUTHORITY_PROVIDER, partnerB.get(), partnerA.get()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Cannot create partnership between companies %s and %s because that would result in a circular relation",
                    partnerA.get().businessId(), partnerB.get().businessId()));
        }

        return ResponseEntity.ok(new Resource<>(companyHierarchyService.createPartnershipAndReturnUpdatedHierarchy(
            PartnershipType.AUTHORITY_PROVIDER, partnerA.get(), partnerB.get()), null, null));
    }

    @DeleteMapping(path = "/admin/partnership")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Hierarchy>>> deletePartnership(
        @RequestParam("partnerABusinessId") String partnerABusinessId,
        @RequestParam("partnerBBusinessId") String partnerBBusinessId) {
        Optional<Company> partnerA = companyHierarchyService.findByBusinessId(partnerABusinessId);
        Optional<Company> partnerB = companyHierarchyService.findByBusinessId(partnerBBusinessId);

        if (partnerA.isEmpty() || partnerB.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Either of the provided company' business ID (%s, %s) does not exist",
                    partnerABusinessId, partnerBBusinessId));
        }

        if (!meService.isAdmin() && !meService.findCompanies().contains(partnerB.get())) {
            // Let's check that company admin has right to edit anything for partnerB
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("User does not have rights to remove partnership for company %s (%s)",
                    partnerB.get().name(), partnerB.get().businessId()));
        }

        return companyHierarchyService.findPartnership(PartnershipType.AUTHORITY_PROVIDER, partnerA.get(), partnerB.get())
            .map(partnership ->
                ResponseEntity.ok(new Resource<>(companyHierarchyService.deletePartnership(partnership), null, null))
            ).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Partnership between (%s, %s) cannot be deleted because it does not exist",
                    partnerABusinessId, partnerBBusinessId)));
    }

    @PostMapping(path = "/admin/partnership/swap")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Hierarchy>>> swapPartnership(
        @Valid @RequestBody SwapPartnershipRequest swapPartnershipRequest) {
        String oldPartnerABusinessId = swapPartnershipRequest.oldPartnerABusinessId();
        String newPartnerABusinessId = swapPartnershipRequest.newPartnerABusinessId();
        String partnerBBusinessId = swapPartnershipRequest.partnerBBusinessId();

        Optional<Company> oldPartnerA = companyHierarchyService.findByBusinessId(oldPartnerABusinessId);
        Optional<Company> newPartnerA = companyHierarchyService.findByBusinessId(newPartnerABusinessId);
        Optional<Company> partnerB = companyHierarchyService.findByBusinessId(partnerBBusinessId);

        if (oldPartnerA.isEmpty() || newPartnerA.isEmpty() || partnerB.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Either of the provided company' business ID (%s, %s, %s) does not exist",
                    oldPartnerABusinessId, newPartnerABusinessId, partnerBBusinessId));
        }

        if (!(meService.isAdmin() || meService.findCompanies().contains(partnerB.get()))) {
            // Let's check that company admin has right to edit anything for partnerB
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("User does not have rights to remove partnership for company %s (%s)",
                    partnerB.get().name(), partnerB.get().businessId()));
        }

        Optional<Partnership> existingPartnership = companyHierarchyService
            .findPartnership(PartnershipType.AUTHORITY_PROVIDER, oldPartnerA.get(), partnerB.get());
        if (existingPartnership.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Partnership between %s and %s does not exist, hence swapping is not possible",
                    oldPartnerA.get().name(), partnerB.get().businessId()));
        }

        Optional<Partnership> potentialDuplicatePartnership = companyHierarchyService
            .findPartnership(PartnershipType.AUTHORITY_PROVIDER, newPartnerA.get(), partnerB.get());
        if (potentialDuplicatePartnership.isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                String.format("Partnership between %s and %s already exists, hence swapping is not possible",
                    newPartnerA.get().name(), partnerB.get().businessId()));
        }

        return ResponseEntity.ok(new Resource<>(companyHierarchyService.swapPartnership(
            newPartnerA.get(), partnerB.get(), existingPartnership.get()), null, null));
    }

    @GetMapping(path = "/admin/companies")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<CompanyWithFormatSummary>>> listCompanies() {
        return ResponseEntity.ok(new Resource<>(adminToolsService.getCompaniesWithFormatInfos(), null, null));
    }

    private Resource<CompanyLatestEntry> asCompanyLatestEntryResource(CompanyLatestEntry companyLatestEntry) {
        Map<String, Map<String, Link>> links = new HashMap<>();
        Map<String, Link> refs = new HashMap<>();
        if (companyLatestEntry.publicId() != null) {
            refs.put("badge", Link.to(
                vacoProperties.baseUrl(),
                RequestMethod.GET,
                ignored -> fromMethodCall(on(BadgeController.class).entryBadge(companyLatestEntry.publicId(), null))));
        }
        links.put("refs", refs);
        return new Resource<>(companyLatestEntry, null, links);
    }

    private <T> Resource<T> asEntryStateResource(T data, String publicId) {
        Map<String, Map<String, Link>> links = Map.of(
            "refs",
            Map.of(
                "self",
                Link.to(
                    vacoProperties.baseUrl(),
                    RequestMethod.GET,
                    ignored -> fromMethodCall(on(UiController.class).fetchEntryState(publicId))),
                "badge",
                Link.to(
                    vacoProperties.baseUrl(),
                    RequestMethod.GET,
                    ignored -> fromMethodCall(on(BadgeController.class).entryBadge(publicId, null))))
        );
        return new Resource<>(data, null, links);
    }

    private Resource<Entry> asQueueHandlerResource(Entry entry) {
        Map<String, Map<String, Link>> links = new HashMap<>();
        links.put("refs", Map.of("self", Link.to(
            vacoProperties.baseUrl(),
            RequestMethod.GET,
            ignored -> fromMethodCall(on(QueueController.class).fetchEntry(entry.publicId())))));

        if (entry.packages() != null) {
            ConcurrentMap<String, Map<String, Link>> packageLinks = new ConcurrentHashMap<>();
            entry.packages().forEach(p -> {
                String taskName = p.task().name();
                packageLinks.computeIfAbsent(taskName, t -> new HashMap<>())
                    .put(p.name(),
                        Link.to(
                            vacoProperties.baseUrl(),
                            RequestMethod.GET,
                            ignored -> fromMethodCall(on(PackagesController.class).fetchPackage(entry.publicId(), taskName, p.name(), null))));
            });

            links.putAll(packageLinks);
        }

        return new Resource<>(entry, null, links);
    }

    @GetMapping(path="/entry-statistics")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Statistics>>> getEntryStatistics() {
        return ResponseEntity.ok(new Resource<>(statisticsService.fetchAllEntryStatistics(), null, null));
    }

    @GetMapping(path="/task-statistics")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public ResponseEntity<Resource<List<Statistics>>> getTaskStatistics() {
        return ResponseEntity.ok(new Resource<>(statisticsService.fetchAllTaskStatistics(), null, null));
    }

    @GetMapping(path ="/refresh-materialized-view")
    @JsonView(DataVisibility.AdminRestricted.class)
    @PreAuthorize("hasAnyAuthority('vaco.admin', 'vaco.company_admin')")
    public String refreshMaterializedView() {
        statisticsService.refreshMaterializedView();
        logger.info("Materialized views refreshed");
        return "Materialized view refreshed successfully!";
    }

}
