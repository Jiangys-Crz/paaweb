package com.cwnupaa.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Compare awards belonging to the applicant or their team, including awards issued by the site. */
@Service
public class CertificateDuplicateCheck {
    public enum Match { DISTINCT, POSSIBLE, SAME }
    record Award(String title, String project, String scope, String prize, LocalDate date,
                 boolean team, Set<String> people, Long categoryId, Long fileId, String imageHash, String printedTitle, String reference) {}
    public record Finding(Match match, String details) {}

    private static final java.util.regex.Pattern DIVISION = java.util.regex.Pattern.compile("(?<![a-z])([a-h])(?:组|赛道|类)");
    private static final java.util.regex.Pattern LANGUAGE = java.util.regex.Pattern.compile("java|python|c\\+\\+");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> TRACK_KEYS = List.of("子项目", "赛道", "组别", "竞赛组别", "比赛组别", "参赛组别", "竞赛项目");
    private final JdbcTemplate jdbc;
    public CertificateDuplicateCheck(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static final String HOME_SCHOOL = """
        WITH home_school AS (
          SELECT coalesce((SELECT university_name FROM university WHERE university_id=1),'本校') AS name
        )
        """;
    // Include the original applicant for historical self-certified awards without member rows.
    private static final String VERIFIED = """
        SELECT v.event_name, v.sub_project_name, l.level_type, l.rank_type, v.time::date,
               coalesce(v.is_team,0)=1, ARRAY(
                 SELECT DISTINCT x FROM (
                   SELECT coalesce(nullif(trim(m.student_id),''),'uid-'||m.user_id::text)||'/'||trim(m.name)||'/'||coalesce(nullif(trim(m.school_name),''),(SELECT name FROM home_school)) x
                     FROM certificate_member m WHERE m.certificate_verify_id=v.certificate_verify_id
                   UNION ALL SELECT coalesce(nullif(trim(u.number_id),''),'uid-'||u.user_id::text)||'/'||trim(u.real_name)||'/'||coalesce(uni.university_name,(SELECT name FROM home_school))
                     FROM users u LEFT JOIN major maj USING(major_id) LEFT JOIN school sch USING(school_id)
                     LEFT JOIN university uni USING(university_id)
                     WHERE u.user_id=v.user_id AND NOT EXISTS (SELECT 1 FROM certificate_member own
                         WHERE own.certificate_verify_id=v.certificate_verify_id AND own.user_id=u.user_id)
                 ) p WHERE x IS NOT NULL
               ), v.category_id, v.file_id, v.ai_image_hash, v.ai_printed_event, '自主认证 #'||v.certificate_verify_id, NULL::text
          FROM certificate_verify v LEFT JOIN certificate_level l ON l.level_id=v.level_id
        """;

    private static final String RELATED = """
        , people AS (
          SELECT user_id,trim(name) name,trim(student_id) num,trim(school_name) school FROM certificate_member WHERE certificate_verify_id=?
          UNION SELECT u.user_id,trim(u.real_name),trim(u.number_id),coalesce(uni.university_name,(SELECT name FROM home_school))
            FROM users u JOIN certificate_verify c ON c.user_id=u.user_id
            LEFT JOIN major maj USING(major_id) LEFT JOIN school sch USING(school_id) LEFT JOIN university uni USING(university_id)
            WHERE c.certificate_verify_id=?
            AND NOT EXISTS (SELECT 1 FROM certificate_member own WHERE own.certificate_verify_id=c.certificate_verify_id
                AND own.user_id=u.user_id AND nullif(trim(own.school_name),'') IS NOT NULL)
        ), verified_ids AS (
          SELECT v.certificate_verify_id FROM certificate_verify v JOIN people p ON v.user_id=p.user_id
          UNION SELECT m.certificate_verify_id FROM certificate_member m JOIN people p ON
               m.user_id=p.user_id OR (m.student_id=p.num AND m.name=p.name AND
                 coalesce(nullif(trim(m.school_name),''),(SELECT name FROM home_school))=coalesce(nullif(p.school,''),(SELECT name FROM home_school)))
        ), matched_grants AS (
          SELECT g.* FROM certificate_grant g WHERE EXISTS (SELECT 1 FROM people p WHERE g.user_id=p.user_id
              OR (g.user_account=p.num AND g.real_name=p.name AND
                  coalesce(nullif(trim(g.school_name),''),(SELECT name FROM home_school))=coalesce(nullif(p.school,''),(SELECT name FROM home_school))))
        ), issued_ids AS (
          SELECT m.issue_id FROM certificate_issue_member m JOIN people p ON m.user_id=p.user_id
              OR (m.student_id=p.num AND m.member_name=p.name AND coalesce(nullif(trim(m.school_name),''),(SELECT name FROM home_school))=coalesce(nullif(p.school,''),(SELECT name FROM home_school)))
          UNION SELECT issue_id FROM matched_grants WHERE issue_id IS NOT NULL
        )
        """;

    public Finding check(long id) {
        List<Award> current = jdbc.query(HOME_SCHOOL + VERIFIED + " WHERE v.certificate_verify_id=?", CertificateDuplicateCheck::read, id);
        if (current.isEmpty()) throw new IllegalStateException("找不到待核验的证书");
        var prior = jdbc.query(HOME_SCHOOL + RELATED + VERIFIED + """
             WHERE v.status='approved' AND v.certificate_verify_id<>? AND v.certificate_verify_id IN (SELECT certificate_verify_id FROM verified_ids)
             UNION ALL
             SELECT t.type_name, NULL, coalesce(nullif(t.level_scope,''),nullif(i.level_scope,''),l.level_type),
                    coalesce(nullif(i.award_name,''),l.rank_type), coalesce(t.time::date,i.issue_date),
                    i.certificate_kind=1, ARRAY(
                      SELECT trim(m.student_id)||'/'||trim(m.member_name)||'/'||coalesce(nullif(trim(m.school_name),''),(SELECT name FROM home_school)) FROM certificate_issue_member m WHERE m.issue_id=i.issue_id
                      UNION ALL
                      SELECT trim(coalesce(nullif(g.user_account,''),u.number_id))||'/'||trim(coalesce(nullif(g.real_name,''),u.real_name))
                            ||'/'||coalesce(nullif(trim(g.school_name),''),(SELECT name FROM home_school))
                        FROM certificate_grant g LEFT JOIN users u USING(user_id) WHERE g.issue_id=i.issue_id
                        AND NOT EXISTS (SELECT 1 FROM certificate_issue_member m WHERE m.issue_id=i.issue_id)
                    ), NULL, NULL, NULL, NULL, '官方发放 #'||i.issue_id, i.custom_fields::text
               FROM certificate_issue i JOIN certificate_type t USING(certificate_type_id)
               LEFT JOIN certificate_level l ON l.level_id=t.type_id
              WHERE i.status='active' AND i.issue_id IN (SELECT issue_id FROM issued_ids)
             UNION ALL
             SELECT t.type_name,NULL, coalesce(nullif(t.level_scope,''),l.level_type), l.rank_type,t.time::date,
                    coalesce(t.is_team,0)=1,ARRAY(
                      SELECT trim(coalesce(nullif(r.user_account,''),u.number_id))||'/'||trim(coalesce(nullif(r.real_name,''),u.real_name))
                            ||'/'||coalesce(nullif(trim(r.school_name),''),(SELECT name FROM home_school))
                        FROM certificate_grant r LEFT JOIN users u USING(user_id) WHERE r.issue_id IS NULL
                        AND r.certificate_type_id=g.certificate_type_id AND
                          (r.certificate_download_id=g.certificate_download_id OR
                           (t.is_team=1 AND nullif(trim(g.group_id),'') IS NOT NULL AND r.group_id=g.group_id))
                    ),NULL,NULL,NULL,NULL,'历史发放 #'||g.certificate_download_id,NULL::text
               FROM matched_grants g JOIN certificate_type t USING(certificate_type_id)
               LEFT JOIN certificate_level l ON l.level_id=t.type_id
              WHERE g.issue_id IS NULL
             """, CertificateDuplicateCheck::read, id, id, id);
        Finding result = new Finding(Match.DISTINCT,"");
        for (Award award : prior) {
            Match match = compare(current.getFirst(), award);
            if (match == Match.DISTINCT) continue;
            Finding finding = new Finding(match, award.reference()+"《"+award.title()+"》 · "+award.date()+" · "+Objects.toString(award.prize(),""));
            if (match == Match.SAME) return finding;
            result = finding;
        }
        return result;
    }

    private static Award read(ResultSet r, int row) throws SQLException {
        var date = r.getDate(5);
        String[] roster = (String[]) r.getArray(7).getArray();
        Set<String> members = Arrays.stream(roster).filter(Objects::nonNull).collect(Collectors.toSet());
        String project = r.getString(2);
        if (project == null) project = issuedTrack(r.getString(13));
        return new Award(r.getString(1), project, r.getString(3), r.getString(4),
                date == null ? null : date.toLocalDate(), r.getBoolean(6), members, r.getObject(8,Long.class), r.getObject(9,Long.class), r.getString(10), r.getString(11), r.getString(12));
    }

    private static String issuedTrack(String rawFields) {
        if (rawFields == null || rawFields.isBlank()) return null;
        try {
            JsonNode fields = JSON.readTree(rawFields);
            if (fields==null || !fields.isObject()) return null;
            return TRACK_KEYS.stream().map(fields::path).filter(JsonNode::isTextual).map(JsonNode::textValue)
                    .map(String::strip).filter(value -> !value.isEmpty()).distinct().collect(Collectors.joining(" · "));
        } catch (JsonProcessingException ignored) {
            // Old imports may have incomplete custom fields. Keep an ambiguous match for review.
        }
        return null;
    }

    static Match compare(Award a, Award b) {
        boolean samePeople = !a.people().isEmpty() && a.people().equals(b.people());
        boolean sameImage = (a.fileId()!=null && a.fileId().equals(b.fileId())) || (a.imageHash()!=null && a.imageHash().equals(b.imageHash()));
        String project = text(a.project()), secondProject = text(b.project());
        boolean differentProjects = !project.isEmpty() && !secondProject.isEmpty() && !project.equals(secondProject);
        if (sameImage) return samePeople && a.team()==b.team() && !differentProjects ? Match.SAME : Match.POSSIBLE;
        String name = awardTitle(a), other = awardTitle(b);
        boolean exactName = !name.isEmpty() && name.equals(other);
        String printed = title(a.printedTitle()), otherPrinted = title(b.printedTitle());
        exactName |= !printed.isEmpty() && (printed.equals(otherPrinted) || printed.equals(other));
        exactName |= !otherPrinted.isEmpty() && otherPrinted.equals(name);
        boolean sameDate = a.date()!=null && a.date().equals(b.date());
        if (!sameDate && (a.date()==null || b.date()==null || a.date().getYear()!=b.date().getYear())) return Match.DISTINCT;
        if (differentProjects) {
            // Disjoint divisions/languages identify distinct awards. Other wording differences can be aliases.
            if (differentLabels(DIVISION,LANGUAGE.matcher(project).replaceAll(""),LANGUAGE.matcher(secondProject).replaceAll("")) || differentLabels(LANGUAGE,project,secondProject))
                return Match.DISTINCT;
            return exactName || sameDate ? Match.POSSIBLE : Match.DISTINCT;
        }
        String award = prize(a.prize(),a.scope());
        boolean samePrize = sameText(a.scope(),b.scope()) && !award.isEmpty() && award.equals(prize(b.prize(),b.scope()));
        if (exactName && sameDate && samePrize && samePeople && a.team()==b.team() && project.equals(secondProject)) return Match.SAME;
        boolean similar = name.length()>=3 && other.length()>=3 && (name.contains(other) || other.contains(name));
        boolean sameCategory = a.categoryId()!=null && a.categoryId().equals(b.categoryId());
        // A different abbreviation, roster or award wording must not let an otherwise matching record through automatically.
        if (exactName || (similar && (sameDate || sameCategory)) || (sameDate && (sameCategory || samePeople || samePrize))) return Match.POSSIBLE;
        return Match.DISTINCT;
    }

    private static boolean differentLabels(java.util.regex.Pattern pattern,String first,String second) {
        Set<String> left=pattern.matcher(first).results().map(m -> m.group(m.groupCount()>0 ? 1 : 0)).collect(Collectors.toSet());
        Set<String> right=pattern.matcher(second).results().map(m -> m.group(m.groupCount()>0 ? 1 : 0)).collect(Collectors.toSet());
        return left.size()==1 && right.size()==1 && !left.equals(right);
    }

    private static String text(String s) {
        return s==null ? "" : Normalizer.normalize(s,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Z}\\s\\p{P}]+","");
    }
    private static String awardTitle(Award award) {
        String name=title(award.title());
        for (String suffix : List.of("荣誉证书","获奖证书","证书")) {
            if (!name.endsWith(suffix)) continue;
            name=name.substring(0,name.length()-suffix.length());
            String prize=text(award.prize());
            if (!prize.isEmpty() && name.endsWith(prize)) name=name.substring(0,name.length()-prize.length());
            break;
        }
        return name;
    }

    private static String prize(String value,String scope) {
        String label=text(value), prefix=text(scope);
        return !prefix.isEmpty() && label.startsWith(prefix) ? label.substring(prefix.length()) : label;
    }
    private static boolean sameText(String a,String b) { return !text(a).isEmpty() && text(a).equals(text(b)); }

    static String title(String s) {
        String normalized = java.util.regex.Pattern.compile("第([一二三四五六七八九十]+)届")
                .matcher(text(s)).replaceAll(match -> {
                    String numeral = match.group(1);
                    int ten = numeral.indexOf('十');
                    String digits = "零一二三四五六七八九";
                    if (ten < 0 && numeral.length() == 1) return "第"+digits.indexOf(numeral.charAt(0))+"届";
                    if (ten < 0 || ten > 1 || numeral.length()-ten > 2) return match.group();
                    int tens = ten == 0 ? 1 : digits.indexOf(numeral.charAt(0));
                    int units = ten == numeral.length()-1 ? 0 : digits.indexOf(numeral.charAt(ten+1));
                    return tens < 1 || units < 0 ? match.group() : "第"+(tens*10+units)+"届";
                });
        return normalized.replace("蓝桥杯全国软件和信息技术专业人才大赛","蓝桥杯")
                .replace("蓝桥杯全国大学生软件和信息技术大赛","蓝桥杯")
                .replace("蓝桥杯全国大学生软件和信息技术竞赛","蓝桥杯")
                .replace("国际大学生程序设计竞赛","icpc").replace("中国大学生程序设计竞赛","ccpc")
                .replace("团体程序设计天梯赛","gplt");
    }
}
