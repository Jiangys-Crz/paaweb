package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.utils.DeploymentUrls;
import com.cwnupaa.backend.dto.ExternalTrackerSubmissionQuery;
import com.cwnupaa.backend.entity.OjPlatform;
import com.cwnupaa.backend.entity.OjPracticeRecord;
import com.cwnupaa.backend.mapper.OjPlatformMapper;
import com.cwnupaa.backend.mapper.OjPracticeRecordMapper;
import com.cwnupaa.backend.mapper.OjUserAccountMapper;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.cwnupaa.backend.service.TrackerService.TRACKER_ZONE;

@Service
public class ExternalTrackerService {
    private static final Pattern CODEFORCES_ID = Pattern.compile("(?:CF)?(\\d+)([A-Z][A-Z0-9]*)");
    // Tracker persists a numeric rating (optionally decimal for old records) or N/A.
    private static final String NUMERIC_DIFFICULTY = """
            (CASE WHEN TRIM(problem_difficulty) ~ '^[0-9]+([.,][0-9]+)?$'
                THEN TRUNC(CAST(REPLACE(TRIM(problem_difficulty), ',', '.') AS NUMERIC))
                ELSE 0 END)
            """;

    private final OjPracticeRecordMapper practiceRecords;
    private final OjPlatformMapper platforms;
    private final OjUserAccountMapper accounts;

    public ExternalTrackerService(OjPracticeRecordMapper practiceRecords, OjPlatformMapper platforms,
                                  OjUserAccountMapper accounts) {
        this.practiceRecords = practiceRecords;
        this.platforms = platforms;
        this.accounts = accounts;
    }

    public OjAccountBindings ojAccounts(List<Long> userIds) {
        Map<String, OjAccounts> byUser = new LinkedHashMap<>();
        for (OjUserAccountMapper.ExternalBinding binding : accounts.selectExternalBindings(userIds)) {
            byUser.put(binding.userId().toString(), new OjAccounts(cleanBinding(binding.cf()), cleanBinding(binding.at()),
                    cleanBinding(binding.nc()), cleanBinding(binding.lg()), cleanBinding(binding.cwnuoj())));
        }
        return new OjAccountBindings(byUser);
    }

    private static String cleanBinding(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    public PracticeCounts practiceCounts(List<Long> userIds, Instant startAt, Instant endAt) {
        if (!startAt.isBefore(endAt)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结束时间须晚于开始时间");
        }
        LocalDateTime start = LocalDateTime.ofInstant(startAt, TRACKER_ZONE);
        LocalDateTime end = LocalDateTime.ofInstant(endAt, TRACKER_ZONE);
        Map<Long, Map<String, Long>> byUser = new LinkedHashMap<>();
        for (OjPracticeRecordMapper.PracticeCount row : practiceRecords.countPracticeByUserAndPlatform(userIds, start, end)) {
            Map<String, Long> counts = byUser.computeIfAbsent(row.userId(), id -> new LinkedHashMap<>());
            if (row.platform() != null) counts.put(row.platform(), row.count());
        }
        return new PracticeCounts(byUser);
    }

    public SubmissionPage submissions(long userId, ExternalTrackerSubmissionQuery query) {
        int page = query.page() == null ? 1 : query.page();
        int size = query.size() == null ? 20 : query.size();
        if (query.startTime() != null && query.endTime() != null && query.endTime().isBefore(query.startTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结束日期不能早于开始日期");
        }
        if (query.minDiff() != null && query.maxDiff() != null && query.minDiff() > query.maxDiff()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "最高难度不能低于最低难度");
        }
        Map<Long, String> platformNames = platforms.selectList(new QueryWrapper<OjPlatform>().select("oj_id", "oj_name"))
                .stream().collect(Collectors.toMap(OjPlatform::getOjId, OjPlatform::getOjName));
        QueryWrapper<OjPracticeRecord> filter = new QueryWrapper<OjPracticeRecord>().eq("user_id", userId);
        if (query.sources() != null && !query.sources().isEmpty()) {
            List<Long> sourceIds = platformNames.entrySet().stream()
                    .filter(platform -> query.sources().contains(platform.getValue()))
                    .map(Map.Entry::getKey).toList();
            if (sourceIds.isEmpty()) return new SubmissionPage(List.of(), 0, page, size);
            filter.in("source_id", sourceIds);
        }
        contains(filter, "problem_id", query.problemId());
        contains(filter, "problem_name", query.keyword());
        contains(filter, "problem_tag", query.tags());
        if (query.startTime() != null) filter.ge("ac_time", query.startTime().atStartOfDay());
        if (query.endTime() != null) filter.lt("ac_time", query.endTime().plusDays(1).atStartOfDay());
        if (query.minDiff() != null) filter.apply(NUMERIC_DIFFICULTY + " >= {0}", query.minDiff());
        if (query.maxDiff() != null) filter.apply(NUMERIC_DIFFICULTY + " <= {0}", query.maxDiff());
        filter.orderByDesc("ac_time", "practice_problem_id");

        IPage<OjPracticeRecord> result = practiceRecords.selectPage(new Page<>(page, size), filter);
        List<Submission> rows = result.getRecords().stream()
                .map(record -> toSubmission(record, platformNames.get(record.getSourceId()))).toList();
        return new SubmissionPage(rows, result.getTotal(), result.getCurrent(), result.getSize());
    }

    private static void contains(QueryWrapper<OjPracticeRecord> filter, String column, String value) {
        if (StringUtils.hasText(value)) {
            String search = value.trim().replace("!", "!!").replace("%", "!%").replace("_", "!_");
            filter.apply(column + " ILIKE {0} ESCAPE '!'", "%" + search + "%");
        }
    }

    private static Submission toSubmission(OjPracticeRecord record, String platform) {
        String acTime = record.getAcTime().atZone(TRACKER_ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return new Submission(record.getPracticeProblemId(), record.getSourceId(), platform,
                record.getProblemId(), record.getProblemName(), record.getProblemDifficulty(), record.getProblemTag(),
                acTime, problemUrl(platform, record.getProblemId()),
                Math.max(0, TrackerService.parseDifficulty(record.getProblemDifficulty())));
    }

    private static String problemUrl(String platform, String problemId) {
        String id = problemId.trim();
        String pathId = UriUtils.encodePathSegment(id, StandardCharsets.UTF_8);
        return switch (platform) {
            case "CodeForces" -> {
                var match = CODEFORCES_ID.matcher(id);
                yield match.matches()
                        ? "https://codeforces.com/problemset/problem/" + match.group(1) + "/" + match.group(2)
                        : null;
            }
            case "AtCoder" -> {
                String contestId = id.contains("_") ? id.substring(0, id.indexOf('_')) : id.replaceFirst("[a-z]$", "");
                yield "https://atcoder.jp/contests/" + UriUtils.encodePathSegment(contestId, StandardCharsets.UTF_8)
                        + "/tasks/" + pathId;
            }
            case "NowCoder" -> id.matches("(?:NC)?\\d+")
                    ? "https://ac.nowcoder.com/acm/problem/" + id.replaceFirst("^NC", "") : null;
            case "Luogu" -> "https://www.luogu.com.cn/problem/" + pathId;
            case "CWNU" -> {
                String hydroBase = DeploymentUrls.hydro();
                yield hydroBase.isEmpty() ? null : hydroBase + "/p/" + pathId;
            }
            case null, default -> null;
        };
    }

    public record PracticeCounts(Map<Long, Map<String, Long>> byUser) {}

    public record OjAccountBindings(Map<String, OjAccounts> byUser) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record OjAccounts(String cf, String at, String nc, String lg, String cwnuoj) {}

    public record SubmissionPage(List<Submission> records, long total, long current, long size) {}

    public record Submission(Long practiceProblemId, Long sourceId, String platform, String problemId,
                             String problemName, String problemDifficulty, String problemTag, String acTime,
                             String problemUrl, int difficulty) {}
}
