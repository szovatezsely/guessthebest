# GuessTheBest — Quiz Game

A Hungarian quiz **board game** for 1–10 players. A 5×5 grid of cards each shows a topic
and difficulty; pick one, confirm, and answer the revealed question (four options, one
correct). All questions, answers and the UI are in **Hungarian**.

Two ways to play:

- **One device** (*Egy eszköz*): everyone shares one phone or computer and takes turns.
- **Multiple devices** (*Több eszköz*): one player hosts a room, the others join with a
  4-letter code or an invite link, and everyone sees the same game on their own screen.

- **Backend:** Kotlin + [Ktor](https://ktor.io/), backed by SQLite (plain JDBC). It serves the
  question pool, and keeps the state of multi-device rooms (in memory, or in DynamoDB on AWS).
- **Frontend:** [Vue 3](https://vuejs.org/) + [Vite](https://vitejs.dev/), served by nginx in Docker.

The fastest way to run it is [with Docker](#running-with-docker-recommended).

See [Gameplay](#gameplay) for the full rules.

---

## Structure

```
guessthebest/
├── backend/                 # Ktor REST API + SQLite (stateless)
│   ├── src/main/kotlin/io/adroit/guessthebest/
│   │   ├── Application.kt        # entry point + routes
│   │   ├── Database.kt           # SQLite schema + seed loading
│   │   ├── QuestionRepository.kt # queries (meta, draw, answer check)
│   │   ├── Models.kt             # API DTOs
│   │   ├── Rooms.kt              # multi-device room model, API shapes, in-memory store
│   │   ├── RoomService.kt        # multi-device game rules (turns, scoring, host commands)
│   │   └── DynamoRoomStore.kt    # room store used on AWS Lambda
│   ├── src/test/kotlin/…         # RoomService tests
│   ├── src/main/resources/
│   │   ├── questions.json        # seed set loaded at startup (generated, see tools/)
│   │   └── logback.xml
│   └── Dockerfile           # multi-stage build (JDK build -> JRE runtime)
├── frontend/                # Vue 3 + Vite client
│   ├── src/
│   │   ├── App.vue               # mode choice: one device or multiple devices
│   │   ├── api.js                # question calls (one-device game)
│   │   ├── rooms.js              # room calls + this device's room session (multi-device game)
│   │   ├── game.js               # rules: points, board build, standings
│   │   ├── categories.js         # topic icons for small screens
│   │   ├── style.css             # styling
│   │   └── components/           # SingleGame (one device), MultiGame + MultiEntry + Lobby
│   │                             #   (multiple devices), and the shared QuizGrid,
│   │                             #   CategoryLegend, ConfirmModal, QuestionModal,
│   │                             #   Leaderboard, RankingBar, ResultScreen, …
│   ├── nginx.conf           # serves the SPA + reverse-proxies /api -> backend
│   └── Dockerfile           # multi-stage build (Vite build -> nginx)
├── tools/
│   ├── questions-source.json     # hand-authored Hungarian questions (the source)
│   └── build-questions.mjs       # validates + shuffles -> questions.json
├── deploy/aws/              # free AWS deployment (Lambda + CloudFront + DynamoDB), see below
│   ├── template.yaml             # CloudFormation stack
│   ├── run.sh                    # Lambda startup script
│   └── deploy.sh                 # build + deploy
├── docker-compose.yml       # backend + frontend services
└── README.md
```

On first launch, the questions are loaded from `questions.json` into a SQLite file
named `guessthebest.db` (created inside the `backend/` folder). If the table already
contains questions, seeding is skipped — so the "init once" behavior is automatic.

---

## Running with Docker (recommended)

Requires **Docker** with the Compose plugin. From the repo root:

```bash
docker compose up --build
```

Then open **http://localhost:8080**.

- The **frontend** (nginx) is published on port `8080` and serves the app.
- It reverse-proxies `/api/*` to the **backend** container, so everything runs from a
  single origin (no CORS, no separate ports to juggle).
- The backend seeds its SQLite database on first start; the database lives in a named
  volume (`quizdata`), so it survives restarts.
- Compose waits for the backend's healthcheck before starting the frontend.

Useful commands:

```bash
docker compose up --build -d     # run in the background
docker compose logs -f backend   # follow backend logs
docker compose down              # stop (keeps the quizdata volume)
docker compose down -v           # stop and delete the seeded database
```

> If port `8080` is already taken (e.g. by a local dev backend), stop that first or
> change the published port in `docker-compose.yml` (`"8080:80"` -> `"<host>:80"`).

---

## Running locally (without Docker)

### Prerequisites

- **JDK 17+** (the build uses the Java 17 toolchain)
- **Node.js 18+** and **npm**

The Gradle wrapper (`gradlew`) downloads the correct Gradle version automatically — a
separate Gradle installation is not required.

Run the backend and the frontend in two separate terminals.

### 1) Backend (Ktor API — `http://localhost:8080`)

```powershell
cd backend
./gradlew run
```

The first run downloads dependencies and seeds the questions. On a successful start
you'll see `Seeded 294 questions into SQLite.` in the log (only the first time).

### 2) Frontend (Vite dev server — `http://localhost:5173`)

```powershell
cd frontend
npm install   # first time only
npm run dev
```

Then open **http://localhost:5173** in your browser.

Vite proxies `/api` calls to the backend automatically (see `frontend/vite.config.js`),
so no extra CORS configuration is needed during development.

---

## Deploying to AWS (free tier)

`deploy/aws/` deploys the app to AWS services that have a permanent free allowance, so
occasional personal use costs nothing:

- **Lambda** runs the unchanged Ktor server through the
  [AWS Lambda Web Adapter](https://github.com/awslabs/aws-lambda-web-adapter) layer. The same
  function also serves the built frontend, so there is a single package to deploy.
- A **Lambda function URL** gives the function an HTTPS endpoint, and **CloudFront** sits in front
  of it: `/api/*` is never cached, the static files are cached at the edge. The app's address is
  the distribution's `https://<id>.cloudfront.net`.
- The SQLite database is rebuilt from `questions.json` in `/tmp` on every cold start (the data is
  read-only, so nothing is lost).
- Multi-device rooms live in a **DynamoDB** table with *provisioned* capacity (5 read and 5 write
  units by default: a poll reads under half a unit, and polls reaching the same function instance
  within 0.6 s share one read). Rooms are deleted by TTL 12 hours after their last move.

The free allowances are 1M requests and 400,000 GB-seconds a month for Lambda, 1 TB and 10M
requests a month for CloudFront, and 25 GB plus 25 read and 25 write capacity units for
DynamoDB. The DynamoDB allowance covers **provisioned** tables only (on-demand tables are billed
per request) and is shared by all of the account's tables in every region; the deploy script
adds up the others' capacity and stops if this stack would go past it. The one paid piece is the
S3 bucket that holds the deploy package (at most three versions of ~35 MB: a few cents a year).

Every device in a multi-device game polls the room once a second, so a one-hour game of five
players makes about 18,000 requests, well within the allowances above.

The first request after a quiet period takes a few seconds while the JVM starts; later ones are fast.

### Deploy

Requires **Docker**, **zip**, and the **AWS CLI v2**, signed in to the account to deploy to.

```bash
AWS_PROFILE=<your-profile> ./deploy/aws/deploy.sh
```

The script builds the backend and frontend with the Dockerfiles' build stages, packs them into
`deploy/aws/build/lambda.zip`, uploads it to a versioned S3 bucket
(`guessthebest-deploy-<account>-<region>`, created on first run), and deploys the CloudFormation
stack. It prints the app's URL at the end; a new CloudFront distribution can take a few minutes to
start answering. Run the same command again to deploy changes.

Optional settings (environment variables): `AWS_REGION` (default `eu-central-1`), `STACK_NAME`
(default `guessthebest`), `AWS_CLI` (default `aws`; profiles that sign in with `aws login`
need AWS CLI 2.32 or newer), and `ROOMS_RCU` / `ROOMS_WCU` (rooms table capacity, default 5 / 5).
`./deploy/aws/deploy.sh --build-only` only builds the package.

### Remove

```bash
aws cloudformation delete-stack --stack-name guessthebest
```

Then empty and delete the `guessthebest-deploy-…` bucket in the S3 console.

### Backend settings

| Variable | Default | Used for |
| -------- | ------- | -------- |
| `DB_PATH` | `guessthebest.db` (working directory) | SQLite file location; Lambda uses `/tmp/guessthebest.db` |
| `STATIC_DIR` | unset | Directory of the built frontend to serve; set only on Lambda (nginx serves it in Docker) |
| `CORS_ALLOWED_HOSTS` | unset (CORS off) | Comma-separated extra origins allowed to call the API, e.g. `localhost:5173` |
| `ROOMS_TABLE` | unset (rooms in memory) | DynamoDB table for multi-device rooms; needed when several server instances run, as on Lambda |
| `DYNAMODB_ENDPOINT` | AWS | DynamoDB endpoint override, e.g. a DynamoDB Local container for testing |

---

## API endpoints

| Method | Path | Description |
| ------ | ---- | ----------- |
| `GET`  | `/api/health` | Health check (`{"status":"ok"}`). |
| `GET`  | `/api/meta` | Topic+difficulty combos (and category/difficulty lists) used to build the board. |
| `GET`  | `/api/question?category=&difficulty=&exclude=1,2,3` | Draw one question for a cell, skipping used ids. Does **not** include the correct answer. Falls back to difficulty-only (then any) if a pool is exhausted. |
| `POST` | `/api/questions/{id}/answer` | Check an answer. Body: `{ "selectedIndex": 0-3 }`. Response: `{ "correct": true/false, "correctIndex": 0-3 }`. |
| `GET`  | `/api/questions/categories` | List of available categories. |

> The correct answer is never sent to the client alongside the questions — validation
> always happens server-side via the `POST .../answer` endpoint.

### Multi-device rooms

| Method | Path | Description |
| ------ | ---- | ----------- |
| `POST` | `/api/rooms` | Open a room. Body: `{ "name": "Kovács Anna" }`. Response: `{ playerId, token, room }`; the creator is the host. |
| `POST` | `/api/rooms/{code}/join` | Join a room, also mid-game (the newcomer goes last in the turn order). Same body and response. Joining with the name of a player who left returns that player's seat. |
| `GET`  | `/api/rooms/{code}?since=<version>` | The room (players, board, whose turn, the current question without its answer); `204` if unchanged since `version`. |
| `POST` | `/api/rooms/{code}/actions` | A move. Body: `{ "token", "type", … }` with `type` one of `pick` (`cellIndex`), `cancel`, `confirm`, `answer` (`answerIndex`), `next`; host only: `start`, `skip`, `remove` (`playerId`), `replay`; anyone: `leave`. Returns the room. |

A name can be anything from 1 to 20 characters, as long as nobody else in the room uses it
(case-insensitive). Errors come back as
`{ "error": "<Hungarian message>" }`. The token identifies a player's device and is never
included in the room.

### Example

```bash
curl "http://localhost:8080/api/meta"
curl "http://localhost:8080/api/question?category=Sport&difficulty=könnyű"
curl -X POST http://localhost:8080/api/questions/1/answer \
  -H "Content-Type: application/json" \
  -d '{"selectedIndex":1}'
```

---

## Questions data

The questions are **hand-authored** and genuinely Hungary-focused (Hungarian history,
geography, literature, culture, science & inventors, sport, and general knowledge).

The source of truth is `tools/questions-source.json`. In that file every question
lists the **correct answer first** (`correctIndex: 0`) — that's the only convention
you need to follow when adding questions:

```json
{
  "category": "Magyarország földrajza",
  "difficulty": "könnyű",
  "text": "Mi Magyarország fővárosa?",
  "answers": ["Budapest", "Debrecen", "Szeged", "Pécs"],
  "correctIndex": 0
}
```

- `category` / `difficulty` (`könnyű`, `közepes`, `nehéz`) / `text` are required.
- `answers`: exactly **4** items, the correct one first.
- `correctIndex`: keep it `0` in the source — the build step shuffles for you.

### Building `questions.json`

```powershell
# from the repo root
node tools/build-questions.mjs
```

This validates every entry (4 distinct answers, no duplicate questions, valid fields),
deterministically shuffles each question's answers so the correct one lands in a varied
position, recomputes `correctIndex`, and writes
`backend/src/main/resources/questions.json`. It prints a per-category / per-difficulty
breakdown and fails loudly if any question is malformed.

Seeding only runs when the table is empty. To reload questions after rebuilding,
delete `backend/guessthebest.db` and restart the backend.

---

## Gameplay

A board game for **1–10 players**, either hot-seat on one device or on everyone's own device.

1. **Setup** — choose a mode. *One device:* add players and name them. *Multiple devices:* the
   host opens a room and shares its code or link; everyone joins with their own name and the host
   starts the game (at least 2 players). Late arrivals can join any time and go last in the order.
2. **The board** — a 5×5 grid (25 cards). Each card shows only a **topic** and a
   **difficulty** (and its point value). The difficulty is colour-coded on the card's
   top edge: green = könnyű, amber = közepes, red = nehéz.
3. **A turn** — the current player picks any open card. A **confirmation** appears with
   the topic, difficulty and points; on accept, the question is revealed (four options).
4. **Scoring** — a correct answer awards points by difficulty (**könnyű 1, közepes 2,
   nehéz 3**) and **checks** that card (it's claimed by the player, shown with their name).
5. **Wrong answer** — the correct option is shown, then the card is **re-randomized**
   with a brand-new topic & difficulty and stays open for someone to try later.
6. **Turns rotate** after every question, regardless of the result.
7. **Standings** — a ranking strip sits on top; a leaderboard beside the grid shows
   each player's points, whose turn it is, and how many cards remain.
8. **End** — after all **25 cards** are answered correctly, the final leaderboard is
   shown with the winner, plus options to replay (same players) or start with new ones.

On small screens (600 px wide or less) the cards show a topic **icon** instead of its name, so
the whole board fits; the **i** button above the board lists which icon is which topic.

In a **multi-device** game only the player whose turn it is can pick and answer; the others
watch the same card, question and result on their screens. The host can skip the turn of a
player who doesn't respond, or remove them; if the host leaves, the next player becomes host.
If players leave until only one is left, the game ends. A device that loses its connection,
reloads, or opens the site again (in the same browser) goes straight back into its room. A player
who left (or was removed) and joins again under the same name gets their seat back: the same place
in the turn order, their points and the cards they claimed.

In the one-device game the browser owns all game state and the backend just serves questions
and verifies answers. In a multi-device game the server owns the room's state and every device
polls it once a second (less often in the lobby and on the result screen).
