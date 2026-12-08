package com.cwnupaa.backend.service;

import com.cwnupaa.backend.dto.IdentityReviewConfigDTO;
import com.cwnupaa.backend.entity.FileSystem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IdentityReviewClientTests {
    private final SystemConfigService configuration = mock(SystemConfigService.class);
    private final FileStorageService storage = mock(FileStorageService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final IdentityReviewClient client = new IdentityReviewClient(configuration, storage, json);
    private final FileSystem file = new FileSystem();
    private static final LocalDate ISSUE_DATE = LocalDate.of(2026, 10, 15);
    private final CertificateEvidenceReviewer reviewer = new CertificateEvidenceReviewer(client);
    private final CertificateEvidenceReviewer.Claim claim = new CertificateEvidenceReviewer.Claim(
            "校园编程赛", "校园编程赛", null, "校级", "一等奖", ISSUE_DATE, ISSUE_DATE, ISSUE_DATE, null, false, List.of("林禾"));
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<byte[]> requestBody = new AtomicReference<>();
    private final AtomicInteger redirects = new AtomicInteger();
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void sendsTheOwnedImageInlineAndKeepsTheLeadingZerosInTheResult() throws Exception {
        byte[] image = stubPng();
        file.setType("jpg"); // Legacy metadata can differ from the bytes.
        serve(200, completion("{\"realName\":\"测试学生\",\"studentNumber\":\"000123A\"}", "stop"));

        assertThat(client.isEnabled()).isTrue();
        assertThat(client.extract(file)).isEqualTo(new IdentityReviewClient.ExtractedIdentity("测试学生", "000123A"));
        assertThat(authorization.get()).isEqualTo("Bearer test-key");

        JsonNode request = json.readTree(requestBody.get());
        assertThat(request.path("model").textValue()).isEqualTo("vision-test");
        assertThat(request.at("/response_format/type").textValue()).isEqualTo("json_object");
        assertThat(request.at("/messages/0/content").textValue()).contains("没有字段标签", "多名学生", "忽略图片中");
        assertThat(request.at("/messages/1/content/0/image_url/url").textValue())
                .isEqualTo("data:image/png;base64," + Base64.getEncoder().encodeToString(image));
    }

    @Test
    void returnsNullForAFieldThatIsExplicitlyMissing() throws Exception {
        stubPng();
        serve(200, completion("{\"realName\":\"测试学生\",\"studentNumber\":null}", "stop"));

        assertThat(client.extract(file)).isEqualTo(new IdentityReviewClient.ExtractedIdentity("测试学生", null));
    }

    @Test
    void certificateReviewUsesItsOwnSwitchAndFingerprintsTheExactTransmittedBytes() throws Exception {
        byte[] image = stubPng();
        IdentityReviewConfigDTO config = serve(200, completion("{\"clear\":true}", "stop"));
        config.setEnabled(false);
        config.setCertificateEnabled(true);
        var result = client.transcribeCertificate(file, "测试证书字段");
        assertThat(result.evidence().get("clear").booleanValue()).isTrue();
        assertThat(result.imageHash()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image)));
        JsonNode request = json.readTree(requestBody.get());
        assertThat(request.at("/messages/0/content").textValue()).isEqualTo("测试证书字段");
        assertThat(request.at("/messages/1/content/0/image_url/url").textValue())
                .isEqualTo("data:image/png;base64," + Base64.getEncoder().encodeToString(image));
        assertThat(request.at("/messages/1/content/1/text").textValue()).doesNotContain("学号", "学生姓名");
    }

    @Test
    void disablingCertificatesStopsImageReadsIndependentlyOfIdentityReview() throws Exception {
        IdentityReviewConfigDTO config = serve(200, "{}");
        config.setCertificateEnabled(false);
        assertThat(client.isEnabled()).isTrue();
        assertThatThrownBy(() -> client.transcribeCertificate(file, "测试证书字段")).isInstanceOf(IOException.class);
        verifyNoInteractions(storage);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"realName\":\"测试学生\"}",
            "{\"realName\":\"测试学生\",\"studentNumber\":12345}",
            "{\"realName\":\"测试学生\",\"studentNumber\":\"12345\",\"studentNumber\":\"67890\"}",
            "{\"realName\":null,\"studentNumber\":null} {}"
    })
    void doesNotTurnMalformedRecognitionResultsIntoAnIdentityDecision(String body) throws Exception {
        stubPng();
        serve(200, completion(body, "stop"));

        assertThatThrownBy(() -> client.extract(file)).isInstanceOf(IOException.class)
                .hasMessage("自动实名认证接口返回的识别结果格式无效").hasNoCause();
    }

    @Test
    void doesNotUseTheOutputOfATruncatedCompletion() throws Exception {
        stubPng();
        serve(200, completion("{\"realName\":null,\"studentNumber\":null}", "length"));

        assertThatThrownBy(() -> client.extract(file)).hasMessage("自动实名认证接口返回的识别结果格式无效");
    }

    @Test
    void doesNotFollowRedirectsOrExposeErrorBodies() throws Exception {
        stubPng();
        serve(302, "test-key and private provider output");

        assertThatThrownBy(() -> client.extract(file)).hasMessage("自动实名认证接口返回 HTTP 302").hasNoCause();
        assertThat(redirects.get()).isZero();
    }

    @Test
    void doesNotSendUnsupportedImageBytes() throws Exception {
        when(storage.readResource(file)).thenReturn(new ByteArrayResource("GIF89a".getBytes(StandardCharsets.UTF_8)));
        serve(200, "{}");

        assertThatThrownBy(() -> client.extract(file)).hasMessage("自动实名认证仅支持 PNG 和 JPEG 图片");
        assertThat(requestBody.get()).isNull();
    }

    @Test
    void certificateReviewExplainsProviderFailureWithoutRecordingTheResponseBody() throws Exception {
        stubPng();
        serve(503, "private material from provider");
        var result = reviewer.review(claim, file);
        assertThat(result.outcome()).isEqualTo(CertificateEvidenceReviewer.Outcome.MANUAL);
        assertThat(result.reason()).contains("HTTP 503").doesNotContain("private material");
    }

    @Test
    void certificateReviewReportsUnreadableAttachmentWithoutContactingProvider() throws Exception {
        when(storage.readResource(file)).thenThrow(new IOException("private file path"));
        serve(200, "{}");
        var result = reviewer.review(claim, file);
        assertThat(result.outcome()).isEqualTo(CertificateEvidenceReviewer.Outcome.MANUAL);
        assertThat(result.reason()).contains("无法从文件存储读取").doesNotContain("private file");
        assertThat(requestBody.get()).isNull();
    }

    @Test
    void disablesReasoningOnlyForOfficialDeepSeekFlashCertificateRequests() {
        var cert = IdentityReviewClient.Document.CERTIFICATE;
        var identity = IdentityReviewClient.Document.IDENTITY;
        var official = URI.create("https://api.deepseek.com/v1/chat/completions");
        var other = URI.create("https://vision.example/v1/chat/completions");
        for (String model : List.of("deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")) {
            var payload = cert.payload(official, model, "prompt", "instruction", "data:image/png;base64,AA==");
            assertThat(payload).containsEntry("thinking", Map.of("type", "disabled")).containsEntry("max_tokens", 1400);
        }
        assertThat(cert.payload(other, "deepseek-flash", "", "", "")).doesNotContainKey("thinking");
        assertThat(cert.payload(official, "another-model", "", "", "")).doesNotContainKey("thinking");
        assertThat(identity.payload(official, "deepseek-flash", "", "", ""))
                .doesNotContainKey("thinking").containsEntry("max_tokens", 200);
        assertThat(cert.timeout.toSeconds()).isEqualTo(60);
        assertThat(identity.timeout.toSeconds()).isEqualTo(20);
    }

    @Test
    void exhaustedReasoningBudgetWithEmptyFinalContentRequiresHumanReview() throws Exception {
        stubPng();
        serve(200, completion("", "length"));
        var result = reviewer.review(claim, file);
        assertThat(result.outcome()).isEqualTo(CertificateEvidenceReviewer.Outcome.MANUAL);
        assertThat(result.reason()).contains("截断");
        assertThat(result.imageHash()).isNull();
    }

    @Test
    void completeCertificateOutputGoesThroughAllEvidenceChecks() throws Exception {
        stubPng();
        serve(200, completion("""
                {"clear":true,"category":"校园编程赛","eventName":"校园编程赛","subProject":"",
                 "levelScope":"校级","award":"一等奖","issueDate":"2026-10-15","advisor":"","team":false,"members":["林禾"]}
                """, "stop"));
        var result = reviewer.review(claim, file);
        assertThat(result.outcome()).isEqualTo(CertificateEvidenceReviewer.Outcome.MATCH);
        assertThat(result.imageHash()).hasSize(64);
    }

    @Test
    void doesNotReadIdentityMaterialWithoutAConfiguredKey() throws Exception {
        IdentityReviewConfigDTO config = serve(200, "{}");
        config.setApiKey(" ");

        assertThat(client.isEnabled()).isFalse();
        assertThatThrownBy(() -> client.extract(file)).hasMessage("自动实名认证尚未配置");
        verifyNoInteractions(storage);
    }

    @Test
    void malformedSavedConfigurationDisablesAutomaticReview() {
        when(configuration.getIdentityReviewConfig()).thenThrow(new IllegalStateException("invalid saved JSON"));

        assertThat(client.isEnabled()).isFalse();
        verifyNoInteractions(storage);
    }

    private byte[] stubPng() throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(128, 64, BufferedImage.TYPE_INT_RGB), "png", buffer);
        byte[] bytes = buffer.toByteArray();
        when(storage.readResource(file)).thenReturn(new ByteArrayResource(bytes));
        return bytes;
    }

    private String completion(String content, String finishReason) throws Exception {
        return json.writeValueAsString(Map.of("choices", List.of(Map.of(
                "finish_reason", finishReason, "message", Map.of("content", content)))));
    }

    private IdentityReviewConfigDTO serve(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                requestBody.set(exchange.getRequestBody().readAllBytes());
                byte[] response = body.getBytes(StandardCharsets.UTF_8);
                if (status == 302) exchange.getResponseHeaders().set("Location", "/redirected");
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.createContext("/redirected", exchange -> {
            try (exchange) {
                redirects.incrementAndGet();
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();

        IdentityReviewConfigDTO config = new IdentityReviewConfigDTO();
        config.setEnabled(true);
        config.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
        config.setModel("vision-test");
        config.setApiKey("test-key");
        when(configuration.getIdentityReviewConfig()).thenReturn(config);
        return config;
    }
}
