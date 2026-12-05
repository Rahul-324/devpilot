# DevPilot

DevPilot lets you **chat with your own GitHub repositories**. Sign in with GitHub, pick a repo, index it, and ask questions about the code. Answers stream back live and are grounded in the repo's actual source files (retrieval-augmented generation, RAG).

## Key features

- **GitHub OAuth login**: sign in with GitHub. Your GitHub access token is stored **encrypted** in the database and is only used server-side.
- **Repository sync**: lists the repos you own, collaborate on, or can reach through an organization (up to 1,000).
- **Repository indexing**: fetches a repo's file tree, filters to source and config files, splits them into chunks, and stores OpenAI embeddings in Postgres with pgvector. Runs in the background with live progress (`files processed / total`, chunk count).
- **Streaming AI chat**: each question finds the most relevant code chunks for that repo, then the answer streams token-by-token over Server-Sent Events (SSE). The answer comes with citations to the source files, and the chat history is saved per session.
- **Security guardrails**
  - Every repo and chat query is scoped to the signed-in user (ownership is checked on every request).
  - A user's GitHub token is attached per request and never shared between concurrent users.
  - No secrets in source: they're loaded from a git-ignored `backend/.env`.
  - Session cookie is `HttpOnly` + `SameSite=Lax`. CORS is limited to configured origins.
  - Request validation (message ≤ 4,000 chars, title ≤ 200 chars). 500 errors never expose internal details.
  - Indexing is claimed atomically (no duplicate jobs). Jobs interrupted by a restart are marked `FAILED` on startup so they can be retried.
  - OpenAI streams are cancelled when the client disconnects or times out, so no tokens are spent on abandoned answers.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4.1 (Web MVC, Security, OAuth2 Client, Data JPA, Validation), Lombok |
| AI | Spring AI 2.0 with OpenAI: `gpt-4o-mini` (chat), `text-embedding-3-small` (1536-dim embeddings) |
| Database | PostgreSQL 16 + pgvector (HNSW index, cosine distance), run with Docker Compose |
| Frontend | Next.js 16 (App Router), React 19, TypeScript, TanStack Query, Tailwind CSS 4, shadcn/ui, Streamdown (markdown rendering) |

## Project structure

```
DEVPILOT/
├── docker-compose.yml          # Postgres + pgvector (host port 5431)
├── docker/postgres/
│   └── init-extensions.sql     # enables vector, hstore, uuid-ossp
├── backend/                    # Spring Boot API (port 8080)
│   ├── pom.xml
│   ├── .env.example            # template for backend/.env (secrets)
│   └── src/main/java/devPilot/backend/
│       ├── config/             # Security, CORS, async executor, token encryption
│       ├── controllers/        # AuthController, RepoController, ChatController
│       ├── dto/                # API request/response records
│       ├── entity/             # User, Repository, ChatSession, ChatMessage
│       ├── exception/          # Global error handling
│       ├── repository/         # Spring Data JPA repositories
│       ├── security/           # GitHub OAuth2 user service, current-user helper
│       └── services/
│           ├── github/         # GitHub REST client + rate limiter
│           ├── indexing/       # file filter, chunker, async indexing, restart recovery
│           └── ai/             # retrieval, prompt building, SSE streaming, citations
└── client/                     # Next.js frontend (port 3000)
    ├── app/                    # login, auth/callback, dashboard, chat/[repoId]
    ├── components/             # chat, dashboard, layout, ui (shadcn)
    ├── hooks/                  # use-auth, use-repos, use-chat
    └── lib/                    # api.ts (REST client), stream-chat.ts (SSE parser)
```

## Architecture

```
 Browser (Next.js :3000)
   │  fetch + session cookie (credentials: include)
   ▼
 Spring Boot API (:8080) ──── GitHub OAuth2 / REST API (api.github.com)
   │        │
   │        └─── OpenAI (embeddings + chat completions, streamed)
   ▼
 PostgreSQL + pgvector (:5431)
   ├── users, repositories, chat_sessions, chat_messages   (JPA)
   └── vector_store (code chunks + embeddings)              (Spring AI)
```

**Flows**

1. **Login**: the frontend sends the browser to `GET /oauth2/authorization/github`. After the user approves, the backend saves the user and their encrypted GitHub token, starts a session, and redirects to `http://localhost:3000/auth/callback`.
2. **Repos**: `GET /api/repos?refresh=true` pulls the user's repos from GitHub and saves them. `refresh=false` returns the saved list without calling GitHub.
3. **Indexing**: `POST /api/repos/{id}/index` returns `202` straight away. A background executor then fetches the tree, filters files (skips `node_modules`, `build`, lock files, files over 100 KB, …), chunks them, embeds them, and stores them in pgvector, tagged with `repoId`. Poll `GET /api/repos/{id}/status` for progress.
4. **Chat**: `POST /api/chat/sessions` (repo must be `READY`). Then `POST /api/chat/sessions/{id}/messages` returns an SSE stream:
   - `user_message`, then a series of `token` events, then `assistant_message` (with citations), then `done`
   - the backend retrieves the top 8 most similar chunks for that repo and sends them with a system prompt to OpenAI

**Main API endpoints** (all under `/api/**` need a signed-in session)

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/auth/login-url` | OAuth start URL (public) |
| GET | `/api/auth/me` | Current user |
| POST | `/api/auth/logout` | End session |
| GET | `/api/repos` | List / sync repos |
| GET | `/api/repos/{id}` | Repo details |
| POST | `/api/repos/{id}/index` | Start indexing |
| GET | `/api/repos/{id}/status` | Indexing progress |
| POST / GET | `/api/chat/sessions` | Create / list chat sessions (`?repositoryId=`) |
| GET | `/api/chat/sessions/{id}` | Messages in a session |
| POST | `/api/chat/sessions/{id}/messages` | Ask a question (SSE stream) |

## Local setup

### 1. Prerequisites

- **Java 21+** (the Maven wrapper is included, so a separate Maven install isn't needed)
- **Node.js 20.9+** and npm (required by Next.js 16)
- **Docker Desktop** (for Postgres + pgvector)
- An **OpenAI API key**
- A **GitHub OAuth App**: GitHub → Settings → Developer settings → OAuth Apps → *New OAuth App*
  - Homepage URL: `http://localhost:3000`
  - Authorization callback URL: `http://localhost:8080/login/oauth2/code/github`

### 2. Configure backend secrets (`backend/.env`)

Copy the template and fill in your values. `backend/.env` is git-ignored: never commit it.

```powershell
Copy-Item backend\.env.example backend\.env
```

```properties
OPENAI_API_KEY=sk-...
GITHUB_CLIENT_ID=your-github-oauth-client-id
GITHUB_CLIENT_SECRET=your-github-oauth-client-secret
# Optional but recommended: change from the local defaults
# TOKEN_ENCRYPTOR_PASSWORD=change-me
# TOKEN_ENCRYPTOR_SALT=16-hex-chars
```

The backend reads this file via `spring.config.import=optional:file:.env[.properties]`, relative to the directory you run it from. So **start the backend from inside `backend/`**.

Other settings can be overridden with environment variables:

| Variable | Default |
|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5431/devpilot` |
| `DB_USERNAME` / `DB_PASSWORD` | `postgres` / `postgres` |
| `FRONTEND_URL` | `http://localhost:3000` |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000` (comma-separated) |

### 3. Start the database

From the repository root:

```powershell
docker compose up -d postgres
```

This starts `pgvector/pgvector:pg16` as `devpilot-postgres` on **host port 5431** (database `devpilot`, user/password `postgres`). Data persists in the `devpilot_pg_data` volume. Tables and the vector store schema are created automatically when the backend starts.

### 4. Run the backend

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

On macOS/Linux use `./mvnw spring-boot:run`. The API runs on `http://localhost:8080`.

### 5. Run the frontend

> **Note:** `client/` is currently recorded in this repository as a nested Git repository without a `.gitmodules` entry, so a fresh clone gets an empty `client/` folder. Until that's resolved, get the frontend source separately.

```powershell
cd client
npm install
npm run dev
```

Open `http://localhost:3000` and sign in with GitHub. The frontend calls the API at `http://localhost:8080` by default. To use a different backend URL, set `NEXT_PUBLIC_API_BASE_URL` in `client/.env.local`.

## Troubleshooting

- **`password authentication failed for user "postgres"`**
  - A `DB_PASSWORD` environment variable on your machine may be overriding the default. Unset it, or set it to `postgres`.
  - Another process may also be listening on port 5431 (for example a WSL relay on IPv6 `::1`). Point straight at Docker with `DB_URL=jdbc:postgresql://127.0.0.1:5431/devpilot`.
- **Backend fails to start with missing `OPENAI_API_KEY` / `GITHUB_CLIENT_*`**: `backend/.env` is missing, or the backend wasn't started from the `backend/` directory.
- **A repo shows `FAILED` after a restart**: expected. Indexing runs in-process, so interrupted jobs are marked failed on startup. Click re-index.
- **OAuth redirect error**: the callback URL in your GitHub OAuth App must be exactly `http://localhost:8080/login/oauth2/code/github`.
