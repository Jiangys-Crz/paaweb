package com.cwnupaa.backend.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import jakarta.servlet.http.HttpServletRequest;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

/** Short-lived evidence for the existing email challenge only. */
final class EmailChallengeRisk {
    static final String ENVIRONMENT_HEADER = "X-Human-Environment";
    static final String SIGNALS_HEADER = "X-Human-Signals";
    private static final Pattern ENVIRONMENT = Pattern.compile("1\\.[fcnu]\\.[012u]\\.[01u]");
    private static final Pattern SIGNALS = Pattern.compile("1(?:\\.[0-3]){5,6}");
    private static final long WINDOW = Duration.ofMinutes(1).toNanos();
    private static final long QUICK = Duration.ofMillis(800).toNanos();

    record Scope(String sessionId, String action) {}
    record Evidence(Flow flow, int round, long issuedAt, byte[] browser, byte[] device) {}

    private final Ticker ticker;
    private final Cache<Scope, Flow> flows;
    private final SecretKeySpec digestKey;

    EmailChallengeRisk(SecureRandom random, Ticker ticker) {
        this.ticker = ticker;
        flows = Caffeine.newBuilder().expireAfterAccess(HumanVerificationService.EXPIRY)
                .maximumSize(10_000).ticker(ticker).build();
        byte[] key = new byte[32];
        random.nextBytes(key);
        digestKey = new SecretKeySpec(key, "HmacSHA256");
    }

    Evidence issued(String id, Scope scope, HttpServletRequest request) {
        Flow flow = flows.get(scope, ignored -> new Flow(ticker.read()));
        byte[] browser = digest(id, scope, browserFamily(request.getHeader("User-Agent")));
        byte[] device = digest(id, scope, deviceClass(environment(request)));
        synchronized (flow) {
            long now = ticker.read();
            flow.advance(now);
            flow.issued++;
            return new Evidence(flow, flow.round, now, browser, device);
        }
    }

    HumanVerificationService.Verdict verify(String id, Scope scope, Evidence proof,
                                            boolean correct, HttpServletRequest request) {
        Flow flow = flows.getIfPresent(scope);
        if (flow == null || flow != proof.flow()) return HumanVerificationService.Verdict.INVALID;
        String environment = environment(request);
        boolean changed = changed(proof.browser(), digest(id, scope, browserFamily(request.getHeader("User-Agent"))))
                || changed(proof.device(), digest(id, scope, deviceClass(environment)));
        boolean automated = environment != null && environment.endsWith(".1");
        synchronized (flow) {
            long now = ticker.read();
            flow.advance(now);
            if (flow.round != proof.round()) {
                return correct && flow.additional ? HumanVerificationService.Verdict.ADDITIONAL
                        : HumanVerificationService.Verdict.INVALID;
            }
            if (!correct) {
                flow.failures++;
                return HumanVerificationService.Verdict.INVALID;
            }
            if (flow.additional) {
                // Rotating the round also spends all sibling puzzles issued for the same additional check.
                flow.finishAdditional(now);
                return HumanVerificationService.Verdict.PASSED;
            }
            boolean quick = now - proof.issuedAt() < QUICK;
            if (quick) flow.quickSolutions++;
            boolean repeated = flow.failures >= 3 || flow.issued >= 8 || flow.quickSolutions >= 3;
            boolean clientEvidence = changed || automated || unusualInteraction(request.getHeader(SIGNALS_HEADER));
            // Require independent supporting evidence, including at least one server observation.
            if ((quick && repeated) || ((quick || repeated) && clientEvidence)) {
                flow.additional = true;
                flow.additionalSince = now;
                flow.round++;
                return HumanVerificationService.Verdict.ADDITIONAL;
            }
            return HumanVerificationService.Verdict.PASSED;
        }
    }

    private static boolean unusualInteraction(String signal) {
        if (signal == null || signal.length() > 13 || !SIGNALS.matcher(signal).matches()) return false;
        String[] buckets = signal.split("\\.");
        boolean keyboardOrAssistiveActivation = !buckets[3].equals("0") || !buckets[4].equals("0");
        boolean immediateSubmission = buckets[5].equals("0");
        if (keyboardOrAssistiveActivation || !immediateSubmission) return false;
        boolean noInput = buckets[1].equals("0") && buckets[2].equals("0");
        boolean stationaryBurst = buckets.length == 7 && buckets[1].equals("3") && buckets[6].equals("0");
        return noInput || stationaryBurst;
    }

    private static String environment(HttpServletRequest request) {
        String value = request.getHeader(ENVIRONMENT_HEADER);
        return value != null && value.length() == 7 && ENVIRONMENT.matcher(value).matches() ? value : null;
    }

    private static String deviceClass(String environment) {
        if (environment == null || environment.charAt(2) == 'u' || environment.charAt(4) == 'u') return null;
        return "device:" + environment.charAt(2) + environment.charAt(4);
    }

    private static String browserFamily(String header) {
        if (header == null || header.isBlank() || header.length() > 1024) return null;
        String ua = header.toLowerCase(Locale.ROOT);
        return "browser:" + browser(ua) + '/' + platform(ua);
    }

    private static String browser(String ua) {
        if (ua.contains("edg")) return "edge";
        if (ua.contains("firefox") || ua.contains("fxios")) return "firefox";
        if (ua.contains("chrome") || ua.contains("crios")) return "chrome";
        if (ua.contains("safari")) return "safari";
        return "other";
    }

    private static String platform(String ua) {
        if (ua.contains("android")) return "android";
        if (ua.contains("iphone") || ua.contains("ipad")) return "ios";
        if (ua.contains("windows")) return "windows";
        if (ua.contains("mac os")) return "mac";
        if (ua.contains("linux")) return "linux";
        return "other";
    }

    private byte[] digest(String id, Scope scope, String value) {
        if (value == null) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(digestKey);
            return mac.doFinal((scope.sessionId() + '\0' + id + '\0' + value).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    private static boolean changed(byte[] before, byte[] after) {
        return before != null && after != null && !MessageDigest.isEqual(before, after);
    }

    private static final class Flow {
        private long windowStart;
        private int issued;
        private int failures;
        private int quickSolutions;
        private int round;
        private boolean additional;
        private long additionalSince;

        Flow(long now) {
            windowStart = now;
        }

        void advance(long now) {
            if (additional && now - additionalSince >= HumanVerificationService.EXPIRY.toNanos()) {
                finishAdditional(now);
            } else if (now - windowStart >= WINDOW) {
                resetWindow(now);
            }
        }

        void finishAdditional(long now) {
            additional = false;
            round++;
            resetWindow(now);
        }

        void resetWindow(long now) {
            windowStart = now;
            issued = failures = quickSolutions = 0;
        }
    }
}
