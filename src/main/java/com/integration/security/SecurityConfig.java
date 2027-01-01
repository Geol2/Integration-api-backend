package com.integration.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.http.HttpStatus;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
public class SecurityConfig {

    private final String allowedOrigin;
    private final List<String> appOriginPatterns;
    private final JwtService jwtService;
    private final CustomUserDetailsService userDetailsService;

    @Value("${app.mcp.base-url:https://api.geol2.com}")
    private String mcpBaseUrl;

    public SecurityConfig(@Value("${app.cors.allowed-origin}") String allowedOrigin,
                           @Value("${app.cors.app-origin-patterns:}") String appOriginPatterns,
                           JwtService jwtService,
                           CustomUserDetailsService userDetailsService) {
        this.allowedOrigin = allowedOrigin;
        this.appOriginPatterns = Arrays.stream(appOriginPatterns.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toList();
        this.jwtService = jwtService;
        this.userDetailsService = userDetailsService;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            // Stateless JWT sent via Authorization header, not a cookie — no CSRF exposure.
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/auth/**").permitAll()
                // 캘린더 앱(구글·애플)이 내 할 일을 구독하는 주소 — 주소 안의 긴 비밀 토큰으로 확인(CalendarController.ics)
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/calendar/ics/**").permitAll()
                // 서버-대-서버 내부 엔드포인트(n8n → Web Push). JWT 대신 X-Internal-Key로
                // 자체 검증하므로 여기서 permitAll로 열되, 컨트롤러에서 키를 확인합니다.
                .requestMatchers("/internal/**").permitAll()
                .requestMatchers("/h2-console/**").permitAll()
                // Error dispatch must be reachable, else parse/validation errors surface as 401.
                .requestMatchers("/error").permitAll()
                // MCP 커넥터(claude.ai)용 OAuth: 메타데이터·등록·로그인·토큰 발급은 로그인 전에 열려 있어야 함.
                // /mcp 자체는 아래 anyRequest().authenticated() 로 JWT가 있어야 씀.
                .requestMatchers("/.well-known/**", "/oauth/**").permitAll()
                .anyRequest().authenticated()
            )
            // Return 401 instead of redirecting to a login page for unauthenticated API calls.
            // MCP 엔드포인트는 401에 WWW-Authenticate 로 OAuth 메타데이터 위치를 알려 줘야 커넥터가 로그인 흐름을 시작합니다.
            .exceptionHandling(ex -> ex.authenticationEntryPoint((req, res, e) -> {
                if (req.getRequestURI().startsWith("/mcp")) {
                    res.setHeader("WWW-Authenticate", "Bearer resource_metadata=\"" + mcpBaseUrl + "/.well-known/oauth-protected-resource\"");
                }
                res.sendError(HttpStatus.UNAUTHORIZED.value());
            }))
            // Allow the H2 console (served in a frame) during development.
            .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
            .addFilterBefore(new JwtAuthenticationFilter(jwtService, userDetailsService),
                UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(allowedOrigin));
        // 웹이 아닌 앱 오리진. Even G2 설치형 앱(.ehpk)은 Even 앱 WebView 안에서
        // http://127.0.0.1:<실행마다 바뀌는 포트> 로 열리므로 포트를 패턴([*])으로 허용합니다.
        // 인증은 쿠키가 아니라 Authorization 헤더의 JWT라서, 다른 로컬 페이지가 이 오리진으로
        // 호출해도 사용자 토큰 없이는 아무것도 할 수 없습니다.
        if (!appOriginPatterns.isEmpty()) {
            config.setAllowedOriginPatterns(appOriginPatterns);
        }
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        // 브라우저는 기본적으로 소수의 응답 헤더만 JS에 노출합니다. 갱신 토큰 헤더를
        // 여기 명시하지 않으면 cross-origin 환경에서 프론트가 읽지 못해 슬라이딩 만료가
        // 조용히 동작하지 않습니다.
        config.setExposedHeaders(List.of(JwtAuthenticationFilter.RENEWED_TOKEN_HEADER));
        config.setAllowCredentials(true); // required so the browser sends the session cookie
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // MCP 커넥터 OAuth: 로그인 화면(api 도메인)에서 자기 자신으로 폼을 보내는데, 터널 뒤라 서버는 localhost 로 받아
        // Origin(https://api.geol2.com)이 다른 출처로 보여 "Invalid CORS request"로 막혔어요. 이 경로들은 쿠키를 안 쓰므로
        // 출처 제한 없이 허용합니다(먼저 등록한 패턴이 우선).
        CorsConfiguration open = new CorsConfiguration();
        open.addAllowedOriginPattern("*");
        open.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        open.setAllowedHeaders(List.of("*"));
        open.setAllowCredentials(false);
        source.registerCorsConfiguration("/oauth/**", open);
        source.registerCorsConfiguration("/.well-known/**", open);
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
