package com.example.teams.client;

import com.example.teams.cards.AdaptiveCardSpec;
import com.example.teams.cards.TeamsCardFactory;
import com.example.teams.client.TeamsWebhookClient.TeamsDispatchRecord;
import com.example.teams.config.TeamsSettings;
import com.example.teams.security.TeamsLinkSigner;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TeamsWebhookClientTest {

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastCardAuthHeader = new AtomicReference<>();
    private final AtomicReference<String> lastCardBody = new AtomicReference<>();
    private final AtomicReference<String> lastMessageBody = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/card", exchange -> {
            lastCardAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastCardBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        server.createContext("/message", exchange -> {
            lastMessageBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/rate-limit", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Retry-After", "5");
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        server.createContext("/error", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsCardAndMessageToDualWebhooksWithoutAuthorizationHeader() {
        TeamsSettings settings = TeamsSettings.builder()
                .webhookUrl(baseUrl + "/card")
                .messageWebhookUrl(baseUrl + "/message")
                .baseUrl("https://admin.example.com")
                .linkSecret("http-test-hmac-secret-key-2026")
                .build();
        TeamsWebhookClient client = new TeamsWebhookClient(settings);
        TeamsCardFactory cardFactory = new TeamsCardFactory(new TeamsLinkSigner(settings));

        AdaptiveCardSpec spec = AdaptiveCardSpec.builder()
                .eventType("ITEM_CREATED")
                .badgeLabel("NEW ITEM")
                .headline("OK")
                .build();
        TeamsDispatchRecord cardRes = client.sendCard("ITEM-1", cardFactory.buildCard(spec));
        assertThat(cardRes.liveDelivered()).isTrue();
        assertThat(cardRes.isDryRun()).isFalse();
        assertThat(cardRes.isSuccess()).isTrue();
        assertThat(cardRes.isError()).isFalse();
        assertThat(cardRes.httpStatus()).isEqualTo(202);
        assertThat(lastCardAuthHeader.get()).isNull();
        assertThat(lastCardBody.get()).contains("\"AdaptiveCard\"");

        TeamsDispatchRecord msgRes = client.sendMessage("ITEM-1", "HTML test", "<b>Hello</b>");
        assertThat(msgRes.liveDelivered()).isTrue();
        assertThat(msgRes.isSuccess()).isTrue();
        assertThat(msgRes.httpStatus()).isEqualTo(200);
        assertThat(lastMessageBody.get()).contains("\"message\":\"<b>Hello</b>\"");
    }

    @Test
    void handlesRateLimitAndServerErrorsWithoutThrowing() {
        TeamsSettings settings = TeamsSettings.builder()
                .webhookUrl(baseUrl + "/rate-limit")
                .baseUrl("https://admin.example.com")
                .linkSecret("http-test-hmac-secret-key-2026")
                .build();
        TeamsWebhookClient client = new TeamsWebhookClient(settings);
        TeamsCardFactory cardFactory = new TeamsCardFactory(new TeamsLinkSigner(settings));
        var card = cardFactory.buildCard(AdaptiveCardSpec.builder()
                .eventType("RATE_LIMIT_TEST")
                .badgeLabel("TEST")
                .headline("429")
                .build());

        TeamsDispatchRecord limited = client.sendCard("ITEM-429", card);
        assertThat(limited.liveDelivered()).isFalse();
        assertThat(limited.isDryRun()).isFalse();
        assertThat(limited.isSuccess()).isFalse();
        assertThat(limited.isError()).isTrue();
        assertThat(limited.httpStatus()).isEqualTo(429);
        assertThat(limited.deliveryNote()).contains("HTTP 429").contains("Retry-After: 5s");

        TeamsDispatchRecord serverErr = client.sendCardToWebhook(baseUrl + "/error", "ITEM-500", card);
        assertThat(serverErr.isError()).isTrue();
        assertThat(serverErr.httpStatus()).isEqualTo(500);
        assertThat(serverErr.deliveryNote()).contains("HTTP 500");
    }

    @Test
    void sanitizesUrlsInErrorMessages() {
        RuntimeException ex = new RuntimeException("Failed POST https://secret.example.com/webhooks/abc?sig=topsecret timeout");
        String sanitized = TeamsWebhookClient.sanitizeErrorMessage(ex);
        assertThat(sanitized).doesNotContain("topsecret").contains("[REDACTED_URL]");
    }

    @Test
    void dryRunAndDisabledOutboxBehaveDeterministically() {
        TeamsSettings settings = TeamsSettings.builder()
                .baseUrl("https://admin.example.com")
                .linkSecret("http-test-hmac-secret-key-2026")
                .maxOutboxSize(0)
                .build();
        TeamsWebhookClient client = new TeamsWebhookClient(settings);

        TeamsDispatchRecord msgDryRun = client.sendMessage("ITEM-1", "summary", "body");
        assertThat(msgDryRun.isDryRun()).isTrue();
        assertThat(msgDryRun.isSuccess()).isTrue();
        assertThat(msgDryRun.isError()).isFalse();
        assertThat(msgDryRun.deliveryNote()).contains("messageWebhookUrl");
        assertThat(client.getOutbox()).isEmpty();
    }

    @Test
    void outboxRemainsBoundedAndThreadSafeUnderConcurrentDispatches() throws Exception {
        int maxOutbox = 10;
        TeamsSettings settings = TeamsSettings.builder()
                .baseUrl("https://admin.example.com")
                .linkSecret("http-test-hmac-secret-key-2026")
                .maxOutboxSize(maxOutbox)
                .build();
        TeamsWebhookClient client = new TeamsWebhookClient(settings);

        int threads = 32;
        int perThread = 20;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int t = 0; t < threads; t++) {
                final int worker = t;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        client.sendMessage("RES-" + worker + "-" + i, "s", "m");
                        assertThat(client.getOutbox().size()).isLessThanOrEqualTo(maxOutbox);
                    }
                    return null;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(client.getOutbox()).hasSize(maxOutbox);
    }
}
