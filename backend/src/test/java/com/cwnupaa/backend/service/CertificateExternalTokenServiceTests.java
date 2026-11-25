package com.cwnupaa.backend.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CertificateExternalTokenServiceTests {
    private final CertificateExternalTokenService service =
            new CertificateExternalTokenService("test-secret-that-is-long-enough-for-hmac");

    @Test
    void grantTokenRoundTripsResourceWithoutExposingIdentity() {
        String token = service.issueGrant(12L);

        var payload = service.resolve(token);

        assertThat(payload).isNotNull();
        assertThat(payload.type()).isEqualTo(CertificateExternalTokenService.TYPE_GRANT);
        assertThat(payload.id()).isEqualTo(12L);
        assertThat(payload.fileId()).isNull();
        assertThat(payload.exp()).isGreaterThan(System.currentTimeMillis());
        assertThat(token).doesNotContain("示例大学", "20220001", "张三");
    }

    @Test
    void verifyTokenRoundTripsFileId() {
        String token = service.issueVerify(8L, 99L);

        var payload = service.resolve(token);

        assertThat(payload).isNotNull();
        assertThat(payload.type()).isEqualTo(CertificateExternalTokenService.TYPE_VERIFY);
        assertThat(payload.id()).isEqualTo(8L);
        assertThat(payload.fileId()).isEqualTo(99L);
    }

    @Test
    void tamperedOrMalformedTokensAreRejected() {
        String token = service.issueGrant(12L);
        int separator = token.indexOf('.');
        String tamperedPayload = token.substring(0, 1) + (token.charAt(1) == 'A' ? 'B' : 'A')
                + token.substring(2);
        String tamperedSignature = token.substring(0, separator + 1)
                + (token.charAt(separator + 1) == 'A' ? 'B' : 'A') + token.substring(separator + 2);

        assertThat(service.resolve(null)).isNull();
        assertThat(service.resolve("")).isNull();
        assertThat(service.resolve("not-a-token")).isNull();
        assertThat(service.resolve(tamperedPayload)).isNull();
        assertThat(service.resolve(tamperedSignature)).isNull();
    }

    @Test
    void verifyTokenWithoutFileIdIsRejected() {
        String token = service.issueVerify(8L, null);

        assertThat(service.resolve(token)).isNull();
    }

    @Test
    void tokensFromAnotherSecretAreRejected() {
        String token = service.issueGrant(12L);
        var other = new CertificateExternalTokenService("another-secret-that-is-long-enough");

        assertThat(other.resolve(token)).isNull();
    }
}
