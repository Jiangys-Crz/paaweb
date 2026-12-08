package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.vo.PublicUserProfileVO;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class QqAvatarPreferenceTests {
    @Test void optionalNumberAndUploadedPhotoCanBeEditedIndependently() {
        Users user=new Users();
        user.setUserId(8L);
        user.setAvatarFileId(98L);
        assertThat(QqAvatarService.apply(user,"",null)).isNull();
        assertThat(QqAvatarService.url(user)).isEqualTo("/api/file/image/98");
        assertThat(QqAvatarService.apply(user,"234567899","qq")).isNull();
        assertThat(QqAvatarService.url(user)).isEqualTo("/api/user/qq-avatar/8");
        assertThat(QqAvatarService.apply(user,"234567800",null)).isNull();
        assertThat(user.getAvatarSource()).isEqualTo("qq");
        assertThat(user.getQqNumber()).isEqualTo("234567800");
        assertThat(QqAvatarService.apply(user,"https://other.invalid/avatar",null)).isNotNull();
        assertThat(QqAvatarService.apply(user,null,"upload")).isNull();
        assertThat(user.getQqNumber()).isEqualTo("234567800");
        assertThat(QqAvatarService.apply(user,"",null)).isNull();
        assertThat(user.getQqNumber()).isEmpty();
        assertThat(QqAvatarService.url(user)).isEqualTo("/api/file/image/98");
        assertThat(QqAvatarService.apply(user,null,"qq")).isNotNull();
    }

    @Test void accountNumberOnlySerializesInThePrivateProfile() throws Exception {
        var json = new ObjectMapper();
        var user = json.readValue("{\"qqNumber\":\"234567899\",\"avatarSource\":\"qq\"}",Users.class);
        assertThat(user.getQqNumber()).isEqualTo("234567899");
        assertThat(json.valueToTree(user).has("qqNumber")).isFalse();
        assertThat(json.valueToTree(new PublicUserProfileVO()).has("qqNumber")).isFalse();
        var privateProfile=new UserProfileVO();
        privateProfile.setQqNumber(user.getQqNumber());
        assertThat(json.valueToTree(privateProfile).path("qqNumber").asText()).isEqualTo(user.getQqNumber());
    }
}
