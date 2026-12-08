package com.cwnupaa.backend.service;

import com.cwnupaa.backend.controller.HumanVerificationController;
import com.cwnupaa.backend.controller.UserController;
import com.cwnupaa.backend.dto.LoginDTO;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.UserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static com.cwnupaa.backend.service.HumanVerificationService.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class HumanVerificationTests {
    private final AtomicLong now = new AtomicLong();
    private HumanVerificationService service;

    @BeforeEach
    void setUp() {
        SecureRandom random = mock(SecureRandom.class);
        when(random.nextInt(10)).thenReturn(2, 4, 9, 0, 6, 7);
        service = new HumanVerificationService(random, now::get);
    }

    @Test
    void refreshingAlwaysCreatesANewServerGeneratedIconPuzzle() throws Exception {
        var generator = new HumanVerificationService();
        var request = new MockHttpServletRequest();
        var first = generator.issue(HumanVerificationService.SEND_REGISTER_CODE,"icon",request);
        var refreshed = generator.issue(HumanVerificationService.SEND_REGISTER_CODE,"icon",request);
        assertThat(refreshed.id()).isNotEqualTo(first.id());
        assertThat(refreshed.content()).isNotEqualTo(first.content());
    }

    @Test
    void serverIssuesUncachedPngWithoutPlainAnswerAndAudioCanBeDecoded() throws Exception {
        var issue = new HumanVerificationController(service).issue(
                new HumanVerificationController.Request(HumanVerificationService.SEND_LOGIN_CODE, "image"), new MockHttpServletRequest());
        assertThat(issue.getHeaders().getCacheControl()).isEqualTo("no-store");
        var graphic = issue.getBody().getData();
        assertThat(graphic.mediaType()).isEqualTo("image/png");
        assertThat(graphic.id()).hasSize(36);
        assertThat(new ObjectMapper().valueToTree(graphic).properties()).extracting(java.util.Map.Entry::getKey)
                .containsExactlyInAnyOrder("id", "mediaType", "content");
        var image = ImageIO.read(media(graphic));
        assertThat(image.getWidth()).isEqualTo(245);
        assertThat(image.getHeight()).isEqualTo(85);

        var voice = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "audio", new MockHttpServletRequest());
        assertThat(voice.mediaType()).isEqualTo("audio/wav");
        try (var audio = AudioSystem.getAudioInputStream(media(voice))) {
            assertThat(audio.getFrameLength()).isGreaterThan(1_000);
        }
        assertThat(service.issue("unknown", "image", new MockHttpServletRequest())).isNull();
    }

    @Test
    void iconPngHasOnlyDisplayMetadataAndOneScopedCoordinateCanPass() throws Exception {
        SecureRandom random = mock(SecureRandom.class);
        when(random.nextInt(8)).thenReturn(5);
        var icons = new HumanVerificationService(random, now::get);
        var request = new MockHttpServletRequest();
        var response = new HumanVerificationController(icons).issue(
                new HumanVerificationController.Request(HumanVerificationService.SEND_LOGIN_CODE, "icon"), request);
        var challenge = response.getBody().getData();
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(challenge.mediaType()).isEqualTo("image/png");
        assertThat(challenge.prompt()).startsWith("请点击图中的「");
        assertThat(challenge.width()).isEqualTo(448);
        assertThat(challenge.height()).isEqualTo(224);
        assertThat(new ObjectMapper().valueToTree(challenge).properties()).extracting(java.util.Map.Entry::getKey)
                .containsExactlyInAnyOrder("id", "mediaType", "content", "prompt", "width", "height");
        var image = ImageIO.read(media(challenge));
        assertThat(image.getWidth()).isEqualTo(challenge.width());
        assertThat(image.getHeight()).isEqualTo(challenge.height());

        var session = (MockHttpSession) request.getSession(false);
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(new MockHttpSession(), challenge, "168,168"))).isEqualTo(INVALID);
        assertThat(icons.verify(HumanVerificationService.SEND_REGISTER_CODE, answer(session, challenge, "168,168"))).isEqualTo(INVALID);
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "168,168"))).isEqualTo(PASSED);
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "168,168"))).isEqualTo(INVALID);

        var missed = icons.issue(HumanVerificationService.SEND_LOGIN_CODE, "icon", request);
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, missed, "56,56"))).isEqualTo(INVALID);
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, missed, "168,168"))).isEqualTo(INVALID);

        var expired = icons.issue(HumanVerificationService.SEND_LOGIN_CODE, "icon", request);
        now.set(Duration.ofMinutes(3).toNanos());
        assertThat(icons.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, expired, "168,168"))).isEqualTo(INVALID);
    }

    @Test
    void malformedIconCoordinatesAndOutOfBoundsAreRejected() {
        var target = new HumanVerificationIcons.Target(412, 191);
        assertThat(target.matches("412,191")).isTrue();
        assertThat(target.matches("400,195")).isTrue();
        assertThat(target.matches("441,195")).isFalse();
        assertThat(target.matches("447,224")).isFalse();
        assertThat(target.matches("-1,0")).isFalse();
        assertThat(target.matches("412, 191")).isFalse();
        assertThat(target.matches("00412,191")).isFalse();
        assertThat(target.matches("249067")).isFalse();
        assertThat(target.matches(null)).isFalse();
    }

    @Test
    void actionsSessionsExpiryAndAnySameSessionAttemptAreEnforced() throws Exception {
        var issueRequest = new MockHttpServletRequest();
        var challenge = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issueRequest);
        MockHttpSession session = (MockHttpSession) issueRequest.getSession(false);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(180);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(new MockHttpSession(), challenge, "249067"))).isEqualTo(INVALID);
        assertThat(service.verify(HumanVerificationService.SEND_REGISTER_CODE, answer(session, challenge, "249067"))).isEqualTo(INVALID);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "000000"))).isEqualTo(INVALID);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "249067"))).isEqualTo(INVALID);

        var expiring = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issueRequest);
        now.set(Duration.ofMinutes(3).toNanos());
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, expiring, "777777"))).isEqualTo(INVALID);
    }

    @Test
    void exactlyOneConcurrentCorrectAttemptSucceeds() throws Exception {
        var issueRequest = new MockHttpServletRequest();
        var challenge = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issueRequest);
        MockHttpSession session = (MockHttpSession) issueRequest.getSession(false);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "249067")));
            var second = threads.submit(() -> service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, challenge, "249067")));
            assertThat(first.get()).isNotEqualTo(second.get());
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "1.3.1.0.0.0.3", // pointer
            "1.0.1.0.0.0.0", // direct tap
            "1.0.0.2.0.0.0", // keyboard
            "1.0.0.0.1.0.0", // assistive activation
            "1.0.0.1.0.2",   // earlier format without distance
            "unknown-client"
    })
    void normalInteractionAndMissingOrUnsupportedSignalsCanPass(String signal) throws Exception {
        var issue = new MockHttpServletRequest();
        issue.addHeader(EmailChallengeRisk.ENVIRONMENT_HEADER, "1.u.u.u");
        issue.setRemoteAddr("192.0.2.1");
        var challenge = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "audio", issue);
        var submit = answer((MockHttpSession) issue.getSession(), challenge, "249067");
        submit.setRemoteAddr("198.51.100.2");
        if (signal != null) submit.addHeader(EmailChallengeRisk.SIGNALS_HEADER, signal);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, submit)).isEqualTo(PASSED);
    }

    @Test
    void oneEnvironmentChangeAloneDoesNotRequireAnotherAnswer() throws Exception {
        var issue = new MockHttpServletRequest();
        issue.addHeader("User-Agent", "Safari Mac OS");
        issue.addHeader(EmailChallengeRisk.ENVIRONMENT_HEADER, "1.f.0.0");
        var challenge = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issue);
        now.addAndGet(Duration.ofSeconds(2).toNanos());
        var submit = answer((MockHttpSession) issue.getSession(), challenge, "249067");
        submit.addHeader("User-Agent", "Firefox Windows");
        submit.addHeader(EmailChallengeRisk.ENVIRONMENT_HEADER, "1.c.2.1");
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, submit)).isEqualTo(PASSED);
    }

    @Test
    void serverTimeAndPointerDistanceAreEvaluatedTogether() throws Exception {
        var issue = new MockHttpServletRequest();
        var fast = service.issue(HumanVerificationService.SEND_REGISTER_CODE, "image", issue);
        var session = (MockHttpSession) issue.getSession();
        var submit = answer(session, fast, "249067");
        submit.addHeader(EmailChallengeRisk.SIGNALS_HEADER, "1.3.1.0.0.0.0");
        assertThat(service.verify(HumanVerificationService.SEND_REGISTER_CODE, submit)).isEqualTo(ADDITIONAL);

        var ordinary = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issue);
        var timed = answer(session, ordinary, "777777");
        timed.addHeader(EmailChallengeRisk.SIGNALS_HEADER, "1.3.1.0.0.0.0");
        now.addAndGet(Duration.ofSeconds(2).toNanos());
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, timed)).isEqualTo(PASSED);
    }

    @Test
    void repeatedWrongAnswersTriggerAdditionalVerificationEvenOnLegacyClients() throws Exception {
        var issue = new MockHttpServletRequest();
        for (int i = 0; i < 3; i++) {
            var challenge = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issue);
            assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE,
                    answer((MockHttpSession) issue.getSession(), challenge, "000000"))).isEqualTo(INVALID);
        }
        var first = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "image", issue);
        var session = (MockHttpSession) issue.getSession();
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE,
                answer(session, first, "777777"))).isEqualTo(ADDITIONAL);
        var retry = service.issue(HumanVerificationService.SEND_LOGIN_CODE, "audio", issue);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE,
                answer(session, retry, "777777"))).isEqualTo(PASSED);
    }

    @Test
    void frequentIssuesAreConfinedToTheSessionPurposeAndExpire() throws Exception {
        var issue = new MockHttpServletRequest();
        String action = HumanVerificationService.SEND_LOGIN_CODE;
        for (int i = 0; i < 7; i++) service.issue(action, "image", issue);
        var session = (MockHttpSession) issue.getSession();
        var other = service.issue(HumanVerificationService.SEND_REGISTER_CODE, "image", issue);
        assertThat(service.verify(HumanVerificationService.SEND_REGISTER_CODE,
                answer(session, other, "777777"))).isEqualTo(PASSED);
        var busy = service.issue(action, "image", issue);
        assertThat(service.verify(action, answer(session, busy, "777777"))).isEqualTo(ADDITIONAL);
        var old = service.issue(action, "image", issue);
        now.addAndGet(HumanVerificationService.EXPIRY.toNanos());
        assertThat(service.verify(action, answer(session, old, "777777"))).isEqualTo(INVALID);
        var fresh = service.issue(action, "image", issue);
        assertThat(service.verify(action, answer(session, fresh, "777777"))).isEqualTo(PASSED);
    }

    @Test
    void refreshingUnreadablePuzzlesAloneDoesNotTriggerStepUp() throws Exception {
        var issue = new MockHttpServletRequest();
        String action = HumanVerificationService.SEND_LOGIN_CODE;
        for (int i = 0; i < 7; i++) service.issue(action, "image", issue);
        var voice = service.issue(action, "audio", issue);
        now.addAndGet(Duration.ofSeconds(3).toNanos());
        assertThat(service.verify(action, answer((MockHttpSession) issue.getSession(), voice, "777777"))).isEqualTo(PASSED);
    }

    @Test
    void identicalEnvironmentProducesUnlinkableDigestsAcrossChallengesAndSessions() {
        var risk = new EmailChallengeRisk(new SecureRandom(), now::get);
        var browser = new MockHttpServletRequest();
        browser.addHeader("User-Agent", "Firefox Linux");
        browser.addHeader(EmailChallengeRisk.ENVIRONMENT_HEADER, "1.f.0.0");
        var firstSession = new EmailChallengeRisk.Scope("session-1", HumanVerificationService.SEND_LOGIN_CODE);
        var same = risk.issued("challenge-1", firstSession, browser);
        var newChallenge = risk.issued("challenge-2", firstSession, browser);
        var anotherSession = new EmailChallengeRisk.Scope("session-2", HumanVerificationService.SEND_LOGIN_CODE);
        var other = risk.issued("challenge-1", anotherSession, browser);
        assertThat(same.browser()).hasSize(32).isNotEqualTo(newChallenge.browser()).isNotEqualTo(other.browser());
        assertThat(same.device()).hasSize(32).isNotEqualTo(newChallenge.device()).isNotEqualTo(other.device());
    }

    @Test
    void changingBrowserAndMultipleTabsCannotSpendAnAdditionalAnswerTwice() throws Exception {
        String action = HumanVerificationService.SEND_REGISTER_CODE;
        var issue = new MockHttpServletRequest();
        issue.addHeader("User-Agent", "Chrome Linux");
        var first = service.issue(action, "image", issue);
        var earlier = service.issue(action, "image", issue);
        var session = (MockHttpSession) issue.getSession();
        var submit = answer(session, first, "249067");
        submit.addHeader("User-Agent", "Safari iPhone");
        assertThat(service.verify(action, submit)).isEqualTo(ADDITIONAL);
        assertThat(service.verify(action, submit)).isEqualTo(INVALID);
        assertThat(service.verify(action, answer(session, earlier, "777777"))).isEqualTo(ADDITIONAL);
        var retry = service.issue(action, "audio", issue);
        var sibling = service.issue(action, "image", issue);
        assertThat(service.verify(action, answer(new MockHttpSession(), retry, "777777"))).isEqualTo(INVALID);
        assertThat(service.verify(HumanVerificationService.SEND_LOGIN_CODE, answer(session, retry, "777777"))).isEqualTo(INVALID);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var a = threads.submit(() -> service.verify(action, answer(session, retry, "777777")));
            var b = threads.submit(() -> service.verify(action, answer(session, sibling, "777777")));
            assertThat(java.util.List.of(a.get(), b.get())).containsExactlyInAnyOrder(PASSED, INVALID);
        }
    }

    @Test
    void stepUpRequiresFreshCorrectAnswerAndNeverReplacesMailAuthorization() throws Exception {
        var controller = new UserController();
        var users = mock(UserMapper.class);
        var email = mock(EmailService.class);
        var accounts = mock(AccountSecurityService.class);
        ReflectionTestUtils.setField(controller, "humanVerification", service);
        ReflectionTestUtils.setField(controller, "userMapper", users);
        ReflectionTestUtils.setField(controller, "emailService", email);
        ReflectionTestUtils.setField(controller, "accountSecurityService", accounts);
        var issue = new MockHttpServletRequest();
        String action = HumanVerificationService.SEND_SECURITY_CODE;
        var challenge = service.issue(action, "image", issue);
        var session = (MockHttpSession) issue.getSession();
        var submit = answer(session, challenge, "249067");
        submit.addHeader(EmailChallengeRisk.ENVIRONMENT_HEADER, "1.f.0.1");
        String address = "human-additional@example.test";
        assertThat(controller.sendCode(address, "change-password", submit).getCode()).isEqualTo(401);
        var owner = new Users();
        owner.setUserId(54321L);
        owner.setEmail(address);
        when(accounts.validateSession(any())).thenReturn(owner);
        assertThat(controller.sendCode("another@example.test", "change-password", submit).getMsg()).contains("绑定邮箱");
        assertThat(controller.sendCode(address, "change-password", submit).getCode()).isEqualTo(428);
        var wrong = service.issue(action, "audio", issue);
        assertThat(controller.sendCode(address, "change-password", answer(session, wrong, "000000")).getCode()).isEqualTo(500);
        verifyNoInteractions(users, email);
        var valid = service.issue(action, "audio", issue);
        var finalAnswer = answer(session, valid, "777777");
        assertThat(controller.sendCode(address, "change-password", finalAnswer).getCode()).isEqualTo(200);
        assertThat(controller.sendCode(address, "change-password", finalAnswer).getCode()).isEqualTo(500);
        verify(email).sendCodeEmail(eq(address), matches("[0-9]{6}"), eq("change-password"));
    }

    @Test
    void onlySendingEmailCodesRequiresAOneTimeServerChallenge() throws Exception {
        var controller = new UserController();
        var users = mock(UserMapper.class);
        var email = mock(EmailService.class);
        var accounts = mock(AccountSecurityService.class);
        ReflectionTestUtils.setField(controller, "humanVerification", service);
        ReflectionTestUtils.setField(controller, "userMapper", users);
        ReflectionTestUtils.setField(controller, "emailService", email);
        ReflectionTestUtils.setField(controller, "accountSecurityService", accounts);
        var noProof = new MockHttpServletRequest();
        assertThat(controller.login(new LoginDTO(), noProof).getMsg()).isEqualTo("账号不能为空");
        assertThat(controller.loginByCode(new LoginDTO(), noProof).getMsg()).isEqualTo("验证码错误或已失效，请重新获取");
        for (String obsolete : java.util.List.of("login-password","login-email","register","activate-identity","activate-account"))
            assertThat(service.issue(obsolete,"icon",noProof)).isNull();
        assertThat(controller.sendCode("captcha-login@example.test", "login", noProof).getMsg()).startsWith("人机");
        assertThat(controller.sendCode("captcha-register@example.test", "register", noProof).getMsg()).startsWith("人机");
        verifyNoInteractions(users, email, accounts);

        var issueRequest = new MockHttpServletRequest();
        var registerCodeProof = service.issue(HumanVerificationService.SEND_REGISTER_CODE, "image", issueRequest);
        var sendRequest = answer((MockHttpSession) issueRequest.getSession(false), registerCodeProof, "249067");
        assertThat(controller.sendCode("captcha-register@example.test", "register", sendRequest).getCode()).isEqualTo(200);
        verify(email).sendCodeEmail(eq("captcha-register@example.test"), matches("[0-9]{6}"), eq("register"));
        assertThat(controller.sendCode("captcha-register@example.test", "register", sendRequest).getMsg()).startsWith("人机");

        var current = new Users();
        current.setUserId(1L);
        current.setEmail("captcha-private@example.test");
        when(accounts.validateSession(any())).thenReturn(current);
        assertThat(controller.sendCode("captcha-private@example.test", "change-password", noProof).getMsg()).startsWith("人机");
        var securityProof = service.issue(HumanVerificationService.SEND_SECURITY_CODE, "image", issueRequest);
        var securityRequest = answer((MockHttpSession)issueRequest.getSession(false),securityProof,"777777");
        assertThat(controller.sendCode("captcha-private@example.test","change-password",securityRequest).getCode()).isEqualTo(200);
        verify(email).sendCodeEmail(eq("captcha-private@example.test"), matches("[0-9]{6}"), eq("change-password"));
    }

    private static MockHttpServletRequest answer(MockHttpSession session, HumanVerificationService.Challenge challenge, String value) {
        var request = new MockHttpServletRequest();
        request.setSession(session);
        request.addHeader(HumanVerificationService.CHALLENGE_HEADER, challenge.id());
        request.addHeader(HumanVerificationService.ANSWER_HEADER, value);
        return request;
    }

    private static ByteArrayInputStream media(HumanVerificationService.Challenge challenge) {
        return new ByteArrayInputStream(Base64.getDecoder().decode(challenge.content()));
    }
}
