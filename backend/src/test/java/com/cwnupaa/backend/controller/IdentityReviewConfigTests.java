package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.dto.IdentityReviewConfigDTO;
import com.cwnupaa.backend.entity.SysIntro;
import com.cwnupaa.backend.mapper.SysIntroMapper;
import com.cwnupaa.backend.service.SystemConfigService;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IdentityReviewConfigTests {
    private static final String ENDPOINT = "https://vision.example.com/v1/chat/completions";
    private final ObjectMapper json = new ObjectMapper();
    private final SysIntroMapper mapper = mock(SysIntroMapper.class);
    private final SystemConfigService service = new SystemConfigService(mapper, json);

    @BeforeEach
    void savedConfigExists() throws Exception {
        var row = new SysIntro();
        row.setContent(json.writeValueAsString(config(ENDPOINT, "existing-key", true)));
        when(mapper.selectOne(any())).thenReturn(row);
    }

    @Test
    void onlyBuiltInAdministratorCanReadRedactedSettings() {
        var controller = new SystemConfigController(service, null, null, json);
        var request = new MockHttpServletRequest();
        var user = new UserProfileVO();
        user.setUserAccount("delegate");
        user.setRole("stu_admin");
        user.setAccountStatus("normal");
        user.setPermissions(List.of("manage_sys"));
        request.setAttribute("user", user);
        assertThat(controller.getIdentityReview(request).getCode()).isEqualTo(403);
        assertThat(controller.saveIdentityReview(config(ENDPOINT, "attempted-key", true), request).getCode()).isEqualTo(403);

        user.setRole("super_admin");
        user.setUserAccount("admin");
        var response = controller.getIdentityReview(request).getData();
        assertThat(response.isHasApiKey()).isTrue();
        assertThat(response.getApiKey()).isNull();
        assertThat(new SysIntroController().getIntro(SystemConfigService.IDENTITY_REVIEW_CATEGORY).getCode()).isNotEqualTo(200);
    }

    @Test
    void emptyKeyIsReusedOnlyForTheSameEndpoint() {
        var sameEndpoint = config(ENDPOINT, " ", true);
        service.saveIdentityReviewConfig(sameEndpoint, 1L);
        assertThat(sameEndpoint.getApiKey()).isEqualTo("existing-key");

        var otherEndpoint = config("https://other.example.com/v1/chat/completions", null, true);
        assertThatThrownBy(() -> service.saveIdentityReviewConfig(otherEndpoint, 1L))
                .isInstanceOf(IllegalArgumentException.class);

        otherEndpoint.setEnabled(false);
        service.saveIdentityReviewConfig(otherEndpoint, 1L);
        assertThat(otherEndpoint.getApiKey()).isNull();
        assertThat(otherEndpoint.isHasApiKey()).isFalse();
    }

    @Test
    void rejectsEndpointsThatCouldLeakCredentialsInTheUrlOrTransport() {
        for (String endpoint : List.of("http://vision.example.com/v1/chat/completions",
                "https://secret@vision.example.com/v1/chat/completions", ENDPOINT + "?key=secret")) {
            assertThatThrownBy(() -> service.saveIdentityReviewConfig(config(endpoint, "key", true), 1L))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("secret");
        }
    }

    private IdentityReviewConfigDTO config(String endpoint, String key, boolean enabled) {
        var config = new IdentityReviewConfigDTO();
        config.setEndpoint(endpoint);
        config.setApiKey(key);
        config.setModel("vision-model");
        config.setEnabled(enabled);
        return config;
    }
}
