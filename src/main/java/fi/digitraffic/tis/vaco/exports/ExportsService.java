package fi.digitraffic.tis.vaco.exports;

import fi.digitraffic.tis.vaco.db.model.CompanyRecord;
import fi.digitraffic.tis.vaco.db.model.ImmutableCompanyRecord;
import fi.digitraffic.tis.vaco.db.repositories.CompanyRepository;
import fi.digitraffic.tis.vaco.exports.utils.NetexObjectFactory;
import fi.digitraffic.tis.vaco.fintrafficid.FintrafficIdService;
import fi.digitraffic.tis.vaco.fintrafficid.model.FintrafficIdGroup;
import jakarta.xml.bind.JAXBElement;
import org.rutebanken.netex.model.Authority;
import org.rutebanken.netex.model.ContactStructure;
import org.rutebanken.netex.model.MultilingualString;
import org.rutebanken.netex.model.Operator;
import org.rutebanken.netex.model.Organisation_VersionStructure;
import org.rutebanken.netex.model.PublicationDeliveryStructure;
import org.rutebanken.netex.model.ResourceFrame;
import org.rutebanken.netex.model.ValidBetween;
import org.rutebanken.netex.model.ValidityConditions_RelStructure;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

@Service
public class ExportsService {

    /**
     * This is hardcoded until we can figure out a better strategy for its management.
     */
    private static final String NETEX_ROOT_ID = "FSR";

    /**
     * NeTEx supports versioning all elements, but we don't have version history available so this value will be
     * hardcoded to be simply <code>"1"</code>.
     */
    private static final String ORGANISATION_VERSION = "1";

    private final CompanyRepository companyRepository;

    private final FintrafficIdService fintrafficIdService;

    private final NetexObjectFactory netexObjectFactory;

    public ExportsService(CompanyRepository companyRepository,
                          NetexObjectFactory netexObjectFactory,
                          FintrafficIdService fintrafficIdService) {
        this.companyRepository = Objects.requireNonNull(companyRepository);
        this.netexObjectFactory = Objects.requireNonNull(netexObjectFactory);
        this.fintrafficIdService = Objects.requireNonNull(fintrafficIdService);
    }

    /**
     * Organisations with contact details enriched from {@link FintrafficIdService}, includes personal data.
     * Not for public consumption, see {@link #publicNetexOrganisations()}.
     */
    public JAXBElement<PublicationDeliveryStructure> netexOrganisations() {
        return buildNetexOrganisations(this::createContactStructure);
    }

    /**
     * Same organisations and ids as {@link #netexOrganisations()}, but the website URL is the only contact detail.
     * This document is served without authentication so it must never contain personal data.
     */
    public JAXBElement<PublicationDeliveryStructure> publicNetexOrganisations() {
        return buildNetexOrganisations(ExportsService::createPublicContactStructure);
    }

    private JAXBElement<PublicationDeliveryStructure> buildNetexOrganisations(
        Function<CompanyRecord, Optional<ContactStructure>> contactStructureFactory) {
        AtomicInteger availabilityConditionCounter = new AtomicInteger(1);
        List<Organisation_VersionStructure> organisations = new ArrayList<>();
        companyRepository.listAll().forEach(companyRecord -> companyRecord.roles().forEach(role -> {
            Optional<Organisation_VersionStructure> organisation = switch (role) {
                case OPERATOR -> asOperator(availabilityConditionCounter, companyRecord, contactStructureFactory);
                case AUTHORITY -> asAuthority(availabilityConditionCounter, companyRecord, contactStructureFactory);
            };
            organisation.ifPresent(organisations::add);
        }));

        ResourceFrame compositeFrame = netexObjectFactory.createResourceFrame(
            NETEX_ROOT_ID + ":ResourceFrame:1",
            organisations);

        return netexObjectFactory.createPublicationDelivery(
            "1.08:NO-NeTEx-fares:1.0",
            NETEX_ROOT_ID,
            compositeFrame,
            LocalDateTime.now());
    }

    public JAXBElement<PublicationDeliveryStructure> netexAuthorities() {
        List<Organisation_VersionStructure> organisations = new ArrayList<>();
        companyRepository.listPublishedAuthoritiesWithCodespace().forEach(companyRecord ->
            companyRecord.codespaces().forEach(codespace -> {
                Authority authority = new Authority();
                authority
                    .withId(codespace + ":Authority:" + codespace)
                    .withVersion(ORGANISATION_VERSION)
                    .withName(multilingualString(companyRecord.name(), companyRecord.language()))
                    .withCompanyNumber(companyRecord.businessId());
                String website = companyRecord.website();
                if (website != null && !website.isBlank()) {
                    authority.withContactDetails(new ContactStructure().withUrl(website));
                }
                organisations.add(authority);
            }));

        ResourceFrame resourceFrame = netexObjectFactory.createResourceFrame(
            NETEX_ROOT_ID + ":ResourceFrame:1",
            organisations);

        return netexObjectFactory.createPublicationDelivery(
            "1.08:NO-NeTEx-fares:1.0",
            NETEX_ROOT_ID,
            resourceFrame,
            LocalDateTime.now());
    }

    public JAXBElement<PublicationDeliveryStructure> netexOperators(boolean temporaryAirlinesWithoutBusinessId) {
        List<Organisation_VersionStructure> organisations = new ArrayList<>();
        List<CompanyRecord> operatorsWithCodespace = companyRepository.listPublishedOperatorsWithCodespace();
        if (temporaryAirlinesWithoutBusinessId) {
            operatorsWithCodespace.addAll(getAirlinesWithoutBusinessId());
        }

        operatorsWithCodespace.forEach(companyRecord ->
            companyRecord.codespaces().forEach(codespace -> {
                Operator operator = new Operator();
                operator
                    .withId(codespace + ":Operator:" + codespace)
                    .withVersion(ORGANISATION_VERSION)
                    .withName(multilingualString(companyRecord.name(), companyRecord.language()))
                    .withCompanyNumber(companyRecord.businessId());
                String website = companyRecord.website();
                if (website != null && !website.isBlank()) {
                    operator.withContactDetails(new ContactStructure().withUrl(website));
                }
                organisations.add(operator);
            }));

        ResourceFrame resourceFrame = netexObjectFactory.createResourceFrame(
            NETEX_ROOT_ID + ":ResourceFrame:1",
            organisations);

        return netexObjectFactory.createPublicationDelivery(
            "1.08:NO-NeTEx-fares:1.0",
            NETEX_ROOT_ID,
            resourceFrame,
            LocalDateTime.now());
    }

    /**
     * TODO: this a temporary trick, will be removed when a shift to supporting companies without business ID happens;
     */
    private List<CompanyRecord> getAirlinesWithoutBusinessId() {
        return List.of(ImmutableCompanyRecord.builder()
            .id(900000L)
            .businessId("temp-airline-id-1")
            .name("Aegean Airlines")
            .codespaces(List.of("FA3"))
            .publish(false)
            .website("https://en.aegeanair.com/")
            .build(),
            ImmutableCompanyRecord.builder()
                .id(900001L)
                .businessId("temp-airline-id-2")
                .name("Norwegian Air International")
                .codespaces(List.of("fd8"))
                .publish(false)
                .website("www.norwegian.com")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900002L)
                .businessId("temp-airline-id-3")
                .name("FlexFlight")
                .codespaces(List.of("fw2"))
                .publish(false)
                .website("https://flexflight.dk/")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900003L)
                .businessId("temp-airline-id-4")
                .name("PopulAir (Amapola Flyg)")
                .codespaces(List.of("fhp"))
                .publish(false)
                .website("www.populair.com")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900004L)
                .businessId("temp-airline-id-5")
                .name("TUI fly Netherlands")
                .codespaces(List.of("for"))
                .publish(false)
                .website("www.tui.nl")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900005L)
                .businessId("temp-airline-id-6")
                .name("Smartwings")
                .codespaces(List.of("fqs"))
                .publish(false)
                .website("www.smartwings.com")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900006L)
                .businessId("temp-airline-id-7")
                .name("TUI fly Belgium")
                .codespaces(List.of("ftb"))
                .publish(false)
                .website("www.tuifly.be/")
                .build(),
            ImmutableCompanyRecord.builder()
                .id(900007L)
                .businessId("temp-airline-id-8")
                .name("Edelweiss Air")
                .codespaces(List.of("fwk"))
                .publish(false)
                .website("www.flyedelweiss.com")
                .build());
    }

    private <O extends Organisation_VersionStructure> O createOrganisation(
        Supplier<O> organisation,
        CompanyRecord companyRecord) {
        O org = organisation.get();
        org.withId(NETEX_ROOT_ID + ":" + org.getClass().getSimpleName() + ":" + companyRecord.businessId())
            .withVersion(ORGANISATION_VERSION)
            .withName(multilingualString(companyRecord.name(), companyRecord.language()))
            .withCompanyNumber(companyRecord.businessId());
        return org;
    }

    private Optional<Organisation_VersionStructure> asAuthority(AtomicInteger availabilityConditionCounter,
                                                                CompanyRecord companyRecord,
                                                                Function<CompanyRecord, Optional<ContactStructure>> contactStructureFactory) {
        return contactStructureFactory.apply(companyRecord)
            .map(contactStructure -> {
                Authority authority = createOrganisation(Authority::new, companyRecord);
                return authority.withValidityConditions(createValidityConditions(availabilityConditionCounter))
                    .withContactDetails(contactStructure);
            });
    }

    private Optional<Organisation_VersionStructure> asOperator(AtomicInteger availabilityConditionCounter,
                                                               CompanyRecord companyRecord,
                                                               Function<CompanyRecord, Optional<ContactStructure>> contactStructureFactory) {
        return contactStructureFactory.apply(companyRecord)
            .map(contactStructure -> {
                Operator operator = createOrganisation(Operator::new, companyRecord);
                return operator.withValidityConditions(createValidityConditions(availabilityConditionCounter))
                    .withCustomerServiceContactDetails(contactStructure);
            });
    }

    private ValidityConditions_RelStructure createValidityConditions(AtomicInteger availabilityConditionCounter) {
        return new ValidityConditions_RelStructure().withValidityConditionRefOrValidBetweenOrValidityCondition_(
            new ValidBetween()
                .withId(NETEX_ROOT_ID + ":AvailabilityCondition:" + availabilityConditionCounter.getAndIncrement())
                .withFromDate(LocalDateTime.of(2020, 1, 1, 0, 0)));
    }

    private static Optional<ContactStructure> createPublicContactStructure(CompanyRecord companyRecord) {
        if (companyRecord.website() == null || companyRecord.website().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new ContactStructure().withUrl(companyRecord.website()));
    }

    private Optional<ContactStructure> createContactStructure(CompanyRecord companyRecord) {
        return createPublicContactStructure(companyRecord).map(contactStructure -> withOrganizationData(contactStructure, companyRecord));
    }

    // Only place where personal data (FintrafficIdService contact person and phone) enters the document; never use for the public document.
    private ContactStructure withOrganizationData(ContactStructure contactStructure, CompanyRecord companyRecord) {
        Optional.ofNullable(companyRecord.adGroupId())
            .flatMap(fintrafficIdService::getGroup)
            .flatMap(FintrafficIdGroup::organizationData)
            .ifPresent(organizationData ->
                contactStructure.withPhone(organizationData.phoneNumber())
                    .withContactPerson(multilingualString(organizationData.contactName(), companyRecord.language())));
        return contactStructure;
    }

    private static MultilingualString multilingualString(String organizationData, String language) {
        return new MultilingualString()
            .withValue(organizationData)
            .withLang(language);
    }

}
