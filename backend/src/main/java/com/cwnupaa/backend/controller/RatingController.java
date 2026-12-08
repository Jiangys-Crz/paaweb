package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.vo.RatingContestHistoryVO;
import com.cwnupaa.backend.vo.RatingBadgeVO;
import com.cwnupaa.backend.entity.Term;
import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import com.cwnupaa.backend.mapper.TermMapper;
import com.cwnupaa.backend.service.RatingService;
import com.cwnupaa.backend.vo.LeaderboardVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/rating")
public class RatingController {

    @Autowired
    private RatingService ratingService;

    @Autowired
    private TermMapper termMapper;
    @Autowired
    private RatingCompositionMapper ratings;

    @GetMapping("/leaderboard")
    public Result<List<LeaderboardVO>> getLeaderboard(@RequestParam(required = false) Long termId) {
        return Result.success(ratingService.getLeaderboard(termId));
    }

    @GetMapping("/terms")
    public Result<List<Term>> getTerms() {
        return Result.success(termMapper.selectList(new QueryWrapper<Term>().orderByDesc("start_time")));
    }

    @PostMapping("/admin/settle-contest/{eventId}")
    public Result<String> settleContest(@PathVariable Long eventId) {
        ratingService.settleContestRating(eventId);
        return Result.success("结算成功");
    }

    @PostMapping("/admin/settle-daily-practice")
    public Result<String> settlePractice() {
        ratingService.refreshAllRatings();
        return Result.success("全量刷新触发成功");
    }

    @GetMapping("/history")
    public Result<List<RatingContestHistoryVO>> history(@RequestParam long userId) {
        return Result.success(ratings.selectHistory(userId));
    }

    @GetMapping("/badges")
    public Result<List<RatingBadgeVO>> badges(@RequestParam List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id <= 0))
            return Result.error("每次请查询 1 至 100 个有效的站内用户 ID");
        return Result.success(ratings.selectBadges(ids.stream().distinct().toList()));
    }
}
