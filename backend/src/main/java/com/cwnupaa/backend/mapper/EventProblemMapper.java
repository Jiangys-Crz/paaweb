package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.dto.ExternalBoardConfigDTO.ProblemConfig;
import com.cwnupaa.backend.entity.EventProblem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface EventProblemMapper extends BaseMapper<EventProblem> {
    @Select("""
            SELECT p.display_id, p.problem AS name, p.score, p.time_limit, p.memory_limit,
                   COALESCE(c.color, p.source_color) AS color
            FROM event_problem p
            LEFT JOIN external_board_balloon_color c
              ON c.board_id = p.board_id AND c.problem_relation_id = p.relation_id
            WHERE p.board_id = #{boardId} AND p.active = TRUE
            ORDER BY p.display_id
            """)
    List<ProblemConfig> selectActiveBoardProblems(@Param("boardId") Long boardId);
}
