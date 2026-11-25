package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.ExternalBoardService;
import com.cwnupaa.backend.service.ResolverPhotoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@RestController
@RequestMapping("/leaderboard/admin/{boardId}/resolver/capture")
public class ResolverCaptureController {
    private final ExternalBoardService boards;
    private final ResolverPhotoService photos;

    public ResolverCaptureController(ExternalBoardService boards, ResolverPhotoService photos) {
        this.boards = boards;
        this.photos = photos;
    }

    @GetMapping
    public ResponseEntity<Result<ExternalBoardService.CaptureRoster>> roster(@PathVariable Long boardId, HttpServletRequest request) {
        BoardExtrasController.requireSameOrigin(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(boards.captureRoster(boardId)));
    }

    public record SavedPhoto(String thumbnailUrl) {}

    @PostMapping(value = "/{participantId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<SavedPhoto> save(@PathVariable Long boardId, @PathVariable Long participantId,
                                   @RequestPart("file") MultipartFile file, HttpServletRequest request) throws IOException {
        BoardExtrasController.requireSameOrigin(request);
        return Result.success(new SavedPhoto(photos.saveCapture(boardId, participantId, file)));
    }

    @GetMapping("/thumbnails/{key}")
    public ResponseEntity<Resource> thumbnail(@PathVariable Long boardId, @PathVariable String key, HttpServletRequest request) {
        BoardExtrasController.requireSameOrigin(request);
        var file = photos.captureThumbnail(boardId, key);
        var type = file.getFileName().toString().endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type)
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(file));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> error(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Result.error(exception.getStatusCode().value(), exception.getReason()));
    }
}
