package com.cwnupaa.backend.service;

import com.cwnupaa.backend.vo.RankItemVO;
import java.math.BigDecimal;
import java.util.*;
import static com.cwnupaa.backend.service.ContestRatingCalculator.*;

final class ContestRatingRound {
    record Unit(RankItemVO standing, List<Long> users, String group) {}
    record Change(String group, double rank, int participants, State before, State after) {
        int delta() { return after.rating() - before.rating(); }
    }
    private record Seed(List<Long> users, double rank, int internal) {}

    static List<Unit> entrants(List<RankItemVO> rows, boolean teams, boolean grouped, Map<Long, ExternalBoardRatingIdentities.Match> imports,
                               Map<Long, String> signupGroups, Set<Long> staff) {
        // Prefer a registered account's actual entry over a matching imported roster entry.
        Set<Long> registered = new HashSet<>();
        List<Unit> imported = new ArrayList<>(), direct = new ArrayList<>();
        for (var row : rows) {
            if (!row.getHasSubmission()) continue;
            List<Long> memberIds = row.getMemberIds();
            if ((memberIds == null || memberIds.isEmpty()) && !teams) memberIds = List.of(row.getItemId());
            if (memberIds == null) continue;
            var members = new LinkedHashSet<Long>();
            String group = grouped ? Objects.toString(row.getGroup(), "") : "";
            for (Long id : memberIds) {
                if (id == null) continue;
                if (id < 0) {
                    var match = imports.get(id);
                    if (match == null) continue;
                    id = match.user();
                    if (grouped && match.group() != null) group = match.group();
                } else registered.add(id);
                if (!staff.contains(id)) members.add(id);
            }
            if (grouped && !actualDivision(group) && !members.isEmpty()) {
                var divisions = members.stream().map(id -> signupGroups.getOrDefault(id, "")).distinct().toList();
                if (divisions.size() == 1) group = divisions.getFirst();
            }
            if (!members.isEmpty())
                (row.getItemId() < 0 ? imported : direct).add(new Unit(row, List.copyOf(members), actualDivision(group) ? group.strip() : ""));
        }
        for (var unit : imported) {
            var unique = unit.users().stream().filter(id -> !registered.contains(id)).toList();
            if (!unique.isEmpty()) direct.add(new Unit(unit.standing(), unique, unit.group()));
        }
        // An ambiguous duplicate team/person must never receive two settlements on one board.
        var counts = new HashMap<Long, Integer>();
        direct.forEach(unit -> unit.users().forEach(id -> counts.merge(id, 1, Integer::sum)));
        return direct.stream().map(unit -> new Unit(unit.standing(),
                unit.users().stream().filter(id -> counts.get(id) == 1).toList(), unit.group()))
                .filter(unit -> !unit.users().isEmpty()).toList();
    }

    private static final Set<String> PARTICIPATION_FLAGS = Set.of("star","girl","official","default","打星","打星选手","打星队","打星队伍","打星参赛",
            "普通","普通组","普通队伍","正式","正式队","正式队伍","正式参赛","女队","女生队","女生组","女生队伍");
    static boolean actualDivision(String value) {
        return value != null && !value.isBlank() && !PARTICIPATION_FLAGS.contains(value.strip().toLowerCase(Locale.ROOT));
    }

    static Map<Long, Change> calculate(List<Unit> entrants, boolean xcpc, Set<Long> staff, Map<Long, State> previous) {
        var byGroup = new TreeMap<String, List<Unit>>();
        entrants.forEach(unit -> byGroup.computeIfAbsent(unit.group(), ignored -> new ArrayList<>()).add(unit));
        Map<Long, Change> result = new LinkedHashMap<>();
        Comparator<RankItemVO> order = xcpc
                ? Comparator.comparingInt((RankItemVO r) -> Objects.requireNonNullElse(r.getSolved(), 0)).reversed()
                    .thenComparingLong(r -> Objects.requireNonNullElse(r.getPenalty(), 0L))
                : Comparator.comparing((RankItemVO r) -> Objects.requireNonNullElse(r.getTotalScore(), BigDecimal.ZERO)).reversed()
                    .thenComparingLong(r -> Objects.requireNonNullElse(r.getPenaltyMillis(), 0L));
        byGroup.forEach((group, units) -> {
            if (units.size() + staff.size() < 5) return;
            units.sort(Comparator.comparing(Unit::standing, order).thenComparing(u -> u.standing().getItemId()));
            var seeds = new ArrayList<Seed>();
            for (int first = 0; first < units.size();) {
                int end = first + 1;
                while (end < units.size() && order.compare(units.get(first).standing(), units.get(end).standing()) == 0) end++;
                double rank = (first + 1 + end) / 2.0;
                for (int index = first; index < end; index++) {
                    List<Long> members = units.get(index).users();
                    int average = (int)Math.round(members.stream().mapToInt(id -> previous.getOrDefault(id, State.INITIAL).internal()).average().orElseThrow());
                    seeds.add(new Seed(members, rank, average));
                }
                first = end;
            }
            staff.stream().sorted().forEach(id -> seeds.add(new Seed(List.of(id), 1, previous.getOrDefault(id, State.INITIAL).internal())));
            if (seeds.stream().allMatch(s -> s.rank() == seeds.getFirst().rank())) return;
            int[] deltas = performanceDeltas(seeds.stream().map(seed -> new Input(seed.internal(), seed.rank())).toList());
            for (int i = 0; i < seeds.size(); i++) {
                var seed = seeds.get(i);
                int performance = deltas[i];
                int common = 0;
                if (seed.users().size() > 1) {
                    var team = seed.users().stream().map(id -> previous.getOrDefault(id, State.INITIAL)).toList();
                    int meanDelta = (int)Math.round(team.stream().mapToInt(s -> s.advance(performance).rating() - s.rating()).average().orElseThrow());
                    common = Math.max(meanDelta, -team.stream().mapToInt(State::rating).min().orElseThrow());
                }
                for (long id : seed.users()) {
                    var before = previous.getOrDefault(id, State.INITIAL);
                    var after = before.advance(performance);
                    if (seed.users().size() > 1 && after.rating() - before.rating() != common) after = before.advanceTeam(common);
                    var change = new Change(group, seed.rank(), seeds.size(), before, after);
                    // A staff member may serve every group but earn only their best first-place result.
                    result.merge(id, change, (a, b) -> b.delta() > a.delta() ? b : a);
                }
            }
        });
        return result;
    }
}
