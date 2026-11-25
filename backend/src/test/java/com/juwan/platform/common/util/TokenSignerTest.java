package com.juwan.platform.common.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.util.TokenSigner.IssuedToken;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.common.util.TokenSigner.TokenClaims;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TokenSignerTest {

    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");

    private final String secret = CodeGenerator.tokenId() + CodeGenerator.tokenId();
    private final ObjectMapper mapper = new ObjectMapper();
    private final TokenSigner signer = signerAt(NOW);

    @Test
    void signsRawJsonAndPreservesGuestIdentityFields() throws Exception {
        IssuedToken issued = signer.issue(
                "tk_test",
                "G_123456789abc",
                null,
                Role.GUEST
        );
        String[] segments = issued.accessToken().split("\\.");
        Base64.Decoder decoder = Base64.getUrlDecoder();
        byte[] payload = decoder.decode(segments[0]);

        Mac expected = Mac.getInstance("HmacSHA256");
        expected.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        assertThat(decoder.decode(segments[1])).isEqualTo(expected.doFinal(payload));

        JsonNode json = mapper.readTree(payload);
        assertThat(json.size()).isEqualTo(6);
        assertThat(json.get("uid").isNull()).isTrue();

        TokenClaims claims = signer.verify(issued.accessToken());
        assertThat(claims.tid()).isEqualTo("tk_test");
        assertThat(claims.aid()).isEqualTo("G_123456789abc");
        assertThat(claims.role()).isEqualTo(Role.GUEST);
        assertThat(claims.iat()).isEqualTo(NOW.toEpochMilli());
        assertThat(claims.exp()).isEqualTo(NOW.plus(Duration.ofHours(24)).toEpochMilli());
        assertThat(issued.expiresAt()).isEqualTo(claims.exp());
    }

    @Test
    void expiresAtTheExactDeadline() {
        IssuedToken issued = signer.issue(
                "tk_test",
                "U_1",
                1L,
                Role.USER
        );
        Instant deadline = Instant.ofEpochMilli(issued.expiresAt());

        assertThat(signerAt(deadline.minusMillis(1)).verify(issued.accessToken()).uid()).isEqualTo(1L);

        BizException exception = assertThrows(
                BizException.class,
                () -> signerAt(deadline).verify(issued.accessToken())
        );
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void rejectsAlteredSignatures() {
        IssuedToken issued = signer.issue(
                "tk_test",
                "U_1",
                1L,
                Role.ADMIN
        );
        int signatureStart = issued.accessToken().indexOf('.') + 1;
        char replacement = issued.accessToken().charAt(signatureStart) == 'A' ? 'B' : 'A';
        String altered = issued.accessToken().substring(0, signatureStart)
                + replacement
                + issued.accessToken().substring(signatureStart + 1);

        BizException exception = assertThrows(
                BizException.class,
                () -> signer.verify(altered)
        );
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void rejectsPlaceholderKey() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new TokenSigner(
                        mapper,
                        "CHANGE_ME_AT_LEAST_32_CHARS_RANDOM_HEX_SECRET",
                        Clock.systemUTC()
                )
        );
    }

    private TokenSigner signerAt(Instant instant) {
        return new TokenSigner(
                mapper,
                secret,
                Clock.fixed(instant, ZoneOffset.UTC)
        );
    }
}
