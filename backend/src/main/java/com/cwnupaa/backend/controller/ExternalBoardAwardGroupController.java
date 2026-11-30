package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.AdminGroup;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.EditableParticipant;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.GroupRequest;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.MemberChanges;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/leaderboard/admin/{boardId}/award-groups")
public class ExternalBoardAwardGroupController {
    private final ExternalBoardAwardGroupService groups;

    public ExternalBoardAwardGroupController(ExternalBoardAwardGroupService groups) {
        this.groups = groups;
    }

    @GetMapping
    public Result<List<AdminGroup>> list(@PathVariable Long boardId) {
        return Result.success(groups.list(boardId));
    }

    @PostMapping
    public Result<AdminGroup> create(@PathVariable Long boardId, @RequestBody GroupRequest request) {
        return Result.success(groups.create(boardId, request));
    }

    @PutMapping("/{groupId}")
    public Result<AdminGroup> update(@PathVariable Long boardId, @PathVariable Long groupId, @RequestBody GroupRequest request) {
        return Result.success(groups.update(boardId, groupId, request));
    }

    @DeleteMapping("/{groupId}")
    public Result<String> delete(@PathVariable Long boardId, @PathVariable Long groupId) {
        groups.delete(boardId, groupId);
        return Result.success("评奖组别已删除");
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template(@PathVariable Long boardId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("外榜评奖组别成员导入模板.xlsx", StandardCharsets.UTF_8).build().toString())
                .body(groups.template(boardId));
    }

    @PostMapping(path = "/{groupId}/members", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<AdminGroup> upload(@PathVariable Long boardId, @PathVariable Long groupId,
                                     @RequestPart("file") MultipartFile file) {
        return Result.success(groups.replaceMembers(boardId, groupId, file));
    }

    @GetMapping("/{groupId}/members")
    public ResponseEntity<Result<List<EditableParticipant>>> members(@PathVariable Long boardId, @PathVariable Long groupId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(groups.editableMembers(boardId, groupId)));
    }

    @PostMapping(path = "/{groupId}/members", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<AdminGroup> editMembers(@PathVariable Long boardId, @PathVariable Long groupId,
            @RequestBody MemberChanges changes, HttpServletRequest request) {
        BoardExtrasController.requireSameOrigin(request);
        return Result.success(groups.editMembers(boardId, groupId, changes));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<String>> requestError(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode())
                .body(Result.error(exception.getStatusCode().value(), exception.getReason()));
    }
}
