package com.integration.calendar;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * iCalendar(.ics) 읽기·쓰기 — 구글·애플 캘린더 구독 주소에서 쓰는 만큼만.
 *
 * <p>읽기: VEVENT의 UID·SUMMARY·LOCATION·DTSTART(날짜 / UTC / TZID / 시간대 없음)·STATUS,
 * 반복(RRULE: DAILY·WEEKLY·MONTHLY·YEARLY, INTERVAL·COUNT·UNTIL·BYDAY·BYMONTHDAY),
 * 빠진 날(EXDATE), 반복 중 한 번만 바뀐 일정(RECURRENCE-ID)을 정해진 기간 안에서 하루 단위로 펼칩니다.
 * 여러 날 이어지는 종일 일정은 시작 날에만 넣습니다.
 */
public final class Ics {
    private Ics() {}

    /** 펼친 일정 한 번 */
    public record Occurrence(String key, String title, LocalDate date, LocalTime time, String place) {}

    // ── 읽기 ──

    private record Prop(String name, Map<String, String> params, String value) {}

    private static List<String> unfold(String text) {
        List<String> out = new ArrayList<>();
        for (String raw : text.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && !out.isEmpty()) out.set(out.size() - 1, out.get(out.size() - 1) + raw.substring(1));
            else out.add(raw);
        }
        return out;
    }

    private static Prop parse(String line) {
        // 이름;파라미터=값;…:값 — 따옴표 안의 ; : 는 건너뜀
        int colon = -1; boolean q = false;
        for (int i = 0; i < line.length(); i++) { char c = line.charAt(i); if (c == '"') q = !q; else if (c == ':' && !q) { colon = i; break; } }
        if (colon < 0) return null;
        String head = line.substring(0, colon), value = line.substring(colon + 1);
        String[] parts = head.split(";(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)");
        Map<String, String> params = new HashMap<>();
        for (int i = 1; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            if (eq > 0) params.put(parts[i].substring(0, eq).toUpperCase(Locale.ROOT), parts[i].substring(eq + 1).replace("\"", ""));
        }
        return new Prop(parts[0].toUpperCase(Locale.ROOT), params, value);
    }

    static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 'n' || n == 'N' ? ' ' : n);
            } else b.append(c);
        }
        return b.toString().trim();
    }

    /** 시각 한 점: 날짜만(종일)이면 time = null. 모두 기본 시간대(zone)의 벽시계로 바꿔 둠 */
    private record When(LocalDate date, LocalTime time) {
        LocalDateTime ldt() { return date.atTime(time == null ? LocalTime.MIDNIGHT : time); }
    }

    private static final Map<String, String> WINDOWS_TZ = Map.of(
            "Korea Standard Time", "Asia/Seoul", "Tokyo Standard Time", "Asia/Tokyo",
            "China Standard Time", "Asia/Shanghai", "UTC", "UTC", "GMT Standard Time", "Europe/London",
            "Pacific Standard Time", "America/Los_Angeles", "Eastern Standard Time", "America/New_York");

    private static ZoneId zoneOf(String tzid, ZoneId fallback) {
        if (tzid == null) return fallback;
        try { return ZoneId.of(tzid); } catch (Exception e) { /* 윈도우식 이름 */ }
        String w = WINDOWS_TZ.get(tzid);
        return w != null ? ZoneId.of(w) : fallback;
    }

    private static When when(String value, Map<String, String> params, ZoneId zone) {
        String v = value.trim();
        if (v.length() == 8 || "DATE".equalsIgnoreCase(params.get("VALUE"))) {
            return new When(LocalDate.parse(v.substring(0, 8), DateTimeFormatter.BASIC_ISO_DATE), null);
        }
        LocalDateTime t = LocalDateTime.parse(v.substring(0, 15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"));
        ZonedDateTime z = v.endsWith("Z") ? t.atZone(ZoneOffset.UTC) : t.atZone(zoneOf(params.get("TZID"), zone));
        LocalDateTime local = z.withZoneSameInstant(zone).toLocalDateTime();
        return new When(local.toLocalDate(), local.toLocalTime().truncatedTo(ChronoUnit.MINUTES));
    }

    private static final class Ev {
        String uid, summary = "", location, rrule, status;
        When start, recurrenceId;
        final List<When> exdates = new ArrayList<>();
    }

    /** ICS 글에서 [from, to] 기간(날짜, 양끝 포함)의 일정을 하루 단위로 펼쳐 돌려줌 */
    public static List<Occurrence> expand(String ics, LocalDate from, LocalDate to, ZoneId zone) {
        List<Ev> evs = new ArrayList<>();
        Ev cur = null; int depth = 0;
        for (String line : unfold(ics)) {
            if (line.isBlank()) continue;
            Prop p = parse(line);
            if (p == null) continue;
            if (p.name.equals("BEGIN")) { if (p.value.equalsIgnoreCase("VEVENT") && cur == null) cur = new Ev(); else if (cur != null) depth++; continue; }
            if (p.name.equals("END")) { if (cur != null && depth > 0) depth--; else if (p.value.equalsIgnoreCase("VEVENT") && cur != null) { evs.add(cur); cur = null; } continue; }
            if (cur == null || depth > 0) continue; // VALARM 같은 안쪽 묶음은 무시
            try {
                switch (p.name) {
                    case "UID" -> cur.uid = p.value.trim();
                    case "SUMMARY" -> cur.summary = unescape(p.value);
                    case "LOCATION" -> cur.location = unescape(p.value);
                    case "STATUS" -> cur.status = p.value.trim().toUpperCase(Locale.ROOT);
                    case "RRULE" -> cur.rrule = p.value.trim();
                    case "DTSTART" -> cur.start = when(p.value, p.params, zone);
                    case "RECURRENCE-ID" -> cur.recurrenceId = when(p.value, p.params, zone);
                    case "EXDATE" -> { for (String x : p.value.split(",")) if (!x.isBlank()) cur.exdates.add(when(x, p.params, zone)); }
                    default -> { }
                }
            } catch (Exception ignored) { /* 못 읽는 줄은 건너뜀 */ }
        }

        // 반복 중 한 번만 바뀐 일정: UID별로 원래 날짜 → 바뀐 일정
        Map<String, Map<LocalDate, Ev>> overrides = new HashMap<>();
        for (Ev e : evs) if (e.recurrenceId != null && e.uid != null) overrides.computeIfAbsent(e.uid, k -> new HashMap<>()).put(e.recurrenceId.date(), e);

        List<Occurrence> out = new ArrayList<>();
        for (Ev e : evs) {
            if (e.start == null || e.uid == null) continue;
            if (e.recurrenceId != null) { // 바뀐 한 번
                if (!"CANCELLED".equals(e.status)) add(out, e, e.start, e.recurrenceId.date(), from, to);
                continue;
            }
            if ("CANCELLED".equals(e.status)) continue;
            if (e.rrule == null) { add(out, e, e.start, null, from, to); continue; }
            Set<LocalDate> skip = new HashSet<>();
            for (When x : e.exdates) skip.add(x.date());
            Map<LocalDate, Ev> ov = overrides.getOrDefault(e.uid, Map.of());
            for (LocalDate d : rruleDates(e.rrule, e.start, to, zone)) {
                if (skip.contains(d) || ov.containsKey(d)) continue;
                add(out, e, new When(d, e.start.time()), d, from, to);
            }
        }
        return out;
    }

    private static void add(List<Occurrence> out, Ev e, When w, LocalDate occDate, LocalDate from, LocalDate to) {
        if (w.date().isBefore(from) || w.date().isAfter(to)) return;
        String key = e.uid + (occDate != null ? "|" + occDate : "");
        String title = e.summary == null || e.summary.isBlank() ? "(제목 없음)" : e.summary;
        out.add(new Occurrence(key.length() > 500 ? key.substring(0, 500) : key,
                title.length() > 200 ? title.substring(0, 200) : title, w.date(), w.time(),
                e.location == null || e.location.isBlank() ? null : (e.location.length() > 200 ? e.location.substring(0, 200) : e.location)));
    }

    private static final Map<String, DayOfWeek> DOW = Map.of("MO", DayOfWeek.MONDAY, "TU", DayOfWeek.TUESDAY, "WE", DayOfWeek.WEDNESDAY,
            "TH", DayOfWeek.THURSDAY, "FR", DayOfWeek.FRIDAY, "SA", DayOfWeek.SATURDAY, "SU", DayOfWeek.SUNDAY);

    /** RRULE이 만드는 날짜들(시작일 포함, to까지). 지원하지 않는 규칙이면 시작일 하나만 */
    static List<LocalDate> rruleDates(String rule, When start, LocalDate to, ZoneId zone) {
        Map<String, String> r = new HashMap<>();
        for (String kv : rule.split(";")) { int i = kv.indexOf('='); if (i > 0) r.put(kv.substring(0, i).toUpperCase(Locale.ROOT), kv.substring(i + 1)); }
        String freq = r.getOrDefault("FREQ", "");
        int interval = Math.max(1, parseInt(r.get("INTERVAL"), 1));
        int count = parseInt(r.get("COUNT"), Integer.MAX_VALUE);
        LocalDate until = to;
        if (r.containsKey("UNTIL")) {
            try { LocalDate u = when(r.get("UNTIL"), Map.of(), zone).date(); if (u.isBefore(until)) until = u; } catch (Exception ignored) { }
        }
        LocalDate s = start.date();
        List<LocalDate> out = new ArrayList<>();
        int made = 0, guard = 0;
        List<String> byday = r.containsKey("BYDAY") ? Arrays.asList(r.get("BYDAY").split(",")) : List.of();
        List<Integer> bymd = new ArrayList<>();
        if (r.containsKey("BYMONTHDAY")) for (String x : r.get("BYMONTHDAY").split(",")) bymd.add(parseInt(x, 0));

        switch (freq) {
            case "DAILY" -> {
                for (LocalDate d = s; !d.isAfter(until) && made < count && guard++ < 5000; d = d.plusDays(interval)) { out.add(d); made++; }
            }
            case "WEEKLY" -> {
                List<DayOfWeek> days = new ArrayList<>();
                for (String b : byday) { DayOfWeek w = DOW.get(b.replaceAll("[^A-Z]", "")); if (w != null) days.add(w); }
                if (days.isEmpty()) days.add(s.getDayOfWeek());
                days.sort(Comparator.naturalOrder());
                LocalDate weekStart = s.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                outer:
                for (LocalDate w = weekStart; !w.isAfter(until) && guard++ < 2000; w = w.plusWeeks(interval)) {
                    for (DayOfWeek dw : days) {
                        LocalDate d = w.with(TemporalAdjusters.nextOrSame(dw));
                        if (d.isBefore(s)) continue;
                        if (d.isAfter(until) || made >= count) break outer;
                        out.add(d); made++;
                    }
                }
            }
            case "MONTHLY" -> {
                outer:
                for (LocalDate m = s.withDayOfMonth(1); !m.isAfter(until) && guard++ < 1200; m = m.plusMonths(interval)) {
                    List<LocalDate> inMonth = new ArrayList<>();
                    if (!byday.isEmpty()) {
                        for (String b : byday) {
                            DayOfWeek dw = DOW.get(b.replaceAll("[^A-Z]", "")); if (dw == null) continue;
                            String num = b.replaceAll("[A-Z]", "");
                            if (num.isEmpty()) { for (LocalDate d = m.with(TemporalAdjusters.firstInMonth(dw)); d.getMonth() == m.getMonth(); d = d.plusWeeks(1)) inMonth.add(d); }
                            else { int n = parseInt(num, 1); inMonth.add(n > 0 ? m.with(TemporalAdjusters.dayOfWeekInMonth(n, dw)) : m.with(TemporalAdjusters.lastInMonth(dw)).minusWeeks(-n - 1)); }
                        }
                    } else if (!bymd.isEmpty()) {
                        for (int md : bymd) { int len = m.lengthOfMonth(); int day = md > 0 ? md : len + md + 1; if (day >= 1 && day <= len) inMonth.add(m.withDayOfMonth(day)); }
                    } else if (s.getDayOfMonth() <= m.lengthOfMonth()) inMonth.add(m.withDayOfMonth(s.getDayOfMonth()));
                    inMonth.sort(Comparator.naturalOrder());
                    for (LocalDate d : inMonth) {
                        if (d.isBefore(s) || d.getMonth() != m.getMonth()) continue;
                        if (d.isAfter(until) || made >= count) break outer;
                        out.add(d); made++;
                    }
                }
            }
            case "YEARLY" -> {
                for (int y = 0; guard++ < 200; y += interval) {
                    LocalDate d = s.plusYears(y);
                    if (d.isAfter(until) || made >= count) break;
                    if (d.getDayOfMonth() == s.getDayOfMonth()) { out.add(d); made++; } // 2월 29일은 윤년에만
                }
            }
            default -> out.add(s);
        }
        return out;
    }

    private static int parseInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    // ── 쓰기(내 할 일 → 캘린더 구독) ──

    /** 내보낼 일정 한 건. time = null이면 종일 */
    public record OutEvent(String uid, String title, LocalDate date, LocalTime time, String place, boolean done) {}

    public static String write(String calName, List<OutEvent> events, ZoneId zone) {
        String tz = zone.getId();
        ZoneOffset off = zone.getRules().getOffset(Instant.now());
        String offs = off.getId().equals("Z") ? "+0000" : off.getId().replace(":", "");
        StringBuilder b = new StringBuilder();
        line(b, "BEGIN:VCALENDAR");
        line(b, "VERSION:2.0");
        line(b, "PRODID:-//Momentum//달빛 서랍//KO");
        line(b, "CALSCALE:GREGORIAN");
        line(b, "METHOD:PUBLISH");
        line(b, "X-WR-CALNAME:" + escape(calName));
        line(b, "X-WR-TIMEZONE:" + tz);
        line(b, "REFRESH-INTERVAL;VALUE=DURATION:PT1H");
        line(b, "X-PUBLISHED-TTL:PT1H");
        // 서머타임이 없는 시간대라고 보고 고정 오프셋 한 줄(서울 기준). 다른 시간대여도 클라이언트가 TZID로 맞춤
        line(b, "BEGIN:VTIMEZONE");
        line(b, "TZID:" + tz);
        line(b, "BEGIN:STANDARD");
        line(b, "DTSTART:19700101T000000");
        line(b, "TZOFFSETFROM:" + offs);
        line(b, "TZOFFSETTO:" + offs);
        line(b, "END:STANDARD");
        line(b, "END:VTIMEZONE");
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").format(LocalDateTime.now(ZoneOffset.UTC));
        DateTimeFormatter dd = DateTimeFormatter.BASIC_ISO_DATE, dt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm'00'");
        for (OutEvent e : events) {
            line(b, "BEGIN:VEVENT");
            line(b, "UID:" + e.uid());
            line(b, "DTSTAMP:" + stamp);
            if (e.time() == null) {
                line(b, "DTSTART;VALUE=DATE:" + dd.format(e.date()));
                line(b, "DTEND;VALUE=DATE:" + dd.format(e.date().plusDays(1)));
            } else {
                line(b, "DTSTART;TZID=" + tz + ":" + dt.format(e.date().atTime(e.time())));
                line(b, "DURATION:PT1H");
            }
            line(b, "SUMMARY:" + escape((e.done() ? "✓ " : "") + e.title()));
            if (e.place() != null && !e.place().isBlank()) line(b, "LOCATION:" + escape(e.place()));
            line(b, "TRANSP:TRANSPARENT"); // 할 일이라 '바쁨'으로 막지 않음
            line(b, "END:VEVENT");
        }
        line(b, "END:VCALENDAR");
        return b.toString();
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n");
    }

    /** 한 줄 75바이트마다 접기(UTF-8 글자 중간에서 자르지 않게) */
    private static void line(StringBuilder b, String s) {
        int bytes = 0, start = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i), n = Character.charCount(cp);
            int len = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (bytes + len > (start == 0 ? 75 : 74)) { b.append(s, start, i).append("\r\n "); start = i; bytes = 0; }
            bytes += len; i += n;
        }
        b.append(s.substring(start)).append("\r\n");
    }
}
