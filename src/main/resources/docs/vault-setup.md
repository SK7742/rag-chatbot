# HashiCorp Vault Configuration & Troubleshooting Guide

Reference documentation for integrating **HashiCorp Vault (KV v2)** with the `learning` Spring Boot application to load database credentials (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`) without hardcoding them in properties files.

---

## Stack Overview

| Component | Version / Details |
| --- | --- |
| Application | Spring Boot `4.2.1`, Spring Data JPA |
| Spring Cloud BOM | `2026.0.1` (`org.springframework.cloud:spring-cloud-dependencies`) |
| Vault Starter | `spring-cloud-starter-vault-config` (managed version `5.1.1`) |
| Runtime | Java `27` (`corretto-27.0.1.1`) |
| Vault Server | Vault `v2.2.2` (persistent `file` storage at `C:\vault\data`, `http://127.0.0.1:8200`) |
| Secrets Engine | KV **v2**, mount `kv`, secret path `rag` (API path `/v1/kv/data/rag`) |
| IDE | IntelliJ IDEA Community Edition `2025.2.3` |

### Config Loading Flow

```mermaid
flowchart LR
  AppProps["application.properties\n(profile=local)"] --> DotEnv["optional:classpath:.env[.properties]\n(loads VAULT_TOKEN)"]
  DotEnv --> LocalProps["application-local.properties\n(spring.config.import=vault://)"]
  LocalProps --> Vault["Vault (127.0.0.1:8200)\nGET /v1/kv/data/rag"]
  Vault --> DS["Spring Environment\n(DB_URL, DB_USERNAME, DB_PASSWORD)"]
```

> **Why `.env` and `vault://` are in separate files:**  
> When both are placed on the same `spring.config.import` line, Spring Boot resolves `vault://` before the `.env` values from that same import batch are available to the `Binder`. That causes `spring.cloud.vault.token=${VAULT_TOKEN}` to be sent literally as `${VAULT_TOKEN}` and fail with `403 invalid token`. Keeping `.env` in `application.properties` ensures `VAULT_TOKEN` is loaded in Phase 1 before `application-local.properties` resolves `vault://` in Phase 2.

---

## 1. Start Local Vault Server

### Option A: Persistent Local Server (`file` storage — recommended)

Dev mode uses in-memory storage (`inmem`), so secrets vanish on every restart or reboot. Using `file` storage encrypts secrets on disk (`C:\vault\data`) so they survive restarts and reboots.

**Config file (`C:\vault\vault.hcl`):**

```hcl
ui            = true
disable_mlock = true
api_addr      = "http://127.0.0.1:8200"

storage "file" {
  path = "C:/vault/data"
}

listener "tcp" {
  address     = "127.0.0.1:8200"
  tls_disable = "true"
}
```

*(Forward slashes in `path` avoid HCL escape issues on Windows.)*

**Start the server:**

```powershell
vault server -config="C:\vault\vault.hcl"
```

**One-time initialization** (in a second PowerShell terminal):

```powershell
$env:VAULT_ADDR="http://127.0.0.1:8200"

# Use 1 unseal key for local dev convenience and save output to disk
vault operator init -key-shares=1 -key-threshold=1 | Tee-Object -FilePath "C:\vault\init-keys.txt"

# Unseal and log in
vault operator unseal <unseal-key>
vault login <initial-root-token>

# Verify if KV v2 is already mounted at "kv" (check Options: map[version:2])
vault secrets list -detailed

# Only run this if "kv/" is NOT listed above:
# vault secrets enable -path=kv kv-v2

# Store your secret once — it persists in C:\vault\data across restarts/reboots
vault kv put -mount="kv" "rag" `
  DB_URL="jdbc:mysql://localhost:3306/ai?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" `
  DB_USERNAME="<db-user>" `
  DB_PASSWORD="<db-password>"

# Verify the secret was saved
vault kv get -mount="kv" "rag"
```

Update `VAULT_TOKEN` in `src/main/resources/.env` with `<initial-root-token>`.

*(Never commit or share `C:\vault\init-keys.txt` — keep it outside the Git repo for local dev only.)*

**After every restart / reboot**, Vault starts **sealed** to protect the encrypted disk data. Just start it and unseal once — all mounts and secrets are still there:

```powershell
vault server -config="C:\vault\vault.hcl"
# In another terminal:
$env:VAULT_ADDR="http://127.0.0.1:8200"
vault operator unseal <unseal-key>
```

**If you lose the unseal key or root token (local reset):**

Stop Vault, wipe `C:\vault\data\*`, restart Vault, and re-run `vault operator init` above:

```powershell
Stop-Process -Name vault -Force
Remove-Item -Recurse -Force C:\vault\data\*
```

### Option B: Ephemeral Dev Server (`-dev` mode)

```powershell
vault server -dev -dev-root-token-id="<your-dev-token>"
```

- **UI / API Address:** `http://127.0.0.1:8200`
- **Dev-mode caveat:** `-dev` uses **in-memory (`inmem`) storage**, so all secrets and custom mounts are wiped every time Vault stops or restarts.

If using `-dev` mode, create the secret after each restart via UI (`Secrets engines → kv → rag`) or CLI:

```powershell
$env:VAULT_ADDR="http://127.0.0.1:8200"
$env:VAULT_TOKEN="<your-dev-token>"
vault secrets enable -path=kv kv-v2
vault kv put -mount="kv" "rag" `
  DB_URL="jdbc:mysql://localhost:3306/ai?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" `
  DB_USERNAME="<db-user>" `
  DB_PASSWORD="<db-password>"
```

Vault KV v2 stores this under:
- **API path:** `/v1/kv/data/rag`
- **Configuration path:** `kv/data/rag`
- **CLI path:** `-mount="kv" "rag"`

*(Spring Cloud Vault automatically inserts `/data/` when `backend-version=2` is set.)*

---

## 2. Maven Configuration (`pom.xml`)

Import `spring-cloud-dependencies` inside `<dependencyManagement>` (not `<dependencies>`) and omit any hardcoded version on `spring-cloud-starter-vault-config`:

```xml
<properties>
	<java.version>27</java.version>
	<spring.cloud.version>2026.0.1</spring.cloud.version>
</properties>

<dependencies>
	<dependency>
		<groupId>org.springframework.cloud</groupId>
		<artifactId>spring-cloud-starter-vault-config</artifactId>
	</dependency>
</dependencies>

<dependencyManagement>
	<dependencies>
		<dependency>
			<groupId>org.springframework.cloud</groupId>
			<artifactId>spring-cloud-dependencies</artifactId>
			<version>${spring.cloud.version}</version>
			<type>pom</type>
			<scope>import</scope>
		</dependency>
	</dependencies>
</dependencyManagement>
```

---

## 3. Application Configuration Files

### `src/main/resources/application.properties`

Imports the optional local `.env` file **before** profile-specific configuration runs:

```properties
spring.application.name=learning
spring.profiles.active=local
spring.config.import=optional:classpath:.env[.properties]

#datasource
spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver
```

Because `optional:` is used, environments that supply `VAULT_TOKEN` via OS/container environment variables (without a `.env` file) still start cleanly.

### `src/main/resources/application-local.properties`

Connects to Vault, reads `kv/data/rag`, and binds the fetched secrets to the datasource properties:

```properties
spring.config.import=vault://
spring.datasource.url=${DB_URL}
spring.datasource.username=${DB_USERNAME}
spring.datasource.password=${DB_PASSWORD}

#vault configuration
spring.cloud.vault.uri=http://127.0.0.1:8200
spring.cloud.vault.authentication=TOKEN
spring.cloud.vault.token=${VAULT_TOKEN}

spring.cloud.vault.kv.enabled=true
spring.cloud.vault.kv.backend=kv
spring.cloud.vault.kv.backend-version=2
spring.cloud.vault.kv.default-context=rag
```

### `src/main/resources/.env` (local only, gitignored)

Stores the bootstrap token outside committed properties files (already listed in `.gitignore`):

```properties
VAULT_TOKEN=<your-dev-token>
```

> **Alternative (no `.env` file):** Pass `VAULT_TOKEN=<your-dev-token>` as an environment variable in your IntelliJ Run Configuration or shell. If you name it `SPRING_CLOUD_VAULT_TOKEN`, Spring Boot binds it automatically and you can remove `spring.cloud.vault.token=${VAULT_TOKEN}` entirely.

---

## 4. Running the Application

### IntelliJ IDEA

Because `.mvn/wrapper/maven-wrapper.properties` targets **Maven 3.10.2**, IntelliJ IDEA `2025.2.3` cannot reload the project with the wrapper:

1. Go to **File → Settings → Build, Execution, Deployment → Build Tools → Maven**.
2. Change **Maven home path** from **Use Maven wrapper** to **Bundled (Maven 3)**.
3. Click **Apply → OK** and run **Reload All Maven Projects**.
4. Confirm `org.springframework.cloud:spring-cloud-vault-config:5.1.1` appears under **External Libraries**, then run `LearningApplication`.

*(Permanent alternative: upgrade IntelliJ IDEA to a version supporting Maven 3.10.2, or change `distributionUrl` in `.mvn/wrapper/maven-wrapper.properties` to a Maven `3.9.x` release.)*

### PowerShell (Maven Wrapper)

```powershell
$env:JAVA_HOME="C:\Users\DELL\.jdks\corretto-27.0.1.1"
$env:VAULT_TOKEN="<your-dev-token>"
.\mvnw.cmd spring-boot:run
```

### Docker / Podman (Containerized App)

A container cannot reach `127.0.0.1:8200` on the Windows host. If running the app in a container:

1. Start Vault listening on all interfaces:
   ```powershell
   vault server -dev -dev-root-token-id="<your-dev-token>" -dev-listen-address="0.0.0.0:8200"
   ```
2. Pass these environment variables in `docker-compose.yml`:
   ```yaml
   - SPRING_CLOUD_VAULT_URI=http://Shivam.mshome.net:8200
   - VAULT_TOKEN=${VAULT_TOKEN}
   ```
   *(Replace `Shivam.mshome.net` with `host.docker.internal` or `host.containers.internal` depending on your container runtime — see [docker-podman-setup.md](./docker-podman-setup.md).)*

---

## 5. Verification

To check that Vault is reachable and accepts your token:

```powershell
Invoke-RestMethod -Uri "http://127.0.0.1:8200/v1/auth/token/lookup-self" `
  -Headers @{ "X-Vault-Token" = "<your-dev-token>" }
```

To inspect which paths Spring Cloud Vault queries on startup, temporarily add:

```properties
logging.level.org.springframework.cloud.vault=DEBUG
```

---

## 6. Troubleshooting

| Symptom / Error | Cause | Fix |
| --- | --- | --- |
| `Driver com.mysql.cj.jdbc.Driver claims to not accept jdbcUrl, ${DB_URL}` | Vault secrets were not loaded (missing `spring.config.import=vault://`, wrong `kv.backend`, or missing secret keys). | Ensure `spring.config.import=vault://` is set, `spring.cloud.vault.kv.backend` matches your mount (`kv`), and `kv/rag` defines `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`. |
| `Config data location 'vault://' does not exist` | `spring-cloud-starter-vault-config` is missing from the runtime classpath (often alongside `${project.build.directory}` in IntelliJ's run command). | Reload Maven in IntelliJ (see Maven 3.10.2 note below) and verify `spring-cloud-vault-config:5.1.1` is in **External Libraries**. |
| `[Guice/MissingImplementation]: No implementation for ArtifactHandlerManager was bound` on Maven reload | Incompatibility between IntelliJ `2025.2.3` and Maven wrapper `3.10.2`. | Switch **Maven home path** in IntelliJ settings to **Bundled (Maven 3)** and reload Maven. |
| `Status 403 Forbidden ... permission denied / invalid token` | `VAULT_TOKEN` is invalid, expired, or unresolved because `.env` and `vault://` were on the same `spring.config.import` line. | Put `spring.config.import=optional:classpath:.env[.properties]` in `application.properties` and `spring.config.import=vault://` in `application-local.properties` (or pass `VAULT_TOKEN` as an env var). Also verify the token via `lookup-self`. |
| `Fatal error compiling: error: release version 27 not supported` | Shell default `JAVA_HOME` points to an older JDK. | Set `$env:JAVA_HOME="C:\Users\DELL\.jdks\corretto-27.0.1.1"` before running `.\mvnw.cmd`. |
| `Error enabling ... Code: 400 ... path is already in use at kv/` | The `kv/` secrets engine is already mounted. | Skip `vault secrets enable`. Confirm it is KV v2 with `vault secrets list -detailed` (`Options: map[version:2]`) and run `vault kv put -mount="kv" "rag" ...` directly. |
| UI shows **Vault is sealed** and unseal key was lost | Persistent server started sealed after init/reboot without the saved key. | For a fresh local setup, stop Vault, run `Remove-Item -Recurse -Force C:\vault\data\*`, restart, and re-initialize with `Tee-Object -FilePath "C:\vault\init-keys.txt"`. |

---

## 7. Security Notes

- **Never store the Vault token inside Vault KV** (chicken-and-egg problem: Spring needs the token before it can authenticate to Vault).
- **`.gitignore`:** `src/main/resources/.env` is already ignored by Git.
- **`.dockerignore`:** `src/main/resources/.env` is **not** currently listed in `.dockerignore`. Because `Dockerfile` copies `src ./src` and builds the JAR, add `src/main/resources/.env` to `.dockerignore` before building or pushing container images so your local token is not baked into the image.
- **Production auth:** Replace static token auth (`TOKEN`) with a dynamic/workload auth method such as `APPROLE`, `KUBERNETES`, `AWS_IAM`, or `GCP_IAM`.
