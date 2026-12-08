package com.cwnupaa.backend.service;

import com.cwnupaa.backend.service.qqbot.HydroBotClient;
import com.cwnupaa.backend.service.qqbot.HydroBotClient.HydroUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class SchoolOjBindingService {
    private static final Logger log = LoggerFactory.getLogger(SchoolOjBindingService.class);
    private static final int BATCH_SIZE = 50;
    private static final Pattern EMAIL = Pattern.compile("[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+");
    private static final String ACCOUNTS = """
            SELECT u.user_id, LOWER(BTRIM(u.email)), a.cwnuoj_id
              FROM users u LEFT JOIN oj_user_account a USING (user_id)
            """;
    private record Account(long id, String email, String uid) {}
    private static final RowMapper<Account> ACCOUNT = (rs, i) ->
            new Account(rs.getLong(1), rs.getString(2), rs.getString(3));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final HydroBotClient hydro;

    public SchoolOjBindingService(JdbcTemplate jdbc, TransactionTemplate transactions, HydroBotClient hydro) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.hydro = hydro;
    }

    public String refresh(long userId) {
        for (int attempt = 0; attempt < 2; attempt++) {
            var account = jdbc.query(ACCOUNTS + " WHERE u.user_id = ?", ACCOUNT, userId).stream()
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("官网账号不存在"));
            var matches = lookup(List.of(account));
            if (!matches.containsKey(account.email())) throw new IllegalArgumentException("请先在官网绑定有效邮箱。");
            String uid = matches.get(account.email());
            if (Boolean.TRUE.equals(transactions.execute(tx -> reconcile(account, uid)))) return uid;
        }
        throw new IllegalStateException("邮箱或绑定刚刚发生变化，请重新刷新。");
    }

    public void refreshAll() {
        long cursor = Long.MIN_VALUE;
        int scanned = 0, matched = 0, changed = 0, failed = 0;
        while (true) {
            var page = jdbc.query(ACCOUNTS + " WHERE u.user_id > ? ORDER BY u.user_id LIMIT ?", ACCOUNT, cursor, BATCH_SIZE);
            if (page.isEmpty()) break;
            cursor = page.getLast().id();
            scanned += page.size();
            try {
                var matches = lookup(page);
                matched += (int) page.stream().filter(account -> matches.get(account.email()) != null).count();
                for (var account : page) {
                    if (!matches.containsKey(account.email())) {
                        failed++;
                        continue;
                    }
                    String uid = matches.get(account.email());
                    if (Objects.equals(uid, account.uid())) continue;
                    if (Boolean.TRUE.equals(transactions.execute(tx -> reconcile(account, uid)))) changed++;
                    else failed++;
                }
            } catch (HydroUnavailableException e) {
                // A failed lookup is not evidence that an account is unbound.
                failed += page.size();
            }
            if (page.size() < BATCH_SIZE) break;
            // Hydro allows 60 batch lookups per key per minute; reserve capacity for profile refreshes.
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        log.info("School OJ binding sync completed: scanned={}, matched={}, changed={}, failed={}",
                scanned, matched, changed, failed);
    }

    private Map<String, String> lookup(List<Account> accounts) {
        var emails = accounts.stream().map(Account::email)
                .filter(email -> email != null && email.length() <= 254 && EMAIL.matcher(email).matches())
                .distinct().toList();
        return emails.isEmpty() ? Collections.emptyMap() : hydro.schoolOjBindings(emails);
    }

    // The remote call happens before this short transaction. Profile/admin writers take this same user lock.
    private boolean reconcile(Account lookup, String uid) {
        var locked = jdbc.queryForList("SELECT user_id FROM users WHERE user_id=? AND LOWER(BTRIM(email))=? FOR UPDATE",
                Long.class, lookup.id(), lookup.email());
        if (locked.isEmpty()) return false;
        var current = jdbc.queryForList("SELECT cwnuoj_id FROM oj_user_account WHERE user_id=?", String.class, lookup.id());
        String currentUid = current.isEmpty() ? null : current.getFirst();
        if (Objects.equals(currentUid, uid)) return true;
        if (!Objects.equals(currentUid, lookup.uid())) return false;

        if (uid == null) {
            jdbc.update("UPDATE oj_user_account SET cwnuoj_id=NULL WHERE user_id=?", lookup.id());
        } else {
            jdbc.update("""
                    INSERT INTO oj_user_account (user_id,cwnuoj_id) VALUES (?,?)
                    ON CONFLICT(user_id) DO UPDATE SET cwnuoj_id=excluded.cwnuoj_id
                    """, lookup.id(), uid);
        }
        return true;
    }
}
