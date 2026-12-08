package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Session;
import com.cwnupaa.backend.service.SchoolAdminScope;
import com.cwnupaa.backend.service.SchoolAdmissionTicketExportService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/admin/school-signup/admission-tickets")
public class SchoolAdmissionTicketController {
    private final SchoolAdminScope scope;
    private final SchoolAdmissionTicketExportService exports;
    private final Semaphore exportSlots = new Semaphore(2);

    public SchoolAdmissionTicketController(SchoolAdminScope scope, SchoolAdmissionTicketExportService exports) {
        this.scope = scope;
        this.exports = exports;
    }

    @GetMapping("/sessions")
    public ResponseEntity<Result<List<Session>>> sessions(@RequestParam Long eventId, HttpServletRequest request) {
        schoolId(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(exports.sessions(eventId)));
    }

    @GetMapping("/export")
    public WebAsyncTask<Void> export(@RequestParam Long eventId, @RequestParam(required = false) Long boardId,
                                      HttpServletRequest request, HttpServletResponse response) {
        Long universityId = schoolId(request);
        if (!exportSlots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "参赛证明正在集中生成，请稍后重试");
        try {
            var archive = exports.prepare(eventId, boardId, universityId);
            var download = new WebAsyncTask<Void>(TimeUnit.MINUTES.toMillis(10), () -> {
                response.setContentType("application/zip");
                response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
                response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(archive.fileName(), StandardCharsets.UTF_8).build().toString());
                try {
                    archive.writeTo(response.getOutputStream());
                } catch (IOException e) {
                    if (!response.isCommitted()) {
                        response.reset();
                        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "参赛证明导出失败");
                    }
                    throw e;
                }
                return null;
            });
            download.onCompletion(exportSlots::release);
            return download;
        } catch (RuntimeException | Error e) {
            exportSlots.release();
            throw e;
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<String> requestFailed(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).cacheControl(CacheControl.noStore())
                .contentType(MediaType.TEXT_PLAIN).body(failure.getReason());
    }

    private Long schoolId(HttpServletRequest request) {
        Long universityId = scope.requireUniversityId(request);
        if (universityId == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无学校报名管理员权限");
        return universityId;
    }
}
