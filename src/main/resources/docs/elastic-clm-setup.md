# Elastic CLM (Centralized Log Management) Setup & Configuration Guide

Reference documentation for the **Elastic Stack (Filebeat + Elasticsearch + Kibana)** centralized logging setup in the `learning` Spring Boot application, supporting both **local IDE runs** and **Podman container runs** simultaneously.

---

## Stack Overview

| Component | Version / Details |
| --- | --- |
| Application | Spring Boot `4.2.1`, Java `27` (`learning`) |
| Local Run | IntelliJ / Maven on port `8081` → `logs/local/learning.log` (`log_source: "local-ide"`, `service.environment: "local"`) |
| Container Run | Podman (`learning-app`) on port `8080` → `logs/docker/learning.log` (`log_source: "container"`, `service.environment: "docker"`) |
| Log Format | Built-in Spring Boot **ECS (Elastic Common Schema)** JSON (`ecs.version: "8.11"`) |
| Log Shipper | Filebeat `8.17.3` (`docker.elastic.co/beats/filebeat:8.17.3`) |
| Search & Storage | Elasticsearch `8.17.3` (single-node, `http://localhost:9200`, index `learning-logs-YYYY.MM.DD`) |
| UI & Search | Kibana `8.17.3` (`http://localhost:5601`) |
| Compose Files | `docker-compose.yml` (app) + `docker-compose-elastic.yml` (Elastic CLM stack) |

### Log Flow Architecture

```mermaid
flowchart LR
  subgraph Local["Local IDE (port 8081)"]
    LocalApp["LearningApplication\n(profile=local)"]
    LocalLog["logs/local/learning.log\n(ECS JSON)"]
    LocalApp --> LocalLog
  end

  subgraph Podman["Podman Containers"]
    subgraph AppC["learning-app (port 8080)"]
      DockerApp["Spring Boot\n(profile=docker)"]
    end
    DockerLog["logs/docker/learning.log\n(./logs/docker:/app/logs/docker)"]
    DockerApp --> DockerLog

    subgraph Elastic["Elastic CLM Stack (docker-compose-elastic.yml)"]
      FB["Filebeat 8.17.3\n(mounts ./logs:/logs:ro)"]
      ES["Elasticsearch 8.17.3\n(:9200, es-data)"]
      KB["Kibana 8.17.3\n(:5601)"]
      FB -- "HTTP bulk ingest" --> ES
      KB -- "Search API" --> ES
    end
  end

  LocalLog -- "id: learning-local-logs\nlog_source: local-ide" --> FB
  DockerLog -- "id: learning-docker-logs\nlog_source: container" --> FB
```

---

## Key Concepts & Glossary

| Term | Meaning & Why It Matters |
| --- | --- |
| **CLM (Centralized Log Management)** | Collecting logs from multiple app instances/environments into one searchable store so you don't have to tail separate files or containers. |
| **ECS (Elastic Common Schema)** | Standardized JSON field naming used by Elastic (`@timestamp`, `log.level`, `service.name`, `error.stack_trace`). Spring Boot `4.2.1` supports it natively with no extra libraries. |
| **MDC (Mapped Diagnostic Context)** | A thread-local key/value map inside SLF4J. Values put in MDC (such as `requestId`) are automatically attached to every log line emitted on that thread. |
| **Correlation ID (`X-Request-Id` / `requestId`)** | A unique ID attached to every HTTP request and echoed in the response header so all logs from one request can be filtered together in Kibana. |
| **NDJSON** | Newline-Delimited JSON — one complete JSON object per line, which Filebeat parses into structured Elasticsearch fields. |
| **Filebeat `filestream`** | Filebeat's modern log reader input that tails files and tracks the exact byte offset in a registry so already-read lines are not re-sent. |
| **Filebeat Registry** | Persistent state stored in `/usr/share/filebeat/data` tracking which files and offsets have already been shipped (prevents duplicates on restart). |
| **Index** | A logical storage bucket in Elasticsearch (similar to a database table). This setup creates daily indices named `learning-logs-YYYY.MM.DD`. |
| **Shard / Replica** | An index is split into primary shards (data) and replica shards (copies for redundancy). On a 1-node local cluster, unassigned replicas cause status `yellow`, which is normal. |
| **ILM (Index Lifecycle Management)** | Automated policies in Elasticsearch that roll over, archive, and delete old indices to save disk space. Disabled locally (`setup.ilm.enabled: false`) for simplicity. |
| **Data View (Kibana)** | A saved index pattern (e.g., `learning-logs-*`) and timestamp field (`@timestamp`) that tells Kibana which indices to query in **Discover**. |
| **KQL (Kibana Query Language)** | Filter syntax used in Kibana's search bar (e.g., `log.level : "ERROR" and log_source : "container"`). |
| **Relaxed Binding** | Spring Boot's rule allowing uppercase env vars like `LOGGING_FILE_NAME` to override properties like `logging.file.name` without changing files. |

---

## Configuration Reference (File by File)

### 1. `src/main/resources/application.properties`

Shared base configuration for Actuator probes and ECS structured file logging.

```properties
# Actuator
management.endpoints.web.exposure.include=health,info,metrics
management.endpoint.health.show-details=when_authorized
management.endpoint.health.probes.enabled=true

# Structured ECS logging (for Elastic CLM)
logging.structured.format.file=ecs
logging.structured.ecs.service.name=${spring.application.name}
logging.structured.ecs.service.environment=${spring.profiles.active}
```

| Property | Meaning | Usage |
| --- | --- | --- |
| `management.endpoints.web.exposure.include` | Comma-separated list of Actuator HTTP endpoints to expose. | Exposes `/actuator/health`, `/actuator/info`, and `/actuator/metrics` for monitoring and CI/CD smoke tests. |
| `management.endpoint.health.show-details` | Controls visibility of internal health components (DB, disk space). | `when_authorized` returns only `{"status":"UP"}` to anonymous callers, avoiding leaking internals. |
| `management.endpoint.health.probes.enabled` | Turns on Kubernetes-style liveness/readiness probes. | Enables `/actuator/health/liveness` and `/actuator/health/readiness`. |
| `logging.structured.format.file` | Sets the log format written to the log file. | `ecs` writes ECS JSON to disk while keeping the console output human-readable in IntelliJ. |
| `logging.structured.ecs.service.name` | Value for the `service.name` JSON field. | Reuses `${spring.application.name}` (`learning`) so logs identify which app emitted them. |
| `logging.structured.ecs.service.environment` | Value for the `service.environment` JSON field. | Reuses `${spring.profiles.active}` (`local` or `docker`) to distinguish environments in Kibana. |

> **Tip:** To output JSON directly to container `stdout` (standard in Kubernetes/production), set `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`.

---

### 2. `src/main/resources/application-local.properties`

Profile-specific overrides when running locally (`spring.profiles.active=local`).

```properties
server.port=8081
logging.file.name=logs/local/learning.log
springdoc.swagger-ui.enabled=true
```

| Property | Meaning | Usage |
| --- | --- | --- |
| `server.port=8081` | Overrides the default HTTP port `8080`. | Lets your local IntelliJ app (`:8081`) and Podman container (`:8080`) run at the same time with no port clash. |
| `logging.file.name=logs/local/learning.log` | Relative path to the log file for local runs. | Isolates IDE logs inside `logs/local/`, separate from container logs in `logs/docker/`. |
| `springdoc.swagger-ui.enabled=true` | Enables Swagger UI in local dev. | Opens interactive API docs at `http://localhost:8081/swagger-ui.html`. |

---

### 3. `docker-compose.yml`

Container runtime configuration for `learning-app` (relevant logging settings).

```yaml
    environment:
        - SPRING_PROFILES_ACTIVE=docker
        # ...Vault settings...
        - LOGGING_FILE_NAME=logs/docker/learning.log
    volumes:
      - ./logs/docker:/app/logs/docker
```

| Setting | Meaning | Usage |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE=docker` | Activates the `docker` profile inside the container. | Sets `service.environment: "docker"` in ECS logs and skips `application-local.properties`. |
| `LOGGING_FILE_NAME=logs/docker/learning.log` | Overrides `logging.file.name` via relaxed binding. | Because `Dockerfile` sets `WORKDIR /app`, Spring resolves this path to `/app/logs/docker/learning.log`. |
| `./logs/docker:/app/logs/docker` | Bind-mounts the host's `logs/docker` directory into the container at `/app/logs/docker`. | Writes container logs straight to the Windows host folder where Filebeat can read them (also ensures non-root `USER spring` can write logs). |

---

### 4. `src/main/java/com/shivam/learning/config/RequestFilter.java`

Servlet filter attaching a correlation ID to every request's MDC and HTTP response.

| Element | Meaning | Usage |
| --- | --- | --- |
| `OncePerRequestFilter` | Spring base class guaranteeing the filter runs once per HTTP request. | Prevents double-execution during forwards/dispatches. |
| `HEADER = "X-Request-Id"` | Standard HTTP correlation header name. | Reuses incoming IDs (from gateways/upstream services) or generates a `UUID` if missing. |
| `MDC.put("requestId", correlationId)` | Stores the ID on the current request thread's SLF4J MDC. | Spring Boot's ECS formatter automatically serializes it as `"requestId": "..."` in JSON logs. |
| `response.setHeader(HEADER, correlationId)` | Echoes the ID back to the caller. | Lets developers/users copy the header from Postman/curl and search it in Kibana. |
| `finally { MDC.remove("requestId"); }` | Clears MDC when the request finishes. | **Essential** because Tomcat reuses worker threads; prevents leaking one request's ID into another. |

> **Small idiom note:** `@Component` is preferred over `@Configuration` for servlet filters that don't declare `@Bean` methods.

---

### 5. `src/main/java/com/shivam/learning/controller/HomeController.java`

Sample endpoints that emit `INFO` and `ERROR` logs for testing CLM ingestion.

| Element | Meaning | Usage |
| --- | --- | --- |
| `@Slf4j` | Lombok annotation generating an SLF4J `Logger log` field. | Enables structured logging with `log.info(...)` / `log.error(...)`. |
| `log.info("Handling request for API version: {}", ...)` | Parameterized SLF4J log call. | Faster and safer than string concatenation; captures the resolved API version. |
| `GET /api/error-demo` | Intentionally logs an `ERROR` and throws `IllegalStateException`. | Tests that `log.level: "ERROR"` and full `error.type` / `error.message` / `error.stack_trace` fields appear in Kibana. |

---

### 6. `observability/filebeat.yml`

Configures Filebeat to read **both** local and container log files independently, parse ECS JSON, tag the source, and ship to Elasticsearch.

```yaml
filebeat.inputs:
  - type: filestream
    id: learning-local-logs
    paths:
      - /logs/local/*.log
    fields:
      log_source: local-ide
    fields_under_root: true
    parsers:
      - ndjson:
          overwrite_keys: true
          add_error_key: true
          target: ""

  - type: filestream
    id: learning-docker-logs
    paths:
      - /logs/docker/*.log
    fields:
      log_source: container
    fields_under_root: true
    parsers:
      - ndjson:
          overwrite_keys: true
          add_error_key: true
          target: ""

setup.ilm.enabled: false
setup.template.enabled: false

output.elasticsearch:
  hosts: ["http://elasticsearch:9200"]
  index: "learning-logs-%{+yyyy.MM.dd}"
```

| Key | Meaning | Usage |
| --- | --- | --- |
| `filebeat.inputs` | List of log sources Filebeat monitors. | Two separate inputs isolate local IDE logs from Podman container logs. |
| `type: filestream` | File tailing input plugin. | Monitors matching files continuously and ships new lines within ~1 second. |
| `id` | Unique identifier for each input (`learning-local-logs`, `learning-docker-logs`). | Required so Filebeat tracks each input's read offset separately in its registry. |
| `paths` | Glob patterns inside the **container** (`/logs/...`). | Matches files mounted via `./logs:/logs:ro`. |
| `fields` | Custom static metadata added to every event. | Tags events with `log_source: local-ide` or `log_source: container`. |
| `fields_under_root: true` | Places custom fields at the JSON root. | Lets you query `log_source : "container"` instead of `fields.log_source : "container"`. |
| `parsers: ndjson` | Parses each line as newline-delimited JSON. | Converts raw JSON text into structured, filterable Elasticsearch fields. |
| `overwrite_keys: true` | Parsed JSON keys replace default Filebeat keys. | Ensures Spring Boot's exact `@timestamp` replaces Filebeat's read time. |
| `add_error_key: true` | Adds an `error` field if a line fails JSON parsing. | Makes malformed/non-JSON lines visible for debugging instead of dropping them silently. |
| `target: ""` | Writes parsed fields to the root of the document. | Keeps ECS fields (`service.name`, `log.level`, `requestId`) top-level so Kibana recognizes them natively. |
| `setup.ilm.enabled: false` | Disables Index Lifecycle Management. | Avoids ILM setup errors with custom daily index names in local dev. *(Keep enabled in production.)* |
| `setup.template.enabled: false` | Disables Filebeat's default index template upload. | Simplifies local setup with custom index `learning-logs-*`. |
| `output.elasticsearch.hosts` | Target Elasticsearch endpoint(s). | Uses Docker/Podman DNS name `elasticsearch` on port `9200`. |
| `output.elasticsearch.index` | Target index name with date format token. | Creates one index per UTC day (`learning-logs-2026.12.22`) for easier cleanup and browsing. |

---

### 7. `docker-compose-elastic.yml`

Defines the 3-container Elastic CLM stack.

| Service / Key | Meaning | Usage |
| --- | --- | --- |
| **`elasticsearch`** | Core search & analytics engine storing all logs. | Receives bulk writes from Filebeat and serves search queries to Kibana. |
| `discovery.type=single-node` | Runs Elasticsearch as a 1-node cluster. | Skips multi-node cluster bootstrap checks for local development. |
| `xpack.security.enabled=false` | Disables authentication and TLS. | Local convenience **only** — never disable security outside `localhost`. |
| `ES_JAVA_OPTS=-Xms512m -Xmx512m` | Fixes JVM initial and max heap at 512 MB. | Keeps Elasticsearch lightweight on a developer laptop. |
| `ports: "9200:9200"` | Publishes Elasticsearch HTTP API to host port `9200`. | Lets you run `curl http://localhost:9200/_cluster/health`. |
| `es-data:/usr/share/elasticsearch/data` | Named persistent volume for index data. | Preserves stored logs across container restarts. |
| `healthcheck` | Polls `/_cluster/health` every 10s (up to 15 retries). | Prevents Kibana and Filebeat from crashing while Elasticsearch is still booting (~30–60s). |
| **`kibana`** | Web UI for searching, filtering, and visualizing logs. | Accessible at `http://localhost:5601`. |
| `ELASTICSEARCH_HOSTS` | URL Kibana uses to reach Elasticsearch. | Set to `http://elasticsearch:9200` (internal Compose network DNS). |
| `depends_on: condition: service_healthy` | Startup ordering dependency. | Starts Kibana/Filebeat only after Elasticsearch passes its healthcheck. |
| **`filebeat`** | Log shipper reading host `./logs` and pushing to ES. | Watches both `local` and `docker` subfolders simultaneously. |
| `user: root` | Runs Filebeat process as UID 0 inside the container. | Avoids read/write issues with Windows/WSL2 bind-mounted folders and registry state. |
| `-e` | Sends Filebeat's own logs to `stderr`. | Makes Filebeat logs visible via `podman logs learning-filebeat-1`. |
| `--strict.perms=false` | Disables Filebeat's strict config file permission check. | Required on Windows bind mounts because WSL2 exposes files as world-writable (`0777`). |
| `./logs:/logs:ro` | Mounts host `./logs` read-only (`:ro`). | Filebeat can read log files without being able to modify or delete them. |
| `./observability/filebeat.yml:.../:ro` | Mounts Filebeat config read-only. | Changes to `filebeat.yml` take effect on container restart without rebuilding an image. |
| `filebeat-data:/usr/share/filebeat/data` | Named persistent volume for Filebeat's registry. | Remembers read offsets across restarts so old log lines are **not** duplicated in Elasticsearch. |

---

### 8. `.gitignore` and `.dockerignore`

Both include `/logs/` so generated log files are neither committed to Git nor copied into Docker build contexts.

---

## Common Commands

```powershell
# Start both the app AND the Elastic CLM stack together (no orphan warning)
podman compose -f docker-compose.yml -f docker-compose-elastic.yml up -d

# Rebuild & restart only the app after Java/Dockerfile changes
podman compose -f docker-compose.yml -f docker-compose-elastic.yml up -d --build learning-app

# Recreate Filebeat after editing observability/filebeat.yml
podman compose -f docker-compose.yml -f docker-compose-elastic.yml up -d --force-recreate filebeat

# Stop everything (preserves es-data and filebeat-data volumes)
podman compose -f docker-compose.yml -f docker-compose-elastic.yml down

# Check container status
podman compose -f docker-compose.yml -f docker-compose-elastic.yml ps

# Stop & remove a single container (docker/podman compose down stops the whole stack)
podman compose -f docker-compose.yml -f docker-compose-elastic.yml rm -sf learning-app

# Quick health & ingestion checks
curl.exe http://localhost:9200/_cluster/health
curl.exe "http://localhost:9200/learning-logs-*/_count"
curl.exe "http://localhost:9200/_cat/indices/learning-logs-*?v"

# Wipe test logs from Elasticsearch (local reset)
curl.exe -X DELETE "http://localhost:9200/learning-logs-*"
```

> **Command syntax note:** Always put `-f <file>` flags **before** `up` / `down` / `ps`, never after.

---

## Kibana Setup & Useful KQL Filters

1. Open `http://localhost:5601`.
2. Go to **Stack Management → Data Views → Create data view**.
3. Set **Name** = `learning-logs`, **Index pattern** = `learning-logs-*`, **Timestamp field** = `@timestamp`.
4. Open **Discover** and adjust the top-right time picker (default is **Last 15 minutes**).

| Goal | KQL Filter |
| --- | --- |
| Only Podman container logs | `log_source : "container"` |
| Only IntelliJ local logs | `log_source : "local-ide"` |
| Filter by Spring profile | `service.environment : "docker"` or `service.environment : "local"` |
| Only errors & stack traces | `log.level : "ERROR"` |
| Trace a single request | `requestId : "<value-from-X-Request-Id-header>"` |
| Filter by app name | `service.name : "learning"` |

---

## Troubleshooting

| Symptom / Error | Cause | Fix |
| --- | --- | --- |
| `Error: changing memory not supported for WSL machines` | WSL2 manages RAM dynamically across distros (~50% of host RAM by default, ignoring `podman machine set --memory`). | Skip resizing on WSL2; optionally cap RAM via `C:\Users\<you>\.wslconfig` (`[wsl2]` → `memory=6GB`). |
| `FileNotFoundException: logs/learning.log` in container logs | Volume was mounted to `/logs` instead of `/app/logs` (`WORKDIR /app`), and `USER spring` cannot create `/app/logs` under root-owned `/app`. | Mount `./logs/docker:/app/logs/docker` and set `LOGGING_FILE_NAME=logs/docker/learning.log`. |
| Duplicate log counts in Elasticsearch (e.g., `67` → `134`) | Filebeat restarted without a persistent registry volume and re-read files from byte 0. | Mount `filebeat-data:/usr/share/filebeat/data` in `docker-compose-elastic.yml`. |
| Logs not appearing in Kibana Discover | Either app is running without the log mount, or Kibana's time picker (`Last 15 minutes`) excludes older timestamps. | Verify line count in `logs/local/learning.log` or `logs/docker/learning.log`, check `_count` in ES, and widen Kibana's time range. |
| Tomcat `dispatcherServlet` error line lacks `requestId` | Uncaught exception bubbled past `RequestFilter`'s `finally { MDC.remove(...) }` before Tomcat logged it. | Add a `@RestControllerAdvice` / `@ExceptionHandler` so exceptions are handled and logged *inside* the filter chain while `requestId` is still in MDC. |
| Cluster health reports `"status": "yellow"` | Single-node cluster cannot assign replica shards to a second node. | Expected and healthy for local 1-node development. |
| `Found orphan containers (learning-learning-app-1)` | Running only `docker-compose-elastic.yml` sees the `learning-app` container from `docker-compose.yml` sharing the same project name. | Safe to ignore, or run both files together with `-f docker-compose.yml -f docker-compose-elastic.yml`. Do **not** pass `--remove-orphans` unless you want to delete it. |
| Filebeat exits complaining about `filebeat.yml` permissions | Windows bind mounts inside WSL2 expose files with `0777` permissions. | Keep `user: root` and `--strict.perms=false` for local Windows development. |

---

## Production Considerations

- **Enable security:** Turn on Elasticsearch TLS and authentication (`xpack.security.enabled=true`) and use API keys / least-privilege roles for Filebeat.
- **Keep ILM enabled:** Configure rollover/retention policies so logs don't fill disk indefinitely (or use Elastic Data Streams).
- **Log to stdout in containers:** Switch containers to `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` and let a cluster-level collector (Elastic Agent / Fluent Bit) harvest container logs rather than bind-mounting log files.
- **Drop `--strict.perms=false` and `user: root`:** On Linux hosts, run Filebeat non-root with `chmod 600` on `filebeat.yml`.
- **Correlate with APM traces:** Once OpenTelemetry / Dynatrace is added, `traceId` and `spanId` automatically appear in SLF4J MDC and ECS logs, linking each Kibana log line directly to its distributed trace.
