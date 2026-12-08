package com.cwnupaa.backend.service;

import com.cwnupaa.backend.controller.BoardRatingRecalculationController;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.mapper.RatingCompositionMapper;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongFunction;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BoardRatingRecalculationTests {
    @Test void rejectsCrossOriginPostsAndReturnsTheServiceOutcome() {
        var service=mock(BoardRatingRecalculation.class);
        var api=new BoardRatingRecalculationController(service);
        var request=new MockHttpServletRequest("POST","/leaderboard/admin/boards/20/recalculate-rating");
        request.addHeader("Sec-Fetch-Site","cross-site");
        assertThatThrownBy(()->api.recalculate(20,request)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(service);
        var result = new BoardRatingRecalculation.Result(20,false,"尚未结束",0,0);
        when(service.recalculate(20)).thenReturn(result);
        assertThat(api.recalculate(20,new MockHttpServletRequest()).getData()).isSameAs(result);
    }

    @Test @EnabledIfSystemProperty(named="rating.audit.url",matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres")
    void matchesFullReplayAcrossDependenciesReschedulingAndRetractions() {
        RatingRefreshPersistenceTests.withLocalDatabase(this::verifyReplay);
    }

    private void verifyReplay(DriverManagerDataSource data) {
        var jdbc=RatingRefreshPersistenceTests.schema(data);
        jdbc.update("INSERT INTO users(user_id) SELECT generate_series(1,35)");
        for (int id: List.of(10,19,20,21,30,40,50,60)) {
            // 19,20,21 share a timestamp; only 21 follows the target.
            int day=id<19 ? 1 : id<=21 ? 2 : id/10;
            jdbc.update("""
                INSERT INTO external_board VALUES(?,null,?,true,true,timestamp '2025-01-01',
                    timestamp '2025-02-01'+(? * interval '1 day'))
                """,id,"场次"+id,day);
        }
        jdbc.update("UPDATE external_board SET rating_enabled=false WHERE board_id=50");
        jdbc.update("UPDATE external_board SET actual_end_time=now()+interval '1 day' WHERE board_id=60");
        var boards=mock(ExternalBoardService.class);
        Map<Long,List<RankItemVO>> results=new HashMap<>();
        Map<Long,Event> events=new HashMap<>();
        for (long id: List.of(10L,19L,20L,21L,30L,40L,50L,60L)) {
            var e=new Event(); e.setType(id==20?"GPLT":"XCPC"); e.setIsTeam(0); events.put(id,e);
            when(boards.boardEvent(id)).thenReturn(e);
            long start=id==30?21:id==40?9:id==21?5:1;
            int size=id==20?10:6;
            results.put(id,rows(start,size,id==20));
        }
        when(boards.ratingRows(anyLong(),any())).thenAnswer(invocation->results.get(invocation.<Long>getArgument(0)));
        var mapper = mock(RatingCompositionMapper.class);
        when(mapper.lockRatingRefresh()).thenAnswer(invocation->jdbc.queryForObject(
                "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('rating:refresh-all',0))",Integer.class));
        var engine = new RatingService(boards,new ExternalBoardRatingIdentities(jdbc),mapper,jdbc);
        var targeted=new BoardRatingRecalculation(jdbc,engine,mapper);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(data));
        Runnable full=()->tx.executeWithoutResult(status->engine.refreshAllRatings());
        LongFunction<BoardRatingRecalculation.Result> run=id->tx.execute(status->targeted.recalculate(id));
        full.run();
        assertThat(run.apply(50).processed()).isFalse();
        assertThat(run.apply(60).message()).contains("尚未结束");
        assertThatThrownBy(()->run.apply(900)).isInstanceOf(ResponseStatusException.class);
        jdbc.update("UPDATE external_board SET rating_enabled=true WHERE board_id=50");
        var prefix=versions(jdbc,"board_id IN (10,19,30)");
        var independent=jdbc.queryForList("SELECT xmin::text FROM rating_composition WHERE user_id BETWEEN 21 AND 26 ORDER BY user_id",String.class);
        results.get(20L).getFirst().setTotalScore(50);
        results.get(20L).getLast().setTotalScore(1);
        clearInvocations(boards);
        var change=run.apply(20);
        assertThat(change.processed()).isTrue();
        assertThat(change.userEntries()).isEqualTo(10);
        assertThat(change.downstreamBoards()).isEqualTo(2);
        assertThat(versions(jdbc,"board_id IN (10,19,30)")).isEqualTo(prefix);
        assertThat(jdbc.queryForList("SELECT xmin::text FROM rating_composition WHERE user_id BETWEEN 21 AND 26 ORDER BY user_id",String.class)).isEqualTo(independent);
        for(long id:List.of(10L,19L,30L,50L,60L)) verify(boards,never()).boardEvent(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rating_board_result WHERE board_id=50",Integer.class)).isZero();
        var stable=versions(jdbc,"true");
        assertThat(run.apply(20).downstreamBoards()).isZero();
        assertThat(versions(jdbc,"true")).isEqualTo(stable);
        assertOracle(jdbc,full);

        // A changed target must leave the whole chain intact while a dependent board is judging.
        results.get(20L).getFirst().setTotalScore(1);
        var original21=results.put(21L,null);
        stable=versions(jdbc,"true");
        assertThat(run.apply(20).message()).contains("未终评");
        assertThat(versions(jdbc,"true")).isEqualTo(stable);
        results.put(21L,original21);
        assertThat(run.apply(20).processed()).isTrue();
        assertOracle(jdbc,full);

        // Move the target through other settlements in both directions and compare every ledger column.
        for(String end:List.of("2025-02-05 12:00","2025-02-01 18:00")) {
            jdbc.update("UPDATE external_board SET actual_end_time=CAST(? AS timestamp) WHERE board_id=20",end);
            assertThat(run.apply(20).processed()).isTrue();
            assertOracle(jdbc,full);
        }
        results.get(20L).forEach(r->r.setTotalScore(1));
        var removed=run.apply(20);
        assertThat(removed.processed()).isTrue();
        assertThat(removed.message()).contains("撤销");
        assertThat(removed.userEntries()).isZero();
        assertOracle(jdbc,full);
        assertThat(run.apply(20).processed()).isFalse();
        results.put(20L,rows(1,10,true));
        assertThat(run.apply(20).userEntries()).isEqualTo(10);
        assertOracle(jdbc,full);
        verifyConcurrentReplay(data, jdbc, run);
    }

    private void verifyConcurrentReplay(DriverManagerDataSource data, JdbcTemplate jdbc,
                                        LongFunction<BoardRatingRecalculation.Result> run) {
        var versions = versions(jdbc, "true");
        var executor = Executors.newSingleThreadExecutor();
        try (var holder = data.getConnection(); var statement = holder.createStatement()) {
            holder.setAutoCommit(false);
            statement.execute("SELECT pg_advisory_xact_lock(hashtextextended('rating:refresh-all',0))");
            var pending = executor.submit(() -> run.apply(20));
            // Observe PostgreSQL waiting on the actual full-refresh lock before releasing it.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean waiting;
            do {
                waiting = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_locks
                        WHERE locktype='advisory' AND NOT granted AND database=(SELECT oid FROM pg_database WHERE datname=current_database()))
                    """, Boolean.class));
                if (!waiting) Thread.sleep(10);
            } while (!waiting && System.nanoTime() < deadline);
            assertThat(waiting).isTrue();
            holder.commit();
            assertThat(pending.get(5, TimeUnit.SECONDS).processed()).isTrue();
            assertThat(versions(jdbc, "true")).isEqualTo(versions);
        } catch (Exception e) {
            throw new AssertionError("并发重算验证失败", e);
        } finally {
            executor.shutdownNow();
        }
    }

    private void assertOracle(JdbcTemplate jdbc,Runnable full) {
        // An unrelated newly eligible board is explicitly outside a targeted rebuild.
        jdbc.update("UPDATE external_board SET rating_enabled=false WHERE board_id=50");
        var ledger=jdbc.queryForList("SELECT * FROM rating_board_result ORDER BY board_id,user_id");
        var projections=jdbc.queryForList("SELECT * FROM rating_composition ORDER BY user_id");
        full.run();
        assertThat(jdbc.queryForList("SELECT * FROM rating_board_result ORDER BY board_id,user_id")).isEqualTo(ledger);
        assertThat(jdbc.queryForList("SELECT * FROM rating_composition ORDER BY user_id")).isEqualTo(projections);
        jdbc.update("UPDATE external_board SET rating_enabled=true WHERE board_id=50");
    }

    private List<String> versions(JdbcTemplate db,String scope) {
        return db.queryForList("SELECT xmin::text FROM rating_board_result WHERE "+scope+" ORDER BY board_id,user_id",String.class);
    }

    private List<RankItemVO> rows(long first,int count,boolean grouped) {
        List<RankItemVO> rows=new ArrayList<>();
        for(int n=0;n<count;n++) {
            var r=new RankItemVO();r.setItemId(first+n);r.setMemberIds(List.of(first+n));r.setHasSubmission(true);
            r.setSolved(n);r.setTotalScore(n); if(grouped) r.setGroup(n<5?"星芒初绽":"长风破浪");
            rows.add(r);
        }
        return rows;
    }
}
