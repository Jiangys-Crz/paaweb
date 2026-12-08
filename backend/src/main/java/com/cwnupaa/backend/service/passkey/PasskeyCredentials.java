package com.cwnupaa.backend.service.passkey;

import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;

@Repository
public class PasskeyCredentials implements CredentialRepository {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CREDENTIALS = """
        SELECT k.credential_id,h.handle,k.public_key_cose,k.signature_count,k.backup_eligible,k.backed_up
        FROM user_passkey k JOIN user_passkey_handle h ON h.user_id=k.user_id WHERE k.credential_id=?
        """;

    private final JdbcTemplate jdbc;

    public PasskeyCredentials(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    ByteArray handleFor(long userId) {
        byte[] bytes=new byte[32];
        RANDOM.nextBytes(bytes);
        jdbc.update("INSERT INTO user_passkey_handle(user_id,handle) VALUES(?,?) ON CONFLICT(user_id) DO NOTHING",userId,bytes);
        return jdbc.queryForObject("SELECT handle FROM user_passkey_handle WHERE user_id=?",
                (rs,n)->new ByteArray(rs.getBytes(1)),userId);
    }

    @Override public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String username) {
        return Set.copyOf(jdbc.query("""
            SELECT k.credential_id FROM user_passkey k JOIN users u ON u.user_id=k.user_id WHERE u.user_account=?
            """,(rs,n)-> PublicKeyCredentialDescriptor.builder().id(new ByteArray(rs.getBytes(1))).build(),username));
    }

    @Override public Optional<ByteArray> getUserHandleForUsername(String username) {
        return jdbc.query("""
            SELECT h.handle FROM user_passkey_handle h JOIN users u ON u.user_id=h.user_id WHERE u.user_account=?
            """,(rs,n)->new ByteArray(rs.getBytes(1)),username).stream().findFirst();
    }

    @Override public Optional<String> getUsernameForUserHandle(ByteArray handle) {
        return jdbc.query("""
            SELECT u.user_account FROM user_passkey_handle h JOIN users u ON u.user_id=h.user_id WHERE h.handle=?
            """,(rs,n)->rs.getString(1),handle.getBytes()).stream().findFirst();
    }

    @Override public Optional<RegisteredCredential> lookup(ByteArray id,ByteArray handle) {
        return jdbc.query(CREDENTIALS+" AND h.handle=?",PasskeyCredentials::credential,id.getBytes(),handle.getBytes()).stream().findFirst();
    }

    @Override public Set<RegisteredCredential> lookupAll(ByteArray id) {
        return Set.copyOf(jdbc.query(CREDENTIALS,PasskeyCredentials::credential,id.getBytes()));
    }

    private static RegisteredCredential credential(ResultSet rs,int row) throws SQLException {
        return RegisteredCredential.builder().credentialId(new ByteArray(rs.getBytes(1))).userHandle(new ByteArray(rs.getBytes(2)))
                .publicKeyCose(new ByteArray(rs.getBytes(3))).signatureCount(rs.getLong(4))
                .backupEligible(rs.getBoolean(5)).backupState(rs.getBoolean(6)).build();
    }
}
