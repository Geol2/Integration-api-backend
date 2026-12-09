package com.integration.web;

import com.integration.auth.EmailVerificationService;
import com.integration.domain.User;
import com.integration.repository.UserRepository;
import com.integration.security.CurrentUserService;
import com.integration.security.JwtService;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final CurrentUserService currentUser;
    private final JwtService jwtService;
    private final EmailVerificationService emailVerification;
    private final com.integration.auth.AccountDeletionService accountDeletion;

    public AuthController(UserRepository users,
                          PasswordEncoder passwordEncoder,
                          AuthenticationManager authenticationManager,
                          CurrentUserService currentUser,
                          JwtService jwtService,
                          EmailVerificationService emailVerification,
                          com.integration.auth.AccountDeletionService accountDeletion) {
        this.accountDeletion = accountDeletion;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.currentUser = currentUser;
        this.jwtService = jwtService;
        this.emailVerification = emailVerification;
    }

    public record RequestCodeRequest(@Email @NotBlank String email) {}

    public record SignupRequest(
            @Email @NotBlank String email,
            @NotBlank @Size(min = 6, max = 100) String password,
            @NotBlank String name,
            @NotBlank @Pattern(regexp = "\\d{6}", message = "code must be 6 digits") String code) {}

    public record LoginRequest(
            @Email @NotBlank String email,
            @NotBlank String password) {}

    public record DeleteAccountRequest(@NotBlank String password) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 100) String newPassword) {}

    public record ForgotPasswordRequest(@Email @NotBlank String email) {}

    public record ResetPasswordRequest(
            @Email @NotBlank String email,
            @NotBlank @Pattern(regexp = "\\d{6}", message = "code must be 6 digits") String code,
            @NotBlank @Size(min = 6, max = 100) String password) {}

    public record UserResponse(Long id, String email, String name) {
        static UserResponse of(User u) {
            return new UserResponse(u.getId(), u.getEmail(), u.getName());
        }
    }

    public record AuthResponse(String token, UserResponse user) {}

    /** Step 1 of signup: email a 6-digit verification code to the given address. */
    @PostMapping("/request-code")
    public ResponseEntity<Void> requestCode(@Valid @RequestBody RequestCodeRequest req) {
        emailVerification.requestCode(req.email());
        return ResponseEntity.noContent().build();
    }

    /** Step 2 of signup: verify the emailed code, then create the account. */
    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest req) {
        // Consume the code first — an invalid/expired code 400s before we touch users.
        emailVerification.verifyAndConsume(req.email(), req.code());
        if (users.existsByEmail(req.email())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered");
        }
        User user = new User(req.email(), passwordEncoder.encode(req.password()), req.name());
        user.setLastLoginAt(java.time.Instant.now());   // 가입 즉시 자동 로그인되므로 최근 로그인에 기록
        users.save(user);
        // Auto-login on signup so the frontend doesn't need a second round trip.
        String token = jwtService.generateToken(user.getEmail());
        return ResponseEntity.status(HttpStatus.CREATED).body(new AuthResponse(token, UserResponse.of(user)));
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest req) {
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(req.email(), req.password()));
        } catch (BadCredentialsException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        // This request carries no JWT of its own, so currentUser.require() would 401 here —
        // look the user up directly instead.
        User user = users.findByEmail(req.email())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        user.setLastLoginAt(java.time.Instant.now());
        users.save(user);
        String token = jwtService.generateToken(user.getEmail());
        return new AuthResponse(token, UserResponse.of(user));
    }

    /**
     * Step 1 of the password reset: email a 6-digit code. Always 204, even for an
     * address with no account — the response must not reveal who is registered.
     */
    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest req) {
        emailVerification.requestPasswordResetCode(req.email());
        return ResponseEntity.noContent().build();
    }

    /** Step 2 of the password reset: verify the code, then replace the password. */
    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest req) {
        // Consume the code first — an invalid/expired code 400s before we touch the user.
        emailVerification.verifyAndConsume(req.email(), req.code());
        // A code only exists for a registered address (requestPasswordResetCode no-ops
        // otherwise), so a missing user here means the account was deleted mid-flow.
        User user = users.findByEmail(req.email())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Account not found"));
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setPasswordChangedAt(java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        users.save(user);
        // No auto-login: the user re-enters the new password so it's committed to memory,
        // and any device that had the old password stays logged out until it's used.
        return ResponseEntity.noContent().build();
    }

    /**
     * 로그인한 상태에서 비밀번호 바꾸기. 지금 비밀번호를 확인한 뒤 바꾸고,
     * 이전에 발급된 토큰은 모두 무효로 만들어 다른 기기(털린 곳 포함)는 로그아웃됩니다.
     * 이 기기는 새 토큰을 돌려받아 로그인이 유지돼요.
     */
    @PostMapping("/change-password")
    public AuthResponse changePassword(@Valid @RequestBody ChangePasswordRequest req) {
        User user = currentUser.require();
        if (!passwordEncoder.matches(req.currentPassword(), user.getPasswordHash()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "지금 비밀번호가 맞지 않아요.");
        if (req.currentPassword().equals(req.newPassword()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "새 비밀번호가 지금과 같아요.");
        user.setPasswordHash(passwordEncoder.encode(req.newPassword()));
        user.setPasswordChangedAt(java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        users.save(user);
        return new AuthResponse(jwtService.generateToken(user.getEmail()), UserResponse.of(user));
    }

    /** 회원 탈퇴: 비밀번호를 한 번 더 확인하고 모든 데이터를 지웁니다(되돌릴 수 없음). */
    @PostMapping("/delete-account")
    public ResponseEntity<Void> deleteAccount(@Valid @RequestBody DeleteAccountRequest req) {
        User user = currentUser.require();
        if (!passwordEncoder.matches(req.password(), user.getPasswordHash()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "비밀번호가 맞지 않아요.");
        accountDeletion.deleteEverything(user);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public UserResponse me() {
        // 앱을 열 때 저장된 토큰으로 이 엔드포인트를 호출하는 게 곧 '자동 로그인'이므로,
        // 여기서도 최근 로그인 시각을 갱신한다. (useAuth.js 의 booting → /api/auth/me)
        User user = currentUser.require();
        user.setLastLoginAt(java.time.Instant.now());
        users.save(user);
        return UserResponse.of(user);
    }
}
