package com.discussit.auth;

import com.discussit.common.security.AuthenticatedUser;
import com.discussit.common.security.JwtKeys;
import com.discussit.common.security.JwtVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthControllerTest {

    private static final KeyPair KEYS = JwtKeys.generate();

    @DynamicPropertySource
    static void jwt(DynamicPropertyRegistry registry) {
        registry.add("discussit.jwt.private-key", () -> JwtKeys.toPem((RSAPrivateKey) KEYS.getPrivate()));
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Test
    void registerThenLoginIssuesVerifiableTokens() throws Exception {
        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"alice@example.com\",\"password\":\"correct horse\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode registered = mapper.readTree(body);

        String loginBody = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ALICE\",\"password\":\"correct horse\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        AuthenticatedUser user = new JwtVerifier((RSAPublicKey) KEYS.getPublic(), "discussit-auth")
                .verify(mapper.readTree(loginBody).get("token").asText());
        assertThat(user.userId()).isEqualTo(registered.get("userId").asLong());
        assertThat(user.username()).isEqualTo("alice");
    }

    @Test
    void rejectsDuplicatesBadPasswordsAndInvalidInput() throws Exception {
        String bob = "{\"username\":\"bob\",\"email\":\"bob@example.com\",\"password\":\"password123\"}";
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(bob))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(bob))
                .andExpect(status().isConflict());

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"nobody\",\"password\":\"whatever1\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"<script>\",\"email\":\"x@example.com\",\"password\":\"password123\"}"))
                .andExpect(status().isBadRequest());
    }
}
