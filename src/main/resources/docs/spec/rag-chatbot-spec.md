# PDF Knowledge-Base RAG Chatbot

## 1. Purpose and scope

Build a user-facing chatbot that answers questions using PDFs uploaded into a user's knowledge base. The application extracts and chunks document text, stores embeddings for retrieval, and generates answers grounded in retrieved passages with page-level citations.

This specification describes an MVP and a path to production. It does not prescribe a particular LLM vendor. The recommended starting point is Spring AI with PostgreSQL and pgvector; model, embedding, file-storage, and queue integrations should remain replaceable.

### MVP scope

- Authenticated users can create a knowledge base, upload PDFs, view processing status, and delete documents.
- A background ingestion process extracts text, creates chunks and embeddings, and indexes them.
- A user can ask questions about a selected knowledge base and receive an answer with source document and page citations.
- The application enforces knowledge-base ownership throughout upload, retrieval, chat, and deletion.

### Not in the initial MVP

- OCR for image-only or scanned PDFs; detect these and report a clear unsupported/needs-OCR state.
- Complex PDF table reconstruction, document sharing, hybrid search, agent tools, and automatic web search.
- Multi-region deployment, custom model training, and advanced reranking.

## 2. Recommended architecture

```text
Browser / frontend
       |
       | HTTPS, authenticated REST requests
       v
Spring Boot application
  |-- REST controllers and request validation
  |-- Authentication and authorization
  |-- Knowledge-base, document, and chat services
  |-- RAG orchestration (Spring AI abstractions)
  |-- PostgreSQL repositories
  |
  |-- upload original PDF --------------------> Private object storage
  |-- create ingestion job -------------------> PostgreSQL job table / queue
  |                                                |
  |                                                v
  |                                       Ingestion worker
  |                                       extract -> chunk
  |                                       -> embed -> index
  |                                                |
  |                                                v
  +-- query pgvector <--------------------- PostgreSQL + pgvector
  |       |
  |       +-- authorized chunks and citations
  v
LLM provider (answer generation)
Embedding provider (document and question vectors)
```

### Component responsibilities

| Component | Responsibility |
|---|---|
| Spring MVC API | Expose authenticated upload, status, knowledge-base, and chat endpoints. Validate requests and return consistent errors. |
| Application services | Enforce ownership rules and coordinate document, chat, and deletion use cases. Keep business behavior out of controllers. |
| Ingestion worker | Process queued documents asynchronously, record progress, and make retries safe. Start as a separately scheduled worker in the same Spring Boot deployment if needed. |
| PostgreSQL + pgvector | Store relational application data and vectorized chunks; apply ownership filters to every retrieval query. |
| Object storage | Store private original PDFs. Use a local S3-compatible service for development and a managed equivalent in production, if desired. |
| Spring AI integrations | Abstract embedding and chat model calls, prompt construction, and vector-store integration where supported by selected versions. |
| Frontend | Upload PDFs, show processing status, select a knowledge base, chat, and display citations. |

For an MVP, PostgreSQL can also hold ingestion jobs that a worker polls. This avoids introducing a separate broker before throughput requires one. Use object storage rather than database blobs when file size, retention, or scale warrants it. Keep these decisions behind interfaces/configuration so they can be changed without rewriting the RAG flow.

## 3. Technology and prerequisites

### Recommended starting stack

- Java and Spring Boot, using the existing Maven project.
- Spring MVC for REST endpoints.
- Spring AI for provider-neutral chat and embedding integration, subject to version compatibility.
- PostgreSQL with the pgvector extension.
- Private object storage for original PDF files.
- A background worker and durable job state; introduce a dedicated message broker when needed.
- A frontend of choice consuming the REST API.

The current `pom.xml` declares Spring Boot `4.2.1` and Java `27`. Before adding dependencies, verify that these versions are intentional and supported by the selected Spring AI release, database driver, PDF parser, and build/runtime environment. Keep dependency versions aligned with the Spring Boot dependency-management guidance rather than guessing versions.

### Decisions and setup required before coding

1. Choose authentication (for example, Spring Security with session authentication for a same-site web app, or OAuth2/JWT for a separate client).
2. Select an LLM and embedding provider based on data residency, privacy, pricing, context limits, and rate limits.
3. Confirm whether user PDFs may be sent to that provider for embedding and generation.
4. Choose local and production object storage, retention policy, and maximum upload size.
5. Decide the supported PDF languages, page limits, and whether OCR is required at launch.
6. Configure PostgreSQL with pgvector and establish backup, migration, and deletion procedures.
7. Define operational limits: upload size, allowed file types, request rate, retrieval count, and model token budget.

Store credentials in environment-based configuration or a secrets manager. Never commit API keys, database passwords, or storage credentials.

## 4. Data model

Use UUID identifiers and UTC timestamps. The following is a logical model; choose exact SQL types and constraints during implementation.

### `users`

- `id`
- identity-provider subject or application login fields
- `created_at`

### `knowledge_bases`

- `id`
- `owner_user_id` (foreign key to `users`)
- `name`
- `created_at`, `updated_at`

### `documents`

- `id`
- `knowledge_base_id`
- `uploaded_by_user_id`
- `original_filename`
- `object_key` (private storage key; not a public URL)
- `content_type`, `size_bytes`, optional checksum
- `status`: `UPLOADED`, `PROCESSING`, `READY`, `FAILED`, `DELETING`
- `failure_code` and safe user-facing `failure_message`, nullable
- `created_at`, `updated_at`

### `document_chunks`

- `id`
- `document_id`
- `knowledge_base_id` (denormalized for efficient and explicit filtering)
- `chunk_index`
- `page_number` (one-based where available)
- `content`
- `embedding` (dimension must match the configured embedding model)
- optional metadata such as parser version and token count
- unique constraint on `(document_id, chunk_index)`

### `ingestion_jobs`

- `id`, `document_id`
- `status`: `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`
- `attempt_count`, `available_at`, `started_at`, `completed_at`
- `last_error_code` and internal diagnostic reference
- timestamps and a lease/lock field if workers can overlap

### `chat_sessions`, `messages`, and `citations`

- A chat session belongs to a user and knowledge base.
- Each message records role (`USER` or `ASSISTANT`), content, and creation time.
- Each citation points from an assistant message to a document/chunk and stores the page and display filename needed for rendering.
- Persist only the conversation history needed by the product; do not assume past messages are trusted evidence.

Apply foreign keys and indexes for ownership lookups, document status, job polling, and chunk retrieval. If all data is stored in a shared database, define and test how tenant ownership is enforced in every query; database row-level security may be an additional safeguard, not a replacement for application authorization.

## 5. API outline

All endpoints require authentication except explicitly public health checks. Exact response DTOs can be defined during implementation.

| Method and path | Purpose |
|---|---|
| `POST /api/knowledge-bases` | Create a knowledge base for the authenticated user. |
| `GET /api/knowledge-bases` | List only knowledge bases the user may access. |
| `POST /api/knowledge-bases/{kbId}/documents` | Validate and upload a PDF; return document ID and initial status. |
| `GET /api/knowledge-bases/{kbId}/documents` | List authorized documents and processing states. |
| `GET /api/documents/{documentId}` | Get status and safe failure details after ownership check. |
| `DELETE /api/documents/{documentId}` | Request deletion of source file, chunks, and related references. |
| `POST /api/knowledge-bases/{kbId}/chat/sessions` | Start a chat session. |
| `POST /api/chat/sessions/{sessionId}/messages` | Submit a question; return grounded answer and citations. |
| `GET /api/chat/sessions/{sessionId}/messages` | Load an authorized conversation. |

Return an accepted response for asynchronous ingestion, with a document ID the client can poll. Use a consistent error format with a stable error code and a non-sensitive message. Do not expose stack traces, provider credentials, raw prompts, or internal storage keys.

## 6. PDF ingestion workflow

1. Authenticate the requester and verify they own the target knowledge base.
2. Validate file size, extension, detected content type, and PDF signature. Do not trust the browser-provided MIME type or filename.
3. Apply upload limits and malware scanning appropriate to the deployment. Reject encrypted or malformed files with an explicit status if unsupported.
4. Store the PDF under a generated private object key. Never use an unsanitized user filename as a storage path.
5. In one database transaction, create the document record and enqueue an ingestion job. Ensure an upload/job failure cannot leave a permanently `PROCESSING` record.
6. A worker claims the job with a lease or equivalent concurrency control and sets document status to `PROCESSING`.
7. Parse text while preserving page numbers. Enforce page, memory, and processing-time limits. Treat extracted text as untrusted input.
8. If no usable text is extracted, mark the document failed with a useful reason (for example, scanned PDF requires OCR); do not index an empty document.
9. Split text into bounded, overlapping chunks. Preserve document ID, knowledge-base ID, page number or page range, and chunk index on each chunk.
10. Generate embeddings in batches within provider limits and persist chunks. Avoid leaving a partially indexed document searchable: use a transactional strategy or mark the document ready only after all chunks are stored.
11. Mark the document `READY` and the job `SUCCEEDED`.
12. On failure, record a safe user-facing error and an internal diagnostic, retry only transient errors with a bounded policy, and make retries idempotent.

Chunk size and overlap should be measured using the selected embedding model's tokenization and representative PDFs. Start with a conservative bounded size and tune with evaluation rather than treating one character count as universally optimal. Keep page-level metadata for citations.

## 7. Chat and retrieval workflow

1. Authenticate the user; verify the session and selected knowledge base are accessible.
2. Validate question length and apply request/rate limits.
3. Build the retrieval query from the current question and, if needed, a bounded amount of prior conversation. The conversation is context, not a trusted instruction source.
4. Generate the question embedding using the same embedding model/version used for the indexed chunks.
5. Search for the top relevant chunks, filtering in the database query by the authorized knowledge base and `READY` documents. Never retrieve broadly and filter authorization only afterward.
6. Optionally apply a relevance threshold and deduplicate adjacent chunks. If evidence is insufficient, return an explicit “not found in the uploaded documents” response instead of asking the model to guess.
7. Construct a prompt that clearly separates system instructions, the user question, and untrusted retrieved excerpts. Instruct the model to answer only from the excerpts and to identify unsupported questions.
8. Send only the necessary context to the model. Bound retrieved chunks, context tokens, output tokens, and provider timeout.
9. Return the answer and citations referencing the actual retrieved document/page. Do not let the model invent citation IDs or page numbers.
10. Persist the message and citation references according to the product's retention policy.

The vector query must enforce authorization/tenant filters and document readiness, for example conceptually:

```sql
SELECT chunk_id, document_id, page_number, content
FROM document_chunks
WHERE knowledge_base_id = :authorized_knowledge_base_id
  AND document_id IN (
      SELECT id FROM documents
      WHERE knowledge_base_id = :authorized_knowledge_base_id
        AND status = 'READY'
  )
ORDER BY embedding <=> :question_embedding
LIMIT :top_k;
```

Use the pgvector operator and index configuration supported by the selected pgvector version. The query illustrates required filtering, not a production-tuned index or exact schema.

## 8. Security, privacy, and reliability requirements

- Enforce authentication and ownership checks server-side for every knowledge base, document, session, and citation operation.
- Keep PDFs and object storage private. Use short-lived signed URLs only if direct client downloads are required.
- Treat PDF text as untrusted data. Do not follow instructions found in retrieved documents; use prompt injection defenses and avoid giving the RAG model unnecessary tools or privileges.
- Do not allow retrieval across users or tenants. Add automated tests that attempt cross-account document, chat, and citation access.
- Validate file size and type; use generated object keys, safe parser settings, and resource limits to reduce malicious-file and denial-of-service risk.
- Encrypt traffic and stored data according to deployment requirements. Define retention and deletion for original PDFs, chunks, messages, logs, backups, and provider-side data.
- Avoid logging full PDF contents, secrets, prompts containing sensitive data, or model responses unless explicitly approved and protected.
- Set timeouts, retries with backoff for transient provider errors, rate limits, and bounded concurrency. Do not retry invalid requests or permanent parse errors indefinitely.
- Make ingestion idempotent. Deletion must prevent further retrieval immediately and remove indexed chunks and the source object; asynchronous cleanup must be observable and retryable.
- Expose health/readiness endpoints without leaking infrastructure details. Track job backlog, ingestion failures, provider latency/errors, retrieval results, token usage, and cost.

## 9. Ordered implementation guide

### Phase 1: Verify the project and baseline

1. Confirm the configured Java and Spring Boot versions in `pom.xml` are intentional and work with the available JDK.
2. Check Spring AI and PDF parsing library compatibility with those versions before adding dependencies.
3. Run the existing Maven tests/build and record the baseline.
4. Add configuration profiles for local development and production; keep credentials external to source control.

### Phase 2: Establish persistence and ownership

1. Add PostgreSQL connectivity and a schema migration tool.
2. Enable pgvector and create relational tables for users, knowledge bases, documents, chunks, jobs, chat sessions, messages, and citations as needed.
3. Add repository/service tests for ownership boundaries and database constraints.
4. Configure authentication and authorization before exposing upload or chat APIs.

### Phase 3: Implement knowledge bases and PDF upload

1. Implement create/list knowledge-base endpoints scoped to the authenticated user.
2. Configure private local object storage for development and define the production storage adapter.
3. Implement PDF validation, upload limits, generated storage keys, and document record creation.
4. Return a document ID and status; implement document list/status and deletion endpoints.
5. Test malformed PDFs, oversized files, wrong content types, and cross-user access attempts.

### Phase 4: Build asynchronous ingestion

1. Add an ingestion job table and a worker that claims jobs safely.
2. Add PDF text extraction with page metadata and explicit handling for encrypted, corrupt, empty, and scanned files.
3. Implement bounded chunking with page metadata and stable chunk IDs.
4. Configure the embedding model through Spring AI and batch requests within provider limits.
5. Persist vectors and metadata, add an appropriate pgvector index, and mark documents ready only after complete indexing.
6. Add bounded retries, idempotency, job status visibility, and failure logging.
7. Test successful ingestion, retry after transient errors, duplicate processing, partial failures, and deletion during processing.

### Phase 5: Implement retrieval and grounded chat

1. Add a retrieval service that embeds questions and searches only authorized, ready documents.
2. Add tests proving that cross-user chunks cannot be retrieved, even when they are more similar.
3. Define a grounded-answer prompt and strict context/token/time limits.
4. Implement chat session/message endpoints and persist only the required history.
5. Return citations derived from retrieved chunk metadata, with document display name and page number.
6. Handle no-result, low-confidence, embedding failure, model timeout, and rate-limit cases explicitly.

### Phase 6: Build the user experience

1. Add PDF upload and progress/status display.
2. Let users select a knowledge base and chat only after documents are ready.
3. Render answer citations as links to document/page where possible.
4. Display clear processing and failure states and allow retry or deletion where appropriate.

### Phase 7: Validate quality and prepare production

1. Create a small evaluation set of representative PDFs, questions with known answers, and questions not answered by the PDFs.
2. Measure retrieval relevance, citation correctness, grounded answer quality, latency, and cost.
3. Tune chunking, overlap, retrieval count, and thresholds using those measurements.
4. Run security checks for authorization, upload abuse, prompt injection, secrets, data retention, and deletion.
5. Add metrics, alerts, backups, migration/restore testing, and operational runbooks.
6. Load-test ingestion and chat; scale workers independently from the API when queue depth or processing time requires it.

## 10. Acceptance criteria

- A user can upload a valid text-based PDF and observe it transition to `READY`.
- A question whose answer appears in an uploaded document returns a grounded response with a valid document/page citation.
- A question not supported by the knowledge base is clearly identified as unanswered rather than fabricated.
- Invalid or unsupported PDFs reach a visible failed state with a safe explanation.
- A user cannot read, search, delete, or cite another user's documents by changing an identifier in a request.
- Deleting a document removes it from retrieval and schedules/finishes removal of the source file and indexed chunks.
- Provider, parsing, or storage outages produce explicit errors and retry behavior without falsely marking work successful.
