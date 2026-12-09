package fi.digitraffic.tis.vaco.entries;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import fi.digitraffic.tis.Constants;
import fi.digitraffic.tis.SpringBootIntegrationTestBase;
import fi.digitraffic.tis.utilities.Streams;
import fi.digitraffic.tis.vaco.TestObjects;
import fi.digitraffic.tis.vaco.company.service.CompanyHierarchyService;
import fi.digitraffic.tis.vaco.db.mapper.RecordMapper;
import fi.digitraffic.tis.vaco.db.model.CompanyRecord;
import fi.digitraffic.tis.vaco.db.model.EntryRecord;
import fi.digitraffic.tis.vaco.db.model.RulesetRecord;
import fi.digitraffic.tis.vaco.db.repositories.CompanyRepository;
import fi.digitraffic.tis.vaco.db.repositories.EntryRepository;
import fi.digitraffic.tis.vaco.db.repositories.RulesetRepository;
import fi.digitraffic.tis.vaco.entries.model.Status;
import fi.digitraffic.tis.vaco.process.TaskService;
import fi.digitraffic.tis.vaco.process.model.ImmutableTask;
import fi.digitraffic.tis.vaco.process.model.Task;
import fi.digitraffic.tis.vaco.queuehandler.model.ConversionInput;
import fi.digitraffic.tis.vaco.queuehandler.model.Entry;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableConversionInput;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableEntry;
import fi.digitraffic.tis.vaco.queuehandler.model.ImmutableValidationInput;
import fi.digitraffic.tis.vaco.queuehandler.model.ValidationInput;
import fi.digitraffic.tis.vaco.rules.internal.DownloadRule;
import fi.digitraffic.tis.vaco.ruleset.RulesetAccessService;
import fi.digitraffic.tis.vaco.ruleset.model.Category;
import fi.digitraffic.tis.vaco.ruleset.model.ImmutableRuleset;
import fi.digitraffic.tis.vaco.ruleset.model.Ruleset;
import fi.digitraffic.tis.vaco.ruleset.model.RulesetType;
import fi.digitraffic.tis.vaco.ruleset.model.TransitDataFormat;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Optional;

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertAll;

class EntryServiceIntegrationTests extends SpringBootIntegrationTestBase {

    @Autowired
    private EntryService entryService;

    @Autowired
    private EntryRepository entryRepository;

    @Autowired
    private RecordMapper recordMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RulesetRepository rulesetRepository;

    @Autowired
    private RulesetAccessService rulesetAccessService;

    @Autowired
    private TaskService taskService;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private CompanyHierarchyService companyHierarchyService;

    private ImmutableEntry entry;
    private JsonNode metadata;
    private ImmutableValidationInput validation;
    private ImmutableConversionInput conversion;

    @BeforeEach
    void setUp() throws JacksonException {
        entry = TestObjects.anEntry().build();
        metadata = objectMapper.readTree("{\"metadata\":true}");
        validation = ImmutableValidationInput.of("ananas");
        conversion = ImmutableConversionInput.of("bananas");
    }

    @Test
    void createsCompleteEntries() {

        Entry result = entryService.create(entry.withEtag("etag")
                .withMetadata(metadata)
                .withConversions(conversion)
                .withValidations(validation))
            .get();

        assertAll(
            () -> assertThat(result.format(), equalTo("gtfs")),
            () -> assertThat(result.etag(), equalTo("etag")),
            () -> assertThat(result.metadata(), equalTo(metadata)),
            () -> assertThat(result.url(), equalTo("https://example.fi")),
            () -> assertThat(result.businessId(), equalTo(Constants.FINTRAFFIC_BUSINESS_ID)),
            () -> assertThat(Streams.collect(result.validations(), ValidationInput::name), equalTo(List.of(validation.name()))),
            () -> assertThat(Streams.collect(result.conversions(), ConversionInput::name), equalTo(List.of(conversion.name())))
        );
    }

    @Test
    void completeWithFinalStatusStoresStatusAndCompletionTimeTogether() {
        EntryRecord entryRecord = entryRepository.create(entry, Optional.empty(), Optional.empty()).orElseThrow();
        Entry created = recordMapper.toEntryBuilder(entryRecord, Optional.empty(), Optional.empty()).build();
        entryService.markStarted(created);
        Entry started = entryService.findEntry(created.publicId()).orElseThrow();
        assertThat(started.status(), equalTo(Status.PROCESSING));
        assertThat(started.completed(), nullValue());

        entryService.completeWithFinalStatus(created);

        Entry result = entryService.findEntry(created.publicId()).orElseThrow();
        assertAll(
            () -> assertThat(result.completed(), notNullValue()),
            () -> assertThat(result.updated().isAfter(started.updated()), equalTo(true)),
            // an entry without tasks resolves as cancelled
            () -> assertThat(result.status(), equalTo(Status.CANCELLED))
        );
    }

    @Test
    void entryWithoutValidationsAndConversionsGetsNoTasks() {
        Entry result = entryService.create(entry).get();

        assertThat(
            Streams.map(taskService.findTasks(result), this::withoutGeneratedValues).toList(),
            equalTo(List.of()));
    }

    @Test
    void entryWithConversionsGetsGeneratedValidationAndConversionTasks() {
        // matching Ruleset must exist for the task to be generated
        Optional<CompanyRecord> company = companyRepository.findByBusinessId(Constants.FINTRAFFIC_BUSINESS_ID);
        assertThat(company.isPresent(), equalTo(true));
        Ruleset ruleset = ImmutableRuleset.of(
                conversion.name(),
                "This test data is bananas!",
                Category.GENERIC,
                RulesetType.CONVERSION_SYNTAX,
                TransitDataFormat.forField(entry.format()))
            .withBeforeDependencies(DownloadRule.PREPARE_DOWNLOAD_TASK);
        RulesetRecord bananasRule = rulesetRepository.createRuleset(company.get(), ruleset);

        // TODO: should be PersistentEntry for better assertions
        Entry result = entryService.create(entry.withConversions(conversion)).get();

        assertThat(
            Streams.map(taskService.findTasks(result), this::withoutGeneratedValues).toList(),
            equalTo(List.of(
                ImmutableTask.of(DownloadRule.PREPARE_DOWNLOAD_TASK, 100),
                ImmutableTask.of("bananas", 200)
            )));
    }

    /**
     * A company can get tasks generated for a ruleset it has been granted access to, even though it wasn't
     * the company that created it and has no partnership hierarchy path to it.
     */
    @Test
    void entryGetsTasksForRulesetGrantedByAnotherCompany() {
        CompanyRecord granteeCompany = companyRepository.create(TestObjects.aCompany().build()).get();
        try {
            Optional<CompanyRecord> fintraffic = companyRepository.findByBusinessId(Constants.FINTRAFFIC_BUSINESS_ID);
            String grantedRuleName = "mango";
            Ruleset ruleset = ImmutableRuleset.of(
                    grantedRuleName,
                    "Ruleset created by one company, granted to another",
                    Category.SPECIFIC,
                    RulesetType.CONVERSION_SYNTAX,
                    TransitDataFormat.forField(entry.format()))
                .withBeforeDependencies(DownloadRule.PREPARE_DOWNLOAD_TASK);
            // created by Fintraffic (auto-granted access to the ruleset); granteeCompany has no partnership
            // with Fintraffic and initially no grant either
            RulesetRecord rule = rulesetRepository.createRuleset(fintraffic.get(), ruleset);
            try {
                boolean granted = rulesetAccessService.grantAccess(granteeCompany.businessId(), rule.identifyingName());
                assertThat(granted, equalTo(true));

                Entry result = entryService.create(entry.withBusinessId(granteeCompany.businessId()).withConversions(ImmutableConversionInput.of(grantedRuleName))).get();

                assertThat(
                    Streams.map(taskService.findTasks(result), this::withoutGeneratedValues).toList(),
                    equalTo(List.of(
                        ImmutableTask.of(DownloadRule.PREPARE_DOWNLOAD_TASK, 100),
                        ImmutableTask.of(grantedRuleName, 200)
                    )));
            } finally {
                rulesetRepository.deleteRuleset(rule);
            }
        } finally {
            companyRepository.deleteByBusinessId(granteeCompany.businessId());
        }
    }

    @NotNull
    private ImmutableTask withoutGeneratedValues(Task p) {
        return ImmutableTask.copyOf(p).withId(null).withPublicId(null).withCreated(null);
    }
}
