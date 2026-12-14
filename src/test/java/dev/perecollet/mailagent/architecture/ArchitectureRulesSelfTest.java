package dev.perecollet.mailagent.architecture;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import dev.perecollet.mailagent.agent.selftestfixture.AgentUsingAttachmentDownloader;
import dev.perecollet.mailagent.agent.selftestfixture.AgentUsingSyncInternals;
import dev.perecollet.mailagent.agent.selftestfixture.AgentUsingSyncPort;
import dev.perecollet.mailagent.agent.selftestfixture.AgentUsingViewEmail;
import dev.perecollet.mailagent.architecture.fixtures.jpa.HibernateOutsideAgentPersistence;
import dev.perecollet.mailagent.architecture.fixtures.jpa.JpaOutsideAgentPersistence;
import dev.perecollet.mailagent.architecture.fixtures.jpa.SpringDataJpaOutsideAgentPersistence;
import dev.perecollet.mailagent.agent.adapter.out.metrics.MicrometerAgentMetrics;
import dev.perecollet.mailagent.architecture.fixtures.mailcalls.FolderExpunger;
import dev.perecollet.mailagent.architecture.fixtures.mailcalls.FolderOpener;
import dev.perecollet.mailagent.architecture.fixtures.mailcalls.MessageFlagger;
import dev.perecollet.mailagent.architecture.fixtures.mailcalls.ReadOnlyReader;
import dev.perecollet.mailagent.architecture.fixtures.mailcalls.TransportUser;
import dev.perecollet.mailagent.architecture.fixtures.metrics.MicrometerOutsideMetricsAdapter;
import dev.perecollet.mailagent.architecture.fixtures.sync.application.ApplicationUsingAdapter;
import dev.perecollet.mailagent.architecture.fixtures.telegram.TelegramOutsideAdapter;
import dev.perecollet.mailagent.sync.adapter.out.metrics.MicrometerSyncMetrics;
import dev.perecollet.mailagent.telegram.adapter.in.bot.MailAgentBot;
import dev.perecollet.mailagent.telegram.adapter.out.metrics.MicrometerTelegramMetrics;
import dev.perecollet.mailagent.telegram.selftestfixture.TelegramUsingAgentService;
import dev.perecollet.mailagent.architecture.fixtures.sync.application.PlainApplication;
import dev.perecollet.mailagent.architecture.fixtures.sync.domain.DomainUsingSpring;
import dev.perecollet.mailagent.architecture.fixtures.sync.domain.PlainDomain;
import org.junit.jupiter.api.Test;

/**
 * Proves the rules of {@link ArchitectureTest} really fail on violations (and pass on compliant code), so a rule
 * that silently matches nothing cannot go unnoticed. The fixtures are test classes, which the production check
 * excludes ({@code DoNotIncludeTests}).
 */
class ArchitectureRulesSelfTest {

    private static final ClassFileImporter IMPORTER = new ClassFileImporter();

    private static JavaClasses classes(Class<?>... types) {
        return IMPORTER.importClasses(types);
    }

    private static void assertViolated(ArchRule rule, Class<?>... fixtures) {
        assertThatThrownBy(() -> rule.check(classes(fixtures))).isInstanceOf(AssertionError.class);
    }

    private static void assertSatisfied(ArchRule rule, Class<?>... fixtures) {
        assertThatCode(() -> rule.check(classes(fixtures))).doesNotThrowAnyException();
    }

    @Test
    void domainUsingSpringIsRejected() {
        assertViolated(ArchitectureTest.DOMAIN_IS_FRAMEWORK_FREE, DomainUsingSpring.class);
    }

    @Test
    void plainDomainIsAccepted() {
        assertSatisfied(ArchitectureTest.DOMAIN_IS_FRAMEWORK_FREE, PlainDomain.class);
    }

    @Test
    void applicationDependingOnAdapterIsRejected() {
        assertViolated(ArchitectureTest.APPLICATION_DOES_NOT_DEPEND_ON_ADAPTERS,
                ApplicationUsingAdapter.class, dev.perecollet.mailagent.architecture.fixtures.sync.adapter
                        .PlainAdapter.class);
    }

    @Test
    void applicationDependingOnDomainIsAccepted() {
        assertSatisfied(ArchitectureTest.APPLICATION_DOES_NOT_DEPEND_ON_ADAPTERS,
                PlainApplication.class, PlainDomain.class);
        assertSatisfied(ArchitectureTest.APPLICATION_IS_FRAMEWORK_FREE, PlainApplication.class, PlainDomain.class);
    }

    @Test
    void jakartaMailOutsideImapAdapterIsRejected() {
        assertViolated(ArchitectureTest.JAKARTA_MAIL_ONLY_IN_IMAP_ADAPTER, ReadOnlyReader.class);
        assertSatisfied(ArchitectureTest.JAKARTA_MAIL_ONLY_IN_IMAP_ADAPTER, PlainDomain.class);
    }

    @Test
    void jpaOutsideAgentPersistenceIsRejected() throws ClassNotFoundException {
        assertViolated(ArchitectureTest.JPA_ONLY_IN_AGENT_PERSISTENCE, JpaOutsideAgentPersistence.class);
        assertViolated(ArchitectureTest.JPA_ONLY_IN_AGENT_PERSISTENCE, HibernateOutsideAgentPersistence.class);
        assertViolated(ArchitectureTest.JPA_ONLY_IN_AGENT_PERSISTENCE, SpringDataJpaOutsideAgentPersistence.class);
        Class<?> allowed = Class.forName(
                "dev.perecollet.mailagent.agent.adapter.out.persistence.JpaInAgentPersistenceFixture");
        assertSatisfied(ArchitectureTest.JPA_ONLY_IN_AGENT_PERSISTENCE, allowed, PlainDomain.class);
    }

    @Test
    void telegramBotsOutsideTheTelegramAdapterIsRejected() {
        assertViolated(ArchitectureTest.TELEGRAM_ONLY_IN_TELEGRAM_ADAPTER, TelegramOutsideAdapter.class);
        assertSatisfied(ArchitectureTest.TELEGRAM_ONLY_IN_TELEGRAM_ADAPTER, MailAgentBot.class, PlainDomain.class);
    }

    @Test
    void micrometerOutsideTheMetricsAdaptersIsRejected() {
        assertViolated(ArchitectureTest.MICROMETER_ONLY_IN_METRICS_ADAPTERS, MicrometerOutsideMetricsAdapter.class);
        assertSatisfied(ArchitectureTest.MICROMETER_ONLY_IN_METRICS_ADAPTERS,
                MicrometerSyncMetrics.class, MicrometerAgentMetrics.class, MicrometerTelegramMetrics.class,
                dev.perecollet.mailagent.config.SyncConfig.class, PlainDomain.class);
    }

    @Test
    void telegramReachesTheAgentOnlyThroughAskAgent() {
        assertViolated(ArchitectureTest.CONTEXTS_TALK_THROUGH_INBOUND_PORTS, TelegramUsingAgentService.class);
        assertSatisfied(ArchitectureTest.CONTEXTS_TALK_THROUGH_INBOUND_PORTS, MailAgentBot.class);
    }

    @Test
    void ownerOnlyPortsNeverReachTheAgent() {
        assertViolated(ArchitectureTest.OWNER_ONLY_PORTS_NEVER_REACH_THE_AGENT, AgentUsingViewEmail.class);
        assertViolated(ArchitectureTest.OWNER_ONLY_PORTS_NEVER_REACH_THE_AGENT, AgentUsingAttachmentDownloader.class);
        assertSatisfied(ArchitectureTest.OWNER_ONLY_PORTS_NEVER_REACH_THE_AGENT, AgentUsingSyncPort.class);
    }

    @Test
    void sendingMailIsRejected() {
        assertViolated(ArchitectureTest.NO_SENDING_MAIL, TransportUser.class);
        assertSatisfied(ArchitectureTest.NO_SENDING_MAIL, ReadOnlyReader.class);
    }

    @Test
    void settingFlagsIsRejected() {
        assertViolated(ArchitectureTest.NO_SERVER_CHANGING_MAIL_CALLS, MessageFlagger.class);
    }

    @Test
    void expungingIsRejected() {
        assertViolated(ArchitectureTest.NO_SERVER_CHANGING_MAIL_CALLS, FolderExpunger.class);
    }

    @Test
    void readOnlyCallsAreAccepted() {
        assertSatisfied(ArchitectureTest.NO_SERVER_CHANGING_MAIL_CALLS, ReadOnlyReader.class);
    }

    @Test
    void openingFoldersOutsideTheMailboxSessionIsRejected() {
        assertViolated(ArchitectureTest.ONLY_THE_MAILBOX_SESSION_OPENS_AND_CLOSES_FOLDERS, FolderOpener.class);
        assertSatisfied(ArchitectureTest.ONLY_THE_MAILBOX_SESSION_OPENS_AND_CLOSES_FOLDERS, ReadOnlyReader.class);
    }

    @Test
    void contextReachingIntoAnotherContextsInternalsIsRejected() {
        assertViolated(ArchitectureTest.CONTEXTS_TALK_THROUGH_INBOUND_PORTS, AgentUsingSyncInternals.class,
                dev.perecollet.mailagent.sync.application.service.SyncSettings.class);
    }

    @Test
    void contextUsingAnotherContextsInboundPortIsAccepted() {
        assertSatisfied(ArchitectureTest.CONTEXTS_TALK_THROUGH_INBOUND_PORTS, AgentUsingSyncPort.class,
                dev.perecollet.mailagent.sync.application.port.in.SyncMailbox.class);
    }

    @Test
    void buildingSessionPropertiesOutsideTheReaderIsRejected() throws ClassNotFoundException {
        Class<?> fixture = Class.forName("dev.perecollet.mailagent.sync.adapter.out.imap.ImapDebugFixture");
        assertViolated(ArchitectureTest.MAIL_DEBUG_CANNOT_BE_ENABLED, fixture);
    }

    @Test
    void productionScanDoesNotPickUpFixtures() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(com.tngtech.archunit.core.importer.ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ArchitectureTest.ROOT);
        assertThatCode(() -> {
            if (production.contain(DomainUsingSpring.class) || production.contain(AgentUsingSyncInternals.class)
                    || production.contain(TelegramUsingAgentService.class)) {
                throw new IllegalStateException("fixtures leaked into the production scan");
            }
        }).doesNotThrowAnyException();
    }
}
