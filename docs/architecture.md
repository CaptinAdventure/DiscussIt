# DiscussIt architecture

## Services

| Service | Kind | State | Talks to |
|---|---|---|---|
| auth-service | Deployment | Postgres `users` | – |
| gateway | Deployment + HPA | none (per-connection memory only) | RabbitMQ, Redis |
| chat-service | StatefulSet (1 pod = 1 shard) | Postgres (source of truth) | RabbitMQ, Redis |
| notification-service | Deployment | Redis inbox / throttle | RabbitMQ, Redis, Postgres (read), SMTP |
| guild-pages | Deployment | none | Postgres (read-only) |
| media-service | Deployment | Media-owned PostgreSQL mappings and projection | Private RabbitMQ, PostgreSQL, StreamingServer HTTPS API/callback |
| web | Deployment (nginx) | static files | – |

Services use the DiscussIt PostgreSQL deployment. `auth-service` and `chat-service` run the shared
migrations in `common/src/main/resources/db/migration`. `media-service` owns a separate schema and
migration history. Its ACL datasource remains read-only; a separate media writer role owns only the
media schema.

## Authentication

* `auth-service` hashes passwords with BCrypt and issues **RS256** JWTs
  (`iss`, `aud=discussit`, `sub=userId`, `name`, `exp`, `jti`). Only this service gets the private key.
* Gateways only get the **public key**, so they can validate tokens without calling another service.
* The browser sends the token in the first WebSocket frame (`IDENTIFY`) rather than in the URL, which
  keeps tokens out of proxy and access logs.

## WebSocket protocol (`/ws`)

Every frame is JSON. Client → server:

```json
{"type":"IDENTIFY","token":"<jwt>"}                       // must be first, within 10s
{"type":"PING"}
{"type":"<CommandType>","nonce":"7","guildId":5,"payload":{...}}
```

Server → client: `{"type":"<EventType>","nonce":"7","guildId":5,"payload":{...}}`. `nonce` echoes the
command that caused the event, if any.

| Command | Payload | Permission |
|---|---|---|
| `CREATE_GUILD` | `{name}` | – |
| `JOIN_GUILD` | `{inviteCode}` (no guildId needed) | valid invite |
| `LEAVE_GUILD` | – | member, not owner |
| `KICK_MEMBER` | `{userId}` | `KICK_MEMBERS` |
| `FETCH_GUILD` | – | member |
| `CREATE_INVITE` | – | `CREATE_INVITE` |
| `CREATE_CHANNEL` | `{name, type: TEXT\|VOICE}` | `MANAGE_CHANNELS` |
| `SEND_MESSAGE` | `{channelId, content}` | `SEND_MESSAGES` on the channel |
| `FETCH_MESSAGES` | `{channelId, before?, limit?}` | `READ_HISTORY` on the channel |
| `SET_ACL` | `{channelId?, subjectType, subjectId?, allow[], deny[]}` | `MANAGE_ACL` |
| `UPDATE_PAGE` | `{title, tagline, description, accentColor, bannerUrl, inviteCode, published}` | `MANAGE_PAGE` |
| `VOICE_CONNECT` | `{channelId}` | Current membership and `CONNECT_VOICE`; setup is returned only to this connection |
| `VOICE_RESUME` | `{channelId, resumeHandle}` | Authenticated owner, valid handle, and current voice permissions |
| `VOICE_LEAVE` | `{channelId}` | Resolves this connection's media session |
| `FETCH_VOICE_ROSTER` | `{channelId}` | Current channel visibility |

Events: `READY` (`userId`, `username`, `guildIds`, pending `notifications`), `GUILD_JOINED`,
`GUILD_LEFT`, `GUILD_STATE`, `MEMBER_JOINED`, `MEMBER_LEFT`, `CHANNEL_CREATED`, `MESSAGE_CREATED`,
`MESSAGES`, `ACL_UPDATED`, `INVITE_CREATED`, `PAGE_UPDATED`, `VOICE_STATE`, `ERROR` (`code`, `message`),
`PONG`. `VOICE_SESSION` and `VOICE_ROSTER` are direct responses, not user/guild fan-out events.

Close codes: `4001` authentication failed, `4002` identify timeout, `4008` rate limited (token bucket,
5 commands/s, burst 20). Frames are limited to 16 KB and messages to 2000 characters.

## RabbitMQ topology

| Exchange | Type | Routing keys | Consumers |
|---|---|---|---|
| `discussit.commands` | direct | `placement`, `shard.{N}` | `chat.placement` (all shards, competing); `chat.shard.{N}` (durable, single active consumer) |
| `discussit.events` | topic | `guild.{id}`, `user.{id}`, `notify.mention` | one exclusive auto-delete queue per gateway pod; `notifications.mentions` |
| `discussit.media.internal` | direct | `media.command`, `media.access.invalidate` | `media.command` and `media.access.invalidations` (media-service) |

### Event fan-out

Each gateway pod binds its own queue to `user.{id}` for every connected user and to `guild.{id}` for
every guild those users belong to. Bindings are reference-counted, so a pod only receives traffic for
users it actually serves. When a user joins a guild, the gateway binds `guild.{id}` *before* delivering
`GUILD_JOINED`; when the user leaves, it unbinds after `GUILD_LEFT`.

If not every member can see a channel, chat-service publishes that channel's events to each viewer's
`user.{id}` key instead of the guild key, so hidden channels never reach unauthorized clients.

## Guild sharding ("guilds on different servers")

* `chat-service` is a StatefulSet. The pod ordinal (`chat-service-3` → shard `3`) is the shard id, or
  set `SHARD_ID` explicitly.
* `CREATE_GUILD` goes to the competing `chat.placement` queue. Whichever shard consumes it creates the
  guild and records `guilds.shard_id`.
* The shard directory is the Redis hash `guild:shards` (guildId → shard), with `guild:invites` mapping
  invite codes to guilds and `user:{id}:guilds` listing each user's guilds. Postgres is the source of
  truth, and every shard rewrites its entries on startup.
* The gateway looks up the shard and publishes to `shard.{N}`. Shard queues are durable and use single
  active consumer, so each guild's commands are processed in order by exactly one pod. Shards also
  reject commands for guilds they don't own (`WRONG_SHARD`).
* Redis writes and RabbitMQ publishes happen only after the database transaction commits.
* Scaling up adds shards for new guilds. Scaling down strands the guilds owned by the removed shards
  until they are migrated, which is not implemented yet.

## Permissions: ACLs, not roles

Permissions are a 64-bit set (`Permission` enum): `VIEW_CHANNEL`, `SEND_MESSAGES`, `READ_HISTORY`,
`CREATE_INVITE`, `MANAGE_CHANNELS`, `MANAGE_GUILD`, `MANAGE_PAGE`, `MANAGE_ACL`, `KICK_MEMBERS`,
`CONNECT_VOICE`, `SPEAK`, `VIDEO`, `ADMINISTRATOR`.

Each ACL entry is `(scope: guild | channel, subject: EVERYONE | USER id, allow, deny)`. There are no
roles; permissions are granted directly to users or to everyone. `AclEvaluator` resolves them in this
order:

1. Non-members get nothing. The guild owner gets everything.
2. Guild-wide `EVERYONE`, then guild-wide `USER` entries.
3. If the result contains `ADMINISTRATOR`, the user gets everything.
4. Channel `EVERYONE`, then channel `USER` entries.
5. Without `VIEW_CHANNEL` on a channel, the user has no permissions on it.

Within a single entry, deny wins over allow: `perms = (perms | allow) & ~deny`. Because user entries
are applied after `EVERYONE` entries, they can override them.

To prevent privilege escalation, every bit a `SET_ACL` edit adds or removes, in either allow or deny,
must be a permission the caller holds in that scope (on the channel, for channel entries). So a
`MANAGE_ACL` holder cannot lift a deny on themselves, open a channel hidden from them, or revoke
permissions they don't hold. A user's ACL entries are deleted when they leave or are kicked.

## Notifications

Mentions use the syntax `<@userId>`. When a message mentions members who can see the channel,
chat-service publishes a `MentionNotification` to `notify.mention`. notification-service then:

1. Skips users who are online, meaning they have a gateway heartbeat in `presence:{id}` within the
   last 90 seconds.
2. Pushes a **web notification** onto the Redis list `notifications:{id}` (capped at 100, 30-day TTL).
   The gateway drains it into the next `READY`, and the client shows it with the browser Notification
   API.
3. Sends an **email** if the user has opted in (`users.email_notifications`, on by default), at most one per user every
   10 minutes. Without `SMTP_HOST` it only logs the email.

Future work: VAPID Web Push so browsers are notified even with the tab closed.

## Public guild pages

`guild-pages` runs in its own pods, separate from the WebSocket gateways, and serves `/g/{guildId}`
with Thymeleaf. Owners edit the title, tagline, description, accent colour, banner and invite through
`UPDATE_PAGE`, which chat-service validates against `GuildPageRules`. guild-pages reads published pages
with a read-only connection and validates the content again.

Responses include a strict CSP (no scripts), `nosniff` and short caching. All content is HTML-escaped,
banner URLs must use `https`, and colours must match `#rrggbb`.

## Audio/video: independent StreamingServer

DiscussIt owns user authentication, channel authorization, and the mapping from users and channels to
opaque media room and device-session identifiers. `media-service` reads current ACL data through its
read-only datasource. It writes mappings, pending operations, callback receipts, and its rebuildable
roster projection to the media-owned PostgreSQL schema.

The media service uses StreamingServer's public HTTPS API and signed HTTPS callbacks. It does not use a
StreamingServer Java SDK, shared database, Redis namespace, or internal broker contract. The private
`discussit.media.internal` exchange carries DiscussIt gateway requests and durable ACL invalidations.
It does not carry media packets.

Callback source validation fails closed until deployment config sets the sender CIDRs and, when
applicable, the exact trusted reverse-proxy CIDRs. The service uses forwarded client addresses only
when the direct peer matches the trusted-proxy list; the ingress/load balancer must safely set that
header and enforce the deployment's callback source policy.

The gateway binds each media request to its authenticated user and server-generated connection ID.
It returns `VOICE_SESSION` setup only to the requesting open WebSocket connection. It never publishes
client setup or bearer credentials to `user.{id}` or `guild.{id}`. The browser connects directly to the
configured StreamingServer WSS endpoint for signaling and binary RTP audio/video. Media packets do not
traverse the DiscussIt gateway or application RabbitMQ.

StreamingServer owns the authoritative device-session roster. DiscussIt updates its projection from
authenticated, versioned callbacks and authoritative roster snapshots. It rechecks current ACLs before
lease renewal and sends durable capability or termination operations after permission changes. A
network partition can delay remote revocation until StreamingServer's lease enforcement expires.

`VOICE_CONNECT` requires a visible voice channel, membership, and `CONNECT_VOICE`. `SPEAK` and `VIDEO`
control audio and video publishing independently; `VIDEO` applies to both camera and screen sources.
Setup is private to one browser connection. Do not send API keys, callback keys, DiscussIt JWTs, or
resume handles in broadcast events.

The direct-MCU RPC and Redis user-ID roster are obsolete and are not part of this contract. The
`SPEC.md` and `MESSAGES.md` files are StreamingServer reference material, not current DiscussIt
implementation contracts. The browser event contract is approved and implemented, but end-to-end
media behavior remains unverified until the pinned StreamingServer browser artifact is configured
and tested from the deployed DiscussIt origin.
