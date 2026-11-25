package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.dto.ExternalTrackerSubmissionQuery;
import com.cwnupaa.backend.entity.ExternalApp;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.ExternalAppMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.ExternalTrackerService;
import com.cwnupaa.backend.service.TrackerService;
import com.cwnupaa.backend.vo.TrackerDashboardVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/external/tracker")
public class ExternalTrackerController {
    private static final String API_KEY_HEADER = "X-API-Key";
    private final ExternalAppMapper appKeys;
    private final UserMapper users;
    private final TrackerService tracker;
    private final ExternalTrackerService externalTracker;

    public ExternalTrackerController(ExternalAppMapper appKeys, UserMapper users, TrackerService tracker,
                                     ExternalTrackerService externalTracker) {
        this.appKeys = appKeys;
        this.users = users;
        this.tracker = tracker;
        this.externalTracker = externalTracker;
    }

    @GetMapping("/{userId}/dashboard")
    public ResponseEntity<Result<TrackerDashboardVO>> dashboard(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey, @PathVariable long userId) {
        requireTrackerAccess(apiKey);
        requireUser(userId);
        return ok(tracker.getDashboardStats(userId));
    }

    @PostMapping("/{userId}/submissions")
    public ResponseEntity<Result<ExternalTrackerService.SubmissionPage>> submissions(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey, @PathVariable long userId,
            @RequestBody @Valid ExternalTrackerSubmissionQuery query) {
        requireTrackerAccess(apiKey);
        requireUser(userId);
        return ok(externalTracker.submissions(userId, query));
    }

    @PostMapping("/practice-counts")
    public ResponseEntity<Result<ExternalTrackerService.PracticeCounts>> practiceCounts(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey,
            @RequestBody @Valid PracticeCountsQuery query) {
        requireTrackerAccess(apiKey);
        return ok(externalTracker.practiceCounts(parseUserIds(query.userIds()), query.startAt(), query.endAt()));
    }

    @PostMapping("/oj-accounts")
    public ResponseEntity<Result<ExternalTrackerService.OjAccountBindings>> ojAccounts(
            @RequestHeader(value = API_KEY_HEADER, required = false) String apiKey,
            @RequestBody @Valid OjAccountsQuery query) {
        requireTrackerAccess(apiKey);
        return ok(externalTracker.ojAccounts(parseUserIds(query.userIds())));
    }

    private static List<Long> parseUserIds(List<String> userIds) {
        try {
            return userIds.stream().map(Long::valueOf).distinct().toList();
        } catch (NumberFormatException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "官网用户 ID 无效");
        }
    }

    private void requireTrackerAccess(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未提供 API Key");
        }
        ExternalApp app = appKeys.selectOne(new QueryWrapper<ExternalApp>()
                .select("app_id", "cp_tracker_read_enabled").eq("app_key", apiKey).eq("status", 1));
        if (app == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "API Key 无效或已被禁用");
        }
        if (!Boolean.TRUE.equals(app.getCpTrackerReadEnabled())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "API Key 未被授予 CP Tracker数据获取权限");
        }
    }

    private void requireUser(long userId) {
        if (userId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "官网用户 ID 无效");
        }
        if (!users.exists(new QueryWrapper<Users>().eq("user_id", userId))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "官网用户不存在");
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> apiError(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Result.error(exception.getStatusCode().value(), exception.getReason()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    public ResponseEntity<Result<Void>> invalidRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(Result.error(400, "CP Tracker 查询参数无效"));
    }

    private static <T> ResponseEntity<Result<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(data));
    }

    public record PracticeCountsQuery(
            @NotNull @Size(min = 1, max = 100) List<@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String> userIds,
            @NotNull Instant startAt, @NotNull Instant endAt) {}

    public record OjAccountsQuery(
            @NotNull @Size(min = 1, max = 100) List<@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String> userIds) {}
}
