package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.BoardRatingRecalculation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/leaderboard/admin/boards/{boardId}/recalculate-rating")
public class BoardRatingRecalculationController {
    private final BoardRatingRecalculation rating;

    public BoardRatingRecalculationController(BoardRatingRecalculation rating) { this.rating = rating; }

    @PostMapping
    public Result<BoardRatingRecalculation.Result> recalculate(@PathVariable long boardId, HttpServletRequest request) {
        BoardExtrasController.requireSameOrigin(request);
        return Result.success(rating.recalculate(boardId));
    }
}
