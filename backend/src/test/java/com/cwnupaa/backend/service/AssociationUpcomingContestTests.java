package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.qqbot.HydroBotClient;
import com.cwnupaa.backend.vo.OjRecentContestVO;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssociationUpcomingContestTests {
    private final OjRecentContestMapper contests = mock(OjRecentContestMapper.class);
    private final OjPlatformMapper platforms = mock(OjPlatformMapper.class);
    private final HydroBotClient hydro = mock(HydroBotClient.class);
    private final OjRecentContestService service = new OjRecentContestService(contests,platforms,mock(RestTemplate.class),hydro);
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));

    private OjRecentContest tracked(long source,String url,LocalDateTime start) {
        var row = new OjRecentContest(); row.setSourceId(source); row.setUrl(url); row.setContestsStarttime(start);
        row.setContestsName("第三方数据"); return row;
    }
    private HydroBotClient.HydroContest official(String id,LocalDateTime start,LocalDateTime end) {
        return new HydroBotClient.HydroContest(id,"协会赛事 "+id,start,end,null,null,"https://oj.example.com/contest/"+id,false);
    }

    @Test void bothWebsiteViewsShowOngoingAndUpcomingOfficialContestsOnceInChronologicalOrder() {
        var assoc=new OjPlatform(); assoc.setOjId(5L); assoc.setOjName("CWNU");
        var cf=new OjPlatform(); cf.setOjId(1L); cf.setOjName("CodeForces");
        var upcoming=official("round",now.plusDays(1),now.plusDays(2));
        var ongoing=official("ongoing",now.minusHours(1),now.plusHours(1));
        var ended=official("ended",now.minusDays(1),now.minusHours(2));
        when(platforms.selectList(null)).thenReturn(List.of(assoc,cf));
        when(hydro.contests()).thenReturn(List.of(upcoming,ended,ongoing));
        when(contests.selectList(any())).thenReturn(List.of(tracked(5,upcoming.url(),upcoming.beginAt()),tracked(1,"https://codeforces.com/contest/42",now.plusHours(1))));
        assertThat(service.getUpcomingContests()).extracting(OjRecentContest::getUrl)
                .containsExactly(ongoing.url(),"https://codeforces.com/contest/42",upcoming.url());
        assertThat(service.getUpcomingContestsVO()).extracting(OjRecentContestVO::getOjName)
                .containsExactly("协会OJ","CodeForces","协会OJ");
        when(hydro.contests()).thenReturn(List.of());
        assertThat(service.getUpcomingContests()).extracting(OjRecentContest::getUrl).containsExactly("https://codeforces.com/contest/42");
    }
    @Test void providerOutageLeavesThirdPartyCalendarAvailable() {
        when(platforms.selectList(null)).thenReturn(List.of());
        when(contests.selectList(any())).thenReturn(List.of(tracked(1,"https://codeforces.com/contest/42",now.plusHours(1))));
        when(hydro.contests()).thenThrow(new HydroBotClient.HydroUnavailableException("暂不可用"));
        assertThat(service.getUpcomingContestsVO()).extracting(OjRecentContestVO::getLink).containsExactly("https://codeforces.com/contest/42");
    }
}
