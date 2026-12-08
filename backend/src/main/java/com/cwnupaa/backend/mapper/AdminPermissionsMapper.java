package com.cwnupaa.backend.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cwnupaa.backend.entity.AdminPermissions;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AdminPermissionsMapper extends BaseMapper<AdminPermissions> {
    record DepartmentPermissionScope(String term, String permissions) { }

    record DepartmentPermissionSource(String department, String policyJson) { }

    @Select("SELECT MAX(term) FROM association_member")
    String selectLatestAssociationTerm();

    @ConstructorArgs({@Arg(column = "term", javaType = String.class), @Arg(column = "permissions", javaType = String.class)})
    @Select("SELECT term, permissions FROM association_department_permission WHERE id = 1")
    DepartmentPermissionScope selectDepartmentPermissionScope();

    @ConstructorArgs({@Arg(column = "term", javaType = String.class), @Arg(column = "permissions", javaType = String.class)})
    @Select("SELECT term, permissions FROM association_department_permission WHERE id = 1 FOR UPDATE")
    DepartmentPermissionScope lockDepartmentPermissionScope();

    @Update("UPDATE association_department_permission SET term = #{term,jdbcType=VARCHAR}, permissions = #{permissions} WHERE id = 1")
    int updateDepartmentPermissionScope(@Param("term") String term, @Param("permissions") String permissions);

    @ConstructorArgs({@Arg(column = "department", javaType = String.class), @Arg(column = "policy_json", javaType = String.class)})
    @Select("""
            SELECT DISTINCT member.department, scope.permissions AS policy_json
              FROM association_member member
              LEFT JOIN association_department_permission scope ON scope.id = 1 AND scope.term = member.term
             WHERE member.user_id = #{userId}
               AND member.term = (SELECT MAX(term) FROM association_member)
             ORDER BY member.department
            """)
    List<DepartmentPermissionSource> selectCurrentDepartmentSources(@Param("userId") Long userId);
}
