package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.entity.ExternalBoard;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ExternalBoardMapper extends BaseMapper<ExternalBoard> {
    @Select("SELECT DISTINCT user_id FROM external_board_rating_staff WHERE board_id = #{boardId}")
    List<Long> ratingStaffUserIds(@Param("boardId") Long boardId);

    @Select("SELECT * FROM external_board WHERE board_id = #{boardId} FOR UPDATE")
    ExternalBoard lockById(@Param("boardId") Long boardId);
}
