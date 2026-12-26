package com.pulseguard.realtime.controller;

import com.pulseguard.common.exception.ErrorResponse;
import com.pulseguard.realtime.service.SseEventStreamService;
import com.pulseguard.realtime.service.StreamCapacityExceededException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/stream")
public class RealtimeStreamController {

    private final SseEventStreamService streamService;

    public RealtimeStreamController(SseEventStreamService streamService) {
        this.streamService = streamService;
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> streamEvents() {
        SseEmitter emitter = streamService.subscribe();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_EVENT_STREAM);
        headers.setCacheControl(CacheControl.noCache());
        headers.add("X-Accel-Buffering", "no");
        return ResponseEntity.ok()
                .headers(headers)
                .body(emitter);
    }

    @ExceptionHandler(StreamCapacityExceededException.class)
    public ResponseEntity<ErrorResponse> handleCapacityExceeded(
            StreamCapacityExceededException ex,
            HttpServletRequest request
    ) {
        ErrorResponse error = ErrorResponse.of(
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(),
                ex.getMessage(),
                request.getRequestURI()
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON)
                .body(error);
    }
}
