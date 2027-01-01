package com.integration.calendar;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** 캘린더 구독 주소·내보내기 토큰 암호화(AES-GCM, 키는 JWT 비밀에서 용도별로 뽑음) */
@Component
public class CalendarCrypto {
    private static final SecureRandom RNG = new SecureRandom();
    private final SecretKeySpec aes;

    public CalendarCrypto(@Value("${app.jwt.secret}") String secret) {
        try {
            byte[] k = MessageDigest.getInstance("SHA-256").digest(("momentum/calendar/v1:" + secret).getBytes(StandardCharsets.UTF_8));
            this.aes = new SecretKeySpec(k, "AES");
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[12]; RNG.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, aes, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[12 + ct.length];
            System.arraycopy(iv, 0, out, 0, 12); System.arraycopy(ct, 0, out, 12, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) { throw new IllegalStateException("암호화 실패", e); }
    }

    public String decrypt(String b64) {
        try {
            byte[] all = Base64.getDecoder().decode(b64);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, aes, new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) { throw new IllegalStateException("복호화 실패", e); }
    }

    public static String newToken() {
        byte[] b = new byte[24]; RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String sha256(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
