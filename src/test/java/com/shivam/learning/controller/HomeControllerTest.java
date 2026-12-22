package com.shivam.learning.controller;

import com.shivam.learning.config.RequestFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(HomeController.class)
@Import(RequestFilter.class)
@ActiveProfiles("test")
class HomeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void homeUsesDefaultVersionAndGeneratesRequestId() throws Exception {
        mockMvc.perform(get("/api/home"))
                .andExpect(status().isOk())
                .andExpect(content().string("Hello from v1.0!"))
                .andExpect(header().string("X-Request-Id", not(emptyOrNullString())));
    }

    @Test
    void homeSupportsRequestedApiVersionHeader() throws Exception {
        mockMvc.perform(get("/api/home").header("API-Version", "1.1"))
                .andExpect(status().isOk())
                .andExpect(content().string("Hello from 1.1!"));
    }

    @Test
    void homeEchoesIncomingRequestIdHeader() throws Exception {
        mockMvc.perform(get("/api/home").header("X-Request-Id", "ci-test-123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "ci-test-123"));
    }
}
