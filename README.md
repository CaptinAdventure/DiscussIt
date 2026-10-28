# DiscussIt

A Discord-like chat service (web only for now). The backend is Java 21 / Spring Boot 3.5 microservices
on Kubernetes, connected through RabbitMQ, with Redis and PostgreSQL for state.

```
browser ──HTTPS──► Ingress ─┬─ /api/auth ─► auth-service   (issues RS256 JWTs)
                            ├─ /ws ───────► gateway ×N     (WebSocket edge: only validates JWTs)
                            ├─ /g/{id} ───► guild-pages ×N (public guild pages, separate pods)
                            └─ / ─────────► web            (static client, nginx)

gateway ◄──RabbitMQ──► chat-service-0..N (StatefulSet; each pod owns a shard of guilds)
                    ──► notification-service (email + web notifications for offline users)
C++ MCU (future) ◄──RabbitMQ RPC──► media-service (voice/video join/leave authorization)
```

See [docs/architecture.md](docs/architecture.md) for the design: protocol, sharding, ACLs,
notifications and the MCU contract.

## Modules

| Module | Port | Purpose |
|---|---|---|
| `common` | – | Shared library: JWT issue/verify, ACL model and evaluator, messaging contracts, Flyway schema |
| `auth-service` | 8081 | `POST /api/auth/register`, `POST /api/auth/login` → JWT |
| `gateway` | 8080 | WebSocket servers at `/ws`; validate the JWT and relay commands/events over RabbitMQ |
| `chat-service` | 8082 | Owns guilds, channels, messages, ACLs and invites; one shard per StatefulSet pod |
| `notification-service` | 8083 | Notifies mentioned users who are offline (Redis web inbox + email) |
| `guild-pages` | 8084 | Server-rendered, customizable public page for each guild at `/g/{guildId}` |
| `media-service` | 8085 | RabbitMQ request/reply endpoint for the RTC-over-WebSocket MCU |
| `web/` | 8080 | Static browser client (vanilla JS) |

## Building and testing

Requires JDK 21 and Maven 3.9+.

```bash
mvn -B verify                                           # build and test everything
mvn -B -pl chat-service -am test                         # one module plus its dependencies
```

Tests use H2 (PostgreSQL mode) and mocks, so no external services are needed.

## Running on Kubernetes

```bash
scripts/build-images.sh                    # docker build for every service (+ web)
scripts/create-k8s-secrets.sh              # JWT key pair + random DB/RabbitMQ passwords
kubectl apply -k k8s/                      # namespace "discussit"
```

Edit `k8s/config.yaml` (public URL, SMTP) and the host in `k8s/ingress.yaml` first. The bundled
Postgres, Redis and RabbitMQ manifests are single-instance and meant for development; use operators or
managed services in production.

## Running locally

Start Postgres, Redis and RabbitMQ (defaults: `localhost`, user/password `discussit` for Postgres and
`guest` for RabbitMQ). Generate a key pair and export it:

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt-private.pem
openssl pkey -in jwt-private.pem -pubout -out jwt-public.pem
export JWT_PRIVATE_KEY="$(cat jwt-private.pem)" JWT_PUBLIC_KEY="$(cat jwt-public.pem)"
mvn -B install -DskipTests
java -jar auth-service/target/auth-service-*.jar      # also: gateway, chat-service, ... (SHARD_ID=0 for chat)
```

Serve `web/` behind a reverse proxy that routes `/api/auth`, `/ws` and `/g` like the Ingress does.
