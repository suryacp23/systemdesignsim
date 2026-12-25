# System Design Simulator: backend

The REST API behind [System Design Simulator](https://github.com/suryacp23/syssimfrontend), an app for
drawing a system, sending traffic through it and seeing where it breaks.

This service does two things:

1. **Accounts and diagrams.** Registration, login, and saving each user's designs in PostgreSQL.
2. **Real Docker runs** (optional, for your own computer). It turns a design into real containers, sends
   them real HTTP requests, and measures the result.

The simulation itself runs in the browser, not here. To learn what the app does, read the
[user guide](https://github.com/suryacp23/syssimfrontend/blob/main/docs/USER_GUIDE.md). For how both parts
are built, read the [architecture](https://github.com/suryacp23/syssimfrontend/blob/main/docs/ARCHITECTURE.md).

Built with Java 17, Spring Boot 4, Spring Security, Spring Data JPA, Flyway and PostgreSQL.

## Getting started

You need **Java 17 or newer** and **Docker**.

### 1. Start PostgreSQL

```bash
git clone https://github.com/suryacp23/systemdesignsim.git
cd systemdesignsim
docker compose up -d
```

This starts PostgreSQL on port 5432 with a database called `sysdesignlab` (user `postgres`, password
`root`, for local use only). If port 5432 is already taken by a PostgreSQL of your own, you can use that
one: create the database and set the `DB_` variables below.

### 2. Set the required variables

The app does not start without `DB_PASSWORD` and `JWT_SECRET`.

**Windows (PowerShell)**

```powershell
$env:DB_PASSWORD = "root"
$bytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$env:JWT_SECRET = [Convert]::ToBase64String($bytes)
```

**Linux and macOS**

```bash
export DB_PASSWORD=root
export JWT_SECRET=$(openssl rand -base64 32)
```

Everyone has to log in again when `JWT_SECRET` changes, so keep the same value once you have real users.

### 3. Run it

```bash
./mvnw spring-boot:run        # Linux and macOS
.\mvnw.cmd spring-boot:run    # Windows
```

The database tables are created on the first start. Check that it works:

```bash
curl http://localhost:8080/health
# {"status":"ok"}
```

Then start the [frontend](https://github.com/suryacp23/syssimfrontend).

## Settings

All of them are environment variables. `application.properties.example` lists them too.

| Variable | Default | Meaning |
|---|---|---|
| `DB_PASSWORD` | none, required | Database password |
| `JWT_SECRET` | none, required | Base64 key of at least 256 bits that signs the logins |
| `DB_URL` | `jdbc:postgresql://localhost:5432/sysdesignlab` | Database address |
| `DB_USERNAME` | `postgres` | Database user |
| `JWT_EXPIRATION` | `86400000` (24 hours) | How long a login lasts, in milliseconds |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:3000` | Addresses of the frontend, separated by commas |
| `SANDBOX_ENABLED` | `false` | Allows Real Docker runs |
| `SERVER_PORT` | `8080` | Port of this service |

## API

Send the token from the login as `Authorization: Bearer <token>`.

| Method | Path | What it does | Login |
|---|---|---|---|
| POST | `/auth/register` | Create an account: `name`, `email`, `password` (6 characters or more) | No |
| POST | `/auth/login` | Log in: `email`, `password`. Returns `token` and `user` | No |
| GET | `/health` | Is the service up? | No |
| GET | `/me` | The current user | Yes |
| GET | `/api/projects` | Your projects | Yes |
| POST | `/api/projects` | Create one: `title` (3 to 100 characters), `description` | Yes |
| GET, PUT, DELETE | `/api/projects/{id}` | Read, rename or delete one | Yes |
| GET, PUT | `/api/projects/{id}/diagram` | Read or save its diagram: `nodes`, `edges`, `settings` | Yes |
| GET | `/api/sandbox/health` | Is Real Docker switched on, and is Docker running? | Yes |
| POST | `/api/sandbox/run` | Start a run | Yes |
| GET | `/api/sandbox/{runId}` | State and results | Yes |
| GET | `/api/sandbox/{runId}/logs` | Last lines of each container | Yes |
| DELETE | `/api/sandbox/{runId}` | Stop it and remove the containers | Yes |

| Status | Meaning |
|---|---|
| 400 | Something in the request is not valid |
| 401 | Not logged in, the login has expired, or the password is wrong |
| 403 | It belongs to another user, or Real Docker is switched off |
| 404 | Not found |
| 409 | The email is taken, or you already have a run going |
| 429 | Too many runs at the same time |
| 503 | Docker is not running |

Example:

```bash
curl -X POST http://localhost:8080/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"you@example.com","password":"your-password"}'
```

## Real Docker runs

Start Docker Desktop, set `SANDBOX_ENABLED=true` and restart the backend.

> **Only switch this on for your own computer.** It lets any logged-in user start containers on the
> machine that runs this service.

What happens in a run:

1. The diagram becomes a Docker Compose file. Only fixed templates are used; names from the diagram are
   reduced to letters, digits and dashes.
2. The containers start on a network of their own. Only the entry point is reachable, from this computer only.
3. The backend sends the requests and measures them.
4. Everything is removed after 2 minutes, or when the user stops the run.

| Component | Image |
|---|---|
| API Server | `node:22-alpine`, running `src/main/resources/sandbox/mock-api.js` |
| Load Balancer, CDN | `nginx:1.27-alpine` |
| Database | `postgres:16-alpine` |
| Redis | `redis:7.4-alpine` |
| Queue, Kafka | `rabbitmq:3.13-management-alpine` (a Kafka broker needs too much memory) |

**Limits:** 12 containers, 50 users, 20 requests per user, 1 run per user and 2 in total. Each container
gets at most 1 CPU, 512 MB of memory and 128 processes.

**Clean-up after a crash:** every container has a `syssim.expires-at` label. The backend checks it when it
starts and every 30 seconds after that, so containers are removed even if the backend stopped during a run.

## Tests

```bash
./mvnw test
```

One test starts the whole application and needs a real database. It is skipped unless `DB_PASSWORD` is set.

## Where things are

```
src/main/
├── java/com/simulator/backend/
│   ├── config/       Security and CORS
│   ├── controller/   Accounts, projects, health
│   ├── service/      The logic behind them
│   ├── security/     Creating and checking login tokens
│   ├── sandbox/      Real Docker runs
│   ├── exception/    Turning errors into answers
│   ├── entity/, repository/, dto/, mapper/
└── resources/
    ├── db/migration/ Database changes, applied by Flyway in order
    └── sandbox/      The small API server used in Real Docker runs
```

To change the database, add a new `V9__what_it_does.sql` to `db/migration/`. Never edit an older one:
Flyway refuses to start when a migration it already ran has changed.

## Problems and answers

| Problem | What to do |
|---|---|
| `Could not resolve placeholder 'JWT_SECRET'` | Set the variable in the same terminal that starts the app. |
| `password authentication failed` | `DB_PASSWORD` does not match. If you have your own PostgreSQL on port 5432, the app may be reaching that one. |
| `Illegal base64 character` | `JWT_SECRET` is not valid base64. Git Bash on Windows changes values that start with `/`; use PowerShell. |
| The browser reports a CORS error | Add the address of the frontend to `CORS_ALLOWED_ORIGINS`. |
| Port 8080 is taken | Set `SERVER_PORT`, and `NEXT_PUBLIC_API_URL` in the frontend. |

## License

MIT
