package com.example.teams.cards;

import com.example.teams.cards.AdaptiveCardSpec.BannerStyle;
import com.example.teams.cards.AdaptiveCardSpec.Fact;
import com.example.teams.cards.AdaptiveCardSpec.TextColor;
import com.example.teams.cards.TeamsCardFactory.CardBuildResult;
import com.example.teams.cards.TeamsFormatFactory.ActivityFeedSpec;
import com.example.teams.cards.TeamsFormatFactory.HeroCardSpec;
import com.example.teams.cards.TeamsFormatFactory.HtmlMessageSpec;
import com.example.teams.cards.TeamsFormatFactory.ReceiptCardSpec;
import com.example.teams.cards.TeamsFormatFactory.ReceiptItem;
import com.example.teams.cards.TeamsFormatFactory.UrgentAlertSpec;
import com.example.teams.config.TeamsSettings;
import com.example.teams.domain.TeamsFormat;
import com.example.teams.security.TeamsLinkSigner;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TeamsCardAndFormatFactoryTest {

    private final Instant fixedNow = Instant.parse("2026-11-19T09:00:00Z");

    @Test
    void settingsRejectsInvalidUriSchemesAndMasksSecretsInToString() {
        assertThatThrownBy(() -> TeamsSettings.builder().webhookUrl("ftp://hooks.example.com/card").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("http or https");
        assertThatThrownBy(() -> TeamsSettings.builder().messageWebhookUrl("not a valid uri").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("messageWebhookUrl");
        assertThatThrownBy(() -> TeamsSettings.builder().baseUrl("file:///etc/passwd").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseUrl");

        TeamsSettings settings = TeamsSettings.builder()
                .webhookUrl("https://hooks.example.com/secret/token-12345")
                .messageWebhookUrl("https://hooks.example.com/secret/msg-67890")
                .baseUrl("https://admin.example.com")
                .linkSecret("very-sensitive-hmac-secret-2026")
                .outgoingWebhookSecret("sensitive-outgoing-secret")
                .build();

        String text = settings.toString();
        assertThat(text)
                .doesNotContain("token-12345")
                .doesNotContain("msg-67890")
                .doesNotContain("very-sensitive-hmac-secret-2026")
                .doesNotContain("sensitive-outgoing-secret")
                .contains("https://hooks.example.com/...")
                .contains("[REDACTED]");
    }

    @Test
    void adaptiveCardFactoryFormatsDefaultsAndMaintainsImmutability() {
        TeamsSettings settings = TeamsSettings.builder()
                .baseUrl("https://admin.example.com")
                .linkSecret("card-test-hmac-secret-key-2026")
                .build();
        TeamsCardFactory factory = new TeamsCardFactory(new TeamsLinkSigner(settings, Clock.fixed(fixedNow, ZoneOffset.UTC)));

        AdaptiveCardSpec spec = AdaptiveCardSpec.builder()
                .eventType("DEPLOY_DONE")
                .bannerStyle(BannerStyle.GOOD)
                .badgeLabel("DEPLOY")
                .headline("v1.0.0")
                .headlineColor(TextColor.GOOD)
                .addFact("EmptyKey", "   ")
                .addAction(factory.signedEntryButton("Open", "DEP-1", "DEPLOY_DONE", "view"))
                .build();

        assertThat(spec.getFacts().get(0).value()).isEqualTo("-");
        CardBuildResult result = factory.buildCard(spec);
        assertThat(result.signedDetailUrl()).isNotBlank();
        assertThat(result.signedActionUrl()).isEqualTo(result.signedDetailUrl());
        assertThat(TeamsCardFactory.formatCurrencyKrw(128000)).isEqualTo("₩128,000");
        assertThat(factory.formatTimestamp(fixedNow)).contains("2026-11-19");
        assertThatThrownBy(() -> result.teamsEnvelope().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void formatFactoryBuildsAllSixFormatsAndEscapesHtmlAndHrefAttributes() {
        TeamsSettings settings = TeamsSettings.builder()
                .baseUrl("https://admin.example.com")
                .linkSecret("format-test-hmac-secret-key-2026")
                .build();
        TeamsLinkSigner signer = new TeamsLinkSigner(settings, Clock.fixed(fixedNow, ZoneOffset.UTC));
        TeamsCardFactory cardFactory = new TeamsCardFactory(signer);
        TeamsFormatFactory formatFactory = new TeamsFormatFactory(signer, null, Clock.fixed(fixedNow, ZoneOffset.UTC));

        FormatMessage html = formatFactory.buildHtmlMessage(new HtmlMessageSpec(
                "RES-1",
                "Subject",
                "<script>alert('x')</script>",
                "Kim",
                "uid-1",
                "kim@example.com",
                "a & b \"c\" 'd'",
                List.of(new Fact("Key<1>", "Val'2'")),
                "Open",
                "view"
        ));
        String htmlContent = ((Map<?, ?>) html.primaryPayload().get("body")).get("content").toString();
        assertThat(html.format()).isEqualTo(TeamsFormat.HTML_MESSAGE);
        assertThat(htmlContent)
                .doesNotContain("<script>")
                .contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")
                .contains("a &amp; b &quot;c&quot; &#39;d&#39;")
                .contains("Val&#39;2&#39;")
                .contains("&amp;cardType=HTML_MESSAGE");
        assertThat(html.signedEntryUrl()).contains("&cardType=HTML_MESSAGE");

        FormatMessage feed = formatFactory.buildActivityFeed(new ActivityFeedSpec(
                "RES-1", "Topic", "type", "a@example.com", "Preview", Map.of("k", "v"), "view"));
        assertThat(feed.format()).isEqualTo(TeamsFormat.ACTIVITY_FEED);

        FormatMessage urgent = formatFactory.buildUrgentAlert(new UrgentAlertSpec(
                "RES-1", "Oncall", "tag-1", "Alert 'now'", List.of(new Fact("Reason", "<b>bad</b>")), "Go", "view"));
        String urgentHtml = ((Map<?, ?>) urgent.primaryPayload().get("body")).get("content").toString();
        assertThat(urgent.format()).isEqualTo(TeamsFormat.URGENT_TAG_MESSAGE);
        assertThat(urgentHtml).contains("Alert &#39;now&#39;").contains("&lt;b&gt;bad&lt;/b&gt;").contains("&amp;cardType=URGENT_TAG_MESSAGE");

        FormatMessage receipt = formatFactory.buildReceiptCard(new ReceiptCardSpec(
                "RES-1", "Receipt", List.of(new Fact("ID", "RES-1")),
                List.of(new ReceiptItem("Plan", "Monthly", "₩10,000", "1")),
                "₩1,000", "₩11,000", "View", "view"));
        assertThat(receipt.format()).isEqualTo(TeamsFormat.RECEIPT_CARD);

        FormatMessage hero = formatFactory.buildHeroCard(new HeroCardSpec(
                "RES-1", "Title", "Sub", "Text", "Btn1", "view", "Btn2", "approve"));
        assertThat(hero.format()).isEqualTo(TeamsFormat.HERO_CARD);

        FormatMessage adaptive = formatFactory.buildAdaptiveCardFormat(
                "RES-1",
                cardFactory.buildCard(AdaptiveCardSpec.builder().badgeLabel("B").headline("H").build())
        );
        assertThat(adaptive.format()).isEqualTo(TeamsFormat.ADAPTIVE_CARD);
    }
}
