package io.adroit.guessthebest

import kotlinx.serialization.json.Json
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.AttributeValue
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Rooms in DynamoDB, for AWS Lambda, where requests from one game can reach different function
 * instances. One item per room: `code` (key), `version`, `expiresAt` (the table's TTL attribute)
 * and `state` (the whole room as JSON). Credentials and region come from the Lambda environment;
 * DYNAMODB_ENDPOINT points the store elsewhere, e.g. at DynamoDB Local for testing.
 */
class DynamoRoomStore(private val table: String) : RoomStore {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private val client: DynamoDbClient = DynamoDbClient.builder()
        .httpClient(UrlConnectionHttpClient.create())
        .credentialsProvider(EnvironmentVariableCredentialsProvider.create())
        .region(Region.of(System.getenv("AWS_REGION") ?: "eu-central-1"))
        .apply { System.getenv("DYNAMODB_ENDPOINT")?.takeIf { it.isNotBlank() }?.let { endpointOverride(URI(it)) } }
        .build()

    /**
     * Every device of a game polls the room each second. Polls reaching the same function instance
     * within [CACHE_MILLIS] share one read, which keeps the table within its small free capacity.
     * Moves always read the table itself (consistent = true).
     */
    private class Cached(val room: Room, val atMillis: Long)
    private val cache = ConcurrentHashMap<String, Cached>()

    override fun get(code: String, consistent: Boolean): Room? {
        if (!consistent) {
            cache[code]?.takeIf { System.currentTimeMillis() - it.atMillis < CACHE_MILLIS }?.let { return it.room }
        }
        val item = client.getItem { it.tableName(table).key(key(code)).consistentRead(consistent) }.item()
        if (item.isNullOrEmpty()) return null
        return json.decodeFromString<Room>(item.getValue("state").s()).also(::remember)
    }

    private fun remember(room: Room) {
        cache.compute(room.code) { _, old ->
            if (old != null && old.room.version > room.version) old else Cached(room, System.currentTimeMillis())
        }
    }

    override fun create(room: Room): Boolean = put(
        room,
        condition = "attribute_not_exists(code) OR expiresAt < :now",
        values = mapOf(":now" to number(System.currentTimeMillis() / 1000)),
    )

    override fun replace(room: Room, expectedVersion: Long): Boolean = put(
        room,
        condition = "version = :expected",
        values = mapOf(":expected" to number(expectedVersion)),
    )

    private fun put(room: Room, condition: String, values: Map<String, AttributeValue>): Boolean = try {
        client.putItem {
            it.tableName(table)
                .item(
                    key(room.code) + mapOf(
                        "version" to number(room.version),
                        "expiresAt" to number(room.expiresAt),
                        "state" to AttributeValue.fromS(json.encodeToString(Room.serializer(), room)),
                    ),
                )
                .conditionExpression(condition)
                .expressionAttributeValues(values)
        }
        remember(room)
        true
    } catch (_: ConditionalCheckFailedException) {
        false
    }

    private fun key(code: String) = mapOf("code" to AttributeValue.fromS(code))

    private fun number(value: Long) = AttributeValue.fromN(value.toString())

    private companion object {
        const val CACHE_MILLIS = 600L
    }
}
