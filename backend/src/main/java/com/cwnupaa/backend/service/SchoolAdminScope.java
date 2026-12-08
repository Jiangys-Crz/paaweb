package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.SchoolAdminApplication;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.MajorMapper;
import com.cwnupaa.backend.mapper.SchoolAdminApplicationMapper;
import com.cwnupaa.backend.mapper.SchoolMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.utils.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

@Service
public class SchoolAdminScope {
    private final SchoolAdminApplicationMapper applications;
    private final UserMapper users;
    private final MajorMapper majors;
    private final SchoolMapper schools;

    public SchoolAdminScope(SchoolAdminApplicationMapper applications, UserMapper users, MajorMapper majors, SchoolMapper schools) {
        this.applications = applications;
        this.users = users;
        this.majors = majors;
        this.schools = schools;
    }

    public Long requireUniversityId(HttpServletRequest request) {
        var actor = SecurityUtils.currentUser(request);
        if (actor == null || actor.getUserId() == null || !"normal".equals(actor.getAccountStatus())
                || !"school_admin".equals(actor.getRole())) {
            return null;
        }
        SchoolAdminApplication approved = applications.selectOne(new QueryWrapper<SchoolAdminApplication>()
                .eq("user_id", actor.getUserId()).eq("status", "approved")
                .orderByDesc("audit_time", "create_time").last("LIMIT 1"));
        if (approved != null && approved.getUniversityId() != null) return approved.getUniversityId();
        return universityOf(users.selectById(actor.getUserId()));
    }

    public boolean containsUser(Users user, Long universityId) {
        return universityId != null && universityId.equals(universityOf(user));
    }

    private Long universityOf(Users user) {
        if (user == null || user.getMajorId() == null) return null;
        var major = majors.selectById(user.getMajorId());
        if (major == null || major.getSchoolId() == null) return null;
        var school = schools.selectById(major.getSchoolId());
        return school == null ? null : school.getUniversityId();
    }
}
