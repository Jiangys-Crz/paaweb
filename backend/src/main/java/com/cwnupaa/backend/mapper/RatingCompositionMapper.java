package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.entity.RatingComposition;
import com.cwnupaa.backend.vo.LeaderboardVO;
import com.cwnupaa.backend.vo.RatingBadgeVO;
import com.cwnupaa.backend.vo.RatingContestHistoryVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RatingCompositionMapper extends BaseMapper<RatingComposition> {
    @Select("""
            SELECT COUNT(*) + 1 FROM rating_composition WHERE rated_count > 0
              AND (rating_all > #{rating} OR (rating_all = #{rating} AND user_id < #{userId}))
            """)
    Integer getRank(@Param("rating") int rating, @Param("userId") long userId);

    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('rating:refresh-all', 0))")
    Integer lockRatingRefresh();

    @Select("""
            SELECT row_number() OVER (ORDER BY r.rating_all DESC,r.user_id) AS rank,
                   r.user_id, r.rating_all, r.rating_all AS rating_contest, r.max_rating, r.rated_count,
                   u.user_name AS nickname, u.real_name, u.role, u.introduce AS bio,
                   CASE WHEN u.avatar_source='qq' AND NULLIF(u.qq_number,'') IS NOT NULL
                        THEN '/api/user/qq-avatar/' || u.user_id ELSE '/api/file/preview/' || u.avatar_file_id END AS avatar
            FROM rating_composition r JOIN users u ON r.user_id=u.user_id
            WHERE r.rated_count > 0 AND r.rating_all > 0
            ORDER BY r.rating_all DESC, r.user_id
            """)
    List<LeaderboardVO> selectLeaderboard(@Param("termId") Long ignoredTerm);

    @Select("""
            SELECT board_id, contest_name, ended_at AS date, contest_rank AS rank, participants,
                   old_rating, new_rating, max_rating, group_name FROM rating_board_result
            WHERE user_id=#{userId} ORDER BY ended_at,board_id
            """)
    List<RatingContestHistoryVO> selectHistory(@Param("userId") long userId);

    @Select("""
            <script>
            SELECT u.user_id, COALESCE(r.rating_all,0) AS rating, COALESCE(r.rated_count,0) AS rated_count, u.role
            FROM users u LEFT JOIN rating_composition r ON r.user_id=u.user_id
            WHERE u.user_id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<RatingBadgeVO> selectBadges(@Param("ids") List<Long> ids);
}
