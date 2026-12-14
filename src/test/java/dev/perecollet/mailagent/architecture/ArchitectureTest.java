package dev.perecollet.mailagent.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Architecture rules of design §3.1, checked against the production classes.
 *
 * <p>Rules are package-visible static fields so that a self-test can evaluate them against fixtures that
 * violate them. Only the per-context rules allow an empty {@code should}: contexts that do not exist yet
 * ({@code mail}, {@code agent}, {@code telegram}) have no classes, and their rule starts biting as soon as the first
 * class of the context is written.
 */
@AnalyzeClasses(packages = ArchitectureTest.ROOT, importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    static final String ROOT = "dev.perecollet.mailagent";

    /** Bounded contexts; {@code config} is not one of them: it is wiring and may see everything. */
    static final List<String> CONTEXTS = List.of("mail", "sync", "agent", "telegram");

    private static final String IMAP_ADAPTER = ROOT + ".sync.adapter.out.imap..";
    private static final String MAILBOX_SESSION = ROOT + ".sync.adapter.out.imap.AngusMailboxSession";
    private static final String MAIL_SERVER_READER = ROOT + ".sync.adapter.out.imap.AngusMailServerReader";

    private static final String VIEW_EMAIL = ROOT + ".mail.application.port.in.ViewEmail";
    private static final String LOCATE_ATTACHMENT = ROOT + ".mail.application.port.in.LocateAttachment";

    private static final String[] SPRING = {"org.springframework.."};
    private static final String[] JAKARTA_MAIL = {"jakarta.mail..", "org.eclipse.angus.."};
    private static final String[] JDBC = {"java.sql..", "javax.sql..", "org.springframework.jdbc.."};
    private static final String[] JPA = {"jakarta.persistence..", "org.hibernate..", "org.springframework.data.jpa.."};
    private static final String[] ANTHROPIC = {"com.anthropic.."};
    private static final String[] TELEGRAM = {"org.telegram.."};
    private static final String[] PARSERS = {"org.jsoup..", "org.apache.pdfbox.."};
    private static final String[] MICROMETER = {"io.micrometer.."};

    // --- 1. Domain -------------------------------------------------------------------------------------------

    @ArchTest
    static final ArchRule DOMAIN_IS_FRAMEWORK_FREE = noClasses()
            .that().resideInAPackage(ROOT + "..domain..")
            .should().dependOnClassesThat()
            .resideInAnyPackage(concat(SPRING, JAKARTA_MAIL, JDBC, JPA, ANTHROPIC, TELEGRAM, PARSERS, MICROMETER))
            .because("design §3.1: the domain is plain Java; HTML and PDF parsing reach it only through "
                    + "domain interfaces (HtmlTextConverter) implemented in adapters");

    // --- 2. Application --------------------------------------------------------------------------------------

    @ArchTest
    static final ArchRule APPLICATION_DOES_NOT_DEPEND_ON_ADAPTERS = noClasses()
            .that().resideInAPackage(ROOT + "..application..")
            .should().dependOnClassesThat().resideInAPackage(ROOT + "..adapter..")
            .because("design §3.1: the application layer only knows its ports; adapters implement or drive them");

    @ArchTest
    static final ArchRule APPLICATION_IS_FRAMEWORK_FREE = noClasses()
            .that().resideInAPackage(ROOT + "..application..")
            .should().dependOnClassesThat()
            .resideInAnyPackage(concat(SPRING, JAKARTA_MAIL, JDBC, JPA, ANTHROPIC, TELEGRAM, PARSERS, MICROMETER))
            .because("design §3.1: services are plain classes wired in config; technology lives in adapters");

    // --- 3. Each technology in its adapter -------------------------------------------------------------------

    @ArchTest
    static final ArchRule JAKARTA_MAIL_ONLY_IN_IMAP_ADAPTER = noClasses()
            .that().resideOutsideOfPackage(IMAP_ADAPTER)
            .should().dependOnClassesThat().resideInAnyPackage(JAKARTA_MAIL)
            .because("design §3.1: only sync.adapter.out.imap talks to mail servers");

    @ArchTest
    static final ArchRule ANTHROPIC_SDK_ONLY_IN_ANTHROPIC_ADAPTER = noClasses()
            .that().resideOutsideOfPackage(ROOT + ".agent.adapter.out.anthropic..")
            .should().dependOnClassesThat().resideInAnyPackage(ANTHROPIC)
            .because("design §3.1: only agent.adapter.out.anthropic knows the Anthropic SDK");

    @ArchTest
    static final ArchRule TELEGRAM_ONLY_IN_TELEGRAM_ADAPTER = noClasses()
            .that().resideOutsideOfPackage(ROOT + ".telegram.adapter..")
            .should().dependOnClassesThat().resideInAnyPackage(TELEGRAM)
            .because("design §3.1: only telegram.adapter knows TelegramBots");

    @ArchTest
    static final ArchRule JPA_ONLY_IN_AGENT_PERSISTENCE = noClasses()
            .that().resideOutsideOfPackage(ROOT + ".agent.adapter.out.persistence..")
            .should().dependOnClassesThat().resideInAnyPackage(JPA)
            .because("design §3.1: JPA (Jakarta Persistence, Hibernate, Spring Data JPA) is only used for agent "
                    + "data, in agent.adapter.out.persistence; the email index uses JdbcClient");

    @ArchTest
    static final ArchRule JDBC_ONLY_IN_PERSISTENCE_ADAPTERS = noClasses()
            .that().resideOutsideOfPackage(ROOT + "..adapter.out.persistence..")
            // exact name: only MailConfig, which hands the JdbcClient bean to JdbcEmailQueryRepository
            .and().doNotHaveFullyQualifiedName(ROOT + ".config.MailConfig")
            .should().dependOnClassesThat().resideInAnyPackage(JDBC)
            .because("design §3.1: SQL lives in the persistence adapters behind out ports; config only passes "
                    + "the JdbcClient bean to the adapters it builds");

    @ArchTest
    static final ArchRule MICROMETER_ONLY_IN_METRICS_ADAPTERS = noClasses()
            .that().resideOutsideOfPackages(ROOT + "..adapter.out.metrics..", ROOT + ".config..")
            .should().dependOnClassesThat().resideInAnyPackage(MICROMETER)
            .because("design §14: metrics are an out port; only adapter.out.metrics implements it on Micrometer, "
                    + "and config only hands it the MeterRegistry");

    // --- 4. Contexts talk through inbound ports --------------------------------------------------------------

    @ArchTest
    static final ArchRule CONTEXTS_TALK_THROUGH_INBOUND_PORTS = contextsTalkThroughInboundPorts();

    @ArchTest
    static final ArchRule OWNER_ONLY_PORTS_NEVER_REACH_THE_AGENT = noClasses()
            .that().resideInAPackage(ROOT + ".agent..")
            .should().dependOnClassesThat().haveFullyQualifiedName(VIEW_EMAIL)
            .orShould().dependOnClassesThat().haveFullyQualifiedName(LOCATE_ATTACHMENT)
            .orShould().dependOnClassesThat().resideInAPackage(ROOT + ".telegram.application.port.out..")
            .because("design §9 and D6: ViewEmail and LocateAttachment are not redacted and attachments are "
                    + "downloaded by the bot; they serve the Telegram buttons only and must never feed the model");

    // --- 5. Read-only on mail servers ------------------------------------------------------------------------

    @ArchTest
    static final ArchRule NO_SENDING_MAIL = noClasses()
            .should().dependOnClassesThat().haveFullyQualifiedName("jakarta.mail.Transport")
            .orShould().callMethodWhere(callTo("jakarta.mail.Session", "getTransport"))
            .because("design §3.1 and §10: the application never sends mail");

    @ArchTest
    static final ArchRule NO_SERVER_CHANGING_MAIL_CALLS = noClasses()
            .should().callMethodWhere(callTo("jakarta.mail.Message", "setFlag", "setFlags"))
            .orShould().callMethodWhere(callTo("jakarta.mail.Folder",
                    "setFlags", "copyMessages", "moveMessages", "appendMessages", "expunge",
                    "delete", "renameTo", "create", "setSubscribed"))
            .orShould().callMethodWhere(callTo("org.eclipse.angus.mail.imap.IMAPFolder",
                    "copyUIDMessages", "moveUIDMessages", "addMessages", "appendUIDMessages",
                    "setQuota", "addACL", "removeACL", "addRights", "removeRights"))
            .because("design §3.1 and §10: mail servers are read-only; nothing flags, copies, moves, appends, "
                    + "expunges, creates, renames or deletes");

    // --- 6. What cannot be checked statically is confined to one class ---------------------------------------

    @ArchTest
    static final ArchRule ONLY_THE_MAILBOX_SESSION_OPENS_AND_CLOSES_FOLDERS = noClasses()
            // exact name: nested and anonymous classes of AngusMailboxSession are not exempt
            .that().doNotHaveFullyQualifiedName(MAILBOX_SESSION)
            .should().callMethodWhere(callTo("jakarta.mail.Folder", "open", "close"))
            .because("design §3.1: Folder.READ_WRITE is an inlined int constant and close(true) a boolean "
                    + "argument, so ArchUnit cannot see them; folders are opened and closed only in "
                    + "AngusMailboxSession, whose unit tests pin open(READ_ONLY) and close(false)");

    @ArchTest
    static final ArchRule MAIL_DEBUG_CANNOT_BE_ENABLED = noClasses()
            .that().resideInAPackage(IMAP_ADAPTER)
            // exact name: nested and anonymous classes of AngusMailServerReader are not exempt
            .and().doNotHaveFullyQualifiedName(MAIL_SERVER_READER)
            .should().callMethodWhere(callTo(Properties.class.getName(),
                    "setProperty", "put", "putAll", "putIfAbsent", "merge", "compute", "computeIfAbsent",
                    "computeIfPresent", "replace", "replaceAll", "load", "loadFromXML"))
            .orShould().callMethodWhere(callTo("jakarta.mail.Session", "setDebug", "setDebugOut"))
            .orShould().callMethodWhere(callTo(System.class.getName(), "setProperty", "setProperties"))
            .because("design §3.1 and §10: mail.debug prints the IMAP dialogue, credentials included; session "
                    + "properties are built only in AngusMailServerReader, whose unit tests pin that mail.debug "
                    + "is never set");

    // --- helpers ---------------------------------------------------------------------------------------------

    /** One rule per context: it may use other contexts only through their inbound ports and domain types. */
    private static ArchRule contextsTalkThroughInboundPorts() {
        CompositeArchRule rule = null;
        for (String context : CONTEXTS) {
            ArchRule contextRule = noClasses()
                    .that().resideInAPackage(ROOT + "." + context + "..")
                    .should().dependOnClassesThat(internalsOfOtherContexts(context))
                    .because("design §3.1: contexts talk to each other only through application.port.in "
                            + "(and the domain types those ports expose); telegram also exposes its out port, "
                            + "implemented by other contexts' adapters; config is wiring and is exempt")
                    .allowEmptyShould(true);
            rule = rule == null ? CompositeArchRule.of(contextRule) : rule.and(contextRule);
        }
        return rule;
    }

    private static DescribedPredicate<JavaClass> internalsOfOtherContexts(String context) {
        List<String> others = CONTEXTS.stream().filter(other -> !other.equals(context)).toList();
        String[] otherContexts = others.stream().map(other -> ROOT + "." + other + "..").toArray(String[]::new);
        String[] allowed = others.stream()
                .flatMap(other -> Stream.of(
                        ROOT + "." + other + ".application.port.in..",
                        ROOT + "." + other + ".domain..",
                        // telegram's out ports (AttachmentDownloader) are implemented by other contexts' adapters
                        other.equals("telegram") ? ROOT + ".telegram.application.port.out.." : null))
                .filter(Objects::nonNull)
                .toArray(String[]::new);
        return resideInAnyPackage(otherContexts)
                .and(not(resideInAnyPackage(allowed)))
                .as("are internals of another context");
    }

    /** A call to one of the named methods on {@code owner} or any of its subtypes. */
    private static DescribedPredicate<JavaCall<?>> callTo(String owner, String... methodNames) {
        Set<String> names = Set.of(methodNames);
        return DescribedPredicate.describe(
                owner + "." + String.join("/", methodNames),
                call -> names.contains(call.getName()) && call.getTargetOwner().isAssignableTo(owner));
    }

    private static String[] concat(String[]... groups) {
        return Arrays.stream(groups).flatMap(Arrays::stream).toArray(String[]::new);
    }
}
