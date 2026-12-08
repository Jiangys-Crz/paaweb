package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.ExternalBoardRatingStaffService;
import com.cwnupaa.backend.service.ExternalBoardRatingStaffService.Assignments;
import com.cwnupaa.backend.service.ExternalBoardRatingStaffService.Settings;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/leaderboard/admin/boards/{boardId}/rating-staff")
public class ExternalBoardRatingStaffController {
    private final ExternalBoardRatingStaffService staff;

    public ExternalBoardRatingStaffController(ExternalBoardRatingStaffService staff) {
        this.staff = staff;
    }

    @GetMapping
    public ResponseEntity<Result<Settings>> get(@PathVariable long boardId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(staff.get(boardId)));
    }

    @PutMapping
    public Result<Settings> update(@PathVariable long boardId, @RequestBody Assignments assignments, HttpServletRequest request) {
        BoardExtrasController.requireSameOrigin(request);
        return Result.success(staff.update(boardId, assignments));
    }
}
