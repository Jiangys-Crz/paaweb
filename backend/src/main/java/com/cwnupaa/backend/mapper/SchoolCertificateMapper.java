package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.vo.SchoolCertificateRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SchoolCertificateMapper {
    @Select("SELECT certificate_scope_name FROM university WHERE university_id = #{universityId}")
    String selectRegisteredSchoolName(@Param("universityId") Long universityId);

    // Match the recorded award recipient's school. A team award can contribute more than one
    // row, but only members from the requested school are projected.
    @Select("""
            <script>
            SELECT row_key, source, competition_name, award_name, award_name_en, member_name, student_id, issue_date, certificate_no
            FROM (
                SELECT 'issued-' || CAST(member.issue_member_id AS VARCHAR) AS row_key, 'issued' AS source,
                       template.type_name AS competition_name, issue.award_name, issue.award_name_en,
                       member.member_name, member.student_id, issue.issue_date, issue.certificate_no
                FROM certificate_issue_member member
                JOIN certificate_issue issue ON issue.issue_id = member.issue_id
                JOIN certificate_type template ON template.certificate_type_id = issue.certificate_type_id
                WHERE TRIM(member.school_name) = #{school} AND issue.status = 'active'
                UNION ALL
                SELECT 'legacy-' || CAST(grant_record.certificate_download_id AS VARCHAR), 'legacy', template.type_name,
                       COALESCE(level.rank_type, level.name), CAST(NULL AS VARCHAR),
                       COALESCE(NULLIF(TRIM(grant_record.real_name), ''), recipient.real_name),
                       COALESCE(NULLIF(TRIM(grant_record.user_account), ''), recipient.number_id),
                       CAST(COALESCE(template.time, grant_record.create_time) AS DATE), CAST(NULL AS VARCHAR)
                FROM certificate_grant grant_record
                JOIN certificate_type template ON template.certificate_type_id = grant_record.certificate_type_id
                LEFT JOIN certificate_level level ON level.level_id = template.type_id
                LEFT JOIN users recipient ON recipient.user_id = grant_record.user_id
                WHERE grant_record.issue_id IS NULL AND TRIM(grant_record.school_name) = #{school}
                UNION ALL
                SELECT 'verified-' || CAST(member.member_id AS VARCHAR), 'verified', certificate.event_name,
                       COALESCE(level.rank_type, level.name), CAST(NULL AS VARCHAR), member.name,
                       member.student_id, CAST(COALESCE(certificate.time, certificate.create_time) AS DATE), CAST(NULL AS VARCHAR)
                FROM certificate_member member
                JOIN certificate_verify certificate ON certificate.certificate_verify_id = member.certificate_verify_id
                LEFT JOIN certificate_level level ON level.level_id = certificate.level_id
                WHERE TRIM(member.school_name) = #{school} AND certificate.status = 'approved'
            ) records
            <if test="keyword != null">
                WHERE LOWER(competition_name) LIKE '%' || LOWER(#{keyword}) || '%'
                   OR LOWER(award_name) LIKE '%' || LOWER(#{keyword}) || '%'
                   OR LOWER(award_name_en) LIKE '%' || LOWER(#{keyword}) || '%'
                   OR LOWER(member_name) LIKE '%' || LOWER(#{keyword}) || '%'
                   OR LOWER(student_id) LIKE '%' || LOWER(#{keyword}) || '%'
                   OR LOWER(certificate_no) LIKE '%' || LOWER(#{keyword}) || '%'
            </if>
            ORDER BY issue_date DESC NULLS LAST, row_key
            </script>
            """)
    IPage<SchoolCertificateRow> selectForSchool(Page<SchoolCertificateRow> page,
                                               @Param("school") String school, @Param("keyword") String keyword);
}
