# OpenTelemetry (OTLP), Jaeger & Dynatrace Setup Guide

Reference documentation for **distributed tracing, metrics, and log-trace correlation** in the `learning` Spring Boot application using Spring Boot `4.2.1`'s native **OpenTelemetry (`OTLP`)** starter — running locally against **Jaeger**, and ready to switch to **Dynatrace SaaS** with zero code changes.

---

## Stack Overview

| Component | Version / Details |
| --- | --- |
| Application | Spring Boot `4.2.1`, Java `27` (`learning`) |
| Telemetry Starter | `org.springframework.boot:spring-boot-starter-opentelemetry` |
| Managed Versions | OpenTelemetry `1.68.0`, Micrometer Tracing `1.8.1` |
| Local Backend | Jaeger (`jaegertracing/jaeger:latest`, UI: `http://localhost:16686`, OTLP HTTP: `:4318`) |
| Production Target | Dynatrace SaaS (OTLP ingest over HTTPS with Vault-stored `Api-Token`) |
| Log Correlation | Elastic CLM (`traceId` & `spanId` automatically emitted into ECS JSON logs) |
| Infra Automation | Managed by `SK7742/infra` (`.github/workflows/infra-stack.yml`, component `jaeger` / `all`) |

### Telemetry Flow Architecture

```mermaid
flowchart LR
  subgraph Local["Local IDE (profile=local, :8081)"]
    LocalApp["LearningApplication\nservice.name=learning\ndeployment.environment=local"]
  end

  subgraph Podman["Podman Network: learning_default"]
    subgraph AppC["learning-app (profile=docker, :8080)"]
      DockerApp["Spring Boot Container\nservice.name=learning\ndeployment.environment=docker"]
    end
    Jaeger["learning-jaeger-1\nOTLP HTTP :4318\nUI :16686"]
    Elastic["Elastic CLM\n(Filebeat → ES → Kibana :5601)"]
  end

  DT["Dynatrace SaaS\n(swap via env vars only)"]

  LocalApp -- "http://localhost:4318/v1/traces" --> Jaeger
  DockerApp -- "http://jaeger:4318/v1/traces" --> Jaeger
  LocalApp -- "logs/local/learning.log (traceId)" --> Elastic
  DockerApp -- "logs/docker/learning.log (traceId)" --> Elastic
  DockerApp -. "OTEL_TRACES_ENDPOINT +\nApi-Token (optional)" .-> DT
```

---

## Key Concepts & Glossary

| Term | Meaning & Usage |
| --- | --- |
| **OpenTelemetry (OTel)** | Vendor-neutral open standard for generating, collecting, and exporting **traces**, **metrics**, and **logs**. Avoids locking your code to one APM vendor. |
| **OTLP (OpenTelemetry Protocol)** | Standard wire format (`http` on `:4318`, `grpc` on `:4317`) used to ship telemetry to Jaeger, Dynatrace, Grafana Tempo, or an OTel Collector. |
| **Trace & `traceId`** | Represents the full end-to-end journey of one request across services. Micrometer puts `traceId` in SLF4J MDC automatically so logs match traces 1:1. |
| **Span & `spanId`** | One timed unit of work inside a trace (e.g., an HTTP controller call, DB query, or outbound HTTP call). Spans nest into a waterfall view. |
| **Sampling (`sampling.probability`)** | Controls what fraction of requests are recorded (`1.0` = 100% for local learning; `0.05`–`0.1` in production to control cost/volume). |
| **Resource Attributes** | Key/value metadata describing *who* emitted the telemetry (`service.name=learning`, `deployment.environment=local/docker`). |
| **Transport (`http` vs `grpc`)** | Wire transport for OTLP export. This setup uses `http` (`:4318/v1/traces`), which works cleanly through standard HTTP proxies and Dynatrace's SaaS endpoint. |
| **Zero-Agent (Native) vs OneAgent** | Spring Boot's native OTel starter instruments inside your app with **no bytecode agent**, avoiding JVM version lag on bleeding-edge JDKs like Java `27`. |
| **Jaeger vs Dynatrace** | Jaeger is a lightweight local **trace** viewer (~100 MB RAM, no account). Dynatrace is an enterprise APM platform ingesting **traces, metrics, and logs** with AI anomaly detection. |

---

## Configuration Reference (File by File)

### 1. `pom.xml`

Adds the first-party Spring Boot `4.2.1` OpenTelemetry starter (versions managed by `spring-boot-starter-parent`):

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
```

No bytecode agent or vendor-specific Dynatrace SDK is required.

---

### 2. `src/main/resources/application.properties`

Verified directly against `spring-boot-opentelemetry:4.2.1` and `spring-boot-micrometer-tracing-opentelemetry:4.2.1` metadata:

```properties
# OpenTelemetry (OTLP)
management.tracing.sampling.probability=1.0
management.opentelemetry.resource-attributes.service.name=${spring.application.name}
management.opentelemetry.resource-attributes.deployment.environment=${spring.profiles.active}
management.opentelemetry.tracing.export.otlp.endpoint=${OTEL_TRACES_ENDPOINT:http://localhost:4318/v1/traces}
management.opentelemetry.tracing.export.otlp.transport=http
management.otlp.metrics.export.url=${OTEL_METRICS_ENDPOINT:http://localhost:4318/v1/metrics}
```

| Property | Meaning | Usage |
| --- | --- | --- |
| `management.tracing.sampling.probability=1.0` | Fraction of requests traced (`0.0` to `1.0`). | Records 100% of requests locally; lower to `0.05–0.1` in production. |
| `management.opentelemetry.resource-attributes.service.name` | Service identifier shown in Jaeger/Dynatrace. | Reuses `${spring.application.name}` (`learning`). |
| `management.opentelemetry.resource-attributes.deployment.environment` | Environment tag attached to every trace. | Separates `local` (IntelliJ) from `docker` (Podman) in the UI. |
| `management.opentelemetry.tracing.export.otlp.endpoint` | Target OTLP trace endpoint. | Defaults to `http://localhost:4318/v1/traces` for local IDE; overridden by `OTEL_TRACES_ENDPOINT` in containers or Dynatrace. |
| `management.opentelemetry.tracing.export.otlp.transport` | Protocol used by the OTLP trace exporter. | `http` matches port `4318` and Dynatrace's HTTPS OTLP API. |
| `management.otlp.metrics.export.url` | Target OTLP metrics endpoint. | Defaults to `http://localhost:4318/v1/metrics`; overridden by `OTEL_METRICS_ENDPOINT`. |

> **Tip:** To show Local and Docker as two separate entries in Jaeger's Service dropdown instead of filtering by attribute, change `service.name` to `${spring.application.name}-${spring.profiles.active}`.

---

### 3. `src/test/resources/application-test.properties`

Disables OTLP exporters during CI tests so GitHub Actions (`mvn -B verify`) never tries connecting to `localhost:4318`:

```properties
# Disable OTLP export in CI tests
management.tracing.enabled=false
management.tracing.export.otlp.enabled=false
management.logging.export.otlp.enabled=false
management.otlp.metrics.export.enabled=false
```

---

### 4. `docker-compose.yml` & `.github/workflows/ci-cd.yml`

Inside a container, `localhost:4318` points to the **container itself**, not Jaeger. Both `docker-compose.yml` and the GitHub Actions `deploy` job override the endpoints using the Podman DNS name **`jaeger`** (over shared network `learning_default`):

- **`docker-compose.yml`** (`environment:`):
  ```yaml
  - OTEL_TRACES_ENDPOINT=http://jaeger:4318/v1/traces
  - OTEL_METRICS_ENDPOINT=http://jaeger:4318/v1/metrics
  ```
- **`.github/workflows/ci-cd.yml`** (`deploy` job `podman run -d`):
  ```powershell
  -e OTEL_TRACES_ENDPOINT=http://jaeger:4318/v1/traces `
  -e OTEL_METRICS_ENDPOINT=http://jaeger:4318/v1/metrics `
  ```

---

### 5. `docker-compose-otel.yml` (Local Jaeger Backend)

```yaml
services:
  jaeger:
    image: jaegertracing/jaeger:latest
    ports:
      - "16686:16686"   # Jaeger UI
      - "4318:4318"     # OTLP HTTP receiver
```

Managed automatically via **`SK7742/infra`** (`.github/workflows/infra-stack.yml`, `-p learning` so it joins `learning_default` and is reachable from `learning-app` at `http://jaeger:4318`).

---

## Viewing & Correlating Traces (Jaeger ↔ Kibana)

1. Start Jaeger (either via `SK7742/infra` → **Run workflow** with `component: jaeger`/`all`, or locally):
   ```powershell
   podman compose -p learning -f docker-compose-otel.yml up -d
   ```
2. Generate traffic against **either** app:
   ```powershell
   # Local IntelliJ (:8081)
   curl.exe -i -H "API-Version: 1.1" http://localhost:8081/api/home
   curl.exe -i http://localhost:8081/api/error-demo

   # Podman container (:8080)
   curl.exe -i -H "API-Version: 1.1" http://localhost:8080/api/home
   curl.exe -i http://localhost:8080/api/error-demo
   ```
3. Open **Jaeger UI**: `http://localhost:16686`
   - Select **Service:** `learning` → **Find Traces**.
   - Filter Local vs Docker in **Attributes**:
     - `deployment.environment=local`
     - `deployment.environment=docker`
4. Copy the **Trace ID** from any Jaeger span and search it in **Kibana Discover** (`http://localhost:5601`) — it matches the `traceId` in your ECS JSON log line!

---

## Switching from Local Jaeger to Dynatrace SaaS

No Java code or `pom.xml` changes required:

1. In **Dynatrace**: go to **Access Tokens → Generate new token** with scopes:
   - `openTelemetryTrace.ingest`
   - `metrics.ingest`
   - *(optional)* `logs.ingest`
2. Store the token in **HashiCorp Vault** (`kv/rag` → `DT_API_TOKEN`) — never commit it to Git.
3. Pass these environment variables to the app:
   ```properties
   OTEL_TRACES_ENDPOINT=https://<env-id>.live.dynatrace.com/api/v2/otlp/v1/traces
   OTEL_METRICS_ENDPOINT=https://<env-id>.live.dynatrace.com/api/v2/otlp/v1/metrics
   management.opentelemetry.tracing.export.otlp.headers.Authorization=Api-Token ${DT_API_TOKEN}
   management.otlp.metrics.export.headers.Authorization=Api-Token ${DT_API_TOKEN}
   ```

---

## Common Commands

```powershell
# Start / stop Jaeger manually (keeps Elastic & learning_default untouched)
podman compose -p learning -f docker-compose-otel.yml up -d
podman compose -p learning -f docker-compose-otel.yml rm -sf jaeger

# Start / check Jaeger via GitHub Actions (SK7742/infra)
# Open: https://github.com/SK7742/infra/actions/workflows/infra-stack.yml
# → Run workflow → action: start | stop | restart | status, component: jaeger | all

# Rebuild & start local app container with OTel endpoints
podman compose -f docker-compose.yml -f docker-compose-elastic.yml -f docker-compose-otel.yml up -d --build learning-app

# Verify traceId appears in ECS JSON logs
Get-Content logs\local\learning.log -Tail 3
Get-Content logs\docker\learning.log -Tail 3
```

---

## Troubleshooting

| Symptom / Error | Cause | Fix |
| --- | --- | --- |
| Only `jaeger` appears in Jaeger UI Service dropdown (no `learning`) | Running app was started **before** `spring-boot-starter-opentelemetry` was added, or hasn't received HTTP traffic yet. | Rebuild/restart IntelliJ (`:8081`) or redeploy container (`:8080`) with the updated image, hit `/api/home`, and refresh Jaeger UI. |
| Local `:8081` traces appear, but Podman `:8080` traces are missing | Inside a container, `localhost:4318` resolves to the container itself instead of Jaeger. | Ensure `OTEL_TRACES_ENDPOINT=http://jaeger:4318/v1/traces` is set (now configured in both `docker-compose.yml` and `ci-cd.yml`) and both containers share `learning_default`. |
| Harmless warning about `/v1/metrics` returning `404` / unsupported | Jaeger is primarily a **trace** backend; it does not ingest OTLP metrics directly like Dynatrace or an OTel Collector does. | Safe to ignore locally, or set `management.otlp.metrics.export.enabled=false` when using Jaeger only. |
| `infra-stack.yml` fails: `docker-compose-jaeger.yml` not found | Actual filename is `docker-compose-otel.yml`. | Fixed in `SK7742/infra` (`JAEGER_COMPOSE_FILE: "docker-compose-otel.yml"`). |
| `infra-stack.yml` Jaeger health check times out on `/health` | Jaeger v2 serves UI HTML (`HTTP 200`) on `:16686/` (its JSON health check lives on unexposed port `13133`). | Fixed in `SK7742/infra`: polls `http://127.0.0.1:16686/` for `StatusCode -eq 200`. |
| GitHub Actions `sonar` fails with Maven Central `429 Too Many Requests` after editing `pom.xml` | Changing `pom.xml` invalidates the Maven cache key, triggering a fresh download from a shared runner IP during a rate-limit spike. | Wait ~30s and click **Re-run failed jobs** (optionally add `-Daether.connector.http.retryHandler.count=5`). |

---

## Production Considerations

- **Lower sampling rate:** Set `management.tracing.sampling.probability=0.05`–`0.1` (or use tail-based sampling in an OpenTelemetry Collector to always keep 100% of `ERROR` and slow traces).
- **Use an OTel Collector gateway:** In production, apps export to a single **OpenTelemetry Collector**, which batches, redacts sensitive attributes, applies sampling, and fans out to Dynatrace, Elastic, or both.
- **Protect API tokens:** Store Dynatrace ingest tokens in Vault (never in `application.properties`, Git, or container images) and scope them strictly to ingest-only permissions.
- **Avoid leaking sensitive data in spans:** Do not attach raw request bodies, secrets, PDF contents, or unredacted PII as custom span attributes.
