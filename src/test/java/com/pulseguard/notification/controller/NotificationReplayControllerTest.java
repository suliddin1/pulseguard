package com.pulseguard.notification.controller;

import com.pulseguard.common.exception.GlobalExceptionHandler;
import com.pulseguard.common.exception.InvalidStateTransitionException;
import com.pulseguard.common.exception.ResourceNotFoundException;
import com.pulseguard.notification.dto.NotificationResponse;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationEventType;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.service.NotificationManagementService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = NotificationController.class)
@Import(GlobalExceptionHandler.class)
class NotificationReplayControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private NotificationManagementService managementService;

    @Test
    @DisplayName("POST /api/v1/notifications/{id}/retry: Returns 200 OK with reset PENDING NotificationResponse")
    void retryNotification_DeadRecord_Returns200() throws Exception {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();

        NotificationResponse replayed = new NotificationResponse(
                id,
                UUID.randomUUID(),
                NotificationChannelType.WEBHOOK,
                NotificationEventType.INCIDENT_OPENED,
                UUID.randomUUID(),
                UUID.randomUUID(),
                OutboxStatus.PENDING,
                0,
                now,
                null,
                500,
                now.minusSeconds(300),
                now,
                null
        );

        when(managementService.retryNotification(id)).thenReturn(replayed);

        mockMvc.perform(post("/api/v1/notifications/{id}/retry", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(id.toString())))
                .andExpect(jsonPath("$.status", is("PENDING")))
                .andExpect(jsonPath("$.attemptCount", is(0)))
                .andExpect(jsonPath("$.lastError", is(nullValue())))
                .andExpect(jsonPath("$.payload").doesNotExist())
                .andExpect(jsonPath("$.leaseToken").doesNotExist());
    }

    @Test
    @DisplayName("POST /api/v1/notifications/{id}/retry: Returns 404 when notification ID does not exist")
    void retryNotification_NotFound_Returns404() throws Exception {
        UUID missingId = UUID.randomUUID();
        when(managementService.retryNotification(missingId))
                .thenThrow(new ResourceNotFoundException("Notification", missingId));

        mockMvc.perform(post("/api/v1/notifications/{id}/retry", missingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status", is(404)))
                .andExpect(jsonPath("$.error", is("Not Found")))
                .andExpect(jsonPath("$.path", is("/api/v1/notifications/" + missingId + "/retry")));
    }

    @Test
    @DisplayName("POST /api/v1/notifications/{id}/retry: Returns 409 Conflict when notification is not DEAD")
    void retryNotification_NotDead_Returns409() throws Exception {
        UUID id = UUID.randomUUID();
        when(managementService.retryNotification(id))
                .thenThrow(new InvalidStateTransitionException(
                        "Notification '" + id + "' cannot be retried from status DELIVERED; only DEAD notifications can be replayed"
                ));

        mockMvc.perform(post("/api/v1/notifications/{id}/retry", id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status", is(409)))
                .andExpect(jsonPath("$.error", is("Conflict")))
                .andExpect(jsonPath("$.message", is(
                        "Notification '" + id + "' cannot be retried from status DELIVERED; only DEAD notifications can be replayed"
                )))
                .andExpect(jsonPath("$.path", is("/api/v1/notifications/" + id + "/retry")));
    }
}
