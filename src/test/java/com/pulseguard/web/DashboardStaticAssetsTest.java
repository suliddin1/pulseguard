package com.pulseguard.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DashboardStaticAssetsTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /: Returns 200 OK and routes to welcome index.html without template errors")
    void rootPath_Returns200AndRoutesToDashboard() throws Exception {
        MvcResult result = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andReturn();

        String forwardedUrl = result.getResponse().getForwardedUrl();
        String body = result.getResponse().getContentAsString();
        assertThat(forwardedUrl != null || body.contains("PulseGuard")).isTrue();
        if (forwardedUrl != null) {
            assertThat(forwardedUrl).contains("index.html");
        }
        assertThat(body).doesNotContain("Whitelabel Error Page");
    }

    @Test
    @DisplayName("GET /index.html: Returns 200 OK with text/html and strict CSP-compliant markup")
    void indexHtml_Returns200WithHtmlAndStrictCspMarkup() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("PulseGuard")))
                .andExpect(content().string(containsString("/styles.css")))
                .andExpect(content().string(containsString("/app.js")))
                .andExpect(content().string(containsString("/favicon.svg")))
                .andExpect(content().string(not(containsString("Whitelabel Error Page"))))
                .andExpect(content().string(not(containsString("<script>"))))
                .andExpect(content().string(not(containsString("<style"))))
                .andExpect(content().string(not(containsString("onclick="))))
                .andExpect(content().string(not(containsString("onchange="))))
                .andExpect(content().string(not(containsString("style=\""))));
    }

    @Test
    @DisplayName("GET /styles.css: Returns 200 OK with text/css and precision paper telemetry tokens")
    void stylesCss_Returns200WithCssContentType() throws Exception {
        mockMvc.perform(get("/styles.css"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/css"))
                .andExpect(content().string(containsString("--canvas: #F4F2EC")))
                .andExpect(content().string(containsString("dialog:modal")))
                .andExpect(content().string(containsString("overscroll-behavior: contain")));
    }

    @Test
    @DisplayName("GET /app.js: Returns 200 OK with JavaScript content type and XSS-safe API wiring")
    void appJs_Returns200WithJavaScriptAndSafeDomConstruction() throws Exception {
        MvcResult result = mockMvc.perform(get("/app.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/api/v1/analytics/overview")))
                .andExpect(content().string(containsString("/api/v1/stream/events")))
                .andExpect(content().string(containsString("/retry")))
                .andExpect(content().string(containsString("X-API-Key")))
                .andExpect(content().string(containsString("sessionStorage")))
                .andExpect(content().string(not(containsString("innerHTML"))))
                .andExpect(content().string(not(containsString("outerHTML"))))
                .andExpect(content().string(not(containsString("insertAdjacentHTML"))))
                .andExpect(content().string(not(containsString("eval("))))
                .andExpect(content().string(not(containsString("new EventSource"))))
                .andReturn();

        String contentType = result.getResponse().getContentType();
        assertThat(contentType).isNotNull();
        assertThat(contentType).contains("javascript");
    }

    @Test
    @DisplayName("GET /favicon.svg: Returns 200 OK with image/svg+xml content type")
    void faviconSvg_Returns200WithSvgContentType() throws Exception {
        mockMvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
                .andExpect(content().string(containsString("<svg")))
                .andExpect(content().string(containsString("#111317")));
    }
}
