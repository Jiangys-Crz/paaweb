package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.entity.Notice;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface NoticeMapper extends BaseMapper<Notice> {
    @Select(value = """
            UPDATE notice SET view_count = COALESCE(view_count, 0) + 1
            WHERE info_id = #{id}
            RETURNING *
            """, affectData = true)
    Notice incrementViewAndRead(Long id);
}
