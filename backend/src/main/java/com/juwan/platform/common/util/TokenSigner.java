package com.juwan.platform.common.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 按第 03 册签发及校验 24 小时平台凭证。同一实例可并发使用。
 * 调用方仍须通过当前会话核对凭证代次。
 */
public final class TokenSigner {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final long LIFETIME_MS = Duration.ofHours(24).toMillis();
    private static final int MAX_TOKEN_LENGTH = 4096;

    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();
    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}");
    private static final Pattern TOKEN_ID_FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern GUEST_ID_FORMAT = Pattern.compile("G_[A-Za-z0-9]{12}");

    private final ObjectReader claimsReader;
    private final ObjectWriter claimsWriter;
    private final SecretKeySpec secretKey;
    private final Clock clock;

    /**
     * 创建签名器，密钥须由应用配置注入。
     *
     * @param mapper Jackson 映射器
     * @param secret 至少 32 个 UTF-8 字节的随机密钥
     * @param clock 签发与验期使用的时钟
     */
    public TokenSigner(
            ObjectMapper mapper,
            String secret,
            Clock clock
    ) {
        if (secret == null || secret.isBlank() || secret.startsWith("CHANGE_ME_")) {
            throw new IllegalArgumentException("请配置有效的 APP_TOKEN_SECRET");
        }

        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalArgumentException("APP_TOKEN_SECRET 至少需要 32 个 UTF-8 字节");
        }

        this.claimsReader = mapper.readerFor(TokenClaims.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.claimsWriter = mapper.writerFor(TokenClaims.class);
        this.secretKey = new SecretKeySpec(secretBytes, HMAC_ALGORITHM);
        this.clock = Objects.requireNonNull(clock, "签名时钟不能为空");
    }

    /**
     * 签发凭证并返回过期时刻。
     *
     * @param tokenId 本次登录的唯一凭证代次
     * @param actorId 游客或账号身份标识
     * @param userId 账号主键，游客为空
     * @param role 平台角色
     * @return 签发的访问凭证
     */
    public IssuedToken issue(
            String tokenId,
            String actorId,
            Long userId,
            Role role
    ) {
        long issuedAt = clock.millis();
        TokenClaims claims = new TokenClaims(
                tokenId,
                actorId,
                userId,
                role,
                issuedAt,
                issuedAt + LIFETIME_MS
        );
        if (!hasValidIdentity(claims)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "凭证主体信息不合法");
        }

        try {
            // 第 03 册约定签名的输入是原始 JSON 字节。
            byte[] payload = claimsWriter.writeValueAsBytes(claims);
            String encodedPayload = BASE64_URL_ENCODER.encodeToString(payload);
            String encodedSignature = BASE64_URL_ENCODER.encodeToString(hmac(payload));
            return new IssuedToken(encodedPayload + "." + encodedSignature, claims.exp());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法序列化凭证载荷", exception);
        }
    }

    /**
     * 校验凭证结构、签名与过期时刻。
     *
     * @param token 请求提供的凭证
     * @return 已通过签名和有效期校验的载荷
     * @throws BizException 凭证无效或已过期
     */
    public TokenClaims verify(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH || !TOKEN_FORMAT.matcher(token).matches()) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }

        int separator = token.indexOf('.');
        try {
            byte[] payload = BASE64_URL_DECODER.decode(token.substring(0, separator));
            byte[] expectedSignature = BASE64_URL_ENCODER.encode(hmac(payload));
            byte[] givenSignature = token.substring(separator + 1).getBytes(StandardCharsets.US_ASCII);

            // 先验签再解析载荷，避免由未认证的 JSON 决定身份或触发绑定逻辑。
            if (!MessageDigest.isEqual(expectedSignature, givenSignature)) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }

            TokenClaims claims = claimsReader.readValue(payload);
            if (claims == null || !hasValidIdentity(claims) || claims.exp() <= clock.millis()) {
                throw new BizException(ErrorCode.UNAUTHORIZED);
            }
            return claims;
        } catch (IOException | IllegalArgumentException exception) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    private boolean hasValidIdentity(TokenClaims claims) {
        if (claims.tid() == null
                || !TOKEN_ID_FORMAT.matcher(claims.tid()).matches()
                || claims.aid() == null
                || claims.role() == null) {
            return false;
        }

        if (claims.role() == Role.GUEST) {
            return claims.uid() == null && GUEST_ID_FORMAT.matcher(claims.aid()).matches();
        }
        return claims.uid() != null && claims.uid() > 0 && claims.aid().equals("U_" + claims.uid());
    }

    private byte[] hmac(byte[] payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(secretKey);
            return mac.doFinal(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("无法初始化平台签名算法", exception);
        }
    }

    /**
     * 访问凭证支持的三类平台角色。
     */
    public enum Role {
        GUEST,
        USER,
        ADMIN
    }

    /**
     * 凭证载荷，iat、exp 均为 Unix 毫秒时间戳。
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TokenClaims(
            String tid,
            String aid,
            Long uid,
            Role role,
            long iat,
            long exp
    ) {
    }

    /**
     * 签发结果，字符串表示中省略访问凭证明文。
     */
    public record IssuedToken(String accessToken, long expiresAt) {

        @Override
        public String toString() {
            return "IssuedToken[expiresAt=" + expiresAt + "]";
        }
    }
}
