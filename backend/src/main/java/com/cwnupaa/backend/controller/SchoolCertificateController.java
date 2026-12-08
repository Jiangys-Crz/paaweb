package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.mapper.SchoolCertificateMapper;
import com.cwnupaa.backend.service.SchoolAdminScope;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.vo.SchoolCertificateRow;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/school-signup/certificates")
public class SchoolCertificateController {
    private final SchoolAdminScope scope;
    private final SchoolCertificateMapper certificates;

    public SchoolCertificateController(SchoolAdminScope scope, SchoolCertificateMapper certificates) {
        this.scope = scope;
        this.certificates = certificates;
    }

    @GetMapping
    public Result<IPage<SchoolCertificateRow>> list(@RequestParam(defaultValue = "1") Integer current,
                                                  @RequestParam(defaultValue = "15") Integer size,
                                                  @RequestParam(required = false) String keyword,
                                                  HttpServletRequest request) {
        Long universityId = scope.requireUniversityId(request);
        if (universityId == null) return Result.error(403, "无学校管理员权限");
        String school = certificates.selectRegisteredSchoolName(universityId);
        if (!StringUtils.hasText(school)) {
            return Result.error(409, "学校证书归属尚未确认");
        }
        return Result.success(certificates.selectForSchool(
                new Page<>(SecurityUtils.normalizePage(current), SecurityUtils.clampPageSize(size)),
                school, SecurityUtils.trimToNull(keyword, 100)));
    }
}
