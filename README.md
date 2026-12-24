# System Design Simulator — Backend (`systemdesignsim`)

The backend REST API service for the System Design Simulator platform. Built with **Spring Boot 3**, **Spring Security (JWT)**, **PostgreSQL**, **Flyway**, and **Hibernate/JPA**, providing secure user authentication and architecture diagram persistence.

---

## 🚀 Features

- **Authentication & Authorization**:
  - Stateless JWT token-based authentication.
  - Secure password hashing with BCrypt.
  - User registration, login, and profile management.
- **Project & Diagram Management**:
  - Full CRUD operations for system design projects.
  - Diagram persistence supporting React Flow payload formats (nodes, edges, node properties, and canvas state).
- **Database Versioning & Migration**:
  - Flyway migration scripts managing database schema evolution from initial setup to diagram JSON persistence.
- **Dockerized Infrastructure**:
  - Pre-configured `docker-compose.yml` for instant local PostgreSQL setup.

---

## 🛠️ Tech Stack

- **Framework**: [Spring Boot 4 / Spring Framework](https://spring.io/projects/spring-boot)
- **Security**: Spring Security & JJWT (`io.jsonwebtoken`)
- **Database**: PostgreSQL 15+
- **ORM / Persistence**: Spring Data JPA / Hibernate
- **Migrations**: Flyway
- **Build Tool**: Maven (`mvnw` wrapper included)
- **Language**: Java 17

---

## 🏁 Getting Started

### Prerequisites

- Java 17 or higher
- Docker & Docker Compose (for PostgreSQL)

### 1. Start Database Container

Start the PostgreSQL service using Docker Compose:

```bash
docker compose up -d
```

This spins up PostgreSQL on port `5432` with database `sysdesignlab`.

### 2. Configure Database Connection (Optional)

Database connection settings can be adjusted in `src/main/resources/application.properties`:

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/sysdesignlab
spring.datasource.username=postgres
spring.datasource.password=root
```

### 3. Run the Backend Service

Using the Maven wrapper:

```bash
# Windows
.\mvnw.cmd spring-boot:run

# Linux / macOS
./mvnw spring-boot:run
```

The application starts on `http://localhost:8080`.

---

## 📡 API Endpoints Overview

| Method | Endpoint | Description | Auth Required |
|---|---|---|---|
| `POST` | `/auth/register` | Register new user | No |
| `POST` | `/auth/login` | Login and obtain JWT token | No |
| `GET` | `/me` | Get current user profile | Yes (Bearer Token) |
| `GET` | `/api/projects` | List all user projects | Yes |
| `POST` | `/api/projects` | Create a new project | Yes |
| `GET` | `/api/projects/{id}` | Get project and diagram details | Yes |
| `PUT` | `/api/projects/{id}` | Update project metadata / diagram | Yes |
| `DELETE` | `/api/projects/{id}` | Delete a project | Yes |
| `GET` / `PUT` | `/api/projects/{id}/diagram` | Load or save the diagram | Yes |
| `POST` | `/api/sandbox/run` | Run the design as Docker containers (needs `SANDBOX_ENABLED=true`) | Yes |
| `GET` | `/health` | Health check endpoint | No |

---

## 📁 Project Structure

```
src/
├── main/
│   ├── java/com/simulator/backend/
│   │   ├── config/          # Security and CORS configurations
│   │   ├── controller/      # REST API controllers (Auth, Project, User)
│   │   ├── dto/             # Request & Response Data Transfer Objects
│   │   ├── entity/          # JPA Entities (User, Project)
│   │   ├── mapper/          # Entity to DTO mappers
│   │   ├── repository/      # Spring Data JPA repositories
│   │   ├── security/        # JWT filter, token provider, user details service
│   │   ├── service/         # Business logic layer
│   │   └── BackendApplication.java
│   └── resources/
│       ├── db/migration/    # Flyway SQL migration scripts (V1 - V7)
│       └── application.properties
└── test/                    # Unit and integration tests
```

---

## 📄 License

MIT
