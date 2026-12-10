package edu.rutmiit.enterprise.gpuservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "app.outbox.enabled=false"})
@ActiveProfiles("session-auth")
@Testcontainers(disabledWithoutDocker = true)
class SessionHttpTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    int port;

    @Test
    void lessonRequestsEnforceAuthenticationCsrfRolesAndLogout() throws Exception {
        Browser operator = new Browser();
        var anonymous = operator.get("/api/requests");
        assertThat(anonymous.statusCode()).isEqualTo(302);
        assertThat(anonymous.headers().firstValue("location").orElseThrow()).endsWith("/login");

        operator.login("operator");
        assertThat(operator.get("/api/requests").statusCode()).isEqualTo(200);

        String createBody = "{\"clientName\":\"Иван Иванов\",\"gpuModel\":\"NVIDIA RTX 4070\","
                + "\"issueDescription\":\"Не включается\",\"priority\":\"NORMAL\"}";
        var createResponse = operator.post("/api/requests", createBody, "application/json", operator.token());
        assertThat(createResponse.statusCode()).isEqualTo(201);

        var noCsrf = operator.post("/api/requests",
                "{\"clientName\":\"No CSRF\",\"gpuModel\":\"RTX 3060\",\"issueDescription\":\"x\",\"priority\":\"LOW\"}",
                "application/json", null);
        assertThat(noCsrf.statusCode()).isEqualTo(403);

        String rawToken = operator.cookie("XSRF-TOKEN");
        assertThat(rawToken).isNotEqualTo(operator.token());
        var rawCookieCsrf = operator.post("/api/requests",
                "{\"clientName\":\"Raw CSRF\",\"gpuModel\":\"RTX 3060\",\"issueDescription\":\"x\",\"priority\":\"LOW\"}",
                "application/json", rawToken);
        assertThat(rawCookieCsrf.statusCode()).isEqualTo(403);

        Browser client = new Browser();
        client.login("client");
        assertThat(client.get("/api/requests").statusCode()).isEqualTo(200);
        var clientForbidden = client.post("/api/requests",
                "{\"clientName\":\"Forbidden\",\"gpuModel\":\"RTX\",\"issueDescription\":\"x\",\"priority\":\"LOW\"}",
                "application/json", client.token());
        assertThat(clientForbidden.statusCode()).isEqualTo(403);

        String listBody = operator.get("/api/requests").body();
        Pattern idPattern = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");
        var idMatch = idPattern.matcher(listBody);
        assertThat(idMatch.find()).isTrue();
        String requestId = idMatch.group(1);

        String updateBody = "{\"status\":\"IN_PROGRESS\",\"priority\":\"HIGH\"}";
        var patchResponse = operator.patch("/api/requests/" + requestId, updateBody,
                "application/json", operator.token());
        assertThat(patchResponse.statusCode()).isEqualTo(200);
        assertThat(patchResponse.body()).contains("IN_PROGRESS");

        String oldId = operator.cookie("JSESSIONID");
        assertThat(operator.post("/logout", "", "application/x-www-form-urlencoded",
                operator.token()).statusCode()).isEqualTo(302);
        assertThat(operator.get("/api/requests").statusCode()).isEqualTo(302);

        try (HttpClient replay = HttpClient.newHttpClient()) {
            var response = replay.send(HttpRequest.newBuilder(uri("/api/requests"))
                    .header("Cookie", "JSESSIONID=" + oldId).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(response.headers().firstValue("location").orElseThrow()).endsWith("/login");
        }
    }

    @Test
    void newLoginExpiresPreviousSessionAndLogoutAllowsAnotherLogin() throws Exception {
        Browser first = new Browser();
        first.login("operator");
        Browser second = new Browser();
        second.login("operator");
        var expired = first.get("/api/requests");
        assertThat(expired.body()).contains("session has been expired");
        assertThat(second.get("/api/requests").statusCode()).isEqualTo(200);
        assertThat(second.post("/logout", "", "application/x-www-form-urlencoded",
                second.token()).statusCode()).isEqualTo(302);
        Browser third = new Browser();
        third.login("operator");
        assertThat(third.get("/api/requests").statusCode()).isEqualTo(200);
        third.post("/logout", "", "application/x-www-form-urlencoded", third.token());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return client.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body, String type, String token) throws Exception {
            var request = HttpRequest.newBuilder(uri(path)).header("Content-Type", type);
            if (token != null) request.header("X-XSRF-TOKEN", token);
            return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> patch(String path, String body, String type, String token) throws Exception {
            var request = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", type)
                    .header("X-XSRF-TOKEN", token)
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(body));
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        void login(String user) throws Exception {
            var page = get("/login");
            assertThat(page.statusCode()).isEqualTo(200);
            var match = Pattern.compile("name=\"_csrf\" type=\"hidden\" value=\"([^\"]+)\"")
                    .matcher(page.body());
            assertThat(match.find()).isTrue();
            var response = post("/login", "username=" + user + "&password=" + user + "&_csrf="
                    + URLEncoder.encode(match.group(1), StandardCharsets.UTF_8),
                    "application/x-www-form-urlencoded", null);
            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(response.headers().firstValue("location").orElseThrow()).endsWith("/api/requests");
            assertThat(response.headers().allValues("set-cookie").toString())
                    .contains("JSESSIONID=", "HttpOnly", "SameSite=Lax");
        }

        String token() throws Exception {
            var response = get("/csrf");
            assertThat(response.statusCode()).isEqualTo(200);
            var match = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(response.body());
            assertThat(match.find()).isTrue();
            return match.group(1);
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> cookie.getName().equals(name)).findFirst().orElseThrow().getValue();
        }
    }
}
