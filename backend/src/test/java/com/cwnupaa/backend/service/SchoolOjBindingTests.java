package com.cwnupaa.backend.service;

import com.cwnupaa.backend.controller.SchoolOjBindingController;
import com.cwnupaa.backend.service.qqbot.HydroBotClient;
import com.cwnupaa.backend.service.qqbot.HydroBotClient.HydroUnavailableException;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchoolOjBindingTests {
    @Test void refreshUsesOnlyTheSessionIdentity() {
        var service = mock(SchoolOjBindingService.class);
        var controller = new SchoolOjBindingController(service);
        var request = new MockHttpServletRequest();
        request.setParameter("userId", "101");
        request.setParameter("email", "another@example.com");
        assertThat(controller.refresh(request).getCode()).isEqualTo(401);
        verifyNoInteractions(service);
        var owner = new UserProfileVO();
        owner.setUserId(7L);
        request.getSession().setAttribute("user", owner);
        when(service.refresh(7L)).thenReturn("1007");
        assertThat(controller.refresh(request).getData().uid()).isEqualTo("1007");
        verify(service).refresh(7L);
        verifyNoMoreInteractions(service);
    }

    @Test
    @EnabledIfSystemProperty(named="rating.audit.url", matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres")
    void hourlyAndSelfRefreshWriteOnlyAuthoritativeMatchesAndKeepOtherPlatformBindings() {
        RatingRefreshPersistenceTests.withLocalDatabase(source -> {
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE users (user_id bigint primary key, email text not null)");
            jdbc.execute("CREATE TABLE oj_user_account (user_id bigint primary key references users, cwnuoj_id text, luogu_id text)");
            jdbc.update("INSERT INTO users VALUES (1,' Alice+Tag@Example.com '),(2,'bob@example.com'),(3,'new@example.com')");
            jdbc.update("INSERT INTO oj_user_account VALUES (1,'legacy','321'),(2,'old','654')");
            var hydro = mock(HydroBotClient.class);
            var service = new SchoolOjBindingService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)), hydro);
            var emails = List.of("alice+tag@example.com","bob@example.com","new@example.com");
            var result = new java.util.HashMap<>(Map.of(emails.get(0),"51",emails.get(2),"53"));
            result.put(emails.get(1), null);
            when(hydro.schoolOjBindings(emails)).thenThrow(new HydroUnavailableException("upstream unavailable")).thenReturn(result);

            service.refreshAll();
            assertThat(jdbc.queryForList("SELECT cwnuoj_id FROM oj_user_account ORDER BY user_id",String.class))
                    .containsExactly("legacy","old");
            service.refreshAll();
            service.refreshAll();
            assertThat(jdbc.queryForList("SELECT cwnuoj_id FROM oj_user_account ORDER BY user_id",String.class))
                    .containsExactly("51",null,"53");
            assertThat(jdbc.queryForList("SELECT luogu_id FROM oj_user_account ORDER BY user_id",String.class))
                    .containsExactly("321","654",null);

            jdbc.update("INSERT INTO users VALUES (4,''),(5,?),(6,'malformed')", "test\n@example.com");
            jdbc.update("INSERT INTO oj_user_account (user_id,cwnuoj_id) VALUES (4,'84'),(5,'85'),(6,'86')");
            jdbc.update("UPDATE oj_user_account SET cwnuoj_id='changed' WHERE user_id=1");
            service.refreshAll();
            assertThat(jdbc.queryForList("SELECT cwnuoj_id FROM oj_user_account ORDER BY user_id",String.class))
                    .containsExactly("51",null,"53","84","85","86");
            assertThatThrownBy(() -> service.refresh(4)).isInstanceOf(IllegalArgumentException.class);
            verify(hydro,times(4)).schoolOjBindings(emails);

            // An email change during the OJ request invalidates its result. The retry uses the new email.
            when(hydro.schoolOjBindings(List.of("alice+tag@example.com"))).thenAnswer(invocation -> {
                jdbc.update("UPDATE users SET email='renamed@example.com' WHERE user_id=1");
                return Map.of("alice+tag@example.com","999");
            });
            when(hydro.schoolOjBindings(List.of("renamed@example.com"))).thenReturn(Collections.singletonMap("renamed@example.com",null));
            assertThat(service.refresh(1)).isNull();
            assertThat(jdbc.queryForObject("SELECT cwnuoj_id FROM oj_user_account WHERE user_id=1",String.class)).isNull();

            // A more recent binding can also change while the remote lookup is in flight.
            when(hydro.schoolOjBindings(List.of("new@example.com"))).thenAnswer(invocation -> {
                jdbc.update("UPDATE oj_user_account SET cwnuoj_id='67' WHERE user_id=3");
                return Map.of("new@example.com","66");
            }).thenThrow(new HydroUnavailableException("upstream unavailable"));
            assertThatThrownBy(() -> service.refresh(3)).isInstanceOf(HydroUnavailableException.class);
            assertThat(jdbc.queryForObject("SELECT cwnuoj_id FROM oj_user_account WHERE user_id=3",String.class)).isEqualTo("67");
        });
    }
}
