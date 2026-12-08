package com.cwnupaa.backend.service.passkey;

import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.service.SecurityAuditService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

@EnabledIfSystemProperty(named="passkey.audit",matches="true")
class PasskeyIntegrationTests {
    private final ObjectMapper json=new ObjectMapper();

    @Test @Timeout(60)
    void virtualAuthenticatorRegistersSignsInRenamesAndRevokesWithOneTimeSessionBoundChallenges() throws Exception {
        String connection=System.getProperty("passkey.jdbc");
        assertThat(connection).matches("jdbc:postgresql://127\\.0\\.0\\.1:\\d+/passkey_audit");
        var jdbc=new JdbcTemplate(new DriverManagerDataSource(connection,"passkey_audit","isolated_only"));
        jdbc.execute("CREATE TABLE users(user_id bigint PRIMARY KEY,user_account text NOT NULL UNIQUE)");
        jdbc.update("INSERT INTO users VALUES(1,'Alice'),(2,'Bob')");
        String sql=Files.readString(Path.of("../SQL/migration_user_passkeys.sql"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        var service=new PasskeyService(new PasskeyCredentials(jdbc),jdbc,json,mock(SecurityAuditService.class),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        Users alice=new Users(); alice.setUserId(1L); alice.setUserAccount("Alice");
        Users bob=new Users(); bob.setUserId(2L); bob.setUserAccount("Bob");
        Process chrome=new ProcessBuilder("node","src/test/resources/passkey-virtual-browser.cjs").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var writer=chrome.outputWriter(); var reader=chrome.inputReader()) {
            var reg=service.beginRegistration(alice,"session-alice");
            var credential=device(writer,reader,true,reg);
            assertThatThrownBy(()->service.finishRegistration(bob,"session-alice",reg.flowId(),credential,"冒用")).isInstanceOf(IllegalArgumentException.class);
            var entry=service.finishRegistration(alice,"session-alice",reg.flowId(),credential,"手机通行密钥");
            assertThatThrownBy(()->service.finishRegistration(alice,"session-alice",reg.flowId(),credential,"重放")).isInstanceOf(IllegalArgumentException.class);
            assertThat(service.list(1)).hasSize(1);
            assertThat(service.list(2)).isEmpty();
            assertThatThrownBy(()->service.delete(2,entry.id())).isInstanceOf(IllegalArgumentException.class);
            service.rename(1,entry.id(),"新名称");
            var login=service.beginLogin("anonymous-session");
            var signed=device(writer,reader,false,login);
            assertThatThrownBy(()->service.verifyLogin("wrong-session",login.flowId(),signed)).isInstanceOf(IllegalArgumentException.class);
            assertThat(service.verifyLogin("anonymous-session",login.flowId(),signed)).isEqualTo(1L);
            assertThat(service.list(1).getFirst().name()).isEqualTo("新名称");
            assertThat(service.list(1).getFirst().lastUsedAt()).isNotNull();
            assertThatThrownBy(()->service.verifyLogin("anonymous-session",login.flowId(),signed)).isInstanceOf(IllegalArgumentException.class);
            var expired=service.beginLogin("timed-out-session");
            jdbc.update("UPDATE user_passkey_challenge SET expires_at=NOW()-INTERVAL '1 second' WHERE id=?",expired.flowId());
            assertThatThrownBy(()->service.verifyLogin("timed-out-session",expired.flowId(),signed)).isInstanceOf(IllegalArgumentException.class);
            var removed=service.beginLogin("other-session");
            var previouslySigned=device(writer,reader,false,removed);
            service.delete(1,entry.id());
            assertThatThrownBy(()->service.verifyLogin("other-session",removed.flowId(),previouslySigned)).isInstanceOf(Exception.class);
            assertThat(service.list(1)).isEmpty();
        } finally { chrome.destroyForcibly(); }
    }

    private JsonNode device(BufferedWriter writer,BufferedReader reader,boolean create,PasskeyService.Options options) throws Exception {
        writer.write(json.writeValueAsString(Map.of("create",create,"options",options.publicKey())));
        writer.newLine(); writer.flush();
        String result=reader.readLine();
        assertThat(result).isNotNull();
        return json.readTree(result);
    }
}
