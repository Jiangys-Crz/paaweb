package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.entity.CertificateGrant;
import com.cwnupaa.backend.entity.CertificateIssue;
import com.cwnupaa.backend.entity.CertificateVerify;
import com.cwnupaa.backend.entity.ExternalApp;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.mapper.CertificateGrantMapper;
import com.cwnupaa.backend.mapper.CertificateIssueMapper;
import com.cwnupaa.backend.mapper.CertificateVerifyMapper;
import com.cwnupaa.backend.mapper.ExternalAppMapper;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.service.CertificateExternalTokenService;
import com.cwnupaa.backend.service.CertificateGrantService;
import com.cwnupaa.backend.service.ExternalCertificateService;
import com.cwnupaa.backend.service.FileStorageService;
import com.cwnupaa.backend.vo.ExternalCertificateListVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ExternalCertificateControllerTests {
    private final ExternalAppMapper appKeys = mock(ExternalAppMapper.class);
    private final ExternalCertificateService certificateService = mock(ExternalCertificateService.class);
    private final CertificateExternalTokenService tokenService = mock(CertificateExternalTokenService.class);
    private final CertificateGrantService grantService = mock(CertificateGrantService.class);
    private final CertificateGrantMapper grantMapper = mock(CertificateGrantMapper.class);
    private final CertificateIssueMapper issueMapper = mock(CertificateIssueMapper.class);
    private final CertificateVerifyMapper verifyMapper = mock(CertificateVerifyMapper.class);
    private final FileSystemMapper fileMapper = mock(FileSystemMapper.class);
    private final FileStorageService fileStorageService = mock(FileStorageService.class);
    private final ExternalCertificateController controller = new ExternalCertificateController();
    private MockMvc mvc;
    private ExternalApp app;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(controller, "appKeys", appKeys);
        ReflectionTestUtils.setField(controller, "certificateService", certificateService);
        ReflectionTestUtils.setField(controller, "tokenService", tokenService);
        ReflectionTestUtils.setField(controller, "grantService", grantService);
        ReflectionTestUtils.setField(controller, "grantMapper", grantMapper);
        ReflectionTestUtils.setField(controller, "issueMapper", issueMapper);
        ReflectionTestUtils.setField(controller, "verifyMapper", verifyMapper);
        ReflectionTestUtils.setField(controller, "fileMapper", fileMapper);
        ReflectionTestUtils.setField(controller, "fileStorageService", fileStorageService);
        ReflectionTestUtils.setField(controller, "configuredPublicBaseUrl", "https://example.com/api");
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        app = new ExternalApp();
        app.setAppId(1L);
        app.setCertificateReadEnabled(true);
    }

    @Test
    void requiresApiKeyAndCertificatePermission() throws Exception {
        mvc.perform(get("/external/certificate/list").param("school", "示例大学").param("studentId", "20220001"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
        verifyNoInteractions(certificateService);

        when(appKeys.selectOne(any())).thenReturn(null);
        mvc.perform(get("/external/certificate/list").header("X-API-Key", "bad")
                        .param("school", "示例大学").param("studentId", "20220001"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));

        app.setCertificateReadEnabled(false);
        when(appKeys.selectOne(any())).thenReturn(app);
        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("school", "示例大学").param("studentId", "20220001"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(certificateService);
    }

    @Test
    void validKeyReturnsCertificatesAndPassesSourceAndPublicBase() throws Exception {
        ExternalCertificateListVO data = new ExternalCertificateListVO();
        data.setRegistered(true);
        data.setUniversityName("示例大学");
        data.setStudentId("20220001");
        data.setTotal(0);
        data.setCertificates(List.of());
        when(appKeys.selectOne(any())).thenReturn(app);
        when(certificateService.list("示例大学", "20220001",
                ExternalCertificateService.CertificateSource.ISSUED, "https://example.com/api")).thenReturn(data);

        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("school", " 示例大学 ").param("studentId", "20220001").param("source", "issued"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.registered").value(true))
                .andExpect(jsonPath("$.data.studentId").value("20220001"))
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void rejectsMissingParametersAndInvalidSource() throws Exception {
        when(appKeys.selectOne(any())).thenReturn(app);
        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("studentId", "20220001"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("school", "示例大学"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("school", "示例大学").param("studentId", "20220001").param("source", "other"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(certificateService);
    }

    @Test
    void returnsNotFoundWhenStudentAndCertificatesAreBothAbsent() throws Exception {
        when(appKeys.selectOne(any())).thenReturn(app);
        when(certificateService.list(anyString(), anyString(), any(), anyString())).thenReturn(null);

        mvc.perform(get("/external/certificate/list").header("X-API-Key", "ak_test")
                        .param("school", "示例大学").param("studentId", "20229999"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void invalidFileTokenIsRejectedBeforeTouchingGrantOrFile() throws Exception {
        when(tokenService.resolve("bad")).thenReturn(null);

        mvc.perform(get("/external/certificate/file/bad/preview"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(grantMapper, fileMapper, grantService);
    }

    @Test
    void grantTokenStreamsPdfWithDownloadDisposition() throws Exception {
        var payload = new CertificateExternalTokenService.TokenPayload(
                CertificateExternalTokenService.TYPE_GRANT, 501L, null,
                System.currentTimeMillis() + 60_000);
        CertificateGrant grant = new CertificateGrant();
        grant.setCertificateDownloadId(501L);
        grant.setIssueId(900L);
        CertificateIssue issue = new CertificateIssue();
        issue.setIssueId(900L);
        issue.setCertificateNo("CERT-001");
        when(tokenService.resolve("grant-token")).thenReturn(payload);
        when(grantMapper.selectById(501L)).thenReturn(grant);
        when(grantService.generatePdf(eq(501L),
                (java.util.function.Predicate<CertificateGrant>) any())).thenReturn(new byte[]{1, 2, 3});
        when(issueMapper.selectById(900L)).thenReturn(issue);

        mvc.perform(get("/external/certificate/file/grant-token/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition", containsString("CERT-001")))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    @Test
    void verifyTokenStreamsUploadedImageWithInlineDisposition() throws Exception {
        var payload = new CertificateExternalTokenService.TokenPayload(
                CertificateExternalTokenService.TYPE_VERIFY, 700L, 88L,
                System.currentTimeMillis() + 60_000);
        CertificateVerify verify = new CertificateVerify();
        verify.setCertificateVerifyId(700L);
        verify.setUserId(10L);
        verify.setStatus("approved");
        verify.setFileId(88L);
        FileSystem file = new FileSystem();
        file.setFileId(88L);
        file.setName("award.png");
        file.setType("png");
        when(tokenService.resolve("verify-token")).thenReturn(payload);
        when(verifyMapper.selectById(700L)).thenReturn(verify);
        when(fileMapper.selectById(88L)).thenReturn(file);
        when(fileStorageService.readResource(file)).thenReturn(new ByteArrayResource(new byte[]{9, 8}));

        mvc.perform(get("/external/certificate/file/verify-token/preview"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(header().string("Content-Disposition", containsString("inline")))
                .andExpect(content().bytes(new byte[]{9, 8}));
    }

    @Test
    void fileTokenForAnotherVerifyFileIsRejected() throws Exception {
        var payload = new CertificateExternalTokenService.TokenPayload(
                CertificateExternalTokenService.TYPE_VERIFY, 700L, 99L,
                System.currentTimeMillis() + 60_000);
        CertificateVerify verify = new CertificateVerify();
        verify.setCertificateVerifyId(700L);
        verify.setUserId(10L);
        verify.setStatus("approved");
        verify.setFileId(88L);
        when(tokenService.resolve("wrong-file")).thenReturn(payload);
        when(verifyMapper.selectById(700L)).thenReturn(verify);

        mvc.perform(get("/external/certificate/file/wrong-file/preview"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(fileStorageService);
    }
}
