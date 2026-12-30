package com.integration.web;

import com.integration.domain.User;
import com.integration.repository.DeviceTokenRepository;
import com.integration.repository.UserRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** bashtab 로그인: 브라우저 로그인 → 코드 → 범위가 좁은 기기 토큰 → 로그아웃(앱 전체, H2 메모리 DB). */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bashtab-login;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.show-sql=false",
        "app.survey.url="})
class BashtabLoginTest {

    private static final String REDIRECT = "http://127.0.0.1:51234/callback";
    // RFC 7636 부록 B
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";
    private static final String EMAIL = "bashtab@example.com";

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired DeviceTokenRepository devices;
    @Autowired PasswordEncoder encoder;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        users.save(new User(EMAIL, encoder.encode("right-password"), "이름"));
    }

    @AfterEach
    void clean() {
        devices.deleteAll();
        users.deleteAll();
    }

    private static MockHttpServletRequestBuilder params(MockHttpServletRequestBuilder b, String client, String redirect) {
        return b.param("response_type", "code").param("client_id", client).param("redirect_uri", redirect)
                .param("code_challenge", CHALLENGE).param("code_challenge_method", "S256").param("state", "st-1");
    }

    private String code() throws Exception {
        String to = mvc.perform(params(post("/oauth/authorize"), "bashtab", REDIRECT)
                        .contentType("application/x-www-form-urlencoded")
                        .param("email", EMAIL).param("password", "right-password"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(to).startsWith(REDIRECT + "?");
        var q = UriComponentsBuilder.fromUriString(to).build().getQueryParams();
        assertThat(q.getFirst("state")).isEqualTo("st-1");
        return q.getFirst("code");
    }

    private MockHttpServletRequestBuilder exchange(String code, String verifier) {
        return post("/oauth/token").contentType("application/x-www-form-urlencoded")
                .param("grant_type", "authorization_code").param("client_id", "bashtab").param("code", code)
                .param("redirect_uri", REDIRECT).param("code_verifier", verifier).param("device_name", "MY-PC");
    }

    private String login() throws Exception {
        String body = mvc.perform(exchange(code(), VERIFIER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.access_token");
    }

    @Test
    void logsInSeesTheAccountAndLogsOut() throws Exception {
        String auth = login();
        assertThat(devices.findAll()).singleElement().satisfies(d -> {
            assertThat(d.getName()).isEqualTo("bashtab · MY-PC");
            assertThat(d.getScope()).isEqualTo("bashtab");
        });
        mvc.perform(get("/api/auth/me").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(EMAIL));

        mvc.perform(delete("/api/devices/current").header("Authorization", auth)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header("Authorization", auth)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/notes", "/api/todos", "/api/devices", "/api/devices/1", "/api/rig/shifts", "/api/ai/conversations", "/mcp"})
    void tokenOpensNothingElse(String path) throws Exception {
        mvc.perform(get(path).header("Authorization", login())).andExpect(status().isUnauthorized());
    }

    @Test
    void refusesAWrongVerifierOrPassword() throws Exception {
        mvc.perform(exchange(code(), "x".repeat(43))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_grant"));
        mvc.perform(params(post("/oauth/authorize"), "bashtab", REDIRECT).contentType("application/x-www-form-urlencoded")
                .param("email", EMAIL).param("password", "wrong")).andExpect(status().isUnauthorized());
        assertThat(devices.findAll()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example/callback", "http://127.0.0.1:51234.evil.example/callback", "http://127.0.0.1:51234/other",
            "http://127.0.0.1:51234/callback?x=1", "http://127.0.0.1@evil.example:5123/callback", "http://127.0.0.1/callback",
            "https://claude.ai/api/mcp/auth_callback"})
    void sendsTheCodeOnlyToThisPc(String redirect) throws Exception {
        mvc.perform(params(get("/oauth/authorize"), "bashtab", redirect)).andExpect(status().isBadRequest());
    }

    @Test
    void claudeConnectorStaysAsItWas() throws Exception {
        mvc.perform(params(get("/oauth/authorize"), "mcp-1", "https://claude.ai/api/mcp/auth_callback"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Claude가")));
        mvc.perform(params(get("/oauth/authorize"), "mcp-1", REDIRECT)).andExpect(status().isBadRequest());
        mvc.perform(params(get("/oauth/authorize"), "bashtab", REDIRECT))
                .andExpect(status().isOk()).andExpect(content().string(containsString("bashtab에 로그인")));
    }
}
