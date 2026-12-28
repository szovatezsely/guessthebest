package io.adroit.guessthebest

import java.security.SecureRandom
import java.util.Base64
import kotlin.random.Random

/**
 * The rules of a multi-device game. They mirror the single-device game in frontend/src/App.vue and
 * game.js: 25 cards, 1/2/3 points by difficulty, a correct answer claims the card, a wrong one gives
 * the card a new topic, turns rotate after every question, and the game ends when all 25 are claimed.
 *
 * Every change is a read-modify-write of the whole room with a version check, retried on conflict.
 */
class RoomService(
    private val store: RoomStore,
    private val questions: QuestionSource,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val random: Random = Random.Default,
) {
    companion object {
        const val BOARD_SIZE = 25
        const val MAX_ACTIVE_PLAYERS = 10
        const val MIN_PLAYERS_TO_START = 2
        const val ROOM_TTL_SECONDS = 12 * 60 * 60L
        private const val MAX_PLAYER_RECORDS = 30
        private const val MAX_ATTEMPTS = 8
        private const val CODE_LENGTH = 4
        private const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ" // no I or O, which look like 1 and 0
        private val POINTS = mapOf("könnyű" to 1, "közepes" to 2, "nehéz" to 3)
        private val CODE_PATTERN = Regex("^[A-Z]{$CODE_LENGTH}$")

        const val MAX_NAME_LENGTH = 20

        fun pointsFor(difficulty: String) = POINTS[difficulty] ?: 1
    }

    private val secureRandom = SecureRandom()
    private val combos by lazy { questions.meta().combos }

    fun create(name: String): JoinResponse {
        val cleanName = validateName(name, emptyList())
        repeat(MAX_ATTEMPTS) {
            val host = newPlayer(cleanName)
            val room = Room(
                code = newCode(),
                version = 1,
                hostId = host.id,
                players = listOf(host),
                expiresAt = now() + ROOM_TTL_SECONDS,
            )
            if (store.create(room)) return JoinResponse(host.id, host.token, room.view())
        }
        throw IllegalStateException("No free room code after $MAX_ATTEMPTS attempts")
    }

    /**
     * Joins at any time; during a game the newcomer takes their turns after everyone else.
     * Someone who left this game (or was removed) and joins again under the same name gets their
     * seat back: the same place in the turn order, their score and the cards they claimed.
     */
    fun join(code: String, name: String): JoinResponse {
        lateinit var joined: RoomPlayer
        val room = mutate(code) { room ->
            val active = room.players.filter { it.active }
            val cleanName = validateName(name, active)
            if (active.size >= MAX_ACTIVE_PLAYERS) {
                fail(409, "A szoba megtelt (legfeljebb $MAX_ACTIVE_PLAYERS játékos lehet benne).")
            }
            val seat = room.players.indexOfFirst { !it.active && it.name.equals(cleanName, ignoreCase = true) }
            if (seat >= 0) {
                // The same token as before, so a device that still has it (e.g. a phone that was
                // offline while the host removed it) keeps working too.
                joined = room.players[seat].copy(active = true)
                room.copy(players = room.players.replaced(seat, joined))
            } else {
                if (room.players.size >= MAX_PLAYER_RECORDS) {
                    fail(409, "A szoba megtelt (legfeljebb $MAX_ACTIVE_PLAYERS játékos lehet benne).")
                }
                joined = newPlayer(cleanName)
                room.copy(players = room.players + joined)
            }
        }
        return JoinResponse(joined.id, joined.token, room.view())
    }

    fun get(code: String): RoomView = load(normalizeCode(code), consistent = false).view()

    fun act(code: String, request: ActionRequest): RoomView = mutate(code) { room ->
        val me = room.players.firstOrNull { it.token == request.token && it.active }
            ?: fail(403, "Nem vagy tagja ennek a szobának.")
        when (request.type) {
            "start" -> start(room, me)
            "pick" -> pick(room, me, request.cellIndex)
            "cancel" -> cancel(room, me)
            "confirm" -> confirm(room, me)
            "answer" -> answer(room, me, request.answerIndex)
            "next" -> next(room, me)
            "skip" -> skip(room, me)
            "replay" -> replay(room, me)
            "leave" -> removePlayer(room, me.id)
            "remove" -> remove(room, me, request.playerId)
            else -> fail(400, "Ismeretlen művelet.")
        }
    }.view()

    // ---- actions ----

    private fun start(room: Room, me: RoomPlayer): Room {
        requireHost(room, me, "Csak a házigazda indíthatja el a játékot.")
        if (room.status != RoomStatus.LOBBY) fail(409, "A játék már elindult.")
        return newGame(room)
    }

    private fun replay(room: Room, me: RoomPlayer): Room {
        requireHost(room, me, "Csak a házigazda indíthat új játékot.")
        if (room.status != RoomStatus.FINISHED) fail(409, "A játék még tart.")
        // Players who left are dropped now: the new board has no cards claimed by them.
        return newGame(room.copy(players = room.players.filter { it.active }))
    }

    private fun newGame(room: Room): Room {
        val players = room.players.map { it.copy(score = 0) }
        if (players.count { it.active } < MIN_PLAYERS_TO_START) {
            fail(409, "Legalább $MIN_PLAYERS_TO_START játékos kell a kezdéshez.")
        }
        return room.copy(
            status = RoomStatus.PLAYING,
            players = players,
            board = List(BOARD_SIZE) { randomCell() },
            usedQuestionIds = emptyList(),
            currentIndex = players.indexOfFirst { it.active },
            turn = null,
            endedEarly = false,
        )
    }

    private fun pick(room: Room, me: RoomPlayer, cellIndex: Int?): Room {
        requireTurn(room, me)
        if (room.turn != null) fail(409, "Már választottál mezőt.")
        if (cellIndex == null || cellIndex !in room.board.indices) fail(400, "Érvénytelen mező.")
        if (room.board[cellIndex].status == "done") fail(409, "Ez a mező már ki van pipálva.")
        return room.copy(turn = Turn(cellIndex, TurnStage.CONFIRM))
    }

    private fun cancel(room: Room, me: RoomPlayer): Room {
        requireTurn(room, me)
        if (room.turn?.stage != TurnStage.CONFIRM) fail(409, "Most már nem lehet visszalépni.")
        return room.copy(turn = null)
    }

    private fun confirm(room: Room, me: RoomPlayer): Room {
        requireTurn(room, me)
        val turn = room.turn
        if (turn?.stage != TurnStage.CONFIRM) fail(409, "Előbb válassz egy mezőt.")
        val cell = room.board[turn.cellIndex]
        val question = questions.drawQuestion(cell.category, cell.difficulty, room.usedQuestionIds.toSet())
            ?: fail(503, "Nem sikerült kérdést húzni, próbáld újra.")
        // The draw can fall back to another topic; keep the card truthful to what was drawn.
        val board = room.board.replaced(turn.cellIndex, cell.copy(category = question.category, difficulty = question.difficulty))
        return room.copy(board = board, turn = turn.copy(stage = TurnStage.QUESTION, question = question))
    }

    private fun answer(room: Room, me: RoomPlayer, answerIndex: Int?): Room {
        requireTurn(room, me)
        val turn = room.turn
        val question = turn?.question
        if (turn?.stage != TurnStage.QUESTION || question == null) fail(409, "Most nincs megválaszolandó kérdés.")
        if (answerIndex == null || answerIndex !in question.answers.indices) fail(400, "Érvénytelen válasz.")
        val result = questions.checkAnswer(question.id, answerIndex) ?: fail(404, "Ismeretlen kérdés.")

        var players = room.players
        var board = room.board
        if (result.correct) {
            val cell = board[turn.cellIndex]
            players = players.replaced(room.currentIndex, me.copy(score = me.score + pointsFor(cell.difficulty)))
            board = board.replaced(turn.cellIndex, cell.copy(status = "done", doneBy = room.currentIndex))
        }
        return room.copy(
            players = players,
            board = board,
            usedQuestionIds = room.usedQuestionIds + question.id,
            turn = turn.copy(
                stage = TurnStage.RESULT,
                selectedIndex = answerIndex,
                correctIndex = result.correctIndex,
                correct = result.correct,
            ),
        )
    }

    /** The current player moves on after seeing the result; the host may do it for them. */
    private fun next(room: Room, me: RoomPlayer): Room {
        if (!isCurrent(room, me) && room.hostId != me.id) fail(409, "Most nem te következel.")
        if (room.turn?.stage != TurnStage.RESULT) fail(409, "Még nincs eredmény.")
        return endTurn(room)
    }

    /** The host passes the turn of a player who isn't responding. */
    private fun skip(room: Room, me: RoomPlayer): Room {
        requireHost(room, me, "Csak a házigazda hagyhat ki kört.")
        if (room.status != RoomStatus.PLAYING) fail(409, "Most nincs kör, amit ki lehetne hagyni.")
        return endTurn(room)
    }

    private fun remove(room: Room, me: RoomPlayer, playerId: String?): Room {
        requireHost(room, me, "Csak a házigazda távolíthat el játékost.")
        if (playerId == null || playerId == me.id) fail(400, "Érvénytelen játékos.")
        if (room.players.none { it.id == playerId && it.active }) fail(404, "Nincs ilyen játékos.")
        return removePlayer(room, playerId)
    }

    /**
     * Takes a player out of the game. In the lobby they are simply dropped. Once a game has started,
     * they stay in the standings (cards remember who claimed them by position) but no longer get turns,
     * and if fewer than two players remain, the game ends.
     */
    private fun removePlayer(room: Room, playerId: String): Room {
        val index = room.players.indexOfFirst { it.id == playerId }
        var updated = if (room.status == RoomStatus.LOBBY) {
            room.copy(players = room.players.filterNot { it.id == playerId })
        } else {
            room.copy(players = room.players.replaced(index, room.players[index].copy(active = false)))
        }
        if (updated.hostId == playerId) {
            updated = updated.copy(hostId = updated.players.firstOrNull { it.active }?.id ?: playerId)
        }
        if (room.status == RoomStatus.PLAYING && room.currentIndex == index) updated = endTurn(updated)
        if (updated.status == RoomStatus.PLAYING && updated.players.count { it.active } < MIN_PLAYERS_TO_START) {
            updated = updated.copy(status = RoomStatus.FINISHED, turn = null, endedEarly = true)
        }
        return updated
    }

    /** Finishes the current turn (whatever stage it is in) and passes it to the next active player. */
    private fun endTurn(room: Room): Room {
        var board = room.board
        var used = room.usedQuestionIds
        room.turn?.let { turn ->
            // A wrong answer gives the card a new topic & difficulty for whoever picks it next.
            if (turn.stage == TurnStage.RESULT && turn.correct == false) board = board.replaced(turn.cellIndex, randomCell())
            // A revealed but unanswered question is used up, so it isn't drawn again.
            if (turn.stage == TurnStage.QUESTION && turn.question != null) used = used + turn.question.id
        }
        val afterTurn = room.copy(board = board, usedQuestionIds = used, turn = null)
        if (board.all { it.status == "done" }) return afterTurn.copy(status = RoomStatus.FINISHED)
        return afterTurn.copy(currentIndex = nextActiveIndex(room))
    }

    // ---- helpers ----

    private fun mutate(code: String, change: (Room) -> Room): Room {
        val key = normalizeCode(code)
        repeat(MAX_ATTEMPTS) {
            val current = load(key, consistent = true)
            val updated = change(current).copy(version = current.version + 1, expiresAt = now() + ROOM_TTL_SECONDS)
            if (store.replace(updated, expectedVersion = current.version)) return updated
        }
        fail(409, "Túl sokan léptek egyszerre, próbáld újra.")
    }

    private fun load(code: String, consistent: Boolean): Room {
        val room = store.get(code, consistent)
        if (room == null || room.expiresAt < now()) fail(404, "Nincs ilyen szoba. Ellenőrizd a kódot!")
        return room
    }

    private fun normalizeCode(code: String): String {
        val normalized = code.trim().uppercase()
        if (!CODE_PATTERN.matches(normalized)) fail(404, "Nincs ilyen szoba. Ellenőrizd a kódot!")
        return normalized
    }

    private fun isCurrent(room: Room, me: RoomPlayer) = room.players.getOrNull(room.currentIndex)?.id == me.id

    private fun requireTurn(room: Room, me: RoomPlayer) {
        if (room.status != RoomStatus.PLAYING) fail(409, "A játék nem fut.")
        if (!isCurrent(room, me)) fail(409, "Most nem te következel.")
    }

    private fun requireHost(room: Room, me: RoomPlayer, message: String) {
        if (room.hostId != me.id) fail(403, message)
    }

    private fun nextActiveIndex(room: Room): Int {
        val n = room.players.size
        for (step in 1..n) {
            val i = (room.currentIndex + step) % n
            if (room.players[i].active) return i
        }
        return room.currentIndex
    }

    private fun randomCell(): BoardCell = combos.random(random).let { BoardCell(it.category, it.difficulty) }

    private fun newPlayer(name: String) = RoomPlayer(id = randomToken(9), name = name, token = randomToken(18))

    private fun randomToken(bytes: Int): String =
        ByteArray(bytes).also { secureRandom.nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun newCode(): String = String(CharArray(CODE_LENGTH) { CODE_ALPHABET[secureRandom.nextInt(CODE_ALPHABET.length)] })

    /** Any non-empty name nobody else in the room uses; returns it tidied up. */
    private fun validateName(raw: String, others: List<RoomPlayer>): String {
        val name = raw.filterNot { it.isISOControl() }.trim().replace(Regex("\\s+"), " ")
        if (name.isEmpty()) fail(400, "Add meg a neved!")
        if (name.length > MAX_NAME_LENGTH) fail(400, "A név legfeljebb $MAX_NAME_LENGTH karakter lehet.")
        if (others.any { it.name.equals(name, ignoreCase = true) }) fail(409, "Ez a név már foglalt ebben a szobában.")
        return name
    }

    private fun fail(status: Int, message: String): Nothing = throw RoomException(status, message)

    private fun <T> List<T>.replaced(index: Int, value: T): List<T> = toMutableList().also { it[index] = value }
}
