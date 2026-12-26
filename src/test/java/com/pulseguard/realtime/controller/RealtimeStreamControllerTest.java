package com.pulseguard.realtime.controller;

import com.pulseguard.common.exception.GlobalExceptionHandler;
import com.pulseguard.realtime.service.SseEventStreamService;
import com.pulseguard.realtime.service.StreamCapacityExceededException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = RealtimeStreamController.class)
@Import(GlobalExceptionHandler.class)
class RealtimeStreamControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SseEventStreamService streamService;

    @Test
    @DisplayName("GET /api/v1/stream/events returns text/event-stream and flushes connected event")
    void streamEvents_ReturnsSseStream() throws Exception {
        SseEmitter emitter = new SseEmitter(0L);
        emitter.send(SseEmitter.event()
                .name("connected")
                .data("{\"connectedAt\":\"2026-12-26T18:00:00Z\",\"activeSubscribers\":1}"));
        emitter.complete();

        when(streamService.subscribe()).thenReturn(emitter);

        MvcResult mvcResult = mockMvc.perform(get("/api/v1/stream/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();

        MvcResult dispatched = mockMvc.perform(asyncDispatch(mvcResult))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andReturn();

        assertThat(dispatched.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertThat(dispatched.getResponse().getContentAsString())
                .contains("event:connected")
                .contains("\"activeSubscribers\":1");
    }

    @Test
    @DisplayName("GET /api/v1/stream/events returns 503 Service Unavailable with ErrorResponse when full (Accept: text/event-stream)")
    void streamEvents_WhenFullWithSseAcceptHeader_Returns503() throws Exception {
        when(streamService.subscribe())
                .thenThrow(new StreamCapacityExceededException("Maximum number of real-time stream subscribers (100) reached"));

        mockMvc.perform(get("/api/v1/stream/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status", is(503)))
                .andExpect(jsonPath("$.error", is("Service Unavailable")))
                .andExpect(jsonPath("$.path", is("/api/v1/stream/events")));
    }

    @Test
    @DisplayName("GET /api/v1/stream/events returns 503 Service Unavailable when full without explicit Accept header")
    void streamEvents_WhenFullDefaultAccept_Returns503() throws Exception {
        when(streamService.subscribe())
                .thenThrow(new StreamCapacityExceededException("Maximum number of real-time stream subscribers (100) reached"));

        mockMvc.perform(get("/api/v1/stream/events"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status", is(503)))
                .andExpect(jsonPath("$.error", is("Service Unavailable")));
    }
}
