package com.cwnupaa.backend.service.passkey;

import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.service.SecurityAuditService;
import com.cwnupaa.backend.utils.DeploymentUrls;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yubico.webauthn.*;
import com.yubico.webauthn.data.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class PasskeyService {
    private static final URI SITE = URI.create(DeploymentUrls.site());
    private static final String RP_ID = SITE.getHost().toLowerCase(Locale.ROOT);
    public static final Set<String> ORIGINS = Set.of(origin());

    private static String origin() {
        int port = SITE.getPort();
        int defaultPort = "https".equals(SITE.getScheme()) ? 443 : 80;
        return SITE.getScheme() + "://" + RP_ID + (port < 0 || port == defaultPort ? "" : ":" + port);
    }

    public record Options(UUID flowId,JsonNode publicKey) {}
    public record Entry(UUID id,String name,Instant createdAt,Instant lastUsedAt) {}

    private final PasskeyCredentials credentials;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SecurityAuditService audit;
    private final RelyingParty rp;
    private final TransactionTemplate transactions;

    public PasskeyService(PasskeyCredentials credentials,JdbcTemplate jdbc,ObjectMapper json,SecurityAuditService audit,
                          PlatformTransactionManager transactionManager) {
        this.credentials=credentials; this.jdbc=jdbc; this.json=json; this.audit=audit;
        this.transactions=new TransactionTemplate(transactionManager);
        this.rp=RelyingParty.builder().identity(RelyingPartyIdentity.builder().id(RP_ID)
                        .name("PAA Web").build())
                .credentialRepository(credentials).origins(ORIGINS)
                .preferredPubkeyParams(List.of(PublicKeyCredentialParameters.ES256,
                        PublicKeyCredentialParameters.EdDSA,PublicKeyCredentialParameters.RS256)).build();
    }

    public Options beginRegistration(Users actor,String session) throws Exception {
        UserIdentity identity=UserIdentity.builder().name(actor.getUserAccount()).displayName(actor.getUserAccount())
                .id(credentials.handleFor(actor.getUserId())).build();
        var creation=rp.startRegistration(StartRegistrationOptions.builder().user(identity)
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder().residentKey(ResidentKeyRequirement.REQUIRED)
                        .userVerification(UserVerificationRequirement.REQUIRED).build()).timeout(180_000L).build());
        return options("register",actor.getUserId(),session,creation.toJson(),creation.toCredentialsCreateJson());
    }

    public Options beginLogin(String session) throws Exception {
        var assertion=rp.startAssertion(StartAssertionOptions.builder()
                .userVerification(UserVerificationRequirement.REQUIRED).timeout(180_000L).build());
        return options("login",null,session,assertion.toJson(),assertion.toCredentialsGetJson());
    }

    private Options options(String purpose,Long actor,String session,String saved,String browser) throws Exception {
        UUID flow=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO user_passkey_challenge(id,session_hash,operation,owner_id,options_json,expires_at)
            VALUES(?,?,?,?,?,NOW()+INTERVAL '3 minutes')
            ON CONFLICT(session_hash,operation) DO UPDATE SET id=EXCLUDED.id,owner_id=EXCLUDED.owner_id,
                options_json=EXCLUDED.options_json,expires_at=EXCLUDED.expires_at
            """,flow,hash(session),purpose,actor,saved);
        return new Options(flow,json.readTree(browser).required("publicKey"));
    }

    // Consume before verification in its own committed statement, including unsuccessful responses and concurrent replays.
    private String consume(UUID flow,String purpose,Long owner,String session) {
        return jdbc.query("""
            DELETE FROM user_passkey_challenge WHERE id=? AND session_hash=? AND operation=?
                AND owner_id IS NOT DISTINCT FROM ?::bigint AND expires_at>NOW() RETURNING options_json
            """,(rs,n)->rs.getString(1),flow,hash(session),purpose,owner).stream().findFirst()
                .orElseThrow(()->new IllegalArgumentException("通行密钥请求已失效，请重新开始"));
    }

    private static byte[] hash(String session) {
        try { return MessageDigest.getInstance("SHA-256").digest(session.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public Entry finishRegistration(Users actor,String session,UUID flow,JsonNode credential,String name) throws Exception {
        var request=PublicKeyCredentialCreationOptions.fromJson(consume(flow,"register",actor.getUserId(),session));
        String label=label(name);
        var response=PublicKeyCredential.parseRegistrationResponseJson(credentialJson(credential));
        var result=rp.finishRegistration(FinishRegistrationOptions.builder().request(request).response(response).build());
        if (!result.isUserVerified()) throw new IllegalArgumentException("设备未完成用户验证");
        return transactions.execute(status -> {
            var created=jdbc.queryForObject("""
                INSERT INTO user_passkey(id,user_id,credential_id,public_key_cose,signature_count,backup_eligible,backed_up,name)
                VALUES(?,?,?,?,?,?,?,?) RETURNING id,name,created_at,last_used_at
                """,PasskeyService::entry,UUID.randomUUID(),actor.getUserId(),result.getKeyId().getId().getBytes(),
                    result.getPublicKeyCose().getBytes(),result.getSignatureCount(),result.isBackupEligible(),result.isBackedUp(),label);
            audit.record(actor.getUserId(),actor.getUserId(),"passkey_register",List.of("passkey"));
            return created;
        });
    }

    public long verifyLogin(String session,UUID flow,JsonNode credential) throws Exception {
        var request=AssertionRequest.fromJson(consume(flow,"login",null,session));
        var response=PublicKeyCredential.parseAssertionResponseJson(credentialJson(credential));
        var result=rp.finishAssertion(FinishAssertionOptions.builder().request(request).response(response).build());
        if (!result.isSuccess() || !result.isUserVerified()) throw new IllegalArgumentException("通行密钥验证失败");
        var key=result.getCredential();
        return jdbc.query("""
            UPDATE user_passkey k SET last_used_at=NOW(),signature_count=?,backed_up=?
            FROM user_passkey_handle h WHERE h.user_id=k.user_id AND h.handle=? AND k.credential_id=?
                AND (k.signature_count<? OR (k.signature_count=0 AND ?=0)) RETURNING k.user_id
            """,(rs,n)->rs.getLong(1),result.getSignatureCount(),result.isBackedUp(),key.getUserHandle().getBytes(),
                key.getCredentialId().getBytes(),result.getSignatureCount(),result.getSignatureCount()).stream().findFirst()
                .orElseThrow(()->new IllegalArgumentException("通行密钥已失效，请重新登录"));
    }

    public List<Entry> list(long actor) {
        return jdbc.query("SELECT id,name,created_at,last_used_at FROM user_passkey WHERE user_id=? ORDER BY created_at DESC",PasskeyService::entry,actor);
    }

    private static Entry entry(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        var last=rs.getTimestamp("last_used_at");
        return new Entry(rs.getObject("id",UUID.class),rs.getString("name"),rs.getTimestamp("created_at").toInstant(),
                last==null ? null : last.toInstant());
    }

    @Transactional
    public void rename(long actor,UUID id,String name) {
        if (jdbc.update("UPDATE user_passkey SET name=? WHERE id=? AND user_id=?",label(name),id,actor)!=1)
            throw new IllegalArgumentException("找不到这把通行密钥");
        audit.record(actor,actor,"passkey_rename",List.of("name"));
    }

    @Transactional
    public void delete(long actor,UUID id) {
        if (jdbc.update("DELETE FROM user_passkey WHERE id=? AND user_id=?",id,actor)!=1)
            throw new IllegalArgumentException("找不到这把通行密钥");
        audit.record(actor,actor,"passkey_delete",List.of("passkey"));
    }

    private static String credentialJson(JsonNode credential) {
        if (credential==null || !credential.isObject()) throw new IllegalArgumentException("设备响应无效");
        String encoded=credential.toString();
        if (encoded.length()>131072) throw new IllegalArgumentException("设备响应过大");
        return encoded;
    }

    private static String label(String name) {
        if (name==null || name.isBlank()) return "我的通行密钥";
        String value=name.strip();
        if (value.codePointCount(0,value.length())>64 || value.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("通行密钥名称最多 64 个字符");
        return value;
    }

    @Scheduled(fixedDelay=300000) public void expire() {
        jdbc.update("DELETE FROM user_passkey_challenge WHERE expires_at<=NOW()");
    }
}
