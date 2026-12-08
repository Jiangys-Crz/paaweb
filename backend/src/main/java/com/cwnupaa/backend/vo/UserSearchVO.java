package com.cwnupaa.backend.vo;

import lombok.Data;

/** Directory results omit identifiers used for login. Anonymous searches also omit the real name. */
@Data
public class UserSearchVO {
    private Long userId;
    private String userName;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private String realName;
    private Long avatarFileId;
    private String avatarUrl;
}
