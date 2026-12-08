package com.cwnupaa.backend.service.qqbot;

import com.cwnupaa.backend.service.qqbot.QqBotConnection.GroupMessage;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Short-lived, per-sender evidence for invitations sent as adjacent, separate messages. */
public final class BotAdFragments {
    private static final Duration WINDOW = Duration.ofSeconds(90);
    private static final Duration REPORT_CONTEXT = Duration.ofSeconds(30);
    private static final int MAX_SENDERS = 2048;
    private static final int MAX_PARTS = 6;
    private static final int MAX_TEXT = 4096;
    private static final Pattern SHORT_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_+.-]{1,31}");
    private static final Pattern NAMED_LABEL = Pattern.compile("[\\p{IsHan}A-Za-z][\\p{IsHan}A-Za-z0-9·_+.-]{1,23}");
    private static final Pattern NON_LABEL = Pattern.compile(
            "^(?:今天|明天|昨天|请问|谢谢|我想|有人|这是|不要|请勿)|(?:学号|编号|号码|活动|培训|比赛|报名|作业|学分|学时|课程|考试|验证码|表情)$");
    private static final Pattern WELCOME = Pattern.compile("欢迎(?:大家|各位|同学们)?");
    private static final Pattern INVITATION = Pattern.compile("欢迎(?:大家|各位|同学们)?(?:加入|加群|进群|入群)");
    private static final Pattern JOIN_WORD = Pattern.compile("加入|加群|进群|入群");
    private static final String DESTINATION_NUMBER = "[\\s:：,，]*([1-9][0-9]{4,11})";
    private static final Pattern JOIN_WITH_NUMBER = Pattern.compile("(?:" + JOIN_WORD + ")" + DESTINATION_NUMBER);
    private static final Pattern WELCOME_WITH_NUMBER = Pattern.compile("(?:" + WELCOME + ")[\\s,，]*" + JOIN_WITH_NUMBER);
    private static final Pattern NUMBER_WITH_WELCOME = Pattern.compile("([1-9][0-9]{4,11})[\\s,，:：]*"+WELCOME+"[\\s,，]*"+JOIN_WORD);
    private static final Pattern TRAILING_PUNCTUATION = Pattern.compile("[，,：:；;。！!]+$");
    private static final Pattern GROUP_LABEL = Pattern.compile("(?i)(?:QQ|Q)?(?:交流群|群聊|讨论群|群)[：:。；;，,]?");
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,12}");
    private static final Pattern GROUP = Pattern.compile("群|社群|群聊|group", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN = Pattern.compile("加(?:入|群)|进群|入群|进来|邀请|扫码|拉人|招募|来群");
    private static final Pattern OFFICIAL = Pattern.compile(
            "到梦空间|报名时间|活动时间|报名截止|统一补签|活动\\s*(?:ID|编号)|赛事\\s*(?:ID|编号)|培训\\s*(?:ID|编号)|学号|证书编号|发放学时|请勿加群|不要加群|谨防诈骗|^\\s*(?:引用[:：]|转发(?:自|消息|聊天记录|[:：])|【聊天记录】|\\[聊天记录\\])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTENSIBLE_NUMBER = Pattern.compile("(?<![0-9])[1-9][0-9]{4,10}$");
    private static final Pattern NUMBER = Pattern.compile("(?<![0-9])[1-9][0-9]{4,11}(?![0-9])");

    // Bare destinations that also match a phone number, calendar date or campus student ID are too ambiguous.
    private static final Pattern PERSONAL_NUMBER = Pattern.compile(
            "1[3-9][0-9]{9}|(?:19|20)[0-9]{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])|(?:19|20)[0-9]{10}");
    private static final Pattern NUMBER_CONTEXT = Pattern.compile(
            "(?:活动|赛事|培训|报名|证书|项目|订单|课程|作业|会议|房间)\\s*(?:ID|编号|号码|号|代码)|"
            + "到梦空间|报名(?:时间|入口|链接|名单|方式|流程)|(?:参加|参与|报名)(?:培训|比赛|活动|项目)|"
            + "学号|验证码|联系电话|手机号|身份证号|个人\\s*(?:Q{1,2}|号码)|"
            + "(?:联系(?:人|老师|同学|方式)|(?:我的|本人|负责人(?:的)?)\\s*Q{1,2})", Pattern.CASE_INSENSITIVE);
    enum Invitation { NONE, NAMED, DIRECT }

    private record Sender(String appId, String groupId, String userId) {}
    // Retain only text drawn from the configured signature, never the surrounding chat.
    private record SignaturePart(Instant at, String id, String head, String tail, boolean whole) {}
    private static final class Window {
        final List<GroupMessage> messages = new ArrayList<>(MAX_PARTS + 1);
        final List<SignaturePart> signature = new ArrayList<>();
        Instant lastSeen;
        Instant interruptedAt;
        Instant reportAt;
        Instant numberContextAt;
        Instant noticeFrom;
        Instant noticeThrough;
    }

    private final Clock clock;
    private final Map<Sender,Window> windows = new LinkedHashMap<>(128,.75f,true);
    private Instant nextSweep = Instant.MIN;

    public BotAdFragments() { this(Clock.systemUTC()); }
    BotAdFragments(Clock clock) { this.clock = clock; }

    private static Sender sender(GroupMessage m) { return new Sender(m.appId(),m.groupId(),m.userId()); }

    /** A role change, quote, unrelated chat, or protected notice breaks the sequence. Keep no such text. */
    public synchronized void clear(GroupMessage m) {
        if (m == null || m.sentAt() == null) return;
        Instant now = clock.instant();
        if (m.sentAt().isBefore(now.minus(WINDOW)) || m.sentAt().isAfter(now.plusSeconds(5))) return;
        Window window = windows.get(sender(m));
        if (window == null) return;
        if (m.forwarded() || !"member".equals(m.role())) interruptSignature(window,m);
        if (window.interruptedAt == null || window.interruptedAt.isBefore(m.sentAt())) window.interruptedAt=m.sentAt();
        window.messages.removeIf(old -> !old.sentAt().isAfter(window.interruptedAt));
    }

    // An explicit scam report can span a warning and a pasted example. Store only
    // the time so a warning already delivered while an AI request is pending also protects the example.
    public synchronized void noteReport(GroupMessage message) {
        Window window = window(sender(message), clock.instant());
        if (window.reportAt == null || window.reportAt.isBefore(message.sentAt())) window.reportAt = message.sentAt();
        clear(message);
    }

    public synchronized boolean nearReport(GroupMessage message) {
        Window window = windows.get(sender(message));
        return window != null && window.reportAt != null
                && Duration.between(window.reportAt, message.sentAt()).abs().compareTo(REPORT_CONTEXT) <= 0;
    }

    private static boolean freshNoticeMessage(GroupMessage m, Instant now) {
        return m != null && "member".equals(m.role()) && !m.forwarded() && m.content()!=null && m.sentAt()!=null
                && m.messageId()!=null && !m.messageId().isBlank() && m.appId()!=null && m.groupId()!=null && m.userId()!=null
                && !m.sentAt().isBefore(now.minus(WINDOW)) && !m.sentAt().isAfter(now.plusSeconds(5));
    }

    private static SignaturePart signaturePart(GroupMessage m) {
        String text = BotModerationClassifier.associationText(m.content());
        String name = BotModerationClassifier.ASSOCIATION_SIGNATURE;
        if (!text.isEmpty() && name.contains(text)) {
            return new SignaturePart(m.sentAt(), m.messageId(), text, text, true);
        }
        int head = Math.min(text.length(), name.length() - 1);
        int tail = head;
        while (head > 0 && !text.regionMatches(0, name, name.length() - head, head)) head--;
        while (tail > 0 && !text.regionMatches(text.length() - tail, name, 0, tail)) tail--;
        return new SignaturePart(m.sentAt(), m.messageId(),
                name.substring(name.length() - head), name.substring(0, tail), false);
    }

    private static boolean completesSignature(List<SignaturePart> pieces, int end) {
        SignaturePart last = pieces.get(end);
        if (last.head().isEmpty()) return false;
        String name = BotModerationClassifier.ASSOCIATION_SIGNATURE;
        StringBuilder before = new StringBuilder();
        for (int i = end - 1; i >= 0 && before.length() < name.length() - 1; i--) {
            SignaturePart prior = pieces.get(i);
            if (prior.at().isBefore(last.at().minus(WINDOW))) break;
            before.insert(0, prior.tail());
            if (!prior.whole()) break;
        }
        String prefix = before.substring(Math.max(0, before.length() - name.length() + 1));
        return (prefix + last.head()).contains(name);
    }

    private static void insertSignaturePart(Window w, SignaturePart part) {
        if (w.signature.stream().anyMatch(old -> old.id().equals(part.id()))) return;
        w.signature.add(part);
        w.signature.sort(Comparator.comparing(SignaturePart::at));
        // At most one message per character plus an equal number of order/barrier markers.
        if (w.signature.size()>2*BotModerationClassifier.ASSOCIATION_SIGNATURE.length()) w.signature.removeFirst();
    }

    private static void interruptSignature(Window w,GroupMessage m) {
        if (!w.signature.isEmpty() && m.messageId()!=null) insertSignaturePart(w,new SignaturePart(m.sentAt(), m.messageId(), "", "", false));
    }

    private static void markNotice(Window w, Instant at) {
        Instant start=at.minus(WINDOW), end=at.plus(WINDOW);
        if (w.noticeThrough==null || start.isAfter(w.noticeThrough) || end.isBefore(w.noticeFrom)) {
            w.noticeFrom=start;
            w.noticeThrough=end;
        } else {
            if (start.isBefore(w.noticeFrom)) w.noticeFrom=start;
            if (end.isAfter(w.noticeThrough)) w.noticeThrough=end;
        }
    }

    private static boolean protectedAt(Window w, Instant at, Instant now) {
        return w!=null && w.noticeThrough!=null && !now.isAfter(w.noticeThrough)
                && !at.isBefore(w.noticeFrom) && !at.isAfter(w.noticeThrough);
    }

    /** Observe before the ad gate. Ordinary chat without an active signature leaves no record. */
    public synchronized boolean observeAssociationNotice(GroupMessage m) {
        Instant now=clock.instant();
        if (!freshNoticeMessage(m,now)) return false;
        Sender key=sender(m);
        Window w=windows.get(key);
        if (BotModerationClassifier.associationNotice(m.content())) {
            w=window(key,now);
            markNotice(w,m.sentAt());
            interruptSignature(w,m);
        } else {
            SignaturePart part=signaturePart(m);
            if (part.head().isEmpty() && part.tail().isEmpty()) {
                if (w!=null) interruptSignature(w,m);
            } else {
                w=window(key,now);
                w.signature.removeIf(old -> old.at().isBefore(now.minus(WINDOW)));
                insertSignaturePart(w,part);
                for (int i = 0; i < w.signature.size(); i++) {
                    if (completesSignature(w.signature, i)) markNotice(w, w.signature.get(i).at());
                }
            }
        }
        if (!protectedAt(w,m.sentAt(),now)) return false;
        clear(m);
        return true;
    }

    /** Recheck queued evidence immediately before review and recall, including a subsequently delivered signature. */
    public synchronized boolean nearAssociationNotice(GroupMessage m) {
        Instant now=clock.instant();
        if (m==null || m.content()==null || m.sentAt()==null) return false;
        return BotModerationClassifier.associationNotice(m.content()) || protectedAt(windows.get(sender(m)),m.sentAt(),now);
    }

    public synchronized void clear(String appId, String groupId) {
        windows.keySet().removeIf(s -> s.appId().equals(appId) && s.groupId().equals(groupId));
    }

    /** Business references and contact details can explain a separate number. Retain only their timestamp. */
    public synchronized void observeNumberContext(GroupMessage m) {
        Instant now=clock.instant();
        if (!freshNoticeMessage(m,now) || !numberContext(m.content())) return;
        Window w=window(sender(m),now);
        if (w.numberContextAt==null || m.sentAt().isAfter(w.numberContextAt)) w.numberContextAt=m.sentAt();
    }

    static boolean numberContext(String text) {
        return text!=null && NUMBER_CONTEXT.matcher(text).find();
    }

    public synchronized boolean hasNumberContext(List<GroupMessage> parts) {
        return invitation(parts)==Invitation.DIRECT && nearNumberContext(parts);
    }

    private boolean nearNumberContext(List<GroupMessage> parts) {
        Window w=windows.get(sender(parts.getFirst()));
        return w!=null && w.numberContextAt!=null
                && !w.numberContextAt.isBefore(parts.getFirst().sentAt().minus(WINDOW))
                && !w.numberContextAt.isAfter(parts.getLast().sentAt().plus(WINDOW));
    }

    /** A cheap gate for the gateway. Inspect only candidate fragments from an enabled group. */
    public static boolean canStartOrContinue(GroupMessage m) {
        if (m == null || !"member".equals(m.role()) || m.forwarded() || m.content() == null) return false;
        String text = BotGroupDestinations.piece(word(m.content()));
        return (!text.isBlank() || m.groupInvite()) && text.length() <= 512 && retainedCharacters(m) <= MAX_TEXT && !OFFICIAL.matcher(text).find()
                && (DIGITS.matcher(text).matches() || SHORT_NAME.matcher(text).matches() || nameLabel(word(text))
                || WELCOME.matcher(word(text)).matches() || GROUP.matcher(text).find()
                || JOIN.matcher(text).find() || m.groupInvite() || BotModerationClassifier.isGroupInviteUrl(text));
    }

    private static String word(String text) {
        return TRAILING_PUNCTUATION.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC).strip()).replaceFirst("");
    }

    private static boolean nameLabel(String text) {
        return NAMED_LABEL.matcher(text).matches() && !NON_LABEL.matcher(text).find()
                && !WELCOME.matcher(text).matches() && !JOIN_WORD.matcher(text).matches() && !INVITATION.matcher(text).matches();
    }

    static String directInviteNumber(String text) {
        return text == null ? null : destinationIn(WELCOME_WITH_NUMBER, word(text));
    }

    static boolean personalDestination(String text) {
        String value=word(text);
        var match=WELCOME_WITH_NUMBER.matcher(value);
        if (!match.matches()) match=NUMBER_WITH_WELCOME.matcher(value);
        return match.matches() && PERSONAL_NUMBER.matcher(match.group(1)).matches();
    }

    static String directDestination(String text) {
        String value = word(text);
        return bareNumber(value) ? value : destinationIn(JOIN_WITH_NUMBER,value);
    }

    static boolean bareNumber(String value) {
        return NUMBER.matcher(value).matches() && !PERSONAL_NUMBER.matcher(value).matches();
    }

    private static String destinationIn(Pattern pattern, String text) {
        var match = pattern.matcher(text);
        return match.matches() && !PERSONAL_NUMBER.matcher(match.group(1)).matches() ? match.group(1) : null;
    }

    /** Parse a complete invitation in send order, without assuming the number identifies a group. */
    static Invitation invitation(List<GroupMessage> parts) {
        if (parts == null || parts.isEmpty() || parts.size() > MAX_PARTS) return Invitation.NONE;
        GroupMessage first = parts.getFirst();
        Instant previous = first == null ? null : first.sentAt();
        if (previous == null) return Invitation.NONE;
        for (GroupMessage part : parts) {
            if (!canStartOrContinue(part) || part.sentAt() == null || part.sentAt().isBefore(previous)
                    || part.sentAt().isAfter(first.sentAt().plus(WINDOW)) || !sender(first).equals(sender(part))) return Invitation.NONE;
            previous = part.sentAt();
        }
        if (destinationIn(NUMBER_WITH_WELCOME,word(joined(parts).content()))!=null) return Invitation.DIRECT;
        String intro = word(first.content());
        if (parts.size()==1) return directInviteNumber(intro)!=null ? Invitation.DIRECT : Invitation.NONE;
        if (linkOnly(first) && (parts.size()==2 && INVITATION.matcher(word(parts.getLast().content())).matches()
                || parts.size()==3 && WELCOME.matcher(word(parts.get(1).content())).matches()
                && JOIN_WORD.matcher(word(parts.getLast().content())).matches())) return Invitation.DIRECT;
        int target = 1;
        if (!INVITATION.matcher(intro).matches()) {
            if (!WELCOME.matcher(intro).matches()) return Invitation.NONE;
            String join = word(parts.get(1).content());
            if (parts.size()==2 && destinationIn(JOIN_WITH_NUMBER,join)!=null) return Invitation.DIRECT;
            if (!JOIN_WORD.matcher(join).matches()) return Invitation.NONE;
            target = 2;
        }
        if (target >= parts.size()) return Invitation.NONE;
        boolean named = nameLabel(word(parts.get(target).content()));
        if (named) target++;
        if (target >= parts.size()) return Invitation.NONE;
        var destination = parts.subList(target, parts.size());
        if (!numericOrLinkDestination(destination,named)) return Invitation.NONE;
        return named ? Invitation.NAMED : Invitation.DIRECT;
    }

    private static boolean numericOrLinkDestination(List<GroupMessage> destination,boolean named) {
        if (destination.size()==1 && linkOnly(destination.getFirst())) return true;
        StringBuilder digits = new StringBuilder();
        for (GroupMessage part : destination) {
            String text=BotGroupDestinations.piece(word(part.content()));
            if (!DIGITS.matcher(text).matches() || digits.length()+text.length()>12) return false;
            digits.append(text);
        }
        return named ? NUMBER.matcher(digits).matches() : bareNumber(digits.toString());
    }

    // A newly recognised Chinese label must not let unrelated conversation bridge an explicit group invitation.
    static boolean containsDetachedLabel(List<GroupMessage> segment) {
        for (int i = 0; i < segment.size(); i++) {
            String text = segment.get(i).content().strip();
            if (nameLabel(word(text)) && !SHORT_NAME.matcher(text).matches() && !GROUP.matcher(text).find() && !JOIN.matcher(text).find()
                    && (i + 1 == segment.size() || !GROUP_LABEL.matcher(segment.get(i + 1).content().strip()).matches())) return true;
        }
        return false;
    }

    /** Returns original messages in send order. Single-message advertisements are handled by the normal path. */
    public synchronized List<GroupMessage> add(GroupMessage m, List<String> allowedGroups) {
        if (m==null || m.sentAt()==null || m.messageId()==null || m.messageId().isBlank()) return List.of();
        Instant now = clock.instant();
        Instant oldest = now.minus(WINDOW);
        if (m.sentAt().isBefore(oldest) || m.sentAt().isAfter(now.plusSeconds(5))) return List.of();
        if (!canStartOrContinue(m) || (standalone(m) && !linkOnly(m) && !EXTENSIBLE_NUMBER.matcher(m.content().strip()).find())) {
            clear(m);
            return List.of();
        }

        Window window = window(sender(m),now);
        if (window.interruptedAt!=null && !m.sentAt().isAfter(window.interruptedAt)) return List.of();
        var parts = window.messages;
        parts.removeIf(old -> old.sentAt().isBefore(oldest));
        if (parts.stream().anyMatch(old -> old.messageId().equals(m.messageId()))) return List.of();
        parts.add(m);
        parts.sort(Comparator.comparing(GroupMessage::sentAt)); // Stable order for second-resolution timestamps.
        int chars = parts.stream().mapToInt(BotAdFragments::retainedCharacters).sum();
        while (parts.size()>MAX_PARTS || chars+parts.size()-1>MAX_TEXT) chars -= retainedCharacters(parts.removeFirst());
        int index=parts.indexOf(m);
        if(index<0) return List.of();

        for (int length=2;length<=parts.size();length++) {
            int firstStart=Math.max(0,index-length+1);
            int lastStart=Math.min(index,parts.size()-length);
            for (int start=lastStart;start>=firstStart;start--) {
                int end=start+length;
                if (parts.get(end-1).sentAt().isAfter(parts.get(start).sentAt().plus(WINDOW))) continue;
                // Never test only part of an adjacent run of digits as a different group number.
                if ((start>0 && joinDigits(parts.get(start-1),parts.get(start))) ||
                        (end<parts.size() && joinDigits(parts.get(end-1),parts.get(end)))) continue;
                if (start>0 && GROUP_LABEL.matcher(parts.get(start).content().strip()).matches()) {
                    String prefix = parts.get(start-1).content().strip();
                    if (SHORT_NAME.matcher(prefix).matches() || nameLabel(word(prefix))) continue;
                }
                var segment=parts.subList(start,end);
                if (!canCombineStandalone(segment)) continue;
                GroupMessage combined=joined(segment);
                if (prefixOfAllowedNumber(combined.content(),allowedGroups)) continue;
                Invitation invitation=invitation(segment);
                if (invitation==Invitation.DIRECT && (nearNumberContext(segment) || start>0
                        && GROUP.matcher(parts.get(start-1).content()).find())) continue;
                if (invitation==Invitation.NONE && (!GROUP.matcher(combined.content()).find()
                        || !JOIN.matcher(combined.content()).find() || containsDetachedLabel(segment))) continue;
                if (BotModerationClassifier.fragmentCandidate(segment,allowedGroups)) return List.copyOf(segment);
            }
        }
        return List.of();
    }

    private static boolean standalone(GroupMessage m) {
        return BotModerationClassifier.adCandidate(m,List.of());
    }

    private static int retainedCharacters(GroupMessage m) {
        return m.content().length() + (m.inviteUrl()==null ? 0 : m.inviteUrl().length());
    }

    private static boolean linkOnly(GroupMessage m) {
        return m.groupInvite() || BotModerationClassifier.isGroupInviteUrl(m.content().strip());
    }

    // A self-contained invitation is independent unless subsequent digit-only messages extend its number.
    private static boolean canCombineStandalone(List<GroupMessage> segment) {
        for (int i=0;i<segment.size();i++) {
            if (!standalone(segment.get(i))) continue;
            if (linkOnly(segment.get(i))) continue;
            if (i!=0) return false;
            for (int j=1;j<segment.size();j++)
                if (!DIGITS.matcher(BotGroupDestinations.piece(segment.get(j).content())).matches()
                        || !joinDigits(segment.get(j-1),segment.get(j))) return false;
        }
        return true;
    }

    public synchronized void expire() {
        var cutoff = clock.instant().minus(WINDOW);
        windows.values().removeIf(w -> w.lastSeen.isBefore(cutoff));
        for (Window w : windows.values()) {
            w.messages.removeIf(m -> m.sentAt().isBefore(cutoff));
            w.signature.removeIf(p -> p.at().isBefore(cutoff));
        }
    }

    private Window window(Sender sender,Instant now) {
        if (!now.isBefore(nextSweep)) {
            expire();
            nextSweep=now.plusSeconds(5);
        }
        Window window=windows.computeIfAbsent(sender,unused -> new Window());
        window.lastSeen=now;
        if (windows.size()>MAX_SENDERS) {
            Iterator<Sender> it=windows.keySet().iterator();
            it.next();
            it.remove();
        }
        return window;
    }

    public static boolean prefixOfAllowedNumber(String text,List<String> allowedGroups) {
        var observed=NUMBER.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC));
        while(observed.find()) {
            String candidate=observed.group();
            for (String allowed : allowedGroups) {
                var numbers=NUMBER.matcher(allowed);
                while(numbers.find()) {
                    if (numbers.group().length()>candidate.length() && numbers.group().startsWith(candidate)) return true;
                }
            }
        }
        return false;
    }

    static int leadingDigits(String text) {
        int n=0;
        while (n<text.length() && text.charAt(n)>='0' && text.charAt(n)<='9') n++;
        return n;
    }

    static int trailingDigits(String text) {
        int start=text.length();
        while (start>0 && text.charAt(start-1)>='0' && text.charAt(start-1)<='9') start--;
        return text.length()-start;
    }

    static boolean joinDigits(GroupMessage left,GroupMessage right) {
        String before=BotGroupDestinations.piece(left.content());
        String after=BotGroupDestinations.piece(right.content());
        int prefix=trailingDigits(before), suffix=leadingDigits(after);
        if (prefix==0 || suffix==0 || prefix+suffix>12) return false;
        if (prefix<5 || suffix<5) return true;
        // A self-contained invitation may have its final number continued; two independent valid numbers stay separate.
        return !DIGITS.matcher(before).matches() && WELCOME_WITH_NUMBER.matcher(word(before)).find()
                && DIGITS.matcher(after).matches();
    }

    public static GroupMessage joined(List<GroupMessage> parts) {
        GroupMessage last=parts.getLast();
        StringBuilder text=new StringBuilder();
        String inviteUrl="";
        boolean invite=false;
        GroupMessage previous=null;
        for (GroupMessage part : parts) {
            if (previous!=null && !joinDigits(previous,part)) text.append(' ');
            text.append(BotGroupDestinations.piece(part.content()));
            if (BotModerationClassifier.isGroupInviteUrl(part.inviteUrl())) inviteUrl=part.inviteUrl();
            invite |= part.groupInvite();
            previous=part;
        }
        return new GroupMessage(last.appId(),last.groupId(),last.userId(),last.messageId(),last.role(),text.toString(),
                invite,false,last.sentAt(),inviteUrl);
    }
}
