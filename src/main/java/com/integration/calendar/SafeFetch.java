package com.integration.calendar;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

/**
 * 사용자가 적은 캘린더 주소를 서버가 대신 가져올 때의 안전장치.
 * 서버는 집 라즈베리파이라, 주소에 공유기·내부망(192.168.x.x 등)을 적어 내부를 훑는 걸(SSRF) 막아야 함.
 * <ul>
 *   <li>https만(webcal:// 은 https로 바꿈), 포트는 기본(443)만</li>
 *   <li>호스트가 가리키는 IP가 사설·루프백·링크로컬·CGNAT·멀티캐스트면 거절</li>
 *   <li>리다이렉트는 직접 따라가며 매번 다시 검사(최대 3번)</li>
 *   <li>15초 제한, 5MB까지만 읽음</li>
 * </ul>
 */
public final class SafeFetch {
    private SafeFetch() {}

    public static final class Blocked extends Exception {
        public Blocked(String m) { super(m); }
    }

    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10)).build();

    /** 적힌 주소를 https 주소로 정리(검사는 안 함) */
    public static URI normalize(String raw) throws Blocked {
        String s = raw == null ? "" : raw.trim();
        if (s.regionMatches(true, 0, "webcals://", 0, 10)) s = "https://" + s.substring(10);
        else if (s.regionMatches(true, 0, "webcal://", 0, 9)) s = "https://" + s.substring(9);
        URI u;
        try { u = new URI(s); } catch (URISyntaxException e) { throw new Blocked("주소 모양이 올바르지 않아요"); }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) throw new Blocked("https:// 나 webcal:// 로 시작하는 주소만 쓸 수 있어요");
        if (u.getPort() != -1 && u.getPort() != 443) throw new Blocked("기본 포트(443) 주소만 쓸 수 있어요");
        if (u.getUserInfo() != null) throw new Blocked("주소에 아이디·비밀번호를 넣을 수 없어요");
        return u;
    }

    /** 저장 전에 주소 검사만(가져오지는 않음) */
    public static URI check(String raw) throws Blocked {
        URI u = normalize(raw);
        checkHost(u.getHost());
        return u;
    }

    static void checkHost(String host) throws Blocked {
        InetAddress[] all;
        try { all = InetAddress.getAllByName(host); } catch (UnknownHostException e) { throw new Blocked("주소의 서버를 찾지 못했어요"); }
        for (InetAddress a : all) {
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) throw new Blocked("내부망 주소는 쓸 수 없어요");
            byte[] b = a.getAddress();
            if (b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64) throw new Blocked("내부망 주소는 쓸 수 없어요"); // 100.64/10
            if (b.length == 16 && (b[0] & 0xfe) == 0xfc) throw new Blocked("내부망 주소는 쓸 수 없어요"); // fc00::/7
        }
    }

    public static String get(String raw) throws Exception {
        URI u = normalize(raw);
        for (int hop = 0; hop <= 3; hop++) {
            checkHost(u.getHost());
            HttpRequest req = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(15))
                    .header("User-Agent", "Momentum-Calendar/1.0 (+https://momentum.geol2.com)")
                    .header("Accept", "text/calendar, */*;q=0.5").GET().build();
            HttpResponse<InputStream> r = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
            int sc = r.statusCode();
            if (sc >= 300 && sc < 400) {
                String loc = r.headers().firstValue("Location").orElse(null);
                r.body().close();
                if (loc == null) throw new Blocked("캘린더 서버가 잘못된 응답을 줬어요");
                u = normalize(u.resolve(loc).toString());
                continue;
            }
            try (InputStream in = r.body()) {
                if (sc == 404 || sc == 410) throw new Blocked("캘린더를 찾을 수 없어요(주소가 바뀌었거나 공유가 꺼졌어요)");
                if (sc == 401 || sc == 403) throw new Blocked("캘린더를 볼 권한이 없어요(공개·비공개 주소를 확인해 주세요)");
                if (sc >= 400) throw new Blocked("캘린더 서버 오류(" + sc + ")");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384]; int n, total = 0;
                while ((n = in.read(buf)) > 0) { total += n; if (total > MAX_BYTES) throw new Blocked("캘린더가 너무 커요(5MB 넘음)"); out.write(buf, 0, n); }
                String body = out.toString(StandardCharsets.UTF_8);
                if (!body.toUpperCase(Locale.ROOT).contains("BEGIN:VCALENDAR")) throw new Blocked("캘린더(iCal) 주소가 아닌 것 같아요");
                return body;
            }
        }
        throw new Blocked("리다이렉트가 너무 많아요");
    }
}
