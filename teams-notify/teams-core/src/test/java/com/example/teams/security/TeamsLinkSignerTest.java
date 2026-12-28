package com.example.teams.security;

import com.example.teams.TeamsNotifier;
import com.example.teams.cards.AdaptiveCardSpec;
import com.example.teams.cards.AdaptiveCardSpec.BannerStyle;
import com.example.teams.cards.AdaptiveCardSpec.Fact;
import com.example.teams.cards.AdaptiveCardSpec.TextColor;
import com.example.teams.cards.TeamsFormatFactory.ReceiptCardSpec;
import com.example.teams.cards.TeamsFormatFactory.ReceiptItem;
import com.example.teams.config.TeamsSettings;
import com.example.teams.domain.TeamsFormat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TeamsLinkSignerTest {

    private TeamsLinkSigner signer;
    private final Instant fixedNow = Instant.parse("2026-11-19T09:00:00Z");

    @BeforeEach
    void setUp() {
        TeamsSettings settings = TeamsSettings.builder()
                .baseUrl("https://ops.example.com")
                .entryPathTemplate("/admin/items/{id}")
                .linkSecret("unit-test-hmac-secret-2026")
                .linkTtlMinutes(30)
                .build();
        signer = new TeamsLinkSigner(settings, Clock.fixed(fixedNow, ZoneOffset.UTC));
    }

    @Test
    void rejectsTooShortSecretAtBuildTime() {
        assertThatThrownBy(() -> TeamsSettings.builder().linkSecret("short-key").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 16 bytes");
    }

    @Test
    void validSignedUrlWithCustomPathTemplatePassesVerification() {
        String url = signer.createSignedEntryUrl("ITEM-20261119-001", "ALERT_CREATED", "view");
        assertThat(url).startsWith("https://ops.example.com/admin/items/ITEM-20261119-001?");

        Map<String, String> params = parseQueryParams(url);
        LinkVerificationResult result = signer.verifyQueryMap("ITEM-20261119-001", params);

        assertThat(result.status()).isEqualTo(LinkVerificationStatus.VERIFIED_TEAMS);
        assertThat(result.isVerified()).isTrue();
    }

    @Test
    void signCustomUrlAppendsParamsWithExistingQueryString() {
        String signed = signer.signCustomUrl(
                "https://portal.other-service.io/approvals/detail?tenant=kr",
                "REQ-9910",
                "RECEIPT_CARD",
                "approve"
        );
        assertThat(signed).contains("tenant=kr&src=msteams&cardType=RECEIPT_CARD&action=approve");

        Map<String, String> params = parseQueryParams(signed);
        LinkVerificationResult result = signer.verifyQueryMap("REQ-9910", params);
        assertThat(result.isVerified()).isTrue();
        assertThat(result.cardType()).isEqualTo("RECEIPT_CARD");
    }

    @Test
    void directAccessWithoutParamsReturnsDirectUnverified() {
        LinkVerificationResult result = signer.verify("ITEM-001", null, null, null, null, null, null);
        assertThat(result.status()).isEqualTo(LinkVerificationStatus.DIRECT_UNVERIFIED);
        assertThat(result.isVerified()).isFalse();
    }

    @Test
    void tamperedParameterFailsSignatureCheck() {
        String url = signer.createSignedEntryUrl("ITEM-001", "ALERT_CREATED", "view");
        Map<String, String> params = parseQueryParams(url);
        params.put("action", "force_approve");

        LinkVerificationResult result = signer.verifyQueryMap("ITEM-001", params);
        assertThat(result.status()).isEqualTo(LinkVerificationStatus.INVALID_SIGNATURE);
        assertThat(result.isVerified()).isFalse();
    }

    @Test
    void expiredLinkReturnsExpiredStatus() {
        long pastIat = fixedNow.getEpochSecond() - 3600;
        long pastExp = fixedNow.getEpochSecond() - 60;
        String url = signer.createSignedEntryUrl("ITEM-001", "ALERT_CREATED", "view", pastIat, pastExp);
        Map<String, String> params = parseQueryParams(url);

        LinkVerificationResult result = signer.verifyQueryMap("ITEM-001", params);
        assertThat(result.status()).isEqualTo(LinkVerificationStatus.EXPIRED);
        assertThat(result.isVerified()).isFalse();
    }

    @Test
    void domainNeutralFacadeBuildsImmutableCardsAndFormatsWithoutSpring() {
        TeamsNotifier notifier = TeamsNotifier.create(
                TeamsSettings.builder()
                        .baseUrl("https://console.my-company.com")
                        .entryPathTemplate("/deployments/{id}")
                        .linkSecret("standalone-java-secret-key-2026")
                        .build(),
                Clock.fixed(fixedNow, ZoneOffset.UTC)
        );

        AdaptiveCardSpec spec = AdaptiveCardSpec.builder()
                .eventType("DEPLOY_ALERT")
                .bannerStyle(BannerStyle.GOOD)
                .badgeLabel("DEPLOYMENT SUCCEEDED")
                .headline("v2.4.0 Production")
                .headlineColor(TextColor.GOOD)
                .subtitle("배포가 정상 완료되었습니다.")
                .addFact("서비스", "order-api")
                .addAction(notifier.cards().signedEntryButton("배포 상세 열기", "DEP-777", "DEPLOY_ALERT", "view"))
                .build();

        var dispatch = notifier.sendCard("DEP-777", spec);
        assertThat(dispatch.signedDetailUrl()).startsWith("https://console.my-company.com/deployments/DEP-777?");
        assertThatThrownBy(() -> dispatch.payload().put("tamper", "x"))
                .isInstanceOf(UnsupportedOperationException.class);

        var receipt = notifier.formats().buildReceiptCard(new ReceiptCardSpec(
                "DEP-777",
                "클라우드 리소스 명세",
                List.of(new Fact("청구 ID", "DEP-777")),
                List.of(new ReceiptItem("Compute Node", "m6i.large", "$120", "2")),
                "$24",
                "$264",
                "명세 상세 보기",
                "view"
        ));
        assertThat(receipt.format()).isEqualTo(TeamsFormat.RECEIPT_CARD);
        assertThat(notifier.verifySignedQueryMap("DEP-777", parseQueryParams(receipt.signedEntryUrl())).isVerified()).isTrue();
    }

    @Test
    void escapesCanonicalDelimitersToPreventCollisionAttack() {
        long iat = fixedNow.getEpochSecond();
        long exp = iat + 1800;

        String forgedUrl = signer.signCustomUrl("https://ops.example.com/items", "ORD-1|msteams", "ALERT", "view", iat, exp);
        Map<String, String> forgedParams = parseQueryParams(forgedUrl);

        // 구분자 주입이 포함된 원문이라도 자기 자신에 대해서는 검증 가능
        assertThat(signer.verifyQueryMap("ORD-1|msteams", forgedParams).isVerified()).isTrue();

        // 다른 필드 경계로 쪼개서 제출하면 서명 불일치로 차단되어야 함
        LinkVerificationResult collisionAttempt = signer.verify(
                "ORD-1",
                "msteams",
                "ALERT",
                "view",
                iat,
                exp,
                forgedParams.get("sig")
        );
        assertThat(collisionAttempt.status()).isEqualTo(LinkVerificationStatus.INVALID_SIGNATURE);
        assertThat(collisionAttempt.isVerified()).isFalse();

        // 파이프 포함 문자열을 이스케이프하여 경계를 분리
        assertThat(TeamsLinkSigner.escapeCanonicalField("A|B%C\r\n")).isEqualTo("A%7CB%25C%0D%0A");
    }

    @Test
    void signCustomUrlPreservesFragmentAfterQueryParams() {
        String signed = signer.signCustomUrl(
                "https://portal.other-service.io/orders/99?tab=detail#history",
                "ORD-99",
                "ORDER_ALERT",
                "view"
        );
        assertThat(signed).endsWith("#history");
        assertThat(signed).contains("?tab=detail&src=msteams&");

        Map<String, String> params = parseQueryParams(signed);
        assertThat(signer.verifyQueryMap("ORD-99", params).isVerified()).isTrue();
    }

    @Test
    void rejectsReversedTimestampsAndBlankResourceId() {
        long iat = fixedNow.getEpochSecond();
        assertThatThrownBy(() -> signer.createSignedEntryUrl("ITEM-1", "ALERT", "view", iat, iat - 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expEpochSec");
        assertThatThrownBy(() -> signer.createSignedEntryUrl("   ", "ALERT", "view"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resourceId");

        // 검증 시에도 비양수/역전 타임스탬프는 INVALID_SIGNATURE 처리
        String canonical = signer.buildCanonicalPayload("ITEM-1", TeamsLinkSigner.EXPECTED_SOURCE, "ALERT", "view", 0, 100);
        String validSigForZeroIat = signer.computeHmacBase64Url(canonical);
        LinkVerificationResult result = signer.verify(
                "ITEM-1", TeamsLinkSigner.EXPECTED_SOURCE, "ALERT", "view", 0L, 100L, validSigForZeroIat);
        assertThat(result.status()).isEqualTo(LinkVerificationStatus.INVALID_SIGNATURE);
    }

    private static Map<String, String> parseQueryParams(String rawUrl) {
        URI uri = URI.create(rawUrl);
        Map<String, String> map = new LinkedHashMap<>();
        if (uri.getRawQuery() == null) {
            return map;
        }
        for (String pair : uri.getRawQuery().split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }
}
