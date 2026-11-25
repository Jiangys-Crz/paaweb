package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * 第三方应用证书查询接口。
 *
 * <ul>
 *   <li>GET /external/certificate/list：按学校 + 学号查询全部证书，需要 X-API-Key 的证书读取权限；</li>
 *   <li>GET /external/certificate/file/{token}/preview：短期令牌预览；</li>
 *   <li>GET /external/certificate/file/{token}/download：短期令牌下载。</li>
 * </ul>
 */
@RestController
@RequestMapping("/external/certificate")
public class ExternalCertificateController {
    private static final Logger log = LoggerFactory.getLogger(ExternalCertificateController.class);
    private static final String API_KEY_HEADER = "X-API-Key";

    @Autowired private ExternalAppMapper appKeys;
    @Autowired private ExternalCertificateService certificateService;
    @Autowired private CertificateExternalTokenService tokenService;
    @Autowired private CertificateGrantService grantService;
    @Autowired private CertificateGrantMapper grantMapper;
    @Autowired private CertificateIssueMapper issueMapper;
    @Autowired private CertificateVerifyMapper verifyMapper;
    @Autowired private FileSystemMapper fileMapper;
    @Autowired private FileStorageService fileStorageService;

    @Value("${certificate.external.public-base-url:}")
    private String configuredPublicBaseUrl;

    @GetMapping("/list")
    public ResponseEntity<Result<ExternalCertificateListVO>> list(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey,
            @RequestParam(required = false) String school,
            @RequestParam(required = false) String studentId,
            @RequestParam(required = false, defaultValue = "all") String source) {
        requireCertificateAccess(apiKey);
        String normalizedSchool = required(school, "学校", 100);
        String normalizedStudentId = required(studentId, "学号", 50);
        ExternalCertificateService.CertificateSource certificateSource = parseSource(source);

        ExternalCertificateListVO data = certificateService.list(normalizedSchool, normalizedStudentId,
                certificateSource, publicApiBase());
        if (data == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到该学生或其证书记录");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(data));
    }

    @GetMapping("/file/{token}/preview")
    public ResponseEntity<?> preview(@PathVariable String token) {
        return certificateFile(token, false);
    }

    @GetMapping("/file/{token}/download")
    public ResponseEntity<?> download(@PathVariable String token) {
        return certificateFile(token, true);
    }

    private ResponseEntity<?> certificateFile(String token, boolean download) {
        CertificateExternalTokenService.TokenPayload payload = tokenService.resolve(token);
        if (payload == null) {
            return apiError(HttpStatus.FORBIDDEN, "证书访问链接无效或已过期");
        }
        if (CertificateExternalTokenService.TYPE_GRANT.equals(payload.type())) {
            return grantFile(payload, download);
        }
        if (CertificateExternalTokenService.TYPE_VERIFY.equals(payload.type())) {
            return verifyFile(payload, download);
        }
        return apiError(HttpStatus.FORBIDDEN, "证书访问链接无效或已过期");
    }

    private ResponseEntity<?> grantFile(CertificateExternalTokenService.TokenPayload payload, boolean download) {
        CertificateGrant grant = grantMapper.selectById(payload.id());
        if (grant == null) return apiError(HttpStatus.FORBIDDEN, "证书访问链接无效或已过期");
        try {
            byte[] pdf = grantService.generatePdf(grant.getCertificateDownloadId(), candidate ->
                    candidate != null && Objects.equals(candidate.getCertificateDownloadId(), payload.id()));
            if (pdf == null || pdf.length == 0) {
                return apiError(HttpStatus.NOT_FOUND, "证书文件不存在");
            }
            String fileName = grantFileName(grant);
            return fileResponse(new ByteArrayResource(pdf), MediaType.APPLICATION_PDF, fileName, download);
        } catch (CertificateGrantService.CertificateAccessDeniedException exception) {
            return apiError(HttpStatus.FORBIDDEN, "无权访问此证书");
        } catch (Exception exception) {
            String message = exception.getMessage();
            if (message != null && message.contains("已撤销")) {
                return apiError(HttpStatus.FORBIDDEN, "证书已撤销，不能下载");
            }
            log.error("外部证书 PDF 生成失败：grantId={}", payload.id(), exception);
            return apiError(HttpStatus.INTERNAL_SERVER_ERROR, "证书文件生成失败，请稍后重试或联系管理员");
        }
    }

    private ResponseEntity<?> verifyFile(CertificateExternalTokenService.TokenPayload payload, boolean download) {
        CertificateVerify verify = verifyMapper.selectById(payload.id());
        if (verify == null || !"approved".equals(verify.getStatus())
                || !Objects.equals(verify.getFileId(), payload.fileId())) {
            return apiError(HttpStatus.FORBIDDEN, "证书访问链接无效或已过期");
        }
        FileSystem file = fileMapper.selectById(payload.fileId());
        if (file == null) return apiError(HttpStatus.NOT_FOUND, "证书文件不存在");
        if ("IDENTITY".equalsIgnoreCase(file.getAccessPurpose())) {
            return apiError(HttpStatus.FORBIDDEN, "证书访问链接无效或已过期");
        }
        Resource resource;
        try {
            resource = fileStorageService.readResource(file);
        } catch (Exception exception) {
            log.error("外部证书文件读取失败：fileId={}", payload.fileId(), exception);
            return apiError(HttpStatus.INTERNAL_SERVER_ERROR, "证书文件读取失败，请稍后重试");
        }
        if (resource == null) return apiError(HttpStatus.NOT_FOUND, "证书文件不存在");
        return fileResponse(resource, mediaType(file), fileName(file), download);
    }

    private ResponseEntity<Resource> fileResponse(Resource resource, MediaType mediaType, String fileName,
                                                  boolean download) {
        ContentDisposition disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(safeHeaderFileName(fileName), StandardCharsets.UTF_8)
                .build();
        long length;
        try {
            length = resource.contentLength();
        } catch (Exception exception) {
            length = -1;
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .cacheControl(CacheControl.noStore());
        if (length >= 0) builder.contentLength(length);
        return builder.body(resource);
    }

    private String grantFileName(CertificateGrant grant) {
        CertificateIssue issue = grant.getIssueId() == null ? null : issueMapper.selectById(grant.getIssueId());
        if (issue != null && StringUtils.hasText(issue.getCertificateNo())) {
            return "certificate-" + issue.getCertificateNo().trim() + ".pdf";
        }
        return "certificate.pdf";
    }

    private static String fileName(FileSystem file) {
        return StringUtils.hasText(file.getName()) ? file.getName() : "certificate";
    }

    private static String safeHeaderFileName(String value) {
        String name = StringUtils.hasText(value) ? value.trim() : "certificate";
        name = name.replaceAll("[\\r\\n\\\"\\\\/]", "_");
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private static MediaType mediaType(FileSystem file) {
        String type = file.getType() == null ? "" : file.getType().replace(".", "").toLowerCase(Locale.ROOT);
        return switch (type) {
            case "png" -> MediaType.IMAGE_PNG;
            case "gif" -> MediaType.IMAGE_GIF;
            case "jpg", "jpeg" -> MediaType.IMAGE_JPEG;
            case "pdf" -> MediaType.APPLICATION_PDF;
            default -> MediaType.APPLICATION_OCTET_STREAM;
        };
    }

    private void requireCertificateAccess(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未提供 API Key");
        }
        if (apiKey.length() > 200) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "API Key 无效或已被禁用");
        }
        ExternalApp app = appKeys.selectOne(new QueryWrapper<ExternalApp>()
                .select("app_id", "certificate_read_enabled")
                .eq("app_key", apiKey)
                .eq("status", 1));
        if (app == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "API Key 无效或已被禁用");
        }
        if (!Boolean.TRUE.equals(app.getCertificateReadEnabled())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "API Key 未被授予证书信息读取权限");
        }
    }

    private static ExternalCertificateService.CertificateSource parseSource(String source) {
        if (!StringUtils.hasText(source)) return ExternalCertificateService.CertificateSource.ALL;
        try {
            return ExternalCertificateService.CertificateSource.valueOf(source.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "source 仅支持 all、issued、verified");
        }
    }

    private static String required(String value, String label, int maxLength) {
        String normalized = value == null ? null : value.replace('\u3000', ' ').trim();
        if (!StringUtils.hasText(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "不能为空");
        }
        if (normalized.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "长度不能超过 " + maxLength + " 个字符");
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "包含非法字符");
        }
        return normalized;
    }

    private String publicApiBase() {
        if (StringUtils.hasText(configuredPublicBaseUrl)) {
            return configuredPublicBaseUrl.trim().replaceAll("/+$", "");
        }
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString() + "/api";
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> apiError(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(Result.error(exception.getStatusCode().value(), exception.getReason()));
    }

    private static ResponseEntity<Result<Void>> apiError(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(Result.error(status.value(), message));
    }
}
