# Docker / Podman Setup & Troubleshooting Guide

Reference documentation for running the `learning` Spring Boot application in a container while connecting to a **MySQL 8.4 server running on the host machine**.

---

## Stack Overview

| Component | Version / Details |
| --- | --- |
| Application | Spring Boot `4.2.1`, Spring Data JPA, Tomcat `11.0.30` |
| Runtime | Java `27` (`amazoncorretto:27-al2023-headless`) |
| Build Tool | Maven `3.10` (`maven:3.10-amazoncorretto-27-al2023`) |
| Database | MySQL Server `8.4` running on the Windows host (`:::3306`, schema `ai`) |
| Container Engine | Podman `5.8.10` (WSL2 backend on Windows) |

### Network Path (Podman on Windows WSL2)

```mermaid
flowchart LR
  subgraph Host["Windows Host"]
    MySQL["MySQL 8.4 (:::3306/ai)"]
  end
  subgraph WSL["Podman WSL2 VM"]
    VM["VM Loopback / 169.254.1.2 (No MySQL)"]
    subgraph Net["learning_default network"]
      App["learning-app (:8080)"]
    end
  end
  App -- "Shivam.mshome.net:3306 -> 172.17.192.1:3306" --> MySQL
  App -. "host.docker.internal / host.containers.internal (Connection Refused)" .-> VM
```

---

## Configuration Files

### 1. `Dockerfile`

Multi-stage build that compiles the JAR in a Maven image and runs it as a non-root user (`spring:spring`) in a minimal headless Corretto 27 runtime:

- **Stage 1 (`build`):** Uses `docker.io/library/maven:3.10-amazoncorretto-27-al2023`. Copies `pom.xml` first to cache dependencies (`mvn dependency:go-offline -B`), then copies `src` and runs `mvn clean package -DskipTests`.
- **Stage 2 (runtime):** Uses `docker.io/library/amazoncorretto:27-al2023-headless`. Installs `shadow-utils` temporarily to create the system user/group `spring`, cleans up `dnf` cache, copies `/app/target/*.jar` to `/app/app.jar`, switches to `USER spring:spring`, exposes `8080`, and runs `java -jar app.jar`.

### 2. `.dockerignore`

Excludes local build artifacts and IDE/VCS metadata from the Docker build context:

```text
target/
.git/
.idea/
*.iml
.mvn/
```

> **Security note:** `src/main/resources/.env` is ignored in `.gitignore`, so it isn't committed to Git, but it is **not** currently in `.dockerignore`. If present on your machine during `docker build` / `podman build`, Maven will copy it into the built JAR inside the image. Add `src/main/resources/.env` to `.dockerignore` (or keep secrets solely in environment variables) before pushing images anywhere.

### 3. `docker-compose.yml`

Final working configuration for connecting to MySQL on the Windows host under Podman:

```yaml
services:
  learning-app:
    build:
        context: .
        dockerfile: Dockerfile
    ports:
      - "8080:8080"
    environment:
        - SPRING_PROFILES_ACTIVE=docker-dev
        - SPRING_DATASOURCE_URL=jdbc:mysql://Shivam.mshome.net:3306/ai?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
        - SPRING_DATASOURCE_USERNAME=root
        - SPRING_DATASOURCE_PASSWORD=root
```

> **Portability note:** `Shivam.mshome.net` is machine-specific. Replace `Shivam` with your Windows hostname when running Podman on WSL2, or use the table below for other environments.

### 4. Spring Profiles

| Profile | Properties File | How Datasource Is Loaded |
| --- | --- | --- |
| `local` *(default)* | `src/main/resources/application-local.properties` | Imports `optional:classpath:.env[.properties]` and maps `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}` |
| `docker-dev` | *(none)* | Reads `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` directly via Spring Boot relaxed binding |

`src/main/resources/application.properties` sets `spring.application.name=learning` and defaults `spring.profiles.active=local`.

---

## Quick Start for Developers

### Prerequisites

1. MySQL 8.4 running on your host machine on port `3306` with database `ai` created.
2. Podman (or Docker Desktop) installed and running.
3. A MySQL user allowed to connect from the container network (not restricted solely to `localhost`).

### Hostname to Use in `SPRING_DATASOURCE_URL`

| Environment | Hostname | Notes |
| --- | --- | --- |
| **Podman on Windows (WSL2)** | `<your-windows-hostname>.mshome.net` | Recommended over raw WSL IP (e.g. `172.17.192.1`) because the DNS name stays valid if Windows changes the subnet IP after a reboot |
| **Docker Desktop (Windows / macOS)** | `host.docker.internal` | Works out of the box |
| **Linux (Docker / Podman)** | `host.docker.internal` | Add `extra_hosts: ["host.docker.internal:host-gateway"]` to the service |

### Common Commands

```powershell
# Build image and start container
podman compose up --build

# Start without rebuilding (e.g. after editing docker-compose.yml env vars)
podman compose up

# Stop and remove containers/network
podman compose down
```

*(Replace `podman compose` with `docker compose` if using Docker Desktop.)*

---

## Problems Encountered & Fixes

### 1. `Failed to configure a DataSource: 'url' attribute is not specified`

**Symptom:**
```text
Failed to configure a DataSource: 'url' attribute is not specified and no embedded datasource could be configured.
Reason: Failed to determine a suitable driver class
```

**Root Cause:**
- `docker-compose.yml` activated the `docker-dev` profile and passed `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD`.
- Those custom variable names were only mapped to `spring.datasource.*` inside `application-local.properties`, which is **not loaded** when `docker-dev` is active.
- Spring Boot does not automatically bind `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` (even though `mysql-connector-j` is on the classpath).

**Fix:**
Renamed the environment variables in `docker-compose.yml` to Spring Boot's standard relaxed-binding names:
- `DB_URL` → `SPRING_DATASOURCE_URL`
- `DB_USERNAME` → `SPRING_DATASOURCE_USERNAME`
- `DB_PASSWORD` → `SPRING_DATASOURCE_PASSWORD`

*(Alternative: create `src/main/resources/application-docker-dev.properties` mapping `${DB_URL}`, `${DB_USERNAME}`, and `${DB_PASSWORD}` to `spring.datasource.*`.)*

---

### 2. Missing `jdbc:` Prefix in Datasource URL

**Symptom:**
Invalid JDBC URL format even after binding the variable correctly.

**Root Cause:**
`docker-compose.yml` initially had:
```text
mysql://localhost:3306/ai?useSSL=false&serverTimezone=UTC
```

**Fix:**
Added the required `jdbc:` prefix:
```text
jdbc:mysql://...
```

---

### 3. `localhost` Points to the Container, Not the Host

**Root Cause:**
Inside a container, `localhost:3306` resolves to the container's own loopback interface. Since MySQL runs on the host machine and not inside `learning-app`, the connection cannot succeed.

**Fix:**
Replaced `localhost` with the host address reachable from the container (see Issue 4).

---

### 4. `Communications link failure` / `Connection refused` with `host.docker.internal`

**Symptom:**
```text
org.hibernate.exception.JDBCConnectionException: Unable to obtain isolated JDBC connection [Communications link failure
The last packet sent successfully to the server was 0 milliseconds ago. The driver has not received any packets from the server.]
...
Caused by: java.net.ConnectException: Connection refused (connect failed)
```

**Root Cause:**
On **Podman 5.8.10 (WSL2 backend on Windows)**:
- Inside the container's `/etc/hosts`, **both** `host.docker.internal` and `host.containers.internal` (as well as `host-gateway`) resolved to `169.254.1.2`.
- `169.254.1.2` routes to the **Podman Linux VM**, not the Windows host.
- MySQL 8.4 was listening on Windows (`:::3306`), not inside the Podman VM (`ss -tlnp` showed nothing on `3306`).

**Fix:**
Used WSL's auto-generated Windows host DNS name **`Shivam.mshome.net`**, which resolves inside the `learning_default` container network to the Windows WSL adapter (`172.17.192.1`) and connects directly to MySQL on port `3306`:

```yaml
- SPRING_DATASOURCE_URL=jdbc:mysql://Shivam.mshome.net:3306/ai?useSSL=false&serverTimezone=UTC
```

*(Note: `Shivam.mshome.net` also resolved to a secondary Windows virtual adapter `192.168.137.1`; TCP connectivity to port `3306` succeeded.)*

---

### 5. `Public Key Retrieval is not allowed`

**Symptom:**
```text
HHH000247: ErrorCode: 0, SQLState: 08001
Public Key Retrieval is not allowed
```

**Root Cause:**
MySQL 8.4 uses `caching_sha2_password` authentication by default. When SSL is disabled (`useSSL=false`), the MySQL Connector/J driver refuses to fetch the server's RSA public key unless explicitly allowed.

**Fix:**
Appended `&allowPublicKeyRetrieval=true` to `SPRING_DATASOURCE_URL`:

```yaml
- SPRING_DATASOURCE_URL=jdbc:mysql://Shivam.mshome.net:3306/ai?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
```

---

## Diagnostic Commands (If You Hit Connection Issues)

```powershell
# 1. Confirm which container CLI is installed
Get-Command docker,podman,podman-compose -ErrorAction SilentlyContinue

# 2. Confirm MySQL is listening on port 3306 and on all interfaces (:: or 0.0.0.0)
Get-NetTCPConnection -LocalPort 3306 -State Listen

# 3. Inspect the root cause inside container logs
podman logs learning-learning-app-1 2>&1 | Select-String -Pattern "Caused by|Connection refused|Public Key|Access denied|SQLState"

# 4. Check what hostnames resolve to inside the Compose network
podman run --rm --network learning_default --entrypoint bash docker.io/library/amazoncorretto:27-al2023-headless `
  -c "cat /etc/hosts; getent hosts host.docker.internal host.containers.internal <your-hostname>.mshome.net"

# 5. Test raw TCP connectivity to host MySQL from the Compose network
podman run --rm --network learning_default --entrypoint bash docker.io/library/amazoncorretto:27-al2023-headless `
  -c "timeout 3 bash -c 'cat < /dev/null > /dev/tcp/<your-hostname>.mshome.net/3306' && echo OK || echo FAIL"
```

---

## Additional Gotchas & Recommendations

- **If you see `Access denied for user 'root'@'...'`:** MySQL only grants `root` access from `localhost` by default. Grant access to the container/subnet host or create a dedicated dev user (`'app_user'@'%'`).
- **If TCP times out (not refused):** Check Windows Firewall allows inbound TCP `3306` from the WSL virtual adapter (`vEthernet (WSL (Hyper-V firewall))`) and verify MySQL isn't restricted via `bind-address = 127.0.0.1` in `my.ini`.
- **Avoiding machine-specific hostnames in Git:** Consider changing `docker-compose.yml` to use `${DB_HOST:-host.docker.internal}` and setting `DB_HOST=<your-hostname>.mshome.net` in a local `.env` file next to `docker-compose.yml` (or a gitignored `compose.override.yml`).
- **Optional — running MySQL in Compose instead:** If a developer doesn't want MySQL installed locally, add a `mysql:8.4` service with `MYSQL_ROOT_PASSWORD`, `MYSQL_DATABASE: ai`, and a healthcheck, then point `SPRING_DATASOURCE_URL` to `jdbc:mysql://mysql:3306/ai?...`.
