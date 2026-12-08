package com.cwnupaa.backend.service.qqbot;

import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class BotValidationTests {
    @Test void invalidConnectionsCredentialsAndGroupsAreRejected(){
        BotConfig c=new BotConfig();c.setEnabled(true);
        assertThatThrownBy(()->BotConfigService.validate(c)).isInstanceOf(IllegalArgumentException.class);
        c.setAppId("102400001");
        assertThatThrownBy(()->BotConfigService.validate(c)).isInstanceOf(IllegalArgumentException.class);
        c.setAppSecret("secret\r\nInvalid");
        assertThatThrownBy(()->BotConfigService.validate(c)).isInstanceOf(IllegalArgumentException.class);
        c.setAppSecret("secret");c.setHydroBaseUrl("https://user:password@oj.example.com/?key=x");
        assertThatThrownBy(()->BotConfigService.validate(c)).isInstanceOf(IllegalArgumentException.class);
        c.setHydroBaseUrl("https://oj.example.com");c.setPushGroups(List.of("12345"));
        assertThatThrownBy(()->BotConfigService.validate(c)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BotValidation.group("g/12345678901234567890")).isInstanceOf(IllegalArgumentException.class);
        String group = "a190b3c55d1e63f10a99b827410bafd7";
        c.setPushGroups(List.of(group, group));
        BotConfigService.validate(c);
        assertThat(c.getPushGroups()).containsExactly(group);
    }
    @Test void onlyPublicWebsiteImageLinksAreAccepted(){
        BotValidation.publicImage("https://www.example.com/api/file/image/42?public=1");
        for(String url:List.of("file:///etc/passwd","http://127.0.0.1/a.png","https://example.com.evil.test/a","https://example.com@evil.test/a","https://example.com:8080/a","base64://abc"))
            assertThatThrownBy(()->BotValidation.publicImage(url)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void recurrenceSkipsMissedRepeatsAndKeepsShanghaiWallClock(){
        BotTask t=new BotTask();t.setDueAt(LocalDateTime.of(2026,10,26,12,30));
        t.setRecurrence("DAILY");assertThat(BotTaskService.next(t,t.getDueAt().plusDays(5).plusHours(2))).isEqualTo(t.getDueAt().plusDays(6));
        t.setRecurrence("WEEKLY");assertThat(BotTaskService.next(t,t.getDueAt())).isEqualTo(t.getDueAt().plusWeeks(1));
        t.setRecurrence("INTERVAL");t.setIntervalMinutes(30);assertThat(BotTaskService.next(t,t.getDueAt().plusMinutes(65))).isEqualTo(t.getDueAt().plusMinutes(90));
        t.setRecurrence("ONCE");assertThat(BotTaskService.next(t,t.getDueAt())).isNull();
    }
    @Test void taskInputCannotSupplyProtocolActionsOrLocalImages(){
        BotTask t=new BotTask();t.setTitle("test");t.setGroupId("12345");t.setContent("[CQ:at,qq=all]");t.setDueAt(LocalDateTime.of(2026,10,26,12,30));
        assertThatThrownBy(() -> BotTaskService.validate(t)).isInstanceOf(IllegalArgumentException.class);
        t.setGroupId("a190b3c55d1e63f10a99b827410bafd7");
        BotTaskService.validate(t);
        t.setImages(List.of("file:///etc/passwd"));assertThatThrownBy(()->BotTaskService.validate(t)).isInstanceOf(IllegalArgumentException.class);
        t.setImages(List.of());t.setRecurrence("eval");assertThatThrownBy(()->BotTaskService.validate(t)).isInstanceOf(IllegalArgumentException.class);
    }
}
