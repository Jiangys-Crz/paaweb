package com.cwnupaa.backend.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 外部证书接口的短期文件访问令牌。
 *
 * <p>第三方应用先通过 API Key 查询证书，查询结果中的预览/下载链接携带本服务签发的
 * 短期令牌。文件接口不要求 API Key，也不接受证书 ID 或身份参数；令牌只包含令牌类型、
 * 资源 ID、文件 ID 和过期时间，全部经过 HMAC 签名，URL 中不含姓名、学号或学校。</p>
 */
@Service
public class CertificateExternalTokenService {
    public static final String TYPE_GRANT = "grant";
    public static final String TYPE_VERIFY = "verify";

    private static final Logger log = LoggerFactory.getLogger(CertificateExternalTokenService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final long TOKEN_TTL_MILLIS = 15 * 60 * 1000L;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SecureRandom secureRandom = new SecureRandom();
    private final byte[] secret;

    public CertificateExternalTokenService(
            @Value("${certificate.external.token-secret:}") String configuredSecret) {
        if (StringUtils.hasText(configuredSecret)) {
            this.secret = configuredSecret.getBytes(StandardCharsets.UTF_8);
            log.info("外部证书下载令牌使用配置的签名密钥");
        } else {
            this.secret = new byte[32];
            secureRandom.nextBytes(this.secret);
            log.warn("未配置 CERTIFICATE_EXTERNAL_TOKEN_SECRET，已生成进程级随机签名密钥；"
                    + "服务重启后已签发的证书预览/下载链接会失效，多实例部署也无法互通");
        }
    }

    public String issueGrant(Long grantId) {
        return issue(new TokenPayload(TYPE_GRANT, grantId, null,
                System.currentTimeMillis() + TOKEN_TTL_MILLIS));
    }

    public String issueVerify(Long verifyId, Long fileId) {
        return issue(new TokenPayload(TYPE_VERIFY, verifyId, fileId,
                System.currentTimeMillis() + TOKEN_TTL_MILLIS));
    }

    /** 校验签名、有效期和必要字段；任何异常都按无效令牌处理，不向调用方区分原因。 */
    public TokenPayload resolve(String token) {
        if (!StringUtils.hasText(token)) return null;
        String[] segments = token.split("\\.", -1);
        if (segments.length != 2 || !StringUtils.hasText(segments[0]) || !StringUtils.hasText(segments[1])) {
            return null;
        }
        byte[] providedSignature = decode(segments[1]);
        if (providedSignature == null || !MessageDigest.isEqual(sign(segments[0]), providedSignature)) {
            return null;
        }
        TokenPayload payload = parse(segments[0]);
        if (payload == null || payload.exp() < System.currentTimeMillis()) return null;
        if (!TYPE_GRANT.equals(payload.type()) && !TYPE_VERIFY.equals(payload.type())) return null;
        if (payload.id() == null || payload.id() <= 0) return null;
        if (TYPE_VERIFY.equals(payload.type()) && (payload.fileId() == null || payload.fileId() <= 0)) {
            return null;
        }
        return payload;
    }

    private String issue(TokenPayload payload) {
        if (payload == null || payload.id() == null || payload.id() <= 0) {
            throw new IllegalArgumentException("证书访问令牌参数不完整");
        }
        try {
            String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsBytes(payload));
            String encodedSignature = Base64.getUrlEncoder().withoutPadding().encodeToString(sign(encodedPayload));
            return encodedPayload + "." + encodedSignature;
        } catch (Exception exception) {
            throw new IllegalStateException("证书访问令牌签发失败", exception);
        }
    }

    private TokenPayload parse(String encodedPayload) {
        try {
            return objectMapper.readValue(Base64.getUrlDecoder().decode(encodedPayload), TokenPayload.class);
        } catch (Exception exception) {
            return null;
        }
    }

    private byte[] sign(String value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("证书访问令牌签名失败", exception);
        }
    }

    private static byte[] decode(String value) {
        try {
            return Base64.getUrlDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TokenPayload(String type, Long id, Long fileId, long exp) {
    }
}
