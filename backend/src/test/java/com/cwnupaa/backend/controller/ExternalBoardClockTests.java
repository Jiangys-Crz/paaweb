package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.config.LoginInterceptor;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ExternalBoardClockTests {
    @Test void clockIsUncachedAndNeedsNoBoardOrSessionLookup() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ExternalBoardController())
                .addInterceptors(new LoginInterceptor()).build();
        var authenticated = new MockHttpSession();
        authenticated.setAttribute("user", new UserProfileVO());
        for (var request : java.util.List.of(get("/leaderboard/time"), get("/leaderboard/time").session(authenticated))) {
            long before = System.currentTimeMillis();
            var response = mvc.perform(request).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.code").value(200)).andReturn().getResponse();
            var timestamp = new ObjectMapper().readTree(response.getContentAsByteArray()).path("data");
            assertThat(timestamp.isIntegralNumber()).isTrue();
            assertThat(timestamp.longValue()).isBetween(before, System.currentTimeMillis());
        }
        mvc.perform(get("/leaderboard/admin/boards")).andExpect(status().isUnauthorized());
    }
}
