package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.BoardBalloonService;
import com.cwnupaa.backend.service.BoardReactionService;
import com.cwnupaa.backend.service.ExternalBoardService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

@RestController
public class BoardExtrasController {
    private final ExternalBoardService boards;
    private final BoardReactionService reactions;
    private final BoardBalloonService balloons;

    public BoardExtrasController(ExternalBoardService boards, BoardReactionService reactions, BoardBalloonService balloons) {
        this.boards = boards;
        this.reactions = reactions;
        this.balloons = balloons;
    }

    @PostMapping(value = "/leaderboard/admin/{boardId}/reactions", consumes = {"application/zip", MediaType.APPLICATION_OCTET_STREAM_VALUE})
    public Result<BoardReactionService.ImportResult> uploadReactions(@PathVariable long boardId, HttpServletRequest request) throws IOException {
        requireSameOrigin(request);
        return Result.success(reactions.upload(boardId, request.getInputStream(), request.getContentLengthLong()));
    }

    @GetMapping("/leaderboard/{boardId}/reactions/{submissionId}")
    public ResponseEntity<Resource> reaction(@PathVariable long boardId, @PathVariable long submissionId,
                                             @RequestParam(defaultValue = "false") boolean download) {
        String filename = boards.reactionFilename(boardId, submissionId);
        Resource video = reactions.video(boardId, submissionId);
        var disposition = ContentDisposition.builder(download ? "attachment" : "inline").filename(filename, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.valueOf("video/mp4"))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff").body(video);
    }

    @GetMapping("/leaderboard/admin/{boardId}/balloons")
    public ResponseEntity<Result<BoardBalloonService.AdminSnapshot>> balloonAdmin(@PathVariable long boardId,
                                                                                   @RequestParam(required = false) String organization) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(balloons.adminSnapshot(boardId, organization)));
    }

    @PostMapping("/leaderboard/admin/{boardId}/balloons/runners")
    public Result<Integer> importRunners(@PathVariable long boardId, @RequestBody List<BoardBalloonService.RunnerImport> runners,
                                         HttpServletRequest request) {
        requireSameOrigin(request);
        return Result.success(balloons.importRunners(boardId, runners));
    }

    @PostMapping("/leaderboard/admin/{boardId}/balloons/runners/create")
    public Result<Void> createBalloonRunner(@PathVariable long boardId, @RequestBody BoardBalloonService.RunnerImport runner,
                                            HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.createRunner(boardId, runner);
        return Result.success(null);
    }

    @PutMapping("/leaderboard/admin/{boardId}/balloons/runners/{runnerId}")
    public Result<Void> updateBalloonRunner(@PathVariable long boardId, @PathVariable long runnerId,
                                            @RequestBody BoardBalloonService.RunnerImport runner, HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.updateRunner(boardId, runnerId, runner);
        return Result.success(null);
    }

    @DeleteMapping("/leaderboard/admin/{boardId}/balloons/runners/{runnerId}")
    public Result<Void> deleteBalloonRunner(@PathVariable long boardId, @PathVariable long runnerId, HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.deleteRunner(boardId, runnerId);
        return Result.success(null);
    }

    @PutMapping("/leaderboard/admin/{boardId}/balloons/colors")
    public Result<Void> setColors(@PathVariable long boardId, @RequestBody List<BoardBalloonService.ColorSetting> colors,
                                   HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.setColors(boardId, colors);
        return Result.success(null);
    }

    public record Assignment(long runnerId, String organization) {}

    @PostMapping("/leaderboard/admin/{boardId}/balloons/{submissionId}/assign")
    public Result<Void> assign(@PathVariable long boardId, @PathVariable long submissionId, @RequestBody Assignment assignment,
                                HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.assign(boardId, submissionId, assignment.runnerId(), assignment.organization());
        return Result.success(null);
    }

    @PostMapping("/leaderboard/admin/{boardId}/balloons/{submissionId}/complete")
    public Result<Void> completeAsAdmin(@PathVariable long boardId, @PathVariable long submissionId, HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.complete(boardId, submissionId, null, true);
        return Result.success(null);
    }

    @GetMapping("/board/{boardId}/balloons")
    public ResponseEntity<Result<BoardBalloonService.RunnerSnapshot>> runnerTasks(@PathVariable long boardId, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(balloons.runnerSnapshot(boardId, token(boardId, request))));
    }

    public record Credentials(String username, String password) {}

    @PostMapping(value = "/board/{boardId}/balloons/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Result<Void>> runnerLogin(@PathVariable long boardId, @RequestBody Credentials credentials, HttpServletRequest request) {
        requireSameOrigin(request);
        String token = balloons.login(boardId, credentials.username(), credentials.password(), request.getRemoteAddr());
        return withCookie(boardId, token, BoardBalloonService.SESSION_AGE, request);
    }

    @PostMapping("/board/{boardId}/balloons/logout")
    public ResponseEntity<Result<Void>> runnerLogout(@PathVariable long boardId, HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.logout(boardId, token(boardId, request));
        return withCookie(boardId, "", Duration.ZERO, request);
    }

    @PostMapping("/board/{boardId}/balloons/{submissionId}/complete")
    public Result<Void> completeAsRunner(@PathVariable long boardId, @PathVariable long submissionId, HttpServletRequest request) {
        requireSameOrigin(request);
        balloons.complete(boardId, submissionId, token(boardId, request), false);
        return Result.success(null);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> error(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Result.error(exception.getStatusCode().value(), exception.getReason()));
    }

    private ResponseEntity<Result<Void>> withCookie(long boardId, String token, Duration maxAge, HttpServletRequest request) {
        var cookie = ResponseCookie.from(BoardBalloonService.cookieName(boardId), token).httpOnly(true)
                .secure(request.isSecure()).sameSite("Strict").path("/").maxAge(maxAge).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.SET_COOKIE, cookie.toString()).body(Result.success(null));
    }

    private static String token(long boardId, HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        String name = BoardBalloonService.cookieName(boardId);
        return Arrays.stream(cookies).filter(cookie -> name.equals(cookie.getName())).map(Cookie::getValue).findFirst().orElse(null);
    }

    static void requireSameOrigin(HttpServletRequest request) {
        String site = request.getHeader("Sec-Fetch-Site");
        if ("same-origin".equals(site) || "none".equals(site)) return;
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (site == null) {
            if (origin == null) return;
            try {
                URI uri = URI.create(origin);
                int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80;
                if (request.getScheme().equals(uri.getScheme()) && request.getServerName().equalsIgnoreCase(uri.getHost())
                        && request.getServerPort() == port) return;
            } catch (IllegalArgumentException ignored) {
                // Invalid Origin.
            }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请从本站页面提交此操作");
    }
}
