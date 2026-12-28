package io.adroit.guessthebest

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json
import java.io.File

fun main() {
    Database.init()
    embeddedServer(Netty, port = 8080, host = "0.0.0.0", module = Application::module).start(wait = true)
}

fun Application.module() {
    install(ContentNegotiation) {
        json(Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true })
    }
    // The app and the API share one origin everywhere (Vite proxy, nginx, CloudFront), so CORS is
    // only needed for extra origins listed in CORS_ALLOWED_HOSTS, e.g. "localhost:5173,example.com".
    val corsHosts = System.getenv("CORS_ALLOWED_HOSTS")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    if (corsHosts.isNotEmpty()) {
        install(CORS) {
            corsHosts.forEach { allowHost(it, schemes = listOf("http", "https")) }
            allowHeader(HttpHeaders.ContentType)
            allowMethod(HttpMethod.Get)
            allowMethod(HttpMethod.Post)
        }
    }
    install(CallLogging) {
        // Devices in a multi-device game poll their room every second; logging each poll would drown the rest.
        filter { call -> !(call.request.httpMethod == HttpMethod.Get && call.request.path().startsWith("/api/rooms/")) }
    }
    install(StatusPages) {
        exception<RoomException> { call, cause ->
            call.respond(HttpStatusCode.fromValue(cause.status), mapOf("error" to cause.message))
        }
        exception<BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Hibás kérés."))
        }
        exception<Throwable> { call, cause ->
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to (cause.message ?: "internal error")))
        }
    }

    val repo = QuestionRepository()

    // Rooms of multi-device games: in DynamoDB on AWS Lambda (ROOMS_TABLE), in memory otherwise.
    // Created on first use, so the single-device game never pays for the AWS SDK's start-up.
    val rooms by lazy {
        val store = System.getenv("ROOMS_TABLE")?.takeIf { it.isNotBlank() }?.let(::DynamoRoomStore) ?: InMemoryRoomStore()
        RoomService(store, repo)
    }

    routing {
        route("/api/rooms") {
            // POST /api/rooms  body: { "name": "Anna" } -> the host's identity and the new room
            post {
                call.respond(rooms.create(call.receive<JoinRequest>().name))
            }

            // GET /api/rooms/{code}?since=<version> -> the room, or 204 if it hasn't changed since that version
            get("/{code}") {
                val room = rooms.get(call.parameters["code"].orEmpty())
                if (call.request.queryParameters["since"]?.toLongOrNull() == room.version) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.respond(room)
                }
            }

            // POST /api/rooms/{code}/join  body: { "name": "Béla" }
            post("/{code}/join") {
                call.respond(rooms.join(call.parameters["code"].orEmpty(), call.receive<JoinRequest>().name))
            }

            // POST /api/rooms/{code}/actions  body: { "token": "...", "type": "pick", "cellIndex": 7 }
            post("/{code}/actions") {
                call.respond(rooms.act(call.parameters["code"].orEmpty(), call.receive<ActionRequest>()))
            }
        }

        get("/api/health") {
            call.respond(mapOf("status" to "ok"))
        }

        // GET /api/questions?count=10 -> random questions (no correct answer revealed)
        get("/api/questions") {
            val count = call.request.queryParameters["count"]?.toIntOrNull() ?: 10
            call.respond(repo.randomQuestions(count))
        }

        get("/api/questions/categories") {
            call.respond(repo.categories())
        }

        // GET /api/meta -> topic+difficulty combos the client builds the 5x5 board from
        get("/api/meta") {
            call.respond(repo.meta())
        }

        // GET /api/question?category=..&difficulty=..&exclude=1,2,3 -> one question (no answer)
        get("/api/question") {
            val category = call.request.queryParameters["category"]
            val difficulty = call.request.queryParameters["difficulty"]
            val exclude = call.request.queryParameters["exclude"]
                ?.split(",")
                ?.mapNotNull { it.trim().toIntOrNull() }
                ?.toSet()
                ?: emptySet()
            val question = repo.drawQuestion(category, difficulty, exclude)
            if (question == null) {
                call.respond(HttpStatusCode.NotFound, mapOf("error" to "no question available"))
                return@get
            }
            call.respond(question)
        }

        // POST /api/questions/{id}/answer  body: { "selectedIndex": 2 }
        post("/api/questions/{id}/answer") {
            val id = call.parameters["id"]?.toIntOrNull()
            if (id == null) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid question id"))
                return@post
            }
            val req = call.receive<AnswerRequest>()
            val result = repo.checkAnswer(id, req.selectedIndex)
            if (result == null) {
                call.respond(HttpStatusCode.NotFound, mapOf("error" to "question not found"))
                return@post
            }
            call.respond(result)
        }

        // The AWS Lambda package also serves the built frontend (STATIC_DIR); in Docker nginx does it.
        // Vite's hashed files under assets/ never change, so they can be cached for a year; everything
        // else (index.html, the SPA fallback) is revalidated so a new deploy shows up immediately.
        System.getenv("STATIC_DIR")?.let { dir ->
            staticFiles("/", File(dir)) {
                default("index.html")
                cacheControl { file ->
                    if (file.parentFile?.name == "assets") {
                        listOf(CacheControl.MaxAge(maxAgeSeconds = 31_536_000, visibility = CacheControl.Visibility.Public))
                    } else {
                        listOf(CacheControl.NoCache(null))
                    }
                }
            }
        }
    }
}
