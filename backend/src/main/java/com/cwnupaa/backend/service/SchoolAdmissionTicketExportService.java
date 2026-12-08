package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.entity.SignupPersonal;
import com.cwnupaa.backend.entity.SignupTeam;
import com.cwnupaa.backend.entity.SignupTeamDetail;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.EventMapper;
import com.cwnupaa.backend.mapper.SignupPersonalMapper;
import com.cwnupaa.backend.mapper.SignupTeamDetailMapper;
import com.cwnupaa.backend.mapper.SignupTeamMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Credential;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Owner;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Session;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Service
public class SchoolAdmissionTicketExportService {
    private static final String APPROVED = "approved";
    private static final String IN_SCHOOL_PERSON = """
            EXISTS (SELECT 1 FROM users u JOIN major m ON m.major_id = u.major_id
                      JOIN school s ON s.school_id = m.school_id
                     WHERE u.user_id = signup_personal.user_id AND s.university_id = {0})
            """;
    private static final String IN_SCHOOL_TEAM = """
            EXISTS (SELECT 1 FROM signup_team_detail d WHERE d.signup_team_id = signup_team.signup_id)
            AND NOT EXISTS (SELECT 1 FROM signup_team_detail d
                              LEFT JOIN users u ON u.user_id = d.user_id
                              LEFT JOIN major m ON m.major_id = u.major_id
                              LEFT JOIN school s ON s.school_id = m.school_id
                             WHERE d.signup_team_id = signup_team.signup_id
                               AND (s.university_id IS NULL OR s.university_id <> {0}))
            """;
    private final SchoolAdminScope scope;
    private final EventMapper events;
    private final SignupPersonalMapper personalSignups;
    private final SignupTeamMapper teamSignups;
    private final SignupTeamDetailMapper teamDetails;
    private final UserMapper users;
    private final BoardAdmissionTicketService boardTickets;
    private final AdmissionTicketPdfService pdf;

    public SchoolAdmissionTicketExportService(SchoolAdminScope scope, EventMapper events,
                                               SignupPersonalMapper personalSignups, SignupTeamMapper teamSignups,
                                               SignupTeamDetailMapper teamDetails, UserMapper users,
                                               BoardAdmissionTicketService boardTickets, AdmissionTicketPdfService pdf) {
        this.scope = scope;
        this.events = events;
        this.personalSignups = personalSignups;
        this.teamSignups = teamSignups;
        this.teamDetails = teamDetails;
        this.users = users;
        this.boardTickets = boardTickets;
        this.pdf = pdf;
    }

    public List<Session> sessions(Long eventId) {
        Event event = loadEvent(eventId);
        List<Session> sessions = new ArrayList<>();
        if (eventProofOpen(event)) sessions.add(new Session(null, event.getName(), true, event.getEventEnd()));
        boardTickets.sessions(eventId).stream().filter(Session::downloadOpen).forEach(sessions::add);
        return sessions;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Export prepare(Long eventId, Long boardId, Long universityId) {
        Event event = loadEvent(eventId);
        if (boardId == null) {
            if (!eventProofOpen(event)) throw new ResponseStatusException(HttpStatus.CONFLICT, "赛事参赛证明尚未开放或已停止下载");
        } else {
            var board = boardTickets.board(eventId, boardId, false);
            if (board == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "赛事不存在该场次");
            if (!boardTickets.isOpen(boardId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "该场次尚未开放参赛证明下载");
            event.setName(event.getName() + " - " + board.getName());
            String rules = boardTickets.rules(boardId);
            if (rules != null) event.setAdmissionTicketRules(rules);
        }

        List<Ticket> tickets = Integer.valueOf(1).equals(event.getIsTeam())
                ? prepareTeams(event, boardId, universityId) : prepareIndividuals(event, boardId, universityId);
        if (tickets.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "本校暂无可导出的参赛证明");
        return new Export(safeName(event.getName(), "赛事") + "_参赛证明.zip", List.copyOf(tickets));
    }

    private List<Ticket> prepareIndividuals(Event event, Long boardId, Long universityId) {
        List<SignupPersonal> signups = personalSignups.selectList(new QueryWrapper<SignupPersonal>()
                .eq("event_id", event.getEventId()).eq("status", APPROVED).apply(IN_SCHOOL_PERSON, universityId)
                .orderByAsc("signup_id"));
        Map<Long, Users> schoolUsers = loadSchoolUsers(signups.stream().map(SignupPersonal::getUserId).toList(), universityId);
        List<Ticket> tickets = new ArrayList<>();
        for (SignupPersonal signup : signups) {
            Users user = schoolUsers.get(signup.getUserId());
            if (user == null) continue;
            if (boardId != null) {
                Credential credential = boardTickets.credential(boardId, new Owner(signup.getSignupId(), null, null));
                if (credential == null) continue;
                signup.setContestAccount(credential.account());
                signup.setContestPassword(credential.password());
                signup.setSeatNumber(credential.seat());
            }
            if (pdf.hasCredential(signup)) tickets.add(new Ticket(user.getRealName(), () -> pdf.renderPersonal(event, signup, user)));
        }
        return tickets;
    }

    private List<Ticket> prepareTeams(Event event, Long boardId, Long universityId) {
        List<SignupTeam> signups = teamSignups.selectList(new QueryWrapper<SignupTeam>()
                .eq("event_id", event.getEventId()).eq("status", APPROVED).apply(IN_SCHOOL_TEAM, universityId)
                .orderByAsc("signup_id"));
        if (signups.isEmpty()) return List.of();
        List<SignupTeamDetail> details = teamDetails.selectList(new QueryWrapper<SignupTeamDetail>()
                .in("signup_team_id", signups.stream().map(SignupTeam::getSignupId).toList())
                .orderByAsc("member_order", "detail_id"));
        Map<Long, List<SignupTeamDetail>> detailsByTeam = details.stream().collect(Collectors.groupingBy(SignupTeamDetail::getSignupTeamId));
        Map<Long, Users> schoolUsers = loadSchoolUsers(details.stream().map(SignupTeamDetail::getUserId).toList(), universityId);
        List<Ticket> tickets = new ArrayList<>();
        for (SignupTeam signup : signups) {
            List<SignupTeamDetail> members = detailsByTeam.getOrDefault(signup.getSignupId(), List.of());
            if (members.isEmpty() || members.stream().anyMatch(member -> !schoolUsers.containsKey(member.getUserId()))) continue;
            if (boardId != null) {
                signup.setContestAccount(null);
                signup.setContestPassword(null);
                signup.setSeatNumber(null);
            }
            for (int i = 0; i < members.size(); i++) {
                SignupTeamDetail member = members.get(i);
                Users user = schoolUsers.get(member.getUserId());
                List<Users> visibleMembers = i == 0
                        ? members.stream().map(item -> schoolUsers.get(item.getUserId())).toList() : List.of(user);
                Ticket ticket = prepareTeamTicket(event, boardId, signup, member, user, visibleMembers);
                if (ticket != null) tickets.add(ticket);
            }
        }
        return tickets;
    }

    private Ticket prepareTeamTicket(Event event, Long boardId, SignupTeam signup, SignupTeamDetail member, Users user,
                                     List<Users> visibleMembers) {
        if (boardId != null) {
            Credential credential = boardTickets.credential(boardId, new Owner(null, signup.getSignupId(), member.getDetailId()));
            if (credential == null) return null;
            member.setContestAccount(credential.account());
            member.setContestPassword(credential.password());
            member.setSeatNumber(credential.seat());
            return pdf.hasCredential(null, member)
                    ? new Ticket(user.getRealName(), () -> pdf.renderTeam(event, signup, member, user, visibleMembers)) : null;
        }
        SignupTeamDetail personal = pdf.hasCredential(null, member) ? member : null;
        return pdf.hasCredential(signup, personal)
                ? new Ticket(user.getRealName(), () -> pdf.renderTeam(event, signup, personal, user, visibleMembers)) : null;
    }

    private Map<Long, Users> loadSchoolUsers(Collection<Long> userIds, Long universityId) {
        var ids = userIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) return Map.of();
        return users.selectList(new QueryWrapper<Users>()
                        .select("user_id", "major_id", "real_name", "number_id", "gender", "grade_year", "edu_bg", "id_photo_file_id")
                        .in("user_id", ids)).stream().filter(user -> scope.containsUser(user, universityId))
                .collect(Collectors.toMap(Users::getUserId, Function.identity()));
    }

    private Event loadEvent(Long eventId) {
        Event event = events.selectById(eventId);
        if (event == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "赛事不存在");
        return event;
    }

    private static boolean eventProofOpen(Event event) {
        return Boolean.TRUE.equals(event.getAdmissionTicketOpen())
                && (event.getEventEnd() == null || LocalDateTime.now().isBefore(event.getEventEnd()));
    }

    private static String safeName(String name, String fallback) {
        if (!StringUtils.hasText(name)) return fallback;
        String cleaned = name.replaceAll("[\\p{Cntrl}<>:\"/\\\\|?*]", "_").strip();
        if (cleaned.codePointCount(0, cleaned.length()) > 80) return cleaned.substring(0, cleaned.offsetByCodePoints(0, 80));
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    public static final class Export {
        private final String fileName;
        private final List<Ticket> tickets;

        private Export(String fileName, List<Ticket> tickets) {
            this.fileName = fileName;
            this.tickets = tickets;
        }

        public String fileName() { return fileName; }

        public void writeTo(OutputStream output) throws IOException {
            try (ExportArchive archive = new ExportArchive(output)) {
                archive.setLevel(Deflater.NO_COMPRESSION);
                for (int i = 0; i < tickets.size(); i++) {
                    Ticket ticket = tickets.get(i);
                    byte[] pdfBytes;
                    try {
                        pdfBytes = ticket.render().render();
                    } catch (Exception e) {
                        throw new IOException("参赛证明生成失败");
                    }
                    archive.putNextEntry(new ZipEntry((i + 1) + "_" + safeName(ticket.name(), "参赛选手") + "_参赛证明.pdf"));
                    archive.write(pdfBytes);
                    archive.closeEntry();
                    archive.flush();
                }
                archive.complete();
            }
        }
    }

    @FunctionalInterface
    private interface TicketRender { byte[] render() throws Exception; }

    private record Ticket(String name, TicketRender render) { }

    private static final class ExportArchive extends ZipOutputStream {
        private boolean complete;

        private ExportArchive(OutputStream output) { super(output); }

        private void complete() throws IOException {
            finish();
            complete = true;
        }

        @Override
        public void close() throws IOException {
            // A failed render must never produce a valid ZIP that omits the remaining tickets.
            if (complete) super.close();
            else def.end();
        }
    }
}
