# PulseGuard

[![Java](https://img.shields.io/badge/Java-21%2B-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.3.5-6DB33F?style=for-the-badge&logo=spring&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-316192?style=for-the-badge&logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Flyway](https://img.shields.io/badge/Flyway-Database_Migrations-CC0202?style=for-the-badge&logo=flyway&logoColor=white)](https://flywaydb.org/)
[![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=for-the-badge&logo=docker&logoColor=white)](https://www.docker.com/)

**PulseGuard** is a developer-focused, production-grade system health and service monitoring platform. It monitors HTTP/HTTPS services on per-service schedules, records response-time telemetry, computes SLA uptime and latency percentiles, detects outages and statistical anomalies, dispatches signed webhook and Slack alerts through a transactional outbox, streams live events over SSE, and serves a built-in operational web console.

Built as a production-quality backend system, PulseGuard emphasizes clean layered architecture, strict DTO encapsulation, Flyway migration discipline, fail-fast security defaults, and automated verification.

---

## Architecture Overview

PulseGuard follows a layered architecture with strict separation between transport, domain logic, persistence, and background workers:

```
   [ Web Console (/) ]    [ REST / SSE Clients ]    [ Prometheus / OpenAPI ]
            │                       │                          │
            └───────────────────────┼──────────────────────────┘
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                   HTTP Security & Observability Edge                       │
│  - ApiKeyAuthFilter (optional X-API-Key / Bearer auth, constant-time)      │
│  - SecurityHeadersFilter (strict CSP, X-Content-Type-Options, DENY frame)  │
│  - CorsConfig (opt-in origin allowlist)                                    │
│  - OpenAPI 3 / Swagger UI (/swagger-ui.html) & /actuator/prometheus        │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                            Presentation Layer                              │
│  - ServiceController, HealthCheckController, IncidentController            │
│  - AnalyticsController (/api/v1/analytics/overview, .../analytics)         │
│  - NotificationController (audit + POST /{id}/retry dead-letter replay)    │
│  - RealtimeStreamController (GET /api/v1/stream/events SSE)                │
│  - Static Dashboard Assets (/, /index.html, /styles.css, /app.js)          │
│  - GlobalExceptionHandler (standardized ErrorResponse + 409 state errors)  │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ Java 21 Record DTOs
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                   Domain Services & Background Engines                     │
│  - ServiceManagementService & HealthCheckExecutionService                  │
│  - HealthCheckScheduler (bounded ThreadPoolTaskExecutor, overlap guard)    │
│  - IncidentDetectionService & AnomalyDetectionService (p95/p99, streaks)   │
│  - AnalyticsService (SLA uptime, percentiles, merged downtime, buckets)    │
│  - NotificationDispatcher (transactional outbox, CAS leases, backoff)      │
│  - SseEventStreamService (post-commit fan-out, subscriber cap, heartbeat)  │
│  - DataRetentionService (bounded batched purge of expired rows)            │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ JPA Entities & Bounded JPQL Queries
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                            Persistence Layer                               │
│  - Spring Data JPA Repositories + EntityManager Analytics/Purge Repos      │
│  - Pessimistic Row Locking & Partial Unique Open-Incident Constraint       │
│  - Flyway Versioned Migrations (V1–V5) with Hibernate ddl-auto=validate    │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ SQL
                                    ▼
┌────────────────────────────────────────────────────────────────────────────┐
│                           PostgreSQL 16 Database                           │
│  - B-tree Indexes, Foreign Keys, CHECK Constraints, Cascade Cleanup        │
└────────────────────────────────────────────────────────────────────────────┘
```

### Key Engineering Decisions

1. **Domain vs. API Separation**:
   - JPA entities (`MonitoredService`, `HealthCheck`, `Incident`, `NotificationOutbox`) stay inside the persistence and service layers and are never serialized directly by controllers.
   - Immutable Java 21 `record` DTOs (`ServiceResponse`, `FleetOverviewResponse`, `ServiceAnalyticsResponse`, `NotificationResponse`, etc.) define explicit versioned API contracts.

2. **Database Migration Governance**:
   - Schema creation and modifications are governed exclusively via version-controlled Flyway migrations (`db/migration/V*`).
   - Hibernate's `ddl-auto` is set to `validate` in production and tests, preventing runtime schema drift.
   - B-tree indexes cover high-cardinality and filterable columns (`status`, `enabled`, `created_at`, `(service_id, checked_at DESC)`).

3. **Consistent Error Model**:
   - Centralized `@RestControllerAdvice` (`GlobalExceptionHandler`) maps domain exceptions (`400`, `404`, `409` including invalid state transitions), validation failures, and runtime errors into a single `ErrorResponse` payload with UTC timestamps and field-level details.

4. **Reliable Concurrency, Security & Time Handling**:
   - All timestamps (`createdAt`, `updatedAt`, `checkedAt`, `startedAt`) use `java.time.Instant` in UTC.
   - Real-time SSE events are published only after database transactions commit, and all fan-out I/O runs on a dedicated bounded broadcaster thread so slow clients never stall health probes.
   - Production API key auth, strict HTTP security headers, SSRF network guards, and bounded retention purges default safely and fail fast on misconfiguration.

---

## Tech Stack

| Component | Technology | Version | Description |
|-----------|------------|---------|-------------|
| Language | Java | 21+ | Modern LTS Java runtime |
| Framework | Spring Boot | 3.3.5 | Web, scheduling, configuration, and actuator runtime |
| Persistence | Spring Data JPA / Hibernate | 6.5+ | Object-relational mapping and EntityManager queries |
| Database | PostgreSQL | 16 | Primary relational datastore (H2 PostgreSQL mode in tests) |
| Migrations | Flyway | 10.10+ | Schema versioning and evolution (`V1`–`V5`) |
| Validation | Jakarta Bean Validation | 3.0+ | Declarative input validation |
| API Documentation | Springdoc OpenAPI / Swagger UI | 2.6.0 | Interactive OpenAPI 3 docs (`/swagger-ui.html`, `/v3/api-docs`) |
| Observability | Spring Boot Actuator + Micrometer Prometheus | 3.3.5 | Health endpoints, custom metrics, `/actuator/prometheus` |
| Web Console | Vanilla HTML/CSS/JS + SVG | — | Zero-build operational dashboard served at `/` under strict CSP |
| Testing | JUnit 5, Mockito, MockMvc | 5.10+ | Unit, slice, and full-platform integration testing |
| Integration | Testcontainers | 1.20.2 | Real containerized PostgreSQL testing |
| Containers & CI | Docker, Docker Compose v2, GitHub Actions | — | Multi-stage JRE 21 container, full-stack Compose profile, Java 21 CI |

---

## Database Schema

Database migrations are managed via version-controlled Flyway scripts:

### Phase 1 — Monitored Services (`V1__create_services_table.sql`)
```sql
CREATE TABLE IF NOT EXISTS services (
    id UUID PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    url VARCHAR(2048) NOT NULL,
    check_interval_seconds INTEGER NOT NULL DEFAULT 60,
    timeout_ms INTEGER NOT NULL DEFAULT 5000,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    status VARCHAR(30) NOT NULL DEFAULT 'UNKNOWN',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_services_name UNIQUE (name),
    CONSTRAINT chk_services_check_interval CHECK (check_interval_seconds >= 5 AND check_interval_seconds <= 86400),
    CONSTRAINT chk_services_timeout CHECK (timeout_ms >= 500 AND timeout_ms <= 60000)
);

CREATE INDEX idx_services_status ON services(status);
CREATE INDEX idx_services_enabled ON services(enabled);
CREATE INDEX idx_services_created_at ON services(created_at);
```

### Phase 2 — Health Checks (`V2__create_health_checks_table.sql`)
```sql
CREATE TABLE IF NOT EXISTS health_checks (
    id UUID PRIMARY KEY,
    service_id UUID NOT NULL,
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    response_time_ms BIGINT NOT NULL,
    http_status_code INTEGER,
    result VARCHAR(30) NOT NULL,
    error_message VARCHAR(1000),
    CONSTRAINT fk_health_checks_service FOREIGN KEY (service_id) REFERENCES services(id) ON DELETE CASCADE,
    CONSTRAINT chk_health_checks_response_time CHECK (response_time_ms >= 0)
);

CREATE INDEX idx_health_checks_service_id ON health_checks(service_id);
CREATE INDEX idx_health_checks_checked_at ON health_checks(checked_at);
CREATE INDEX idx_health_checks_service_checked_at ON health_checks(service_id, checked_at DESC);
CREATE INDEX idx_health_checks_result ON health_checks(result);
```

### Phase 4 — Incidents (`V3__create_incidents_table.sql` & `V3_1__create_unique_open_incident_index.sql`)
```sql
CREATE TABLE IF NOT EXISTS incidents (
    id UUID PRIMARY KEY,
    service_id UUID NOT NULL,
    incident_type VARCHAR(50) NOT NULL,
    severity VARCHAR(30) NOT NULL,
    status VARCHAR(30) NOT NULL,
    summary VARCHAR(255) NOT NULL,
    details VARCHAR(2000),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_occurrence_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resolved_at TIMESTAMP WITH TIME ZONE,
    occurrence_count BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_incidents_service FOREIGN KEY (service_id) REFERENCES services(id) ON DELETE CASCADE,
    CONSTRAINT chk_incidents_occurrence_count CHECK (occurrence_count >= 1),
    CONSTRAINT chk_incidents_status CHECK (status IN ('OPEN', 'RESOLVED')),
    CONSTRAINT chk_incidents_severity CHECK (severity IN ('WARNING', 'CRITICAL')),
    CONSTRAINT chk_incidents_type CHECK (incident_type IN ('SERVICE_UNAVAILABLE', 'HIGH_LATENCY', 'HIGH_ERROR_RATE'))
);

CREATE INDEX idx_incidents_service_id ON incidents(service_id);
CREATE INDEX idx_incidents_status ON incidents(status);
CREATE INDEX idx_incidents_severity ON incidents(severity);
CREATE INDEX idx_incidents_type ON incidents(incident_type);
CREATE INDEX idx_incidents_started_at ON incidents(started_at DESC);
CREATE INDEX idx_incidents_service_status ON incidents(service_id, status);
CREATE INDEX idx_incidents_service_started_at ON incidents(service_id, started_at DESC);

-- PostgreSQL partial unique index ensuring single active incident per service & type
CREATE UNIQUE INDEX uk_incidents_service_type_open ON incidents(service_id, incident_type) WHERE status = 'OPEN';
```

### Phase 5 — Notification Outbox (`V4__create_notification_outbox.sql`)
```sql
CREATE TABLE IF NOT EXISTS notification_outbox (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL,
    channel VARCHAR(30) NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    incident_id UUID NOT NULL,
    service_id UUID NOT NULL,
    payload VARCHAR(4000) NOT NULL,
    status VARCHAR(20) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    lease_token VARCHAR(64),
    lease_expires_at TIMESTAMP WITH TIME ZONE,
    last_error VARCHAR(1000),
    last_http_status INTEGER,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_notification_outbox_event_channel UNIQUE (event_id, channel),
    CONSTRAINT chk_notification_outbox_status CHECK (status IN ('PENDING', 'PROCESSING', 'DELIVERED', 'DEAD')),
    CONSTRAINT chk_notification_outbox_attempts CHECK (attempt_count >= 0),
    CONSTRAINT chk_notification_outbox_channel CHECK (channel IN ('WEBHOOK', 'SLACK')),
    CONSTRAINT chk_notification_outbox_event_type CHECK (event_type IN ('INCIDENT_OPENED', 'INCIDENT_OCCURRENCE', 'INCIDENT_RESOLVED'))
);

CREATE INDEX idx_notification_outbox_due ON notification_outbox(status, next_attempt_at);
CREATE INDEX idx_notification_outbox_lease ON notification_outbox(status, lease_expires_at);
CREATE INDEX idx_notification_outbox_incident ON notification_outbox(incident_id, event_type, created_at);
CREATE INDEX idx_notification_outbox_created_at ON notification_outbox(created_at);

CREATE TABLE IF NOT EXISTS notification_delivery_attempts (
    id UUID PRIMARY KEY,
    outbox_id UUID NOT NULL,
    attempt_number INTEGER NOT NULL,
    attempted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    duration_ms BIGINT NOT NULL,
    outcome VARCHAR(30) NOT NULL,
    http_status INTEGER,
    error_message VARCHAR(1000),
    CONSTRAINT fk_notification_attempts_outbox FOREIGN KEY (outbox_id) REFERENCES notification_outbox(id) ON DELETE CASCADE,
    CONSTRAINT uk_notification_attempts_outbox_number UNIQUE (outbox_id, attempt_number),
    CONSTRAINT chk_notification_attempts_outcome CHECK (outcome IN ('SUCCESS', 'RETRYABLE_FAILURE', 'PERMANENT_FAILURE')),
    CONSTRAINT chk_notification_attempts_duration CHECK (duration_ms >= 0)
);

CREATE INDEX idx_notification_attempts_outbox ON notification_delivery_attempts(outbox_id, attempt_number);
```

### Phase 6 — Outbox Constraint Evolution (`V5__add_escalation_event_type.sql`)
```sql
ALTER TABLE notification_outbox DROP CONSTRAINT chk_notification_outbox_event_type;

ALTER TABLE notification_outbox ADD CONSTRAINT chk_notification_outbox_event_type
    CHECK (event_type IN ('INCIDENT_OPENED', 'INCIDENT_OCCURRENCE', 'INCIDENT_RESOLVED', 'INCIDENT_ESCALATED'));
```

---

## Health Check Engine

PulseGuard features an HTTP health probing mechanism built on modern Java 21 standard library capabilities (`java.net.http.HttpClient`):

### 1. Probe Lifecycle
1. **Validation & Resolution**: Resolves target service URL, verifies the service is enabled, enforces configured per-service timeout limits, and (when `pulseguard.healthcheck.block-private-networks=true`) validates the target URI and resolved IPs against `DestinationPolicy` to block SSRF probes to private/loopback/metadata networks.
2. **Probing**: Dispatches non-blocking HTTP GET requests without following redirects using `HttpResponse.BodyHandlers.discarding()`, preventing heap memory allocation from large remote response payloads.
3. **High-Precision Timing**: Measures execution latency at millisecond precision using `System.nanoTime()`.
4. **Fault Tolerance**: Isolates external service failures (DNS errors, connection refusals, timeouts, HTTP 5xx, SSRF policy blocks). External service failures never crash the monitoring engine, and error details are scrubbed via `Redactor`.
5. **Atomic State Transition**: Persists the check execution record and transitions the service's health status in a single transaction, then publishes a post-commit `health_check` event to live SSE subscribers.

### 2. Check Result States
* **`SUCCESS`**: The target endpoint responded with an HTTP `2xx` status code within the configured timeout.
* **`FAILURE`**: The endpoint returned an HTTP non-2xx status code (e.g. 404, 500, 503) or an I/O error occurred (connection refused, host unreachable, malformed URL).
* **`TIMEOUT`**: The target failed to respond within the service's configured `timeoutMs` threshold.

### 3. Service Status Transitions
* **Transition to `HEALTHY`**: Triggered when a health check yields `SUCCESS`.
* **Transition to `UNHEALTHY`**: Triggered when a health check yields `FAILURE` or `TIMEOUT`.
* **Disabled Services**: Services marked `enabled: false` reject manual and scheduled probes with HTTP 400 Bad Request (`ServiceDisabledException`), protecting inactive workloads.

---

## Automated Background Scheduling Engine

PulseGuard features an automated background scheduling subsystem that executes periodic health checks according to each service's configured `checkIntervalSeconds`:

```
┌─────────────────────────────────────────────────────────────┐
│                 Spring @Scheduled Poller                    │
│            (fixedDelayString = "pollingIntervalMs")          │
└──────────────────────────────┬──────────────────────────────┘
                               │ Polls enabled services
                               ▼
┌─────────────────────────────────────────────────────────────┐
│                    DueCheckEvaluator                        │
│   - Checks lastCheckedAt + checkIntervalSeconds <= now      │
│   - New/unverified services scheduled immediately           │
└──────────────────────────────┬──────────────────────────────┘
                               │ Eligible service IDs
                               ▼
┌─────────────────────────────────────────────────────────────┐
│              Same-Service Overlap Protection                │
│   - Atomic check reservation via ConcurrentHashSet          │
│   - Skips tick if check is already running for service      │
└──────────────────────────────┬──────────────────────────────┘
                               │ Dispatches check task
                               ▼
┌─────────────────────────────────────────────────────────────┐
│          Bounded ThreadPoolTaskExecutor (Worker Pool)       │
│   - Core / Max Pool Size: configurable (e.g. 10 workers)    │
│   - Queue Capacity: configurable (e.g. 50 tasks)            │
│   - Rejection Policy: AbortPolicy with graceful catch       │
│   - Graceful Shutdown: waitForTasksToCompleteOnShutdown     │
└─────────────────────────────────────────────────────────────┘
```

### Key Scheduling Capabilities

1. **Independent Per-Service Intervals**: Each service defines its own `checkIntervalSeconds` (e.g. Service A every 10s, Service B every 60s, Service C every 5m). The engine dynamically evaluates due status on every tick without creating unbounded threads per service.
2. **Bounded Concurrency & Backpressure**: Background checks execute on a dedicated Spring `ThreadPoolTaskExecutor`. When queue capacity is reached, rejections are handled gracefully without aborting the poller.
3. **Same-Service Overlap Protection**: If a previous check for Service A is still executing or timing out, subsequent scheduler cycles skip Service A until the existing check finishes, preventing check pile-ups.
4. **Slow Service & Fault Isolation**: Long response times or uncaught exceptions from one service do not block or delay health checks of other services.
5. **Dynamic Eligibility**: Newly added or re-enabled services become immediately eligible for monitoring without requiring an application restart.
6. **Graceful Application Shutdown**: The worker pool is configured with `setWaitForTasksToCompleteOnShutdown(true)` and an await termination timeout, ensuring active probes complete cleanly during SIGTERM/shutdown.
7. **Production Observability & Metrics**: Built-in thread-safe counters and Micrometer metrics track:
   - `pulseguard.scheduler.scheduled`: Total checks scheduled
   - `pulseguard.scheduler.started`: Checks that began execution
   - `pulseguard.scheduler.completed`: Successfully finished check tasks
   - `pulseguard.scheduler.failed`: Checks that threw unexpected exceptions
   - `pulseguard.scheduler.skipped`: Due checks skipped due to an in-flight check
   - `pulseguard.scheduler.rejected`: Checks rejected due to executor capacity exhaustion
   - `pulseguard.scheduler.inflight`: Current number of concurrently running checks

### Scheduler Configuration Properties

| Property | Default | Description |
|----------|---------|-------------|
| `pulseguard.scheduler.enabled` | `true` | Master toggle to enable or disable the background scheduling engine |
| `pulseguard.scheduler.polling-interval-ms` | `5000` | Delay between polling iterations in milliseconds |
| `pulseguard.scheduler.initial-delay-ms` | `2000` | Delay after startup before the initial polling cycle begins |
| `pulseguard.scheduler.max-concurrent-checks` | `10` | Maximum worker threads in the health check thread pool |
| `pulseguard.scheduler.queue-capacity` | `50` | Maximum queue size for pending health check tasks |
| `pulseguard.scheduler.termination-timeout-seconds` | `30` | Maximum grace period for in-flight tasks during shutdown |

---

## Incident Detection & Recovery Engine

PulseGuard features an automated Incident Detection & Recovery Engine that continuously evaluates real health-check probe results (from both manual requests and automated scheduler polling cycles), tracks incident lifecycles, and detects recovery:

```
       Consecutive Failures >= Threshold (default: 3)
   [HEALTHY] ───────────────────────────────────────────► [OPEN Incident]
      ▲                                                         │
      │                                                         │ Subsequent Failures
      │                                                         ▼
      │                                                 [Occurrence Update]
      │                                                 (Increments count,
      │                                                  updates lastOccurrenceAt)
      │                                                         │
      │         Consecutive Successes >= Threshold (default: 1) │
      └─────────────────────────────────────────────────────────┘
                            [RESOLVED Incident]
                   (Sets resolvedAt, details, preserves history)
```

### 1. Incident Lifecycle & Transition Rules

- **Detection Threshold**: An incident of type `SERVICE_UNAVAILABLE` with severity `CRITICAL` is generated only when a service experiences `N` consecutive failures (configurable via `pulseguard.incident.consecutive-failures-threshold`, default `3`). Isolated intermittent failures do not generate false-positive alarms.
- **Occurrence Updating**: When a service with an already `OPEN` incident continues to fail, the engine records an occurrence update—incrementing `occurrenceCount` and advancing `lastOccurrenceAt`—instead of generating duplicate incidents.
- **Streak Resetting**: A successful check resets the consecutive-failure counter. For example, 2 failures followed by 1 success and 1 failure results in a failure count of 1.
- **Automated Recovery**: When an open incident exists and the service achieves `M` consecutive successful checks (configurable via `pulseguard.incident.consecutive-successes-threshold`, default `1`), the incident transitions to `RESOLVED` status, timestamps `resolvedAt`, and records resolution details. Subsequent successful checks do not trigger duplicate resolutions.
- **Preserved History**: Resolved incidents remain permanently persisted and queryable for retrospective SLA tracking.

### 2. Concurrency & Duplicate Prevention

To ensure database correctness in multi-threaded and distributed environments:
1. **Row-Level Pessimistic Locking**: `HealthCheckExecutionServiceImpl` acquires a pessimistic write lock (`SELECT ... FOR UPDATE`) on the monitored service row before recording health checks and evaluating incident rules. All checks for the same service execute sequentially with transactional isolation, guaranteeing atomic failure counts and preventing race conditions.
2. **PostgreSQL Partial Unique Constraint**: The database schema enforces `CREATE UNIQUE INDEX uk_incidents_service_type_open ON incidents(service_id, incident_type) WHERE status = 'OPEN'`. If concurrent requests ever bypassed application synchronization, PostgreSQL rejects duplicate open incidents.
3. **Graceful Fallback**: If a duplicate key violation is encountered during an insert race, the transaction safely catches the violation and falls back to recording an occurrence on the existing incident.

### 3. Incident Configuration Properties

| Property | Default | Description |
|----------|---------|-------------|
| `pulseguard.incident.consecutive-failures-threshold` | `3` | Consecutive failures required before opening an incident |
| `pulseguard.incident.consecutive-successes-threshold` | `1` | Consecutive successful checks required to resolve an open incident |
| `pulseguard.incident.initial-severity` | `CRITICAL` | Initial severity assigned to confirmed service outages (`WARNING`, `CRITICAL`) |

### 4. Metrics & Observability

Thread-safe counters and Micrometer metrics track incident activity:
- `pulseguard.incidents.created`: Total number of incidents created
- `pulseguard.incidents.resolved`: Total number of incidents resolved
- `pulseguard.incidents.occurrences`: Total number of incident occurrences updated
- `pulseguard.incidents.failures`: Total count of incident evaluation processing failures
- `pulseguard.incidents.open`: Gauge tracking current number of open incidents

---

## REST API Specification

### Service Management (`/api/v1/services`)

#### 1. Register Monitored Service
* **Endpoint**: `POST /api/v1/services`
* **Status**: `201 Created`
* **Headers**: `Location: /api/v1/services/{id}`

**Request Body**:
```json
{
  "name": "Payment Gateway API",
  "description": "Primary Stripe and PayPal processing cluster",
  "url": "https://api.payment.internal/health",
  "checkIntervalSeconds": 30,
  "timeoutMs": 3000
}
```

**Response Body**:
```json
{
  "id": "c56a4180-65aa-42ec-a945-5fd21dec0538",
  "name": "Payment Gateway API",
  "description": "Primary Stripe and PayPal processing cluster",
  "url": "https://api.payment.internal/health",
  "checkIntervalSeconds": 30,
  "timeoutMs": 3000,
  "enabled": true,
  "status": "UNKNOWN",
  "createdAt": "2026-10-08T17:30:00Z",
  "updatedAt": "2026-10-08T17:30:00Z"
}
```

#### 2. List Monitored Services
* **Endpoint**: `GET /api/v1/services`
* **Query Parameters**:
  * `enabled` (optional, boolean): Filter by active status (`true` / `false`)
  * `status` (optional, string): Filter by health status (`UNKNOWN`, `HEALTHY`, `DEGRADED`, `UNHEALTHY`)
  * `page` (optional, int, default `0`): Page index
  * `size` (optional, int, default `20`): Page size
  * `sort` (optional, string, default `createdAt,desc`): Sort property and direction
* **Status**: `200 OK`

#### 3. Get Service by ID
* **Endpoint**: `GET /api/v1/services/{id}`
* **Status**: `200 OK` (or `404 Not Found`)

#### 4. Update Service Configuration
* **Endpoint**: `PUT /api/v1/services/{id}`
* **Status**: `200 OK`

#### 5. Toggle Service Enabled Status
* **Endpoint**: `PATCH /api/v1/services/{id}/status`
* **Status**: `200 OK`

#### 6. Delete Monitored Service
* **Endpoint**: `DELETE /api/v1/services/{id}`
* **Status**: `204 No Content` (cascades deletion of historical health checks)

---

### Health Check Engine (`/api/v1/services/{id}/checks`)

#### 7. Trigger Manual Health Check
* **Endpoint**: `POST /api/v1/services/{serviceId}/checks`
* **Status**: `200 OK`

**Response Body**:
```json
{
  "id": "b103e33f-8012-4217-bf20-7469a5ad5682",
  "serviceId": "c56a4180-65aa-42ec-a945-5fd21dec0538",
  "serviceName": "Payment Gateway API",
  "checkedAt": "2026-10-08T17:31:15.820Z",
  "responseTimeMs": 112,
  "httpStatusCode": 200,
  "result": "SUCCESS",
  "errorMessage": null
}
```

#### 8. Retrieve Historical Health Checks
* **Endpoint**: `GET /api/v1/services/{serviceId}/checks`
* **Query Parameters**:
  * `from` (optional, ISO-8601 timestamp): Filter checks after this timestamp (e.g. `2026-10-08T00:00:00Z`)
  * `to` (optional, ISO-8601 timestamp): Filter checks before this timestamp (e.g. `2026-10-08T23:59:59Z`)
  * `page` (optional, int, default `0`): Page index
  * `size` (optional, int, default `20`, max `100`): Page size
  * `sort` (optional, string, default `checkedAt,desc`): Newest checks first
* **Status**: `200 OK`

**Response Body**:
```json
{
  "content": [
    {
      "id": "b103e33f-8012-4217-bf20-7469a5ad5682",
      "serviceId": "c56a4180-65aa-42ec-a945-5fd21dec0538",
      "serviceName": "Payment Gateway API",
      "checkedAt": "2026-10-08T17:31:15.820Z",
      "responseTimeMs": 112,
      "httpStatusCode": 200,
      "result": "SUCCESS",
      "errorMessage": null
    }
  ],
  "pageable": {
    "pageNumber": 0,
    "pageSize": 20
  },
  "totalElements": 1,
  "totalPages": 1
}
```

---

### Incident Management (`/api/v1/incidents`)

#### 9. Retrieve Service Incident History
* **Endpoint**: `GET /api/v1/services/{serviceId}/incidents`
* **Query Parameters**:
  * `page` (optional, int, default `0`): Page index
  * `size` (optional, int, default `20`, max `100`): Page size
  * `sort` (optional, string, default `startedAt,desc`): Sort order
* **Status**: `200 OK`

#### 10. List Global Incidents with Filters
* **Endpoint**: `GET /api/v1/incidents`
* **Query Parameters**:
  * `serviceId` (optional, UUID): Filter by service ID
  * `status` (optional, string): Filter by status (`OPEN`, `RESOLVED`)
  * `severity` (optional, string): Filter by severity (`WARNING`, `CRITICAL`)
  * `type` (optional, string): Filter by type (`SERVICE_UNAVAILABLE`, `HIGH_LATENCY`, `HIGH_ERROR_RATE`)
  * `from` (optional, ISO-8601 timestamp): Filter incidents started after this timestamp
  * `to` (optional, ISO-8601 timestamp): Filter incidents started before this timestamp
  * `page` (optional, int, default `0`): Page index
  * `size` (optional, int, default `20`, max `100`): Page size
  * `sort` (optional, string, default `startedAt,desc`): Sort order
* **Status**: `200 OK`

**Response Body**:
```json
{
  "content": [
    {
      "id": "e6fbbd42-2d93-4a18-80f0-c5a5e3052140",
      "serviceId": "c56a4180-65aa-42ec-a945-5fd21dec0538",
      "serviceName": "Payment Gateway API",
      "incidentType": "SERVICE_UNAVAILABLE",
      "severity": "CRITICAL",
      "status": "OPEN",
      "summary": "Service 'Payment Gateway API' unavailable: 3 consecutive health check failures",
      "details": "Connection refused to upstream host",
      "startedAt": "2026-10-10T14:20:00Z",
      "lastOccurrenceAt": "2026-10-10T14:21:30Z",
      "resolvedAt": null,
      "occurrenceCount": 4,
      "createdAt": "2026-10-10T14:21:00Z",
      "updatedAt": "2026-10-10T14:21:30Z"
    }
  ],
  "pageable": {
    "pageNumber": 0,
    "pageSize": 20
  },
  "totalElements": 1,
  "totalPages": 1
}
```

#### 11. List Active / Open Incidents
* **Endpoint**: `GET /api/v1/incidents/open`
* **Status**: `200 OK`

#### 12. Get Incident by ID
* **Endpoint**: `GET /api/v1/incidents/{id}`
* **Status**: `200 OK` (or `404 Not Found`)

---

### SLA, Uptime Analytics & Time-Series (`/api/v1/analytics`)

#### 13. Fleet Overview Summary
* **Endpoint**: `GET /api/v1/analytics/overview`
* **Status**: `200 OK`

Returns fleet-wide counts of monitored services by status/enabled state, open and recently resolved incidents, notification outbox queue depths, and 24-hour check totals with global uptime percentage (nullable when no checks ran in the last 24h).

#### 14. Service SLA Analytics & Time-Series
* **Endpoint**: `GET /api/v1/services/{serviceId}/analytics`
* **Query Parameters**:
  * `window` (optional, string, default `24h`): Shorthand (`1h`, `6h`, `24h`, `7d`, `30d`) or ISO-8601 duration (e.g., `PT6H`). Maximum span is 90 days; invalid or non-positive values return `400 Bad Request`.
  * `from` / `to` (optional, ISO-8601 `Instant`): Explicit time bounds overriding `window` (requires `from < to`, max 90-day span).
  * `buckets` (optional, int, default `24`): Number of time-series buckets (`1..96`).
* **Status**: `200 OK` (or `404 Not Found` if `serviceId` does not exist, `400 Bad Request` on invalid parameters)

Returns window uptime %, error rate, latency percentiles (`minMs`, `avgMs`, `p50Ms`, `p95Ms`, `p99Ms`, `maxMs`), incident metrics (`totalInWindow`, `openCount`, `resolvedInWindow`, `mttrSeconds`, non-overlapping clamped `totalDowntimeSeconds`), and the bucketed `series` array.

---

### Real-Time SSE Event Stream (`/api/v1/stream/events`)

#### 15. Subscribe to Live Operational Events
* **Endpoint**: `GET /api/v1/stream/events`
* **Produces**: `text/event-stream` (`Cache-Control: no-cache`, `X-Accel-Buffering: no`)
* **Status**: `200 OK` (or `503 Service Unavailable` with JSON `ErrorResponse` when `pulseguard.realtime.max-subscribers` is reached)

Emits `connected` immediately on subscription, followed by post-commit `health_check` and `incident` (`OPENED`, `OCCURRENCE`, `ESCALATED`, `RESOLVED`) JSON frames plus periodic `heartbeat` keep-alive frames.

---

## Error Handling

All error responses adhere to a consistent structure:

```json
{
  "timestamp": "2026-10-08T17:35:10.123Z",
  "status": 400,
  "error": "Bad Request",
  "message": "Validation failed for one or more fields",
  "path": "/api/v1/services",
  "validationErrors": [
    {
      "field": "url",
      "rejectedValue": "invalid-url",
      "message": "URL must be a valid HTTP or HTTPS address"
    }
  ]
}
```

---

## Local Development & Deployment

### Prerequisites

* Java 21 or higher installed (`java -version`)
* Docker & Docker Compose v2 (recommended for PostgreSQL or full containerized stack)

### Option A — Local Development (PostgreSQL in Docker + Local JVM)

#### 1. Start PostgreSQL with Docker Compose

```bash
docker compose up -d
```

#### 2. Configure Environment Variables

Copy `.env.example` to `.env` and adjust values as needed (never commit `.env`):
```bash
cp .env.example .env
```

#### 3. Build & Run Application

Using Maven wrapper:
```bash
# On Linux / macOS
./mvnw clean spring-boot:run

# On Windows
.\mvnw.cmd clean spring-boot:run
```

### Option B — Full Containerized Stack (`Dockerfile` + Compose `full` Profile)

PulseGuard includes a multi-stage `Dockerfile` (`eclipse-temurin:21-jdk-alpine` builder -> non-root `eclipse-temurin:21-jre-alpine` runtime with `-XX:MaxRAMPercentage=75.0` and a BusyBox `wget` healthcheck) and a Compose `full` profile that builds and starts the application once PostgreSQL passes `pg_isready`:

```bash
docker compose --profile full up -d --build
```

### Accessible Endpoints

Once started, PulseGuard exposes:
- Operational Web Dashboard: `http://localhost:8080/`
- Service Management API: `http://localhost:8080/api/v1/services`
- Fleet Analytics Overview: `http://localhost:8080/api/v1/analytics/overview`
- Live SSE Event Stream: `http://localhost:8080/api/v1/stream/events`
- Interactive Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI 3 JSON Spec: `http://localhost:8080/v3/api-docs`
- Actuator Health: `http://localhost:8080/actuator/health`
- Prometheus Scrape Endpoint: `http://localhost:8080/actuator/prometheus`

### Continuous Integration (GitHub Actions)

`.github/workflows/ci.yml` runs `./mvnw -B clean test` on `ubuntu-latest` with Temurin JDK 21 and Maven dependency caching on every push and pull request targeting `main`.

---

## Running Automated Tests

PulseGuard includes a multi-tiered test suite covering unit, slice, and end-to-end integration tests:

```bash
# Run the full test suite (H2 PostgreSQL mode + embedded JDK HttpServer)
.\mvnw.cmd clean test

# Build the executable Spring Boot JAR
.\mvnw.cmd -B package -DskipTests
```

* **Full-Platform End-to-End Integration** (`FullPlatformIntegrationTest`): Verifies service registration, real HTTP probing against a local JDK `HttpServer`, fleet and service analytics accuracy, dashboard HTML delivery with strict CSP and `X-Content-Type-Options: nosniff`, OpenAPI 3 endpoint documentation, `/actuator/prometheus` exposition with `pulseguard_` metrics, and SSE `text/event-stream` streaming in one unified Spring context.
* **Domain Unit Tests** (`MonitoredServiceTest`, `HealthCheckTest`, `IncidentTest`): Validates entity lifecycle, state mutations, clamping, and invariant enforcement.
* **Prober & SSRF Guard Tests** (`JavaHttpHealthProberTest`, `JavaHttpHealthProberSsrfGuardTest`): Validates HTTP probing, latency measurement, timeout handling, connection error handling, and optional `block-private-networks` SSRF blocking with redacted diagnostics.
* **Scheduler Unit, Concurrency & Lifecycle Tests** (`DueCheckEvaluatorTest`, `HealthCheckSchedulerTest`, `SchedulerConcurrencyTest`, `SchedulerLifecycleIntegrationTest`): Validates dynamic due evaluation, time interval boundaries, overlap protection, executor backpressure, slow-service isolation, and graceful shutdown.
* **Incident Detection, Recovery & Concurrency Tests** (`IncidentDetectionServiceTest`, `IncidentConcurrencyTest`, `IncidentLifecycleIntegrationTest`): Tests threshold-based incident creation, occurrence counting, streak resets, automatic recovery, pessimistic locking, and database partial unique constraint enforcement.
* **Statistical Anomaly Detection & Escalation Tests** (`PercentileCalculatorTest`, `RollingStatisticsCalculatorTest`, `IncidentSeverityEscalationTest`, `AnomalyDetectionServiceTest`, `AnomalyDetectionIntegrationTest`): Validates deterministic linear interpolation percentiles ($p95$, $p99$), rolling error rates, isolated baseline windows, anti-flapping streaks, monotonic severity escalation (`WARNING` -> `CRITICAL`), and `INCIDENT_ESCALATED` outbox enqueueing.
* **SLA & Uptime Analytics Tests** (`AnalyticsWindowParserTest`, `DowntimeCalculatorTest`, `AnalyticsServiceTest`, `AnalyticsQueryRepositoryTest`, `AnalyticsControllerTest`, `AnalyticsIntegrationTest`): Validates shorthand and ISO-8601 window parsing, 90-day caps, overlapping incident downtime interval merging, MTTR, percentile aggregation, 1..96 bucketing, and fleet overview counts.
* **Notification Dispatcher, Replay & Security Tests** (`NotificationOutboxRepositoryTest`, `NotificationDispatcherTest`, `SafeSocketHttpClientTest`, `SlackNotificationChannelTest`, `WebhookNotificationChannelTest`, `ChannelRateLimiterTest`, `NotificationLifecycleIntegrationTest`, `NotificationDeadLetterReplayIntegrationTest`, `NotificationReplayControllerTest`, `NotificationControllerTest`): Validates transactional outbox claiming, lease expiration, exponential backoff, SSRF/DNS-rebinding defense, HMAC SHA-256 signatures, rate limiting, audit APIs, and atomic `DEAD -> PENDING` replay (`409 Conflict` on non-`DEAD` states).
* **Real-Time SSE Event Stream Tests** (`SseEventStreamServiceTest`, `RealtimeEventPublishingUnitTest`, `RealtimeStreamControllerTest`, `RealtimeEventStreamIntegrationTest`): Validates `connected`, `health_check`, `incident`, and `heartbeat` SSE delivery, post-commit publishing, subscriber capacity limits (`503`), disconnect cleanup, and graceful shutdown.
* **Data Retention Housekeeping Tests** (`DataRetentionServiceUnitTest`, `DataRetentionIntegrationTest`): Validates bounded batched purging of expired `health_checks` and `DELIVERED` outbox rows (cascading delivery attempts) while preserving recent and `PENDING`/`PROCESSING`/`DEAD` records.
* **API Security, Headers, OpenAPI, Prometheus & Dashboard Asset Tests** (`SecurityPropertiesTest`, `ApiKeyAuthFilterTest`, `SecurityHeadersFilterTest`, `SecurityDisabledIntegrationTest`, `SecurityEnabledIntegrationTest`, `DashboardStaticAssetsTest`): Validates fail-fast key validation, constant-time header authentication, path-normalization hardening, strict CSP and Swagger UI exception, CORS opt-in, OpenAPI security schemes, Prometheus scraping, and CSP-safe static dashboard assets.
* **Service, Controller & Repository Slice Tests** (`ServiceManagementServiceTest`, `HealthCheckExecutionServiceTest`, `ServiceControllerTest`, `HealthCheckControllerTest`, `IncidentControllerTest`, `ServiceRepositoryTest`, `HealthCheckRepositoryTest`, `IncidentRepositoryTest`): Validates business logic, Bean Validation, pagination/sorting, Flyway migrations (`V1`–`V5`), and cascade deletes.
* **PostgreSQL Testcontainers** (`PulseGuardPostgresTestcontainersIntegrationTest`): Runs end-to-end against real PostgreSQL when a Docker daemon is available.

---

## Phase 5 — Notification & Alerting Dispatcher Engine

PulseGuard incorporates a production-grade, highly reliable alerting and notification dispatcher engine that reacts to incident lifecycle events (`INCIDENT_OPENED`, `INCIDENT_OCCURRENCE`, `INCIDENT_RESOLVED`).

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                       Incident State Transition                             │
│                  (Opened / Occurrence / Resolved)                           │
└──────────────────────────────────────┬──────────────────────────────────────┘
                                       │ Enqueue in same DB transaction
                                       ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                   Transactional Outbox (notification_outbox)                │
│  - One snapshot row per enabled channel                                     │
│  - Unique constraint (event_id, channel) guarantees idempotency             │
│  - Initial state: PENDING                                                   │
└──────────────────────────────────────┬──────────────────────────────────────┘
                                       │ Atomic CAS Claim (Lease Token)
                                       ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                 Background Dispatcher (NotificationDispatcher)              │
│  - Periodic poll, bounded ThreadPoolTaskExecutor (pg-notify-)               │
│  - Per-channel Token-Bucket Rate Limiter                                    │
│  - State: PROCESSING (lease_expires_at)                                      │
└──────────────────────┬──────────────────────────────┬───────────────────────┘
                       │                              │
                       ▼                              ▼
      ┌────────────────────────────────┐  ┌──────────────────────────────────┐
      │   WebhookNotificationChannel   │  │     SlackNotificationChannel     │
      │ - Signed HMAC-SHA256 payload   │  │ - Slack Incoming Webhook         │
      │ - Idempotency-Key header       │  │ - Escaped mrkdwn text & icons    │
      └────────────────┬───────────────┘  └──────────────────┬───────────────┘
                       │                                     │
                       └──────────────────────┬──────────────┘
                                              │ SSRF Defense & Pinned IP Connect
                                              ▼
                        ┌──────────────────────────────────────────┐
                        │          SafeSocketHttpClient            │
                        │ - DNS resolved once, all IPs validated   │
                        │ - Blocks RFC1918, loopback, link-local   │
                        │ - HTTPS enforcement & SNI verification   │
                        │ - Redirects never followed               │
                        └─────────────────────┬────────────────────┘
                                              │
                      ┌───────────────────────┴───────────────────────┐
                      ▼                                               ▼
         [ Success (2xx) ]                               [ Failure (4xx / 5xx / Network) ]
                 │                                                    │
                 ▼                                                    ▼
    State: DELIVERED                                     Permanent? (4xx / Policy Violation)
    Recorded in delivery_attempts                                     │
                                                     ┌────────────────┴────────────────┐
                                                     ▼                                 ▼
                                                Yes: DEAD                    No: Retryable (5xx, 429)
                                                                                       │
                                                                           Attempt < Max Attempts?
                                                                             ├── Yes: State PENDING
                                                                             │   (Exponential Backoff + Jitter)
                                                                             └── No: State DEAD
```

### 1. Delivery Guarantees & Transactional Outbox
* **At-Least-Once Delivery**: To survive process crashes and network partitions, outbox records are enqueued inside the same database transaction as the incident state change.
* **Lease-Based Worker Safety**: Workers claim batches using an atomic compare-and-set conditional update (`UPDATE notification_outbox SET status='PROCESSING', lease_token=?, lease_expires_at=? WHERE status='PENDING' OR (status='PROCESSING' AND lease_expires_at < now)`). If a worker crashes mid-delivery, the expired lease allows other workers to reclaim the item after `lease_duration`.
* **Idempotency Keys**: Each outbox item carries a deterministic UUID `event_id` (`incident:{id}:OPENED`, `incident:{id}:RESOLVED`, `incident:{id}:OCCURRENCE:{count}`). Webhook receivers receive this in the `Idempotency-Key` header, allowing consumers to deduplicate redeliveries.
* **No Real-Time Network I/O in Transactions**: The incident detection transaction only inserts database rows. Actual HTTP delivery occurs asynchronously in background dispatcher threads.

### 2. Destination Security & SSRF Defense
* **SafeSocketHttpClient**: Standard Java `HttpClient` re-resolves DNS at connect time, leaving a TOCTOU DNS-rebinding window. PulseGuard features a custom socket HTTP client that resolves DNS once, validates **every** resolved IP against blocked CIDR ranges, and connects directly to the validated IP while preserving TLS SNI and hostname verification.
* **Blocked IP Ranges**:
  - IPv4: Loopback (`127.0.0.0/8`), Private RFC1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), Link-Local (`169.254.0.0/16`), CGNAT (`100.64.0.0/10`), Multicast, Reserved (`240.0.0.0/4`), Broadcast (`255.255.255.255`), Documentation (`192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`), Benchmarking (`198.18.0.0/15`).
  - IPv6: Loopback (`::1`), Link-Local (`fe80::/10`), ULA (`fc00::/7`), NAT64 (`64:ff9b::/96`), 6to4 (`2002::/16`), Teredo (`2001::/32`), Documentation (`2001:db8::/32`).
* **Scheme & Host Protections**: Only `https` destinations are allowed by default (`http` is strictly blocked unless `pulseguard.notifications.security.allow-unsafe-destinations=true` in local development). User credentials in URLs are blocked.
* **Slack Host Restriction**: The Slack channel requires destination hosts to match `hooks.slack.com` or `hooks.slack-gov.com`.
* **No Redirects Followed**: HTTP 3xx responses are treated as permanent delivery failures rather than followed automatically.
* **Secret Redaction**: URLs, Slack webhook tokens, HMAC secrets, Bearer tokens, and sensitive JDK network exception messages are scrubbed by `Redactor` prior to persistence or logging.

### 3. Webhook Contract & Signature Verification
HTTP POST headers sent to generic webhook endpoints:
* `Content-Type: application/json; charset=utf-8`
* `User-Agent: PulseGuard-Webhook/1`
* `X-PulseGuard-Event: INCIDENT_OPENED | INCIDENT_OCCURRENCE | INCIDENT_RESOLVED`
* `X-PulseGuard-Delivery: <delivery-uuid>`
* `Idempotency-Key: <event-uuid>`
* `X-PulseGuard-Timestamp: <unix-timestamp>`
* `X-PulseGuard-Signature: sha256=<hex-hmac-sha256>`

**Example Webhook Payload**:
```json
{
  "schemaVersion": 1,
  "eventId": "f5e9d997-c81f-3610-863a-bb09aa903020",
  "deliveryId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "eventType": "INCIDENT_OPENED",
  "occurredAt": "2026-10-10T12:00:00Z",
  "service": {
    "id": "e674a2d8-2b81-4fe6-a947-f7cb12999e5a",
    "name": "Payments API"
  },
  "incident": {
    "id": "bb912803-b097-4022-9442-8809489aa455",
    "type": "SERVICE_UNAVAILABLE",
    "severity": "CRITICAL",
    "status": "OPEN",
    "summary": "Service 'Payments API' unavailable: 3 consecutive health check failures",
    "details": "Connection timed out after 3000ms",
    "startedAt": "2026-10-10T11:58:30Z",
    "lastOccurrenceAt": "2026-10-10T12:00:00Z",
    "resolvedAt": null,
    "occurrenceCount": 3
  }
}
```

**Verifying the HMAC Signature (Java snippet)**:
```java
Mac mac = Mac.getInstance("HmacSHA256");
mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
mac.update(timestamp.getBytes(StandardCharsets.UTF_8));
mac.update((byte) '.');
String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(bodyBytes));
boolean valid = MessageDigest.isEqual(expected.getBytes(), signatureHeader.getBytes());
```

---

## Notification Management API

### List Outbox Notifications
`GET /api/v1/notifications?status=DELIVERED&channel=WEBHOOK&page=0&size=20`

Response:
```json
{
  "content": [
    {
      "id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
      "eventId": "f5e9d997-c81f-3610-863a-bb09aa903020",
      "channel": "WEBHOOK",
      "eventType": "INCIDENT_OPENED",
      "incidentId": "bb912803-b097-4022-9442-8809489aa455",
      "serviceId": "e674a2d8-2b81-4fe6-a947-f7cb12999e5a",
      "status": "DELIVERED",
      "attemptCount": 1,
      "nextAttemptAt": "2026-10-10T12:00:00Z",
      "lastError": null,
      "lastHttpStatus": 200,
      "createdAt": "2026-10-10T12:00:00Z",
      "updatedAt": "2026-10-10T12:00:01Z",
      "deliveredAt": "2026-10-10T12:00:01Z"
    }
  ],
  "totalElements": 1,
  "totalPages": 1
}
```

### Inspect Notification Detail & Delivery Attempts
`GET /api/v1/notifications/{id}`

Response:
```json
{
  "id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "eventId": "f5e9d997-c81f-3610-863a-bb09aa903020",
  "channel": "WEBHOOK",
  "eventType": "INCIDENT_OPENED",
  "incidentId": "bb912803-b097-4022-9442-8809489aa455",
  "serviceId": "e674a2d8-2b81-4fe6-a947-f7cb12999e5a",
  "status": "DELIVERED",
  "attemptCount": 1,
  "nextAttemptAt": "2026-10-10T12:00:00Z",
  "lastError": null,
  "lastHttpStatus": 200,
  "createdAt": "2026-10-10T12:00:00Z",
  "updatedAt": "2026-10-10T12:00:01Z",
  "deliveredAt": "2026-10-10T12:00:01Z",
  "attempts": [
    {
      "id": "99277dca-7182-4422-91f1-3fcf7b1933a2",
      "attemptNumber": 1,
      "attemptedAt": "2026-10-10T12:00:00.500Z",
      "durationMs": 142,
      "outcome": "SUCCESS",
      "httpStatus": 200,
      "errorMessage": null
    }
  ]
}
```

### Replay a Dead-Letter Notification
`POST /api/v1/notifications/{id}/retry`

Atomically resets a `DEAD` outbox row back to `PENDING` (`attemptCount = 0`, `nextAttemptAt = now`, clears `leaseToken`, `leaseExpiresAt`, `lastError`, and removes prior attempt rows so re-delivery starts cleanly at attempt `#1`).
- Returns `200 OK` with the updated `NotificationResponse`.
- Returns `404 Not Found` if `id` does not exist.
- Returns `409 Conflict` (`InvalidStateTransitionException`) if the notification is in `PENDING`, `PROCESSING`, or `DELIVERED` status.

---

## Phase 6 — Statistical Anomaly Detection & Adaptive Alerting

PulseGuard incorporates a statistically grounded, zero-dependency anomaly detection and adaptive alerting subsystem. It continuously calculates historical rolling percentiles and error rates across isolated observation windows, detects sustained regressions, and automatically escalates incident severity from `WARNING` to `CRITICAL`.

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                       Health Check Execution Result                         │
│                    (CheckedAt, ResponseTimeMs, Result)                      │
└──────────────────────────────────────┬──────────────────────────────────────┘
                                       │
                                       ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                 Rolling Window Statistics Calculator                        │
│   Observation Window: [now - 15m, now]   (Strictly isolated)                │
│   Baseline Window:    [now - 75m, now - 15m] (Preceding, zero contamination)│
│                                                                             │
│   - p95 / p99: Deterministic linear interpolation on successful checks      │
│   - Error Rate: N_failed / N_total                                          │
│   - Sample Count Guard: N < minSamples => INSUFFICIENT_DATA (No Alert)      │
└──────────────────────────────────────┬──────────────────────────────────────┘
                                       │
                    ┌──────────────────┴──────────────────┐
                    ▼                                     ▼
┌──────────────────────────────────────┐  ┌──────────────────────────────────┐
│      Latency Regression Rule         │  │       High Error Rate Rule       │
│ - p95_current >= M * p95_baseline    │  │ - error_rate >= threshold (25%)  │
│   AND p95_current >= minAnomalyMs    │  │ - Suppressed if service is       │
│ - OR p95_current >= hardThresholdMs  │  │   already SERVICE_UNAVAILABLE    │
└──────────────────┬───────────────────┘  └──────────────────┬───────────────┘
                   │                                         │
                   └──────────────────┬──────────────────────┘
                                      │
                                      ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                         Anti-Flapping Evaluator                             │
│   - Requires consecutive anomalous evaluations to open incident (default: 3)│
│   - Requires consecutive healthy evaluations to resolve incident (default: 3)│
└─────────────────────────────────────┬───────────────────────────────────────┘
                                      │
                   ┌──────────────────┴──────────────────┐
                   ▼                                     ▼
         [ Breach Streak Met ]                 [ Recovery Streak Met ]
                   │                                     │
                   ▼                                     ▼
        Incident Lifecycle Event             Resolve Open Incident
         - Initial: WARNING (or CRITICAL)     - State -> RESOLVED
         - Record Occurrence                  - Outbox: INCIDENT_RESOLVED
                   │
                   ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                     Adaptive Severity Escalator                             │
│   - Condition 1: Sustained degradation (occurrences >= escalationThreshold) │
│   - Condition 2: Critical multiplier breach (factor >= criticalMultiplier)  │
│   - Monotonic Severity: WARNING -> CRITICAL (no downgrade before resolution)│
│   - Emits INCIDENT_ESCALATED outbox event (deduplicated by event key)       │
└─────────────────────────────────────────────────────────────────────────────┘
```

### 1. Mathematical Definitions

#### Percentile Calculation (Linear Interpolation)
PulseGuard uses the standard linear interpolation method (equivalent to NIST / R-7 / NumPy default / Excel `PERCENTILE.INC`) over sorted latencies of successful health checks within the evaluation window:
For percentile rank $P \in (0, 100]$ and sample count $N$:
$$\text{Rank Index: } \text{idx} = \frac{P}{100} \times (N - 1)$$
$$k = \lfloor \text{idx} \rfloor, \quad f = \text{idx} - k$$
$$\text{Percentile Value: } p_P = v_k + f \times (v_{k+1} - v_k)$$

This yields continuous, deterministic values and avoids the step-function artifacts that nearest-rank methods suffer from on small sample sizes. Latencies from failed or timed-out checks are excluded from the latency percentile pool.

#### Rolling Error Rate
The rolling error rate is computed over all checks in the observation window:
$$\text{Error Rate} = \frac{N_{\text{failed}}}{N_{\text{total}}}$$
where $N_{\text{failed}}$ is the count of checks where $\text{result} \neq \text{SUCCESS}$, and $N_{\text{total}}$ is the total count of executed checks in the window.

#### Insufficient Sample Size Guard
If $N_{\text{total}} < \text{minSamples}$ (default: 10), statistical calculations are skipped, the engine returns `INSUFFICIENT_DATA`, the `pulseguard.anomaly.insufficient_data.total` metric increments, and no alert or recovery is evaluated.

#### Strict Baseline Isolation
To prevent active degradation from polluting the baseline, the baseline window ($[now - W - B, now - W)$) strictly precedes the observation window ($[now - W, now]$). There is zero overlap between the current evaluation window and the historical baseline.

### 2. Anomaly Detection & Escalation Rules

1. **High Latency Regression (`HIGH_LATENCY`)**:
   - **Baseline Regression**: Triggered when $p95_{\text{current}} \ge M \times p95_{\text{baseline}}$ (default multiplier: $2.0\times$) and $p95_{\text{current}} \ge \text{minAnomalyLatencyMs}$ (default: $200\text{ms}$). The absolute minimum guard prevents nuisance alerts on trivial baseline increases (e.g. $4\text{ms} \to 10\text{ms}$).
   - **Absolute Threshold**: Triggered if $p95_{\text{current}} \ge \text{latencyThresholdMs}$ (default: $2000\text{ms}$), providing protection even before a baseline is established.
2. **High Error Rate (`HIGH_ERROR_RATE`)**:
   - Triggered when $\text{Error Rate} \ge \text{errorRateThreshold}$ (default: $0.25$, or $25\%$).
   - **Non-Interference Guard**: If the service is already in an open `SERVICE_UNAVAILABLE` state, new `HIGH_ERROR_RATE` incident creation is suppressed to avoid redundant alarm fatigue.
3. **Anti-Flapping Streaks**:
   - Creating an incident requires $\ge \text{consecutiveBreachesThreshold}$ (default: $3$) consecutive anomalous window evaluations.
   - Resolving an open anomaly incident requires $\ge \text{consecutiveSuccessesThreshold}$ (default: $3$) consecutive healthy evaluations.
4. **Adaptive Severity Escalation**:
   - Initial anomaly severity begins at `WARNING` (unless immediate critical threshold is exceeded).
   - Escalates to `CRITICAL` when:
     - Breach persists for $\ge \text{escalationConsecutiveBreachesThreshold}$ (default: $5$) evaluations, OR
     - Latency exceeds $p95_{\text{baseline}} \times 3.5$ or absolute critical threshold ($5000\text{ms}$), OR
     - Error rate exceeds critical threshold ($0.60$, or $60\%$).
   - **Monotonic Severity**: Once escalated to `CRITICAL`, severity cannot downgrade back to `WARNING` before the incident is formally resolved.
   - **Idempotent Outbox Delivery**: Escalation generates an `INCIDENT_ESCALATED` transactional outbox event. The deterministic event key `incident:{id}:ESCALATED:CRITICAL` ensures exactly-once outbox generation without duplicates.

### 3. Configuration Reference

All properties reside under the `pulseguard.anomaly` prefix:

| Property | Environment Variable | Default | Description |
|---|---|---|---|
| `pulseguard.anomaly.enabled` | `PULSEGUARD_ANOMALY_ENABLED` | `true` | Master switch for anomaly detection |
| `pulseguard.anomaly.observation-window` | `PULSEGUARD_ANOMALY_OBSERVATION_WINDOW` | `PT15M` | Duration of active evaluation window |
| `pulseguard.anomaly.baseline-window` | `PULSEGUARD_ANOMALY_BASELINE_WINDOW` | `PT1H` | Duration of isolated historical baseline |
| `pulseguard.anomaly.min-samples` | `PULSEGUARD_ANOMALY_MIN_SAMPLES` | `10` | Minimum checks required for evaluation |
| `pulseguard.anomaly.latency-regression-multiplier` | `PULSEGUARD_ANOMALY_LATENCY_MULTIPLIER` | `2.0` | Multiplier over baseline p95 to flag regression |
| `pulseguard.anomaly.min-anomaly-latency-ms` | `PULSEGUARD_ANOMALY_MIN_LATENCY_MS` | `200` | Minimum absolute ms for regression alert |
| `pulseguard.anomaly.latency-threshold-ms` | `PULSEGUARD_ANOMALY_LATENCY_THRESHOLD_MS` | `2000` | Hard absolute p95 latency threshold |
| `pulseguard.anomaly.critical-latency-multiplier` | `PULSEGUARD_ANOMALY_CRITICAL_LATENCY_MULTIPLIER` | `3.5` | Multiplier over baseline for CRITICAL severity |
| `pulseguard.anomaly.critical-latency-threshold-ms` | `PULSEGUARD_ANOMALY_CRITICAL_LATENCY_THRESHOLD_MS` | `5000` | Hard absolute p95 threshold for CRITICAL severity |
| `pulseguard.anomaly.error-rate-threshold` | `PULSEGUARD_ANOMALY_ERROR_RATE_THRESHOLD` | `0.25` | Error rate (0.0 - 1.0) for anomaly alert |
| `pulseguard.anomaly.critical-error-rate-threshold` | `PULSEGUARD_ANOMALY_CRITICAL_ERROR_RATE_THRESHOLD` | `0.60` | Error rate (0.0 - 1.0) for CRITICAL escalation |
| `pulseguard.anomaly.consecutive-breaches-threshold` | `PULSEGUARD_ANOMALY_CONSECUTIVE_BREACHES` | `3` | Consecutive breaches to open incident |
| `pulseguard.anomaly.consecutive-successes-threshold` | `PULSEGUARD_ANOMALY_CONSECUTIVE_SUCCESSES` | `3` | Consecutive successes to resolve incident |
| `pulseguard.anomaly.escalation-consecutive-breaches-threshold` | `PULSEGUARD_ANOMALY_ESCALATION_BREACHES` | `5` | Consecutive breaches to escalate to CRITICAL |
| `pulseguard.anomaly.max-history-checks` | `PULSEGUARD_ANOMALY_MAX_HISTORY_CHECKS` | `500` | Bounded limit per window query |

### 4. Observability & Metrics

Low-cardinality Micrometer counters exposed via `/actuator/metrics`:

| Metric Name | Tags | Description |
|---|---|---|
| `pulseguard.anomaly.evaluations.total` | `outcome=NORMAL\|ANOMALOUS\|INSUFFICIENT_DATA\|SKIPPED` | Total anomaly evaluations executed |
| `pulseguard.anomaly.detected.total` | `type=HIGH_LATENCY\|HIGH_ERROR_RATE` | Anomalies detected by category |
| `pulseguard.anomaly.escalations.total` | `type=HIGH_LATENCY\|HIGH_ERROR_RATE` | Severity escalations to CRITICAL |
| `pulseguard.anomaly.insufficient_data.total` | none | Evaluations skipped due to low sample count |
| `pulseguard.anomaly.evaluation.failures.total` | none | Evaluation processing exceptions caught safely |

---

## Phase 7 — Production Operations, Analytics, Live Stream, Dashboard & Security

### 1. Operational Web Dashboard (`/`)
PulseGuard ships an embedded, zero-build operational console served directly by Spring Boot from `src/main/resources/static/` (`index.html`, `styles.css`, `app.js`, `favicon.svg`):
- **Fleet KPI Strip**: Displays global 24-hour uptime SLA, fleet status counts (`HEALTHY`, `DEGRADED`, `UNHEALTHY`, `UNKNOWN`), open critical/warning incidents, 24-hour probe volume, and pending/dead notification outbox totals.
- **Service Registry**: Supports real-time search, status/enabled filtering, service registration and editing dialogs, enable/pause toggles, delete confirmation, and one-click manual probes.
- **Service Telemetry Inspector**: Selecting any service loads `GET /api/v1/services/{serviceId}/analytics` across selectable windows (`1h`, `6h`, `24h`, `7d`, `30d`), showing SLA uptime, error rate, MTTR, merged downtime, latency percentiles (`min`, `avg`, `p50`, `p95`, `p99`, `max`), a 24-bucket SVG availability strip, a dual-series AVG/P95 SVG latency chart, and the latest 15 health checks.
- **Operational Feed Rail**: Switches between active/historical **Incidents**, **Notification Outbox** (with delivery attempt inspection and **Dead-Letter Replay**), and the **Live SSE Stream** feed.
- **Operator Authentication & Strict CSP**: Stores optional API keys strictly in tab-scoped `sessionStorage`, transmits them via the `X-API-Key` header on both REST and `fetch`-based SSE calls, and runs with zero inline scripts, inline styles, or `innerHTML`.

### 2. SLA, Uptime Analytics & Time-Series Engine (`com.pulseguard.analytics`)
- **Fleet Overview (`GET /api/v1/analytics/overview`)**: Aggregates service counts, incident counts, notification outbox counts, and rolling 24-hour check outcomes via bounded `EntityManager` JPQL queries compatible with PostgreSQL and H2.
- **Per-Service Analytics (`GET /api/v1/services/{serviceId}/analytics`)**:
  - Supports shorthand windows (`1h`, `6h`, `24h`, `7d`, `30d`), ISO-8601 durations (`PT6H`), or explicit `from`/`to` timestamps (capped at 90 days) and `1..96` time buckets.
  - Reuses `PercentileCalculator` for linear-interpolation `p50`/`p95`/`p99` latencies over successful checks, bounded to at most 10,000 samples per query.
  - Computes MTTR for incidents resolved inside the window and clamps/merges overlapping incident intervals so simultaneous outages never double-count downtime.

### 3. Real-Time SSE Event Stream (`com.pulseguard.realtime`)
- **`GET /api/v1/stream/events`** streams `text/event-stream` frames (`connected`, `health_check`, `incident`, `heartbeat`) with `Cache-Control: no-cache` and `X-Accel-Buffering: no`.
- Events are published via `TransactionSynchronizationManager.afterCommit` so subscribers never observe rolled-back state.
- Fan-out executes on a bounded single-thread daemon executor (`pg-sse-broadcaster`) with automatic cleanup of disconnected emitters and graceful `@PreDestroy` closure.
- Enforces `pulseguard.realtime.max-subscribers` (default `100`), returning `503 Service Unavailable` when full.
- Exposes Micrometer metrics: `pulseguard.realtime.subscribers.active` (gauge), `pulseguard.realtime.events.emitted` (`type`), and `pulseguard.realtime.events.dropped` (`reason`).

| Property | Environment Variable | Default | Description |
|---|---|---|---|
| `pulseguard.realtime.max-subscribers` | `PULSEGUARD_REALTIME_MAX_SUBSCRIBERS` | `100` | Maximum concurrent SSE subscribers |
| `pulseguard.realtime.heartbeat-interval-ms` | — | `25000` | Interval between `heartbeat` keep-alive frames |
| `pulseguard.realtime.event-queue-capacity` | — | `256` | Bounded broadcaster queue capacity |

### 4. Optional Health Prober SSRF Protection
- `JavaHttpHealthProber` supports an opt-in private-network guard via `pulseguard.healthcheck.block-private-networks` (env `PULSEGUARD_HEALTHCHECK_BLOCK_PRIVATE_NETWORKS`, default `false` so local and internal intranet targets remain reachable by default).
- When set to `true`, every HTTP/HTTPS probe target is validated through `DestinationPolicy` before sending requests, blocking RFC1918, loopback, link-local, CGNAT, and cloud metadata IP ranges and returning a redacted `FAILURE` result.

### 5. Bounded Data Retention Housekeeping (`com.pulseguard.maintenance`)
- `DataRetentionService` runs on a configurable `@Scheduled` delay and purges expired `health_checks` and expired `DELIVERED` `notification_outbox` rows (child `notification_delivery_attempts` are removed by `ON DELETE CASCADE`).
- `PENDING`, `PROCESSING`, and `DEAD` outbox rows are never purged.
- Each batch executes inside its own `PROPAGATION_REQUIRES_NEW` transaction using portable JPQL ID selection + bulk `IN` delete so table locks stay short on both PostgreSQL and H2.
- Records Micrometer counters `pulseguard.retention.purged.total` and `pulseguard.retention.errors.total` tagged by `entity`.

| Property | Environment Variable | Default | Description |
|---|---|---|---|
| `pulseguard.retention.enabled` | `PULSEGUARD_RETENTION_ENABLED` | `true` | Enables scheduled retention housekeeping |
| `pulseguard.retention.interval-ms` | `PULSEGUARD_RETENTION_INTERVAL_MS` | `3600000` | Delay between retention runs (ms) |
| `pulseguard.retention.initial-delay-ms` | `PULSEGUARD_RETENTION_INITIAL_DELAY_MS` | `60000` | Startup delay before first run (ms) |
| `pulseguard.retention.health-check-retention-days` | `PULSEGUARD_RETENTION_HEALTH_CHECK_DAYS` | `30` | Days to retain `health_checks` rows |
| `pulseguard.retention.delivered-outbox-retention-days` | `PULSEGUARD_RETENTION_OUTBOX_DAYS` | `14` | Days to retain `DELIVERED` outbox rows |
| `pulseguard.retention.batch-size` | `PULSEGUARD_RETENTION_BATCH_SIZE` | `500` | Maximum rows deleted per transaction batch |

### 6. Production API Security, Strict Security Headers & CORS (`com.pulseguard.security`)
- **API Key Authentication (`ApiKeyAuthFilter`)**: Disabled by default for local ease of use (`pulseguard.security.api-key.enabled=false`). When enabled, PulseGuard fails fast on startup if `pulseguard.security.api-key.value` is blank or shorter than 16 characters, protects `/api/v1/**` and `/actuator/**` (leaving `/actuator/health/**`, `/actuator/info`, dashboard static assets, `/swagger-ui/**`, and `/v3/api-docs/**` open), accepts credentials strictly via `X-API-Key` or `Authorization: Bearer <key>` headers, normalizes traversal/encoded paths, and verifies keys in constant time (`MessageDigest.isEqual`).
- **Security Headers (`SecurityHeadersFilter`)**: Enabled by default (`pulseguard.security.headers.enabled=true`). Emits `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Permissions-Policy: geolocation=(), microphone=(), camera=()`, and a strict `Content-Security-Policy` on all routes except Swagger UI (`/swagger-ui/**`).
- **CORS (`CorsConfig`)**: Disabled by default (`pulseguard.security.cors.allowed-origins` empty). When origins are configured, applies an explicit allowlist to `/api/v1/**`.

| Property | Environment Variable | Default | Description |
|---|---|---|---|
| `pulseguard.security.api-key.enabled` | `PULSEGUARD_SECURITY_API_KEY_ENABLED` | `false` | Require API key on protected API and actuator routes |
| `pulseguard.security.api-key.value` | `PULSEGUARD_SECURITY_API_KEY` | empty | Operator API key (min 16 characters when enabled) |
| `pulseguard.security.headers.enabled` | `PULSEGUARD_SECURITY_HEADERS_ENABLED` | `true` | Emit strict CSP and defensive HTTP headers |
| `pulseguard.security.cors.allowed-origins` | `PULSEGUARD_SECURITY_CORS_ALLOWED_ORIGINS` | empty | Comma-separated CORS origin allowlist |

### 7. Interactive OpenAPI / Swagger UI & Prometheus Observability
- **OpenAPI 3**: Served at `/v3/api-docs` with Swagger UI at `/swagger-ui.html`, pre-registered with `ApiKeyAuth` (`X-API-Key` header) and `BearerAuth` security schemes in `OpenApiConfig`.
- **Prometheus Scraping**: `micrometer-registry-prometheus` exposes `/actuator/prometheus` alongside `/actuator/health`, `/actuator/info`, and `/actuator/metrics`, publishing `pulseguard_*` scheduler, incident, anomaly, notification, realtime SSE, and retention metrics (protected by API key auth when enabled).

---

## Known Limitations

- **At-Least-Once Delivery & Duplicate Window**: If a destination accepts an alert but the connection closes before PulseGuard reads the HTTP response, or if a slow worker exceeds its lease duration, PulseGuard may redeliver the event. Webhook receivers should deduplicate using `Idempotency-Key` or `eventId` (Slack Incoming Webhooks do not natively support idempotency keys).
- **Single-Instance In-Memory Rate Limiting & SSE Fan-Out**: The notification token-bucket rate limiter and SSE subscriber registry run in-memory per application instance. Across `N` horizontal replicas, dispatch rate scales by `N` and SSE subscribers only receive events generated on the instance to which they are connected.
- **Health Prober DNS Rebinding**: Enabling `pulseguard.healthcheck.block-private-networks=true` validates resolved IP addresses via `DestinationPolicy` prior to invoking Java's standard `HttpClient`. Unlike outbound notification delivery (`SafeSocketHttpClient`, which pins the validated IP directly at socket connect time), `java.net.http.HttpClient` performs its own DNS resolution at connect time; deploy an egress firewall when monitoring untrusted internet targets.
- **No Native Email or PagerDuty**: Email (SMTP/SES) and PagerDuty (Events API v2) can be added via the `NotificationChannel` interface, but are not bundled by default.

---

## Roadmap

* **Phase 1 (Completed)**: Core service registry foundation, PostgreSQL + Flyway persistence, layered architecture, DTO isolation, Bean Validation, Global Exception Handling, and automated test suite.
* **Phase 2 (Completed)**: Health Check Execution Engine with Java 21 `HttpClient`, latency measurement, status code capture, manual check trigger (`POST /api/v1/services/{id}/checks`), historical check pagination (`GET /api/v1/services/{id}/checks`), and Flyway `V2` migration.
* **Phase 3 (Completed)**: Automated background scheduling engine with bounded `ThreadPoolTaskExecutor`, independent per-service intervals, same-service overlap protection, failure isolation, graceful shutdown, and scheduler Micrometer metrics.
* **Phase 4 (Completed)**: Incident Detection & Recovery Engine, consecutive-failure thresholds, automated recovery resolution, occurrence counters, pessimistic row locking, PostgreSQL partial unique open-incident constraint, incident REST APIs (`/api/v1/incidents`), and Micrometer observability.
* **Phase 5 (Completed)**: Alerting & Notification Dispatcher Engine, Transactional Outbox pattern, lease-based concurrent claiming, exponential backoff with jitter, SSRF and DNS-rebinding defense via pinned-IP socket client, Signed Webhook channel, Slack channel, token-bucket rate limiting, management audit APIs (`/api/v1/notifications`), and Micrometer observability.
* **Phase 6 (Completed)**: Statistical Anomaly Detection & Adaptive Alerting — deterministic linear interpolation percentiles ($p95$, $p99$), isolated historical baseline queries, error rate spike detection, anti-flapping streaks, monotonic severity escalation (`WARNING` -> `CRITICAL`), `INCIDENT_ESCALATED` outbox event generation, Flyway `V5` migration, and low-cardinality Micrometer metrics.
* **Phase 7 (Completed)**: Production Platform Upgrade — Operational Web Dashboard (`/`), SLA/Uptime Analytics & Time-Series API (`/api/v1/analytics/overview`, `/api/v1/services/{serviceId}/analytics`), Real-Time SSE Event Stream (`/api/v1/stream/events`), Dead-Letter Notification Replay (`POST /api/v1/notifications/{id}/retry`), optional Health Prober SSRF Guard, Bounded Data Retention Housekeeping, API Key Authentication + Strict Security Headers/CSP + CORS, OpenAPI 3 / Swagger UI, Prometheus scraping (`/actuator/prometheus`), multi-stage Docker + Compose `full` profile, and GitHub Actions CI.
* **Phase 8 (Proposed)**: Distributed Heartbeats & Multi-Region Health Coordination — cross-instance event bus (Redis/Postgres LISTEN), active agent heartbeats, multi-region quorum health consensus, and synthetic multi-step checks.


