# CI/CD Setup & Configuration Guide

Reference documentation for the **enterprise CI/CD setup** on the `learning` (`SK7742/rag-chatbot`) Spring Boot application:
- **Primary Pipeline:** **GitHub Actions** (`.github/workflows/ci-cd.yml`) — Build & Test → SonarCloud Quality Gate → Container Security Scan (Trivy / Prisma-ready) → Deploy to `localhost:8080` via Windows self-hosted runner.
- **Reference Setup:** **Jenkins CI** (`Jenkinsfile`, `Dockerfile.jenkins`, `docker-compose-jenkins.yml`) — kept as a secondary learning reference running on `http://localhost:8082`.

---

## Stack Overview

| Component | Version / Details |
| --- | --- |
| Repository | `https://github.com/SK7742/rag-chatbot.git` (branch `master`) |
| Primary CI/CD | GitHub Actions (`.github/workflows/ci-cd.yml`) |
| Runtime / Build | Amazon Corretto `27`, Maven, Spring Boot `4.2.1` |
| Test Coverage | `jacoco-maven-plugin` `0.8.16` (Java 27 bytecode support) |
| Static Analysis | SonarCloud (`sonar-maven-plugin:5.9.0.7382`, Quality Gate enforced) |
| Container Scan | Trivy (`aquasecurity/trivy-action@ed142fd0673e97e23eac54620cfb913e5ce36c25` — `v0.36.0`) + SARIF upload (`github/codeql-action/upload-sarif@v4`) |
| Deploy Target | Windows self-hosted runner (`C:\actions-runner`, work folder `_work`) → local Podman (`learning-learning-app-1` on `http://localhost:8080`) |
| Secrets | GitHub Repository Secrets (Sonar) + GitHub `local` Environment Secrets (Vault) |
| Reference CI | Jenkins LTS (`learning-jenkins`, `http://localhost:8082`, Corretto `27` + Maven `3.10.3`) |

### Pipeline Architecture

```mermaid
flowchart LR
  Trigger["push to master\nor manual Run workflow\n(workflow_dispatch)"] --> Build

  subgraph Cloud["GitHub Cloud Runners (ubuntu-latest)"]
    Build["1. build\n• Hygiene (.env / logs/)\n• Corretto 27\n• mvn -B verify + JaCoCo\n• Upload JAR & JUnit XML"]
    Sonar["2. sonar\n• SonarCloud scan\n• Quality Gate (wait=true)"]
    Scan["3. prisma-scan\n• docker build\n• Trivy CRITICAL/HIGH\n• SARIF → Security tab"]
    Build --> Sonar
    Build --> Scan
  end

  subgraph Local["Windows Self-Hosted Runner (C:\actions-runner)"]
    Deploy["4. deploy (env: local)\n• Ensure learning_default net\n• podman build & run :8080\n• Vault secrets + log mount\n• Smoke test /actuator/health\n  & /api/home (X-Request-Id)"]
  end

  Sonar --> Deploy
  Scan --> Deploy
  Deploy --> App["http://localhost:8080\n(logs → Elastic CLM / Kibana)"]
```

---

## Key Concepts & Glossary

| Term | Meaning & Usage |
| --- | --- |
| **CI (Continuous Integration)** | Automated checkout, hygiene checks, unit/slice tests, packaging, code quality, and security scanning on every push. |
| **CD (Continuous Deployment)** | Automated deployment of the verified artifact/image to a target environment followed by smoke tests. |
| **`workflow_dispatch`** | GitHub Actions trigger that adds a manual **Run workflow** button (with optional inputs) in the **Actions** tab. |
| **Self-Hosted Runner** | A lightweight agent (`C:\actions-runner`) running on your own machine/VPC so GitHub cloud workflows can deploy to private targets like `localhost:8080` / local Podman. |
| **GitHub Environment (`local`)** | A named deployment target with its own scoped secrets (`VAULT_URI`, `VAULT_TOKEN`) and optional **Required reviewers** manual approval gates. |
| **Quality Gate** | Pass/fail policy enforced by SonarCloud (`sonar.qualitygate.wait=true`). Any red condition stops downstream deployment. |
| **JaCoCo** | Java code coverage tool that records executed lines/branches during `mvn verify` and writes `target/site/jacoco/jacoco.xml` for SonarCloud. |
| **SARIF** | Static Analysis Results Interchange Format — standard JSON schema uploaded to GitHub's **Security → Code scanning** tab so CVEs appear inline with repo alerts. |
| **SHA Pinning** | Referencing a third-party GitHub Action by its immutable 40-character commit SHA instead of a mutable tag (`@v0.36.0`) to prevent supply-chain hijacking (`githubactions:S7637`). |
| **`ignore-unfixed: true`** | Tells Trivy to fail only on CVEs that already have an upstream patch available (avoids blocking deploys on unfixable base-image advisories). |
| **AL2023 `--releasever=latest`** | Amazon Linux 2023 locks package updates to the image's release snapshot unless `--releasever=latest` is passed to `dnf upgrade`. |
| **Smoke Test** | Post-deploy check verifying the running app is healthy (`/actuator/health` → `UP`) and serves a real request (`/api/home` + `X-Request-Id`). |
| **Least-Privilege `permissions`** | Restricting `GITHUB_TOKEN` scope (`contents: read` globally, `security-events: write` only on `prisma-scan`). |
| **`LOGGING_STRUCTURED_ECS_SERVICE_VERSION`** | Tags every deployed container's ECS JSON logs with `GITHUB_RUN_NUMBER` so Kibana (and future APM traces) identify which CI build emitted a log. |

---

## CI-Ready Project Files

### 1. `src/test/resources/application-test.properties`

Allows `mvn test` / `mvn verify` to run cleanly in cloud CI with **no Vault and no MySQL**:

- Sets `spring.cloud.vault.enabled=false`.
- Clears `spring.datasource.*` placeholders and excludes Spring Boot `4.2.1` JDBC/JPA autoconfigurations:
  - `org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration`
  - `org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration`
  - `org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration`
- Keeps `spring.mvc.apiversion.*` active for controller tests.
- Clears `logging.file.name` and `logging.structured.format.file` so tests don't pollute `logs/`.

### 2. Tests

| File | Scope | What It Verifies |
| --- | --- | --- |
| `src/test/java/com/shivam/learning/LearningApplicationTests.java` | `@SpringBootTest` + `@ActiveProfiles("test")` | Full Spring context boots cleanly without Vault/DB. |
| `src/test/java/com/shivam/learning/controller/HomeControllerTest.java` | `@WebMvcTest` (`org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`) + `@Import(RequestFilter.class)` | Default `API-Version: 1.0`, requested `API-Version: 1.1`, generated `X-Request-Id`, and echoing an incoming `X-Request-Id`. |

### 3. `pom.xml` — JaCoCo Coverage Plugin

```xml
<plugin>
    <groupId>org.jacoco</groupId>
    <artifactId>jacoco-maven-plugin</artifactId>
    <version>0.8.16</version>
    <executions>
        <execution>
            <goals>
                <goal>prepare-agent</goal>
            </goals>
        </execution>
        <execution>
            <id>report</id>
            <phase>verify</phase>
            <goals>
                <goal>report</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

> **Note:** `0.8.16` supports Java `27` class files (`71.0`). Older JaCoCo versions fail to instrument Java 27 bytecode.

Baseline local coverage (`target/site/jacoco/jacoco.xml`):
- **Lines:** `31/36` (`86.1%`)
- **Branches:** `5/7` (`71.4%`)
- **Tests:** `4/4` passing (`HomeControllerTest` × 3, `LearningApplicationTests` × 1)

### 4. `Dockerfile` — Security-Patched Runtime Stage

Multi-stage build (`maven:3.10-amazoncorretto-27-al2023` → `amazoncorretto:27-al2023-headless`) running as non-root `USER spring:spring`:

```dockerfile
RUN dnf upgrade -y --releasever=latest expat \
    && dnf install -y shadow-utils \
    && groupadd --system spring \
    && useradd --system --gid spring --shell /sbin/nologin --no-create-home spring \
    && dnf remove -y shadow-utils \
    && dnf clean all \
    && rm -rf /var/cache/dnf
```

`dnf upgrade -y --releasever=latest expat` patches `CVE-2026-141596` (`2.11.0-1.amzn2023.0.1` → `2.11.0-1.amzn2023.0.2`).

---

## Primary Pipeline: GitHub Actions (`.github/workflows/ci-cd.yml`)

### Stage-by-Stage Breakdown

| Job | Runner | Depends On | What It Does |
| --- | --- | --- | --- |
| **`build`** | `ubuntu-latest` | — | Checks out code (`actions/checkout@v7`), fails if `.env` or `logs/` are tracked in Git, installs Corretto `27` (`actions/setup-java@v6`, Maven cache), runs `mvn -B verify` (tests + package + JaCoCo), uploads JUnit XML reports and built JAR artifacts. |
| **`sonar`** | `ubuntu-latest` | `build` | Full-history checkout (`fetch-depth: 0`), Corretto `27`, runs `mvn -B verify org.sonarsource.scanner.maven:sonar-maven-plugin:5.9.0.7382:sonar` against SonarCloud and waits for Quality Gate (`-Dsonar.qualitygate.wait=true`). |
| **`prisma-scan`** | `ubuntu-latest` | `build` | Builds `learning-app:${{ github.sha }}`, scans OS + JAR dependencies with Trivy (`v0.36.0` pinned by SHA) failing on fixable `CRITICAL`/`HIGH` CVEs (unless `skip_quality_gate=true` on manual dispatch), exports SARIF, and uploads findings to GitHub **Security → Code scanning** (`github/codeql-action/upload-sarif@v4`). |
| **`deploy`** | `[self-hosted, windows]` | `sonar`, `prisma-scan` | Targets GitHub Environment `local` (`http://localhost:8080`). Checks out code, builds Podman image tagged with `GITHUB_SHA` and `latest`, auto-creates `learning_default` network if missing, replaces `learning-learning-app-1` with Vault env vars + `./logs/docker:/app/logs/docker` mount + `LOGGING_STRUCTURED_ECS_SERVICE_VERSION=$env:GITHUB_RUN_NUMBER`, and smoke-tests `/actuator/health` and `/api/home` (`API-Version: 1.1` + `X-Request-Id`). |

### Required GitHub Secrets & Configuration

#### Repository Secrets (`Settings → Secrets and variables → Actions`)

| Secret | Value |
| --- | --- |
| `SONAR_TOKEN` | Token from SonarCloud (**My Account → Security**) |
| `SONAR_ORG` | SonarCloud organization key |
| `SONAR_PROJECT_KEY` | SonarCloud project key (e.g., `SK7742_rag-chatbot`) |

#### Environment Secrets (`Settings → Environments → local`)

| Secret | Value |
| --- | --- |
| `VAULT_URI` | Reachable Vault URI from inside Podman (e.g., `http://Shivam.mshome.net:8200`) |
| `VAULT_TOKEN` | Vault token for fetching `kv/data/rag` |

*(Optional: enable **Required reviewers** on the `local` environment to require manual approval before `deploy` runs.)*

### Windows Self-Hosted Runner Setup (`C:\actions-runner`)

1. Open `https://github.com/SK7742/rag-chatbot/settings/actions/runners` → **New self-hosted runner → Windows → x64**.
2. Run the commands in **PowerShell** (not `cmd.exe`) inside `C:\actions-runner`.
3. When `./config.cmd` prompts for the **work folder**, press **Enter** to keep the default **`_work`** (never point it at `C:\workspace\intelliJ\learning`, or runner files will pollute your Git repo).
4. Start the runner with `./run.cmd` and leave the window open while triggering deploys.

> **Swapping scanners later:**
> - **Commercial Prisma Cloud:** Replace the two Trivy steps in `prisma-scan` with Palo Alto's `twistcli images scan --address $PRISMA_API_URL -u $PRISMA_ACCESS_KEY -p $PRISMA_SECRET_KEY learning-app:${{ github.sha }}` using GitHub Secrets.
> - **Local SonarQube:** Change `-Dsonar.host.url` to your SonarQube URL and drop `-Dsonar.organization`.

---

## Secondary Reference: Jenkins CI (`learning-jenkins`)

Kept in the repo as a comparison/reference setup (CI stages: `Commit Info → Secret Hygiene Check → Build & Test → Package → Archive JAR`):

| File | Purpose |
| --- | --- |
| `Dockerfile.jenkins` | Copies Corretto `27` (`/opt/corretto-27`) and Maven `3.10.3` (`/opt/maven`) from `maven:3.10-amazoncorretto-27-al2023` into `jenkins/jenkins:lts`. Keeps Jenkins's own JVM untouched via separate `APP_JAVA_HOME`, and replaces AL2023's dangling `cacerts` symlink with `/opt/java/openjdk/lib/security/cacerts`. |
| `docker-compose-jenkins.yml` | Runs Jenkins on `http://localhost:8082` (`8082:8080`, agent port `50000:50000`) with persistent `jenkins-home` volume. |
| `Jenkinsfile` | Declarative CI pipeline pulling from GitHub (`master`), checking secret hygiene, running `mvn -B test`, packaging, publishing JUnit XML reports, and archiving `target/*.jar`. |

---

## Common Commands

```powershell
# Run CI-safe verification locally (requires Java 27)
$env:JAVA_HOME = "C:\Users\DELL\.jdks\corretto-27.0.1.1"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\mvnw.cmd -B verify

# Start the self-hosted GitHub Actions runner (in C:\actions-runner)
./run.cmd

# Stop/remove the app container deployed by GitHub Actions (podman run, not compose)
podman rm -f learning-learning-app-1
podman network rm learning_default   # safe: deploy job recreates it automatically

# Start / stop all Compose stacks (app + Elastic + Jenkins)
podman compose -f docker-compose.yml -f docker-compose-elastic.yml -f docker-compose-jenkins.yml up -d
podman compose -f docker-compose.yml -f docker-compose-elastic.yml -f docker-compose-jenkins.yml down

# Verify Maven & Corretto 27 inside Jenkins (if running)
podman exec learning-jenkins sh -c 'JAVA_HOME=$APP_JAVA_HOME mvn -version'
```

---

## Troubleshooting

| Symptom / Error | Cause | Fix |
| --- | --- | --- |
| GitHub Push Protection `GH013` — `HashiCorp Vault Root Service Token` | An older local commit (`f33f1bf`) had a hardcoded Vault token in `docker-compose.yml:13`. | Never click GitHub's unblock URL. Remove the secret from history (e.g., fresh orphan commit when unpushed, or `git filter-repo`) and rotate the exposed token. |
| Jenkins `InvalidAlgorithmParameterException: the trustAnchors parameter must be non-empty` | `/opt/corretto-27/lib/security/cacerts` copied from AL2023 symlinked to `/etc/pki/java/cacerts`, which doesn't exist on Debian. | Replace it in `Dockerfile.jenkins` with `/opt/java/openjdk/lib/security/cacerts`. |
| Local `UnsupportedClassVersionError: class file version 71.0 ... up to 65.0` | Classes were compiled with Java `27` (`71.0`), but the terminal's default `JAVA_HOME` is Java `21` (`65.0`). | Set `$env:JAVA_HOME = "C:\Users\DELL\.jdks\corretto-27.0.1.1"` and prepend `$env:JAVA_HOME\bin` to `PATH`. |
| SonarCloud `QUALITY GATE STATUS: FAILED` (`new_security_rating = C`, rule `githubactions:S7637`) | Mutable tag `aquasecurity/trivy-action@v0.36.0` instead of a full commit SHA. | Pin to `aquasecurity/trivy-action@ed142fd0673e97e23eac54620cfb913e5ce36c25 # v0.36.0`. |
| Trivy fails with `expat` `CVE-2026-141596` (`HIGH`, fixed in `2.11.0-1.amzn2023.0.2`) | Outdated `expat` library inside `amazoncorretto:27-al2023-headless`. | Add `dnf upgrade -y --releasever=latest expat` in `Dockerfile` Stage 2 runtime `RUN`. |
| `Error: unable to find network with name or ID learning_default` on deploy | `learning_default` was deleted when shutting down Compose stacks while Elastic was stopped. | Fixed in `ci-cd.yml`: `podman network exists learning_default` creates it automatically if missing. |
| Unversioned `_actions/`, `_PipelineMapping/`, `rag-chatbot/` inside repo | Self-hosted runner's `workFolder` in `C:\actions-runner\.runner` was pointed at the repo directory. | Set `workFolder` to `"_work"` (default) and delete those 3 leftover folders after stopping the runner. |
| `'Invoke-WebRequest' is not recognized` | Runner setup commands executed in Command Prompt (`cmd.exe`) instead of PowerShell. | Run `powershell` first (or open Windows PowerShell directly). |
| Runner shows `A session for this runner already exists` / `Conflict` | Runner process was force-killed instead of stopped with `Ctrl+C`, so GitHub broker holds the session until timeout (~3–5 min). | Wait a few minutes to auto-reconnect, or remove & re-register the runner in GitHub Settings. |
| `podman compose down` leaves `learning-learning-app-1` running | GitHub Actions deploys it with `podman run`, so Compose doesn't own it. | Stop/remove directly with `podman rm -f learning-learning-app-1`. |

---

## Security & Production Notes

- **Pin third-party GitHub Actions by full commit SHA:** Mutable tags can be rewritten (e.g., `aquasecurity/trivy-action` `v0.34.2` and below were compromised in March 2026; always use `v0.36.0+` or its verified commit SHA).
- **Secrets management:** Never commit `.env` or Vault tokens. In production, replace static `VAULT_TOKEN` auth with AppRole/OIDC/Kubernetes auth and rotate any token ever stored in Git history.
- **Separate infra lifecycle:** The `deploy` job only replaces `learning-learning-app-1` (not Vault or Elastic). When adding more services (e.g., ingestion worker, frontend), consider extracting shared infrastructure into a separate `platform-infra` repo — or add `paths-ignore` in `ci-cd.yml` for `docs/**`, `observability/**`, and infra compose files while in a single repo.
- **Container registry for real prod:** Instead of building on the deploy host, push the Trivy-scanned image from CI to a registry (GHCR/ECR/Harbor) and deploy that exact signed digest so the scanned image and deployed image are guaranteed identical.
