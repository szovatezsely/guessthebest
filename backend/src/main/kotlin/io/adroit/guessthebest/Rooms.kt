package io.adroit.guessthebest

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Multi-device games ("rooms"). The single-device game keeps all of its state in the browser;
 * a room's state lives on the server instead, so every player's device can show the same game.
 * Devices poll GET /api/rooms/{code} and send their moves to POST /api/rooms/{code}/actions.
 */

@Serializable
enum class RoomStatus {
    @SerialName("lobby") LOBBY,
    @SerialName("playing") PLAYING,
    @SerialName("finished") FINISHED,
}

/** Where the current player is within their turn: choosing to reveal, answering, or seeing the result. */
@Serializable
enum class TurnStage {
    @SerialName("confirm") CONFIRM,
    @SerialName("question") QUESTION,
    @SerialName("result") RESULT,
}

/** One board card; the same shape the single-device board uses, so the UI components can be shared. */
@Serializable
data class BoardCell(
    val category: String,
    val difficulty: String,
    val status: String = "open", // "open" | "done"
    val doneBy: Int? = null, // index into the room's players
)

/** A player as stored; [token] proves a device's identity and is never sent to other players. */
@Serializable
data class RoomPlayer(
    val id: String,
    val name: String,
    val token: String,
    val score: Int = 0,
    val active: Boolean = true, // false once the player left or was removed; their turns are skipped
)

@Serializable
data class Turn(
    val cellIndex: Int,
    val stage: TurnStage,
    val question: QuestionDto? = null, // never includes the correct answer
    val selectedIndex: Int? = null,
    val correctIndex: Int? = null, // revealed only in the RESULT stage
    val correct: Boolean? = null,
)

@Serializable
data class Room(
    val code: String,
    val version: Long,
    val hostId: String,
    val players: List<RoomPlayer>,
    val expiresAt: Long, // epoch seconds; also the DynamoDB TTL attribute
    val status: RoomStatus = RoomStatus.LOBBY,
    val currentIndex: Int = 0,
    val board: List<BoardCell> = emptyList(),
    val usedQuestionIds: List<Int> = emptyList(),
    val turn: Turn? = null,
    val endedEarly: Boolean = false, // finished because players left, not because the board was cleared
)

// ---- API shapes ----

@Serializable
data class PlayerView(val id: String, val name: String, val score: Int, val active: Boolean)

@Serializable
data class RoomView(
    val code: String,
    val version: Long,
    val status: RoomStatus,
    val hostId: String,
    val players: List<PlayerView>,
    val currentIndex: Int,
    val board: List<BoardCell>,
    val turn: Turn?,
    val remaining: Int,
    val endedEarly: Boolean,
)

@Serializable
data class JoinRequest(val name: String)

@Serializable
data class JoinResponse(val playerId: String, val token: String, val room: RoomView)

@Serializable
data class ActionRequest(
    val token: String,
    val type: String, // start | pick | cancel | confirm | answer | next | skip | replay | leave | remove
    val cellIndex: Int? = null,
    val answerIndex: Int? = null,
    val playerId: String? = null,
)

fun Room.view() = RoomView(
    code = code,
    version = version,
    status = status,
    hostId = hostId,
    players = players.map { PlayerView(it.id, it.name, it.score, it.active) },
    currentIndex = currentIndex,
    board = board,
    turn = turn,
    remaining = board.count { it.status != "done" },
    endedEarly = endedEarly,
)

/** A refused request; [message] is shown to the player, so it is in Hungarian. */
class RoomException(val status: Int, message: String) : RuntimeException(message)

/** Persistence for rooms. Writes are compare-and-set on [Room.version], so concurrent moves can't overwrite each other. */
interface RoomStore {
    /** [consistent] asks for the latest write; polling can do without it. */
    fun get(code: String, consistent: Boolean = false): Room?

    /** Stores a new room; false if the code is already in use by a room that hasn't expired. */
    fun create(room: Room): Boolean

    /** Replaces the room if its stored version is still [expectedVersion]. */
    fun replace(room: Room, expectedVersion: Long): Boolean
}

/** Store for a single server process (local runs and Docker). */
class InMemoryRoomStore(private val now: () -> Long = { System.currentTimeMillis() / 1000 }) : RoomStore {
    private val rooms = HashMap<String, Room>()

    @Synchronized
    override fun get(code: String, consistent: Boolean): Room? = rooms[code]

    @Synchronized
    override fun create(room: Room): Boolean {
        val t = now()
        rooms.values.removeIf { it.expiresAt < t }
        if (rooms.containsKey(room.code)) return false
        rooms[room.code] = room
        return true
    }

    @Synchronized
    override fun replace(room: Room, expectedVersion: Long): Boolean {
        if (rooms[room.code]?.version != expectedVersion) return false
        rooms[room.code] = room
        return true
    }
}
