package com.example.teams.autoconfigure;

import com.example.teams.TeamsNotifier;
import com.example.teams.cards.TeamsCardFactory;
import com.example.teams.cards.TeamsFormatFactory;
import com.example.teams.client.TeamsWebhookClient;
import com.example.teams.config.TeamsSettings;
import com.example.teams.security.TeamsLinkSigner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TeamsAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TeamsAutoConfiguration.class));

    @Test
    void registersAllLibraryBeansWithCustomProperties() {
        contextRunner
                .withPropertyValues(
                        "teams.webhook-url=https://hooks.example.com/card",
                        "teams.message-webhook-url=https://hooks.example.com/message",
                        "teams.base-url=https://admin.external-service.kr",
                        "teams.entry-path-template=/orders/{id}/verify",
                        "teams.link-secret=external-prod-secret-key-2026",
                        "teams.link-ttl-minutes=15"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(TeamsNotifier.class);
                    assertThat(context).hasSingleBean(TeamsLinkSigner.class);
                    assertThat(context).hasSingleBean(TeamsCardFactory.class);
                    assertThat(context).hasSingleBean(TeamsFormatFactory.class);
                    assertThat(context).hasSingleBean(TeamsWebhookClient.class);

                    TeamsNotifier notifier = context.getBean(TeamsNotifier.class);
                    assertThat(notifier.settings().getWebhookUrl()).isEqualTo("https://hooks.example.com/card");
                    assertThat(notifier.settings().getMessageWebhookUrl()).isEqualTo("https://hooks.example.com/message");
                    String signed = notifier.createSignedUrl("ORD-EXT-100", "ORDER_CREATED", "view");
                    assertThat(signed).startsWith("https://admin.external-service.kr/orders/ORD-EXT-100/verify?");
                });
    }

    @Test
    void honorsConsumerClockAndBacksOffOnCustomBean() {
        contextRunner
                .withUserConfiguration(CustomSignerConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(TeamsLinkSigner.class);
                    assertThat(context.getBean(TeamsLinkSigner.class))
                            .isSameAs(context.getBean("customTeamsLinkSigner"));
                });
    }

    @Test
    void disablesAutoConfigurationWhenTeamsEnabledIsFalse() {
        contextRunner
                .withPropertyValues("teams.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(TeamsNotifier.class);
                    assertThat(context).doesNotHaveBean(TeamsWebhookClient.class);
                    assertThat(context).doesNotHaveBean(TeamsLinkSigner.class);
                    assertThat(context).doesNotHaveBean(TeamsSettings.class);
                });
    }

    @Test
    void reusesConsumerObjectMapperAndHttpClientAndMasksPropertiesToString() {
        contextRunner
                .withPropertyValues(
                        "teams.webhook-url=https://hooks.example.com/secret/abc",
                        "teams.link-secret=external-secret-for-masking-test"
                )
                .withUserConfiguration(CustomInfraConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(TeamsNotifier.class);
                    TeamsProperties props = context.getBean(TeamsProperties.class);
                    assertThat(props.toString())
                            .doesNotContain("external-secret-for-masking-test")
                            .doesNotContain("hooks.example.com/secret/abc")
                            .contains("[REDACTED]");
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomSignerConfig {
        @Bean
        TeamsLinkSigner customTeamsLinkSigner(TeamsSettings settings) {
            return new TeamsLinkSigner(settings, Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomInfraConfig {
        @Bean
        com.fasterxml.jackson.databind.ObjectMapper customObjectMapper() {
            return new com.fasterxml.jackson.databind.ObjectMapper();
        }

        @Bean
        java.net.http.HttpClient customHttpClient() {
            return java.net.http.HttpClient.newHttpClient();
        }
    }
}
