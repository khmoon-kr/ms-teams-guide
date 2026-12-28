package com.example.teams.security;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class OutgoingWebhookVerifierTest {

    private static final String SECRET_BASE64 = Base64.getEncoder()
            .encodeToString("outgoing-webhook-unit-test-secret".getBytes(StandardCharsets.UTF_8));

    @Test
    void verifiesValidHmacHeaderAndRejectsTamperedBodyOrWrongHeader() throws Exception {
        OutgoingWebhookVerifier verifier = new OutgoingWebhookVerifier(SECRET_BASE64);
        assertThat(verifier.isVerificationEnabled()).isTrue();

        byte[] body = "{\"type\":\"message\",\"text\":\"<at>Bot</at> ping\"}".getBytes(StandardCharsets.UTF_8);
        String header = "HMAC " + computeHmacBase64(SECRET_BASE64, body);

        assertThat(verifier.verifyAuthorizationHeader(header, body)).isTrue();
        assertThat(verifier.verifyAuthorizationHeader(header, "{\"type\":\"message\",\"text\":\"tampered\"}".getBytes(StandardCharsets.UTF_8)))
                .isFalse();
        assertThat(verifier.verifyAuthorizationHeader("Bearer wrong", body)).isFalse();
        assertThat(verifier.verifyAuthorizationHeader(null, body)).isFalse();
        assertThat(verifier.verifyAuthorizationHeader(header, null)).isFalse();
    }

    @Test
    void invalidBase64SecretFailsSafelyWithoutThrowing() {
        OutgoingWebhookVerifier verifier = new OutgoingWebhookVerifier("%%%not-valid-base64%%%");
        byte[] body = "hello".getBytes(StandardCharsets.UTF_8);

        assertThat(verifier.isVerificationEnabled()).isTrue();
        assertThat(verifier.verifyAuthorizationHeader("HMAC invalid", body)).isFalse();
    }

    @Test
    void blankSecretDisablesVerificationInDevMode() {
        OutgoingWebhookVerifier verifier = new OutgoingWebhookVerifier("");
        assertThat(verifier.isVerificationEnabled()).isFalse();
        assertThat(verifier.verifyAuthorizationHeader(null, null)).isTrue();
    }

    private static String computeHmacBase64(String base64Key, byte[] data) throws Exception {
        byte[] keyBytes = Base64.getDecoder().decode(base64Key);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(data));
    }
}
