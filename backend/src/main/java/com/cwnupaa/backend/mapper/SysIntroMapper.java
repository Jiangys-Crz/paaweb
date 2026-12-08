package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.entity.SysIntro;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysIntroMapper extends BaseMapper<SysIntro> {
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('system-config:identity-review', 0))")
    int lockIdentityReviewConfig();

    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('public-intro:' || #{category}, 0))")
    int lockPublicCategory(@Param("category") String category);
}
