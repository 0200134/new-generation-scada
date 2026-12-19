package com.snoak.py.spring;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"snoak.python.web.enabled=true", "snoak.python.max-steps=100000"})
@AutoConfigureMockMvc
@Import(PythonSpringIntegrationTest.Pricing.class)
class PythonSpringIntegrationTest {
    @SpringBootApplication
    static class App {}

    @Service
    static class Pricing {
        @PythonFunction("price_with_tax")
        public double priceWithTax(double net, int percent) { return net * (100 + percent) / 100; }
    }

    @Autowired MockMvc mvc;

    private org.springframework.test.web.servlet.ResultActions run(String json) throws Exception {
        return mvc.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void beanMethodsAreCallableFromScripts() throws Exception {
        run("{\"source\":\"print(price_with_tax(amount, 10))\",\"variables\":{\"amount\":100}}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.output").value("110.0\n"));
    }

    @Test
    void limitsMapToHttpStatus() throws Exception {
        run("{\"source\":\"while True:\\n    pass\"}")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("LimitError")));
        run("{\"source\":\"x = = 1\"}").andExpect(status().isBadRequest());
    }

    @Test
    void hostCallMistakesAreScriptErrorsWithoutHostText() throws Exception {
        run("{\"source\":\"price_with_tax(1, 10 ** 12)\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("OverflowError")));
        run("{\"source\":\"price_with_tax('x', 1)\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("TypeError")))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("mismatch"))));
    }

    @Test
    void exceptionObjectsAndBuiltinConstantsStayOutOfTheResponse() throws Exception {
        run("{\"source\":\"try:\\n    int('x')\\nexcept ValueError as e:\\n    x = 1\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globals.x").value(1))
                .andExpect(jsonPath("$.globals.e").doesNotExist())
                .andExpect(jsonPath("$.globals.pi").doesNotExist());
    }

    @Test
    void firewallRunsFirstOnTheEndpoint() throws Exception {
        mvc.perform(post("/python/run").contentType(MediaType.TEXT_PLAIN).content("{\"source\":\"print(1)\"}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Frame-Options", "DENY"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/python/run"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).header("Origin", "https://evil.example")
                .content("{\"source\":\"print(1)\"}")).andExpect(status().isForbidden());
    }

    @Autowired SecurityGuard guard;

    @Test
    void aScriptRaisingIoErrorIsTheCallersErrorNotABadGateway() throws Exception {
        run("{\"source\":\"raise IOError('disk')\"}").andExpect(status().isBadRequest());
    }

    @Test
    void exceptionsAndFunctionsNestedInContainersStillSerialize() throws Exception {
        run("{\"source\":\"errs = []\\ntry:\\n    1 / 0\\nexcept ZeroDivisionError as e:\\n    errs.append(e)\\ndef f():\\n    return 1\\nfs = [f]\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globals.errs[0]").value("division by zero"))
                .andExpect(jsonPath("$.globals.fs[0]").value("<function f>"));
    }

    @Test
    void unreadableBodiesAreIdsEvents() throws Exception {
        run("{\"source\":").andExpect(status().isBadRequest());
        var ev = guard.recentEvents();
        org.junit.jupiter.api.Assertions.assertEquals("INVALID_BODY", ev.get(ev.size() - 1).type());
    }

    @org.junit.jupiter.api.Nested
    @SpringBootTest(properties = {"snoak.python.web.enabled=true", "snoak.python.web.api-key=s3cret"})
    @AutoConfigureMockMvc
    class ApiKey {
        @Autowired MockMvc m;

        private org.springframework.test.web.servlet.ResultActions call(String key) throws Exception {
            var rb = post("/python/run").contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"print(1)\"}");
            if (key != null) rb = rb.header("X-Snoak-Key", key);
            return m.perform(rb);
        }

        @Test
        void requiresMatchingKey() throws Exception {
            call(null).andExpect(status().isUnauthorized());
            call("wrong").andExpect(status().isUnauthorized());
            call("s3cret").andExpect(status().isOk());
        }
    }

    @org.junit.jupiter.api.Nested
    @SpringBootTest(properties = {"snoak.python.web.enabled=true", "snoak.python.web.max-body-bytes=200"})
    @AutoConfigureMockMvc
    class BodyLimit {
        @Autowired MockMvc m;

        @Test
        void oversizedBodyIs413AndResponsesCarrySecurityHeaders() throws Exception {
            String big = "{\"source\":\"print(1)\",\"variables\":{\"x\":\"" + "a".repeat(500) + "\"}}";
            m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content(big))
                    .andExpect(status().isPayloadTooLarge());
            m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"print(1)\"}"))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("X-Frame-Options", "DENY"));
        }
    }

    @org.junit.jupiter.api.Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {"snoak.python.web.enabled=true", "snoak.python.web.max-body-bytes=200"})
    class ChunkedBodyLimit {
        @org.springframework.boot.test.web.server.LocalServerPort int port;

        @Test
        void oversizedChunkedBodyIs413WithSecurityHeaders() throws Exception {
            byte[] big = ("{\"source\":\"print(1)\",\"variables\":{\"x\":\"" + "a".repeat(5000) + "\"}}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            // An InputStream publisher has no known length, so the client sends Transfer-Encoding: chunked.
            var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/python/run"))
                    .version(java.net.http.HttpClient.Version.HTTP_1_1)
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(big)))
                    .build();
            try (var client = java.net.http.HttpClient.newHttpClient()) {
                var resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                org.junit.jupiter.api.Assertions.assertEquals(413, resp.statusCode(), resp.body());
                org.junit.jupiter.api.Assertions.assertEquals("nosniff", resp.headers().firstValue("X-Content-Type-Options").orElse(""));
            }
        }
    }

    @org.junit.jupiter.api.Nested
    @SpringBootTest(properties = {"snoak.python.web.enabled=true", "snoak.python.security.max-strikes=2",
            "snoak.python.security.max-requests-per-minute=50"})
    @AutoConfigureMockMvc
    class Ips {
        @Autowired MockMvc m;

        @Test
        void vaccineRejectsThenBansRepeatOffender() throws Exception {
            String evil = "{\"source\":\"__import__('os')\"}";
            for (int i = 0; i < 2; i++) {
                m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content(evil))
                        .andExpect(status().isBadRequest());
            }
            m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"print(1)\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    /** If a request ever reaches the controller without passing the firewall, the controller still admits and authenticates. */
    @org.junit.jupiter.api.Nested
    @SpringBootTest(properties = {"snoak.python.web.enabled=true", "snoak.python.web.api-key=s3cret"})
    @AutoConfigureMockMvc(addFilters = false)
    class WithoutTheFilterChain {
        @Autowired MockMvc m;

        @Test
        void controllerFallsBackToItsOwnChecks() throws Exception {
            m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).content("{\"source\":\"print(1)\"}"))
                    .andExpect(status().isUnauthorized());
            m.perform(post("/python/run").contentType(MediaType.APPLICATION_JSON).header("X-Snoak-Key", "s3cret")
                    .content("{\"source\":\"print(1)\"}")).andExpect(status().isOk());
        }
    }
}
