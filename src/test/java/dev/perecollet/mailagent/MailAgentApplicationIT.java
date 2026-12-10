package dev.perecollet.mailagent;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotRunner;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
		"mailagent.accounts[0].id=test",
		"mailagent.accounts[0].host=imap.example.invalid",
		"mailagent.accounts[0].username=user@example.invalid",
		"mailagent.accounts[0].password=not-a-secret",
		"mailagent.accounts[0].addresses=user@example.invalid",
		"mailagent.sync.enabled=false"
})
class MailAgentApplicationIT {

	@Autowired
	private ApplicationContext context;

	@Test
	void contextLoads() {
	}

	/** The agent is wired for the bot, and the bot itself never starts in tests (no Telegram calls). */
	@Test
	void wiresTheAgentButNotTheBot() {
		assertThat(context.getBeansOfType(AskAgent.class)).hasSize(1);
		assertThat(context.getBeansOfType(TelegramBotRunner.class)).isEmpty();
	}

}
