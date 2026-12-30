package com.integration.security;

import com.integration.domain.DeviceToken;
import com.integration.domain.User;
import com.integration.repository.DeviceTokenRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** 기기용 토큰 발급·끊기. 웹의 "기기 연결"과 bashtab 로그인(/oauth/token)이 같이 씁니다. */
@Service
public class DeviceTokenService {

    private static final Duration TTL = Duration.ofDays(3650); // 사실상 끊을 때까지
    private static final int MAX_DEVICES = 20;
    private static final int MAX_NAME = 60;

    public record Issued(DeviceToken device, String token) {}

    private final DeviceTokenRepository devices;
    private final JwtService jwt;

    public DeviceTokenService(DeviceTokenRepository devices, JwtService jwt) {
        this.devices = devices;
        this.jwt = jwt;
    }

    /** scope 가 null 이면 계정 전체. 토큰 문자열은 저장하지 않으므로 여기서만 얻을 수 있습니다. */
    public Issued issue(User u, String name, String scope) {
        if (devices.findByUserIdAndRevokedFalseOrderByCreatedAtDesc(u.getId()).size() >= MAX_DEVICES)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기기는 " + MAX_DEVICES + "개까지예요. 안 쓰는 걸 먼저 끊어 주세요.");
        String jti = UUID.randomUUID().toString();
        String cut = name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name;
        DeviceToken d = devices.save(new DeviceToken(u.getId(), cut, jti, scope));
        return new Issued(d, jwt.issueTyped(u.getEmail(), "device", TTL, Map.of("jti", jti)));
    }

    /** 이 토큰 자신을 끊습니다(그 기기에서 로그아웃). 기기용 토큰이 아니면 400. */
    public void revokeSelf(String token) {
        String jti = jwt.deviceJti(token);
        if (jti == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기기용 토큰이 아니에요.");
        devices.findByJti(jti).ifPresent(d -> {
            d.setRevoked(true);
            devices.save(d);
        });
    }
}
