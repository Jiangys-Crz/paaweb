package com.cwnupaa.backend.service;

import cn.apiclub.captcha.Captcha;
import cn.apiclub.captcha.audio.AudioCaptcha;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

@Service
public class HumanVerificationService {
    public static final String SEND_LOGIN_CODE = "send-login-code";
    public static final String SEND_REGISTER_CODE = "send-register-code";
    public static final String SEND_SECURITY_CODE = "send-security-code";
    public static final String CHALLENGE_HEADER = "X-Human-Challenge";
    public static final String ANSWER_HEADER = "X-Human-Answer";
    public static final String ERROR_MESSAGE = "人机验证码错误或已失效，请重新验证";

    private static final int CODE_LENGTH = 6;
    static final Duration EXPIRY = Duration.ofMinutes(3);
    private static final Set<String> ACTIONS = Set.of(SEND_LOGIN_CODE, SEND_REGISTER_CODE, SEND_SECURITY_CODE);

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Challenge(String id, String mediaType, String content, String prompt, Integer width, Integer height) {}
    public enum Verdict { PASSED, INVALID, ADDITIONAL }
    private record Pending(EmailChallengeRisk.Scope scope, EmailChallengeRisk.Evidence evidence,
                           Predicate<String> matches) {}

    private final SecureRandom random;
    private final Cache<String, Pending> challenges;
    private final EmailChallengeRisk risk;

    public HumanVerificationService() {
        this(new SecureRandom(), Ticker.systemTicker());
    }

    HumanVerificationService(SecureRandom random, Ticker ticker) {
        this.random = random;
        challenges = Caffeine.newBuilder().expireAfterWrite(EXPIRY).maximumSize(10_000).ticker(ticker).build();
        risk = new EmailChallengeRisk(random, ticker);
    }

    public Challenge issue(String action, String mode, HttpServletRequest request) throws IOException {
        if (action == null || !ACTIONS.contains(action)
                || !("icon".equals(mode) || "image".equals(mode) || "audio".equals(mode))) return null;

        String id = UUID.randomUUID().toString();
        var bytes = new ByteArrayOutputStream();
        String mediaType = "image/png";
        String prompt = null;
        Integer width = null;
        Integer height = null;
        Predicate<String> matches;

        if ("icon".equals(mode)) {
            var puzzle = HumanVerificationIcons.generate(random);
            ImageIO.write(puzzle.image(), "png", bytes);
            prompt = puzzle.prompt();
            width = puzzle.image().getWidth();
            height = puzzle.image().getHeight();
            matches = puzzle.target()::matches;
        } else {
            StringBuilder digits = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) digits.append(random.nextInt(10));
            String answer = digits.toString();
            matches = answer::equals;
            if ("audio".equals(mode)) {
                mediaType = "audio/wav";
                var captcha = new AudioCaptcha.Builder().addAnswer(() -> answer).addNoise().build();
                try (var stream = captcha.getChallenge().getAudioInputStream()) {
                    AudioSystem.write(stream, AudioFileFormat.Type.WAVE, bytes);
                }
            } else {
                var captcha = new Captcha.Builder(245, 85).addBackground().addText(() -> answer).addNoise().gimp().build();
                ImageIO.write(captcha.getImage(), "png", bytes);
            }
        }

        HttpSession session = request.getSession(true);
        // Anonymous challenge-only sessions expire quickly. The normal login flow sets the authenticated lifetime.
        if (session.isNew()) session.setMaxInactiveInterval((int) EXPIRY.toSeconds());
        var scope = new EmailChallengeRisk.Scope(session.getId(), action);
        challenges.put(id, new Pending(scope, risk.issued(id, scope, request), matches));
        return new Challenge(id, mediaType, Base64.getEncoder().encodeToString(bytes.toByteArray()), prompt, width, height);
    }

    public Verdict verify(String action, HttpServletRequest request) {
        String id = request.getHeader(CHALLENGE_HEADER);
        HttpSession session = request.getSession(false);
        if (id == null || id.length() != 36 || session == null) return Verdict.INVALID;
        Pending challenge = challenges.getIfPresent(id);
        var scope = new EmailChallengeRisk.Scope(session.getId(), action);
        if (challenge == null || !challenge.scope().equals(scope)
                || !challenges.asMap().remove(id, challenge)) return Verdict.INVALID;
        return risk.verify(id, scope, challenge.evidence(), challenge.matches().test(request.getHeader(ANSWER_HEADER)), request);
    }
}
