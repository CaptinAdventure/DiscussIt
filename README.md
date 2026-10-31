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
gateway ◄──private RabbitMQ request/reply──► media-service ──HTTPS──► independent StreamingServer
browser ──direct WSS/RTP──► StreamingServer
```

See [docs/architecture.md](docs/architecture.md) for the protocol, sharding, access-control lists
(ACLs), notifications, and independent audio/video integration.

## Modules

| Module | Port | Purpose |
|---|---|---|
| `common` | – | Shared library: JWT issue/verify, ACL model and evaluator, messaging contracts, Flyway schema |
| `auth-service` | 8081 | `POST /api/auth/register`, `POST /api/auth/login` → JWT |
| `gateway` | 8080 | WebSocket servers at `/ws`; validate the JWT and relay commands/events over RabbitMQ |
| `chat-service` | 8082 | Owns guilds, channels, messages, ACLs and invites; one shard per StatefulSet pod |
| `notification-service` | 8083 | Notifies mentioned users who are offline (Redis web inbox + email) |
| `guild-pages` | 8084 | Server-rendered, customizable public page for each guild at `/g/{guildId}` |
| `media-service` | 8085 | Voice authorization, durable session mappings, callbacks, and direct API integration |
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

## Independent media service

DiscussIt media integration uses StreamingServer's public HTTPS API and signed HTTPS callbacks. It
does not use a Java SDK or share database, Redis, or internal broker state with StreamingServer.
Configure `STREAMING_SERVER_API_URL`, `STREAMING_SERVER_MEDIA_ORIGIN`,
`STREAMING_SERVER_TENANT_ID`, `STREAMING_SERVER_CALLBACK_CIDRS`, and
`STREAMING_SERVER_CALLBACK_TRUSTED_PROXY_CIDRS` in `k8s/config.yaml`.
Set `STREAMING_SERVER_MEDIA_ORIGIN` and `STREAMING_SERVER_CLIENT_ORIGIN` in `k8s/config.yaml` to
the approved media and immutable artifact origins. Set the exact immutable registration-module URL,
its SHA-384 integrity value, and the same artifact origin in `k8s/web-media-config.yaml`
(`artifactUrl`, `artifactIntegrity`, and `artifactOrigin`). Keep `web/media-config.json` aligned
when serving the client outside Kubernetes. The client fails closed while these values are blank.
Callback source CIDRs and trusted proxy CIDRs are blank by default, so callback requests fail closed
until an operator configures both for the deployment. Set `STREAMING_SERVER_CALLBACK_CIDRS` to the
actual callback sender ranges. Set `STREAMING_SERVER_CALLBACK_TRUSTED_PROXY_CIDRS` to the exact
reverse-proxy peer ranges seen by `media-service`. The application uses `X-Forwarded-For` only when
the direct peer is in that trusted-proxy list, and resolves a proxy chain from the nearest peer.
Configure the ingress or load balancer to enforce the same callback sender policy and to append or
overwrite forwarded-address headers safely. Do not trust forwarded headers from unlisted peers.
Supply the actual HTTPS/WSS origins, callback source policy, and TLS configuration for the
deployment; do not use placeholder or loopback ranges.

Keep values for `STREAMING_SERVER_API_KEY` and `STREAMING_SERVER_CALLBACK_KEYS_JSON` in the
`discussit-secrets` Secret. The media ACL database role is read-only. The separate
`discussit_media_writer` role owns the `discussit_media` schema and its migration history. Run
`scripts/create-k8s-secrets.sh` to create the local secret object, then configure the operator-owned
StreamingServer credentials and callback keys through the approved secret-management path. Do not
put secret values in manifests or source control.

The browser must connect directly to StreamingServer for media. Media packets do not traverse the
DiscussIt WebSocket gateway or application RabbitMQ. `docs/architecture.md` describes the service
boundary and per-connection setup rules. The approved browser contract is implemented, but actual
artifact loading and the two-browser media path remain unverified until the pinned StreamingServer
browser artifact is configured and tested from the deployed DiscussIt origin.

`SPEC.md` and `MESSAGES.md` are StreamingServer reference material. They are not current DiscussIt
implementation contracts.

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
