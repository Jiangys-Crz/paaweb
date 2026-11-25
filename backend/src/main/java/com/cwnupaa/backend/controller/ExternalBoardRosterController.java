package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.ExternalBoardRosterService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/leaderboard/admin/{boardId}/roster")
public class ExternalBoardRosterController {
    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final ExternalBoardRosterService roster;

    public ExternalBoardRosterController(ExternalBoardRosterService roster) {
        this.roster = roster;
    }

    @GetMapping
    public Result<ExternalBoardRosterService.Stats> list(@PathVariable Long boardId) {
        return Result.success(roster.stats(boardId));
    }

    public record TeamType(@NotNull Boolean isGirl, @NotNull Boolean isStar) {}

    @PutMapping("/{itemId}/type")
    public Result<String> updateTeamType(@PathVariable Long boardId, @PathVariable long itemId,
                                         @Valid @RequestBody TeamType type) {
        roster.updateTeamType(boardId, itemId, type.isGirl(), type.isStar());
        return Result.success("队伍参赛类型已更新");
    }

    @GetMapping("/participants")
    public Result<List<ExternalBoardRosterService.Participant>> participants(@PathVariable Long boardId) {
        return Result.success(roster.list(boardId));
    }

    @DeleteMapping("/participants/{participantId}")
    public Result<Void> delete(@PathVariable Long boardId, @PathVariable Long participantId) {
        roster.delete(boardId, participantId);
        return Result.success(null);
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template(@PathVariable Long boardId, @RequestParam String type) {
        byte[] contents = roster.template(boardId, type);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("external-board-" + type + ".xlsx").build().toString())
                .body(contents);
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<ExternalBoardRosterService.ImportResult> importRoster(@PathVariable Long boardId, @RequestParam String type,
                                                                        @RequestPart("file") MultipartFile file) {
        return Result.success(roster.importRoster(boardId, type, file));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> validationFailure(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Result.error(error.getStatusCode().value(), error.getReason()));
    }
}
