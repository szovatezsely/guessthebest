package io.adroit.guessthebest

import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Question pool where answer 0 is always the correct one. */
private class FakeQuestions : QuestionSource {
    private var nextId = 1
    private val combos = listOf("Sport", "Természet").flatMap { c ->
        listOf("könnyű", "közepes", "nehéz").map { Cell(c, it) }
    }

    override fun meta() = Meta(combos, listOf("Sport", "Természet"), listOf("könnyű", "közepes", "nehéz"))

    override fun drawQuestion(category: String?, difficulty: String?, exclude: Set<Int>): QuestionDto {
        var id = nextId++
        while (id in exclude) id = nextId++
        return QuestionDto(id, category!!, difficulty!!, "Kérdés $id?", listOf("Jó", "Rossz 1", "Rossz 2", "Rossz 3"))
    }

    override fun checkAnswer(id: Int, selectedIndex: Int) = AnswerResult(correct = selectedIndex == 0, correctIndex = 0)
}

class RoomServiceTest {
    private var clock = 1_000_000L
    private val store = InMemoryRoomStore { clock }
    private val service = RoomService(store, FakeQuestions(), now = { clock }, random = Random(42))

    private fun act(code: String, who: JoinResponse, type: String, cell: Int? = null, answer: Int? = null, player: String? = null) =
        service.act(code, ActionRequest(who.token, type, cellIndex = cell, answerIndex = answer, playerId = player))

    private fun status(block: () -> Unit): Int = assertFailsWith<RoomException> { block() }.status

    private fun twoPlayerGame(): Triple<String, JoinResponse, JoinResponse> {
        val host = service.create("Anna")
        val code = host.room.code
        val guest = service.join(code, "Béla")
        act(code, host, "start")
        return Triple(code, host, guest)
    }

    /** Plays the current player's turn on the first open card; answer 0 is correct. */
    private fun playTurn(code: String, who: JoinResponse, answer: Int): RoomView {
        val cell = service.get(code).board.indexOfFirst { it.status == "open" }
        act(code, who, "pick", cell = cell)
        act(code, who, "confirm")
        act(code, who, "answer", answer = answer)
        return act(code, who, "next")
    }

    @Test
    fun `any non-empty name works if nobody else in the room uses it`() {
        assertEquals(400, status { service.create("   ") })
        assertEquals(400, status { service.create("x".repeat(RoomService.MAX_NAME_LENGTH + 1)) })
        val host = service.create("  Kovács   Éva ")
        assertEquals("Kovács Éva", host.room.players.single().name)
        assertEquals(409, status { service.join(host.room.code, "kovács éva") })
        assertEquals("A", service.join(host.room.code, "A").room.players.last().name)
        assertEquals("3. játékos", service.join(host.room.code, "3. játékos").room.players.last().name)
    }

    @Test
    fun `codes are case-insensitive and unknown or expired rooms are not found`() {
        val host = service.create("Anna")
        assertEquals(host.room.code, service.join(host.room.code.lowercase(), "Béla").room.code)
        assertEquals(404, status { service.get("ZZZZ") })
        assertEquals(404, status { service.get("not a code") })
        clock += RoomService.ROOM_TTL_SECONDS + 1
        assertEquals(404, status { service.get(host.room.code) })
    }

    @Test
    fun `only the host starts, and only with at least two players`() {
        val host = service.create("Anna")
        val code = host.room.code
        assertEquals(409, status { act(code, host, "start") })
        val guest = service.join(code, "Béla")
        assertEquals(403, status { act(code, guest, "start") })
        val room = act(code, host, "start")
        assertEquals(RoomStatus.PLAYING, room.status)
        assertEquals(RoomService.BOARD_SIZE, room.board.size)
        assertEquals(0, room.currentIndex)
    }

    @Test
    fun `a correct answer scores and claims the card, then the turn passes`() {
        val (code, host, guest) = twoPlayerGame()
        assertEquals(409, status { act(code, guest, "pick", cell = 0) })

        val picked = act(code, host, "pick", cell = 3)
        assertEquals(TurnStage.CONFIRM, picked.turn?.stage)
        val asked = act(code, host, "confirm")
        assertEquals(TurnStage.QUESTION, asked.turn?.stage)
        assertNull(asked.turn?.correctIndex, "the answer must not be revealed before answering")

        val answered = act(code, host, "answer", answer = 0)
        val difficulty = answered.board[3].difficulty
        assertEquals(TurnStage.RESULT, answered.turn?.stage)
        assertEquals(true, answered.turn?.correct)
        assertEquals("done", answered.board[3].status)
        assertEquals(0, answered.board[3].doneBy)
        assertEquals(RoomService.pointsFor(difficulty), answered.players[0].score)

        val next = act(code, host, "next")
        assertNull(next.turn)
        assertEquals(1, next.currentIndex)
        assertEquals(409, status { act(code, host, "pick", cell = 0) })
        assertEquals(409, status { act(code, guest, "pick", cell = 3) }) // already claimed
    }

    @Test
    fun `a wrong answer leaves the card open and the question is not drawn again`() {
        val (code, host, _) = twoPlayerGame()
        act(code, host, "pick", cell = 0)
        val questionId = act(code, host, "confirm").turn!!.question!!.id
        val result = act(code, host, "answer", answer = 2)
        assertEquals(false, result.turn?.correct)
        assertEquals(0, result.turn?.correctIndex)
        assertEquals(0, result.players[0].score)

        val next = act(code, host, "next")
        assertEquals("open", next.board[0].status)
        assertTrue(questionId in store.get(code)!!.usedQuestionIds)
    }

    @Test
    fun `the player may decline a card before it is revealed`() {
        val (code, host, _) = twoPlayerGame()
        act(code, host, "pick", cell = 5)
        val back = act(code, host, "cancel")
        assertNull(back.turn)
        assertEquals(0, back.currentIndex)
        act(code, host, "pick", cell = 5)
        act(code, host, "confirm")
        assertEquals(409, status { act(code, host, "cancel") })
    }

    @Test
    fun `late joiners take their turns after everyone else`() {
        val (code, host, guest) = twoPlayerGame()
        playTurn(code, host, answer = 0)
        val late = service.join(code, "Csaba")
        assertEquals(listOf("Anna", "Béla", "Csaba"), late.room.players.map { it.name })
        assertEquals(1, late.room.currentIndex)
        assertEquals(2, playTurn(code, guest, answer = 0).currentIndex)
        assertEquals(0, playTurn(code, late, answer = 1).currentIndex)
    }

    @Test
    fun `players who leave are skipped, and the host can skip or remove a silent player`() {
        val (code, host, guest) = twoPlayerGame()
        val third = service.join(code, "Csaba")
        playTurn(code, host, answer = 0) // now Béla's turn

        act(code, guest, "pick", cell = 1)
        val skipped = act(code, host, "skip")
        assertNull(skipped.turn)
        assertEquals(2, skipped.currentIndex)

        val removed = act(code, host, "remove", player = third.playerId)
        assertFalse(removed.players[2].active)
        assertEquals(0, removed.currentIndex, "the removed player's turn passes on")
        assertEquals(403, status { act(code, third, "pick", cell = 0) })

        playTurn(code, host, answer = 1)
        val afterGuest = playTurn(code, guest, answer = 1)
        assertEquals(0, afterGuest.currentIndex, "inactive players get no turns")
    }

    @Test
    fun `when the host leaves, the next player becomes host`() {
        val (code, host, guest) = twoPlayerGame()
        service.join(code, "Csaba")
        val room = act(code, host, "leave")
        assertEquals(RoomStatus.PLAYING, room.status)
        assertEquals(guest.playerId, room.hostId)
        assertEquals(1, room.currentIndex)
        assertEquals(403, status { act(code, host, "skip") })
    }

    @Test
    fun `a player who left gets their seat, score and cards back by joining with the same name`() {
        val (code, host, guest) = twoPlayerGame()
        val third = service.join(code, "Csaba")
        playTurn(code, host, answer = 0)
        playTurn(code, guest, answer = 1)
        val claimed = playTurn(code, third, answer = 0).board.indexOfFirst { it.doneBy == 2 }
        val scoreBefore = service.get(code).players[2].score
        act(code, third, "leave")

        val back = service.join(code, "csaba")
        assertEquals(third.playerId, back.playerId)
        assertEquals(listOf("Anna", "Béla", "Csaba"), back.room.players.map { it.name })
        assertTrue(back.room.players[2].active)
        assertEquals(scoreBefore, back.room.players[2].score)
        assertEquals(2, back.room.board[claimed].doneBy)

        // Back in the same place in the turn order.
        playTurn(code, host, answer = 1)
        playTurn(code, guest, answer = 1)
        assertEquals(2, service.get(code).currentIndex)
        act(code, back, "pick", cell = service.get(code).board.indexOfFirst { it.status == "open" })

        assertEquals(409, status { service.join(code, "Csaba") }, "the name is taken again")
    }

    @Test
    fun `the game ends when fewer than two players are left`() {
        val (code, host, guest) = twoPlayerGame()
        playTurn(code, host, answer = 0)
        act(code, guest, "pick", cell = 3)
        val room = act(code, host, "leave")
        assertEquals(RoomStatus.FINISHED, room.status)
        assertTrue(room.endedEarly)
        assertNull(room.turn)
        assertEquals(guest.playerId, room.hostId)
        assertEquals(409, status { act(code, guest, "replay") }, "a new game still needs two players")

        service.join(code, "Dóra")
        val again = act(code, guest, "replay")
        assertEquals(RoomStatus.PLAYING, again.status)
        assertFalse(again.endedEarly)
        assertEquals(listOf("Béla", "Dóra"), again.players.map { it.name })
    }

    @Test
    fun `the game ends when every card is claimed, and the host can replay`() {
        val (code, host, guest) = twoPlayerGame()
        var room = service.get(code)
        while (room.status == RoomStatus.PLAYING) {
            room = playTurn(code, if (room.currentIndex == 0) host else guest, answer = 0)
        }
        assertEquals(RoomStatus.FINISHED, room.status)
        assertEquals(0, room.remaining)
        assertTrue(room.players.sumOf { it.score } >= RoomService.BOARD_SIZE)
        assertEquals(403, status { act(code, guest, "replay") })

        val again = act(code, host, "replay")
        assertEquals(RoomStatus.PLAYING, again.status)
        assertTrue(again.players.all { it.score == 0 })
        assertEquals(RoomService.BOARD_SIZE, again.remaining)
    }

    @Test
    fun `the room never exposes tokens, and every change bumps the version`() {
        val (code, host, guest) = twoPlayerGame()
        val before = service.get(code)
        val after = act(code, host, "pick", cell = 0)
        assertNotEquals(before.version, after.version)
        val json = Json { encodeDefaults = true }.encodeToString(RoomView.serializer(), after)
        assertFalse(host.token in json || guest.token in json)
    }
}
