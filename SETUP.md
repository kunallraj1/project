# ZipRun Reassignment Engine — Setup

Spring Boot 4.1 (Java 17, Gradle) backend with an in-memory H2 database, fronted by a React + Vite UI. Optionally calls a local Ollama LLM for AI-based routing.

## Prerequisites

| Tool | Version | Notes |
| --- | --- | --- |
| JDK | 17+ | Gradle toolchain pins to 17 |
| Node.js | 18+ | Vite 5 requirement |
| npm | 9+ | Ships with Node |
| Ollama (optional) | latest | Only needed if `llm.enabled=true` |
| Git | any recent | For clone/push |

## Repository

```bash
git clone https://github.com/kunallraj1/project.git
cd project
```

## URLs

| What | URL |
| --- | --- |
| Backend API | http://localhost:8081 |
| Frontend (Vite dev) | http://localhost:5173 |
| H2 console | http://localhost:8081/h2-console |
| Ollama (LLM) | http://localhost:11434 |

H2 console login: JDBC URL `jdbc:h2:mem:testdb`, user `sa`, blank password.

## Backend — run

From the repo root:

```bash
# macOS / Linux
./gradlew bootRun

# Windows
gradlew.bat bootRun
```

Other useful Gradle commands:

```bash
./gradlew build         # compile + run tests + package jar
./gradlew test          # tests only
./gradlew bootJar       # produces build/libs/project-0.0.1-SNAPSHOT.jar
java -jar build/libs/project-0.0.1-SNAPSHOT.jar
```

## Frontend — run

```bash
cd src/main/frontend
npm install
npm run dev             # http://localhost:5173 (proxies API to :8081)
npm run build           # production build into dist/
npm run preview         # preview the built bundle
```

The Vite dev server proxies `/orders`, `/agents`, `/suggestions`, `/admin`, `/loop`, `/logs` to the backend on `:8081`. Override the backend target with:

```bash
ZIPRUN_API=http://localhost:9090 npm run dev
```

## Ollama (optional)

The AI routing strategy calls a local Ollama instance. Skip this section if you set `llm.enabled=false`.

```bash
brew install ollama          # or download from https://ollama.com
ollama serve                 # starts http://localhost:11434
ollama pull llama3.1:8b      # default model used by the app
```

## Configuration

Edit `src/main/resources/application.properties`:

| Property | Default | Purpose |
| --- | --- | --- |
| `server.port` | `8081` | Backend port |
| `routing.active-strategy` | `rule-based` | Switch to `ai` for LLM routing. Flippable at runtime via `PATCH /admin/routing/strategy` |
| `llm.enabled` | `true` | Set `false` to force fallback routing |
| `llm.base-url` | `http://localhost:11434` | Ollama endpoint |
| `llm.model` | `llama3.1:8b` | Ollama model tag |
| `llm.timeout-ms` | `45000` | Per-call timeout |

## Typical local workflow

Two terminals:

```bash
# terminal 1 — backend
./gradlew bootRun

# terminal 2 — frontend
cd src/main/frontend && npm install && npm run dev
```

Open http://localhost:5173.
