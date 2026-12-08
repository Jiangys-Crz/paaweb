package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.service.BoardBalloonService;
import com.cwnupaa.backend.service.BoardReactionService;
import com.cwnupaa.backend.service.ExternalBoardService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BoardBalloonAccessTests {
    @Test
    void adminFilterAndAssignmentKeepTheStableCollegeKey() throws Exception {
        var service = mock(BoardBalloonService.class);
        when(service.adminSnapshot(9, "school:12")).thenReturn(new BoardBalloonService.AdminSnapshot(
                "正式赛", List.of(), List.of(), List.of(new BoardBalloonService.Task(
                        41L, "A", "获奖队", "张同学", "A01", null, null, "", "PENDING", "计算机学院", "school:12")),
                "school", List.of(new BoardBalloonService.OrganizationOption("school:12", "甲大学 · 计算机学院"),
                        new BoardBalloonService.OrganizationOption("school:13", "乙大学 · 计算机学院")), 1));
        var mvc = MockMvcBuilders.standaloneSetup(new BoardExtrasController(
                mock(ExternalBoardService.class), mock(BoardReactionService.class), service)).build();

        mvc.perform(get("/leaderboard/admin/9/balloons").param("organization", "school:12"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.organizationDisplay").value("school"))
                .andExpect(jsonPath("$.data.organizations[1].value").value("school:13"))
                .andExpect(jsonPath("$.data.tasks[0].organizationKey").value("school:12"))
                .andExpect(jsonPath("$.data.tasks[0].recipientName").value("张同学"))
                .andExpect(jsonPath("$.data.tasks[0].seatNumber").value("A01"))
                .andExpect(jsonPath("$.data.pendingCount").value(1));
        mvc.perform(post("/leaderboard/admin/9/balloons/41/assign")
                        .header("Sec-Fetch-Site", "same-origin").contentType("application/json")
                        .content("{\"runnerId\":5,\"organization\":\"school:12\"}"))
                .andExpect(status().isOk());
        verify(service).assign(9L, 41L, 5L, "school:12");
        mvc.perform(post("/leaderboard/admin/9/balloons/42/assign")
                        .header("Sec-Fetch-Site", "same-origin").contentType("application/json")
                        .content("{\"runnerId\":5}"))
                .andExpect(status().isOk());
        verify(service).assign(9L, 42L, 5L, null);
    }

    @Test
    void runnerRouteUsesOnlyItsBoardCookieAndLoginCreatesIndependentSession() throws Exception {
        var service = mock(BoardBalloonService.class);
        when(service.runnerSnapshot(9, null)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        when(service.runnerSnapshot(9, "runner-token")).thenReturn(new BoardBalloonService.RunnerSnapshot(
                "正式赛", new BoardBalloonService.Runner(1, "runner", "分发员"), List.of()));
        when(service.login(eq(9L), eq("runner"), eq("secret"), anyString())).thenReturn("runner-token");
        var mvc = MockMvcBuilders.standaloneSetup(new BoardExtrasController(
                mock(ExternalBoardService.class), mock(BoardReactionService.class), service)).build();

        mvc.perform(get("/board/9/balloons").cookie(new Cookie("JSESSIONID", "association"),
                new Cookie("board_balloon_8", "other-board")))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/board/9/balloons/login").secure(true).contentType("application/json")
                        .content("{\"username\":\"runner\",\"password\":\"secret\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(containsString("board_balloon_9=runner-token"),
                        containsString("HttpOnly"), containsString("Secure"), containsString("SameSite=Strict"),
                        not(containsString("JSESSIONID")))));
        mvc.perform(get("/board/9/balloons").cookie(new Cookie("board_balloon_9", "runner-token")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.runner.username").value("runner"));

        mvc.perform(post("/board/9/balloons/41/complete").header("Sec-Fetch-Site", "cross-site")
                        .cookie(new Cookie("board_balloon_9", "runner-token")))
                .andExpect(status().isForbidden());
        verify(service, never()).complete(anyLong(), anyLong(), any(), anyBoolean());
        mvc.perform(post("/board/9/balloons/41/complete").header("Sec-Fetch-Site", "same-origin")
                        .cookie(new Cookie("board_balloon_9", "runner-token")))
                .andExpect(status().isOk());
        verify(service).complete(9, 41, "runner-token", false);
    }
}
