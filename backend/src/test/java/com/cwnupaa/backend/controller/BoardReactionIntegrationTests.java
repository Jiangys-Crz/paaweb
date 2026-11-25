package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.entity.SubmitRecord;
import com.cwnupaa.backend.mapper.EventMapper;
import com.cwnupaa.backend.mapper.EventProblemMapper;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import com.cwnupaa.backend.mapper.SubmitRecordMapper;
import com.cwnupaa.backend.service.BoardBalloonService;
import com.cwnupaa.backend.service.BoardReactionService;
import com.cwnupaa.backend.service.ExternalBoardService;
import com.cwnupaa.backend.support.ExternalBoardFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BoardReactionIntegrationTests {
    private static final String RID = "sub_11111111-1111-4111-8111-111111111111";
    private static final String NOVA_ID = "22222222-2222-4222-8222-222222222222";
    private static final String HYDRO_ID = "abcd1234567890abcd123456";
    private static final String LEGACY_ID = "c123456789012345678901234";
    private static final byte[] VIDEO = {0, 0, 0, 12, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4};
    private static final String MEDIA = "/leaderboard/7/reactions/10";
    private static final String UPLOAD = "/leaderboard/admin/7/reactions";

    @TempDir Path uploads;
    private BoardReactionService reactions;
    private MockMvc mvc;
    private Event event;
    private NamedParameterJdbcTemplate jdbc;
    private SubmitRecordMapper submissions;

    @BeforeEach
    void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new NamedParameterJdbcTemplate(source);
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE submit_record (submit_record_id BIGINT PRIMARY KEY, board_id BIGINT, rid VARCHAR(200));
                CREATE TABLE external_board_reaction (submission_id BIGINT PRIMARY KEY REFERENCES submit_record(submit_record_id), object_id UUID NOT NULL);
                """);
        jdbc.update("INSERT INTO submit_record VALUES (10, 7, :rid), (20, 8, :rid), (21, 8, 'other-board'), (11, 7, 'second')", Map.of("rid", RID));
        var boardMapper = mock(ExternalBoardMapper.class);
        when(boardMapper.selectById(anyLong())).thenReturn(new ExternalBoard());
        when(boardMapper.lockById(anyLong())).thenReturn(new ExternalBoard());
        reactions = new BoardReactionService(jdbc, boardMapper, new DataSourceTransactionManager(source), uploads.toString(), 1_048_576);

        var events = mock(EventMapper.class);
        var boards = new ExternalBoardService();
        ReflectionTestUtils.setField(boards, "eventMapper", events);
        ExternalBoardFixtures.attach(boards, events);
        submissions = mock(SubmitRecordMapper.class);
        ReflectionTestUtils.setField(boards, "submitRecordMapper", submissions);
        ReflectionTestUtils.setField(boards, "eventProblemMapper", mock(EventProblemMapper.class));
        ReflectionTestUtils.setField(boards, "boardReactionService", reactions);

        event = new Event();
        event.setExternalOpen(true);
        event.setUnfrozen(true);
        event.setEventEnd(LocalDateTime.now().minusDays(1));
        when(events.selectById(7L)).thenReturn(event);
        SubmitRecord submission = new SubmitRecord();
        submission.setRid(RID);
        submission.setSubmitRecordId(10L);
        submission.setProblemId("A");
        submission.setSubmitTime(event.getEventEnd().minusHours(2));
        when(submissions.selectOne(any())).thenReturn(submission);
        doAnswer(call -> {
            var page = call.<Page<SubmitRecord>>getArgument(0);
            page.setRecords(List.of(submission));
            return page;
        }).when(submissions).selectPage(any(), any());

        var boardController = new ExternalBoardController();
        ReflectionTestUtils.setField(boardController, "externalBoardService", boards);
        mvc = MockMvcBuilders.standaloneSetup(boardController,
                new BoardExtrasController(boards, reactions, mock(BoardBalloonService.class))).build();
    }

    @Test
    void matchesRawRidOnlyOnSelectedBoardAndSupportsRangesAndDownload() throws Exception {
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(RID, VIDEO, "other-board", VIDEO))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(1))
                .andExpect(jsonPath("$.data.unmatchedExamples[0]").value("other-board"));
        assertThat(reactions.available(List.of(10L, 20L, 21L))).containsExactly(10L);
        mvc.perform(get("/leaderboard/submissions/7")).andExpect(jsonPath("$.data.records[0].hasReaction").value(true));
        mvc.perform(get(MEDIA).header("Range", "bytes=4-7"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 4-7/" + VIDEO.length))
                .andExpect(content().bytes(Arrays.copyOfRange(VIDEO, 4, 8)));
        mvc.perform(get(MEDIA).param("download", "true"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString(RID + ".mp4")))
                .andExpect(content().bytes(VIDEO));
        mvc.perform(get("/leaderboard/7/reactions/20")).andExpect(status().isNotFound());
        event.setUnfrozen(false);
        mvc.perform(get(MEDIA)).andExpect(status().isForbidden());
        mvc.perform(get("/leaderboard/submissions/7")).andExpect(jsonPath("$.data.records[0].hasReaction").value(false));
        event.setUnfrozen(true);
        event.setActualEndTime(LocalDateTime.now().plusDays(1));
        mvc.perform(get(MEDIA)).andExpect(status().isForbidden());
        event.setActualEndTime(null);
        event.setExternalOpen(false);
        mvc.perform(get(MEDIA)).andExpect(status().isForbidden());
    }

    @Test
    void invalidZipKeepsPreviousVideoAndValidRetryReplacesIt() throws Exception {
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(RID, VIDEO))))
                .andExpect(status().isOk());
        var previous = reactions.video(7, 10).getFile().toPath();
        byte[] replacement = VIDEO.clone();
        replacement[15] = 9;
        var mixed = new LinkedHashMap<String, byte[]>();
        mixed.put(RID, replacement);
        mixed.put("second", new byte[12]);
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(mixed))).andExpect(status().isBadRequest());
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of("../" + RID, VIDEO))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MEDIA)).andExpect(content().bytes(VIDEO));
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(RID, replacement))))
                .andExpect(jsonPath("$.data.replaced").value(1));
        assertThat(previous).doesNotExist();
        mvc.perform(get(MEDIA)).andExpect(content().bytes(replacement));
    }

    @Test
    void importsUnmodifiedProctoringExportsAcrossSources() throws Exception {
        String novaRid = "novajudge:exam-a:" + NOVA_ID;
        insert(12, 7, novaRid);
        insert(13, 7, "hydro:exam-b:0123456789abcdef:" + HYDRO_ID);
        insert(14, 7, "proctor:" + LEGACY_ID);
        insert(22, 8, "novajudge:another-exam:" + NOVA_ID);

        mvc.perform(post(UPLOAD).contentType("application/zip")
                        .content(zip(Map.of(NOVA_ID, VIDEO, HYDRO_ID, VIDEO, LEGACY_ID, VIDEO, RID, VIDEO))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(4))
                .andExpect(jsonPath("$.data.unmatched").value(0));
        assertThat(reactions.available(List.of(10L, 12L, 13L, 14L, 22L))).containsExactlyInAnyOrder(10L, 12L, 13L, 14L);
        var submission = new SubmitRecord();
        submission.setRid(novaRid);
        when(submissions.selectOne(any())).thenReturn(submission);
        mvc.perform(get("/leaderboard/7/reactions/12").param("download", "true"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString(NOVA_ID + ".mp4")))
                .andExpect(content().bytes(VIDEO));
    }

    @Test
    void rejectsAmbiguousOriginalIdsAndAcceptsExplicitRid() throws Exception {
        String first = "novajudge:exam-a:" + NOVA_ID;
        insert(12, 7, first);
        insert(13, 7, "novajudge:exam-b:" + NOVA_ID);
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(NOVA_ID, VIDEO, RID, VIDEO))))
                .andExpect(status().isConflict());
        assertThat(reactions.available(List.of(10L, 12L, 13L))).isEmpty();
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(first, VIDEO))))
                .andExpect(jsonPath("$.data.imported").value(1));
        assertThat(reactions.available(List.of(12L, 13L))).containsExactly(12L);

        insert(14, 7, "proctor:" + RID);
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(RID, VIDEO))))
                .andExpect(status().isConflict());
        assertThat(reactions.available(List.of(10L, 14L))).isEmpty();
    }

    @Test
    void rejectsArchiveWithTwoEntriesForOneSubmission() throws Exception {
        String stored = "proctor:" + LEGACY_ID;
        insert(14, 7, stored);
        mvc.perform(post(UPLOAD).contentType("application/zip").content(zip(Map.of(stored, VIDEO, LEGACY_ID, VIDEO))))
                .andExpect(status().isBadRequest());
        assertThat(reactions.available(List.of(14L))).isEmpty();
    }

    private void insert(long submissionId, long boardId, String rid) {
        jdbc.update("INSERT INTO submit_record VALUES (:submission, :board, :rid)",
                Map.of("submission", submissionId, "board", boardId, "rid", rid));
    }

    private byte[] zip(Map<String, byte[]> files) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey() + ".mp4"));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
