package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.OjPlatform;
import com.cwnupaa.backend.entity.OjPracticeRecord;
import com.cwnupaa.backend.mapper.OjPlatformMapper;
import com.cwnupaa.backend.mapper.OjPracticeRecordMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TrackerDashboardTests {
    @Test
    void derivesChartsAndHeatmapsFromOnlyTheThreeRequiredColumns() {
        var platforms = mock(OjPlatformMapper.class);
        var records = mock(OjPracticeRecordMapper.class);
        var platform = new OjPlatform();
        platform.setOjId(2L);
        platform.setOjName("AtCoder");
        when(platforms.selectList(null)).thenReturn(List.of(platform));
        var today = LocalDate.now(TrackerService.TRACKER_ZONE);
        var recent = today.minusDays(2);
        var unknown = today.minusDays(12);
        when(records.selectList(any())).thenAnswer(call -> {
            QueryWrapper<?> query = call.getArgument(0);
            assertThat(query.getSqlSelect().split(",")).containsExactlyInAnyOrder("source_id", "ac_time", "problem_difficulty");
            return List.of(solve(recent, "1200"), solve(recent, "*1800"), solve(unknown, null),
                    solve(today.minusDays(40), "2200.0"), solve(today.minusYears(6), "3000"));
        });
        var service = new TrackerService(null, records, platforms, null, null);
        var dashboard = service.getDashboardStats(7L);
        assertThat(dashboard.getTotalSolved()).isEqualTo(5);
        assertThat(dashboard.getLast7DaysSolved()).isEqualTo(2);
        assertThat(dashboard.getLast30DaysSolved()).isEqualTo(3);
        assertThat(dashboard.getLastYearSolved()).isEqualTo(4);
        assertThat(dashboard.getPlatformStats()).singleElement().satisfies(stat -> {
            assertThat(stat.getName()).isEqualTo("AtCoder");
            assertThat(stat.getCount()).isEqualTo(5);
        });
        assertThat(dashboard.getScope7Days().getDifficultyDistribution()).containsExactly(0, 0, 1, 0, 1, 0, 0, 0, 0, 0);
        assertThat(dashboard.getDailyHeatmap()).hasSize(3).contains(List.of(recent.toString(), 2), List.of(unknown.toString(), 1));
        assertThat(dashboard.getMaxDifficultyHeatmap()).hasSize(2).contains(List.of(recent.toString(), 1800));
        verify(records).selectList(any());
    }

    private static OjPracticeRecord solve(LocalDate day, String difficulty) {
        var result = new OjPracticeRecord();
        result.setSourceId(2L);
        result.setAcTime(day.atStartOfDay());
        result.setProblemDifficulty(difficulty);
        return result;
    }
}
