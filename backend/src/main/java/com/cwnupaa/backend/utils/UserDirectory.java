package com.cwnupaa.backend.utils;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.vo.UserSearchVO;

import java.util.List;

/** Name/student-number lookups for signed-in user pickers. */
public final class UserDirectory {
    private UserDirectory() {}

    private static String pattern(String keyword) {
        return "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    public static void match(QueryWrapper<Users> query, String keyword) {
        query.apply("(real_name ILIKE {0} ESCAPE '!' OR number_id ILIKE {0} ESCAPE '!')", pattern(keyword.strip()));
    }

    public static List<UserSearchVO> search(UserMapper mapper, String keyword, int limit) {
        if (keyword == null) return List.of();
        String key = keyword.strip();
        if (key.isEmpty() || key.length() > 100) return List.of();
        return mapper.searchDirectory(key, pattern(key), limit).stream().map(user -> {
            UserSearchVO result = SecurityUtils.publicSearchUser(user);
            result.setRealName(user.getRealName());
            return result;
        }).toList();
    }
}
