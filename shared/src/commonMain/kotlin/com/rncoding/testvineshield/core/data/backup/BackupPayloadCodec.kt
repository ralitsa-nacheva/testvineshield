package com.rncoding.testvineshield.core.data.backup

import com.rncoding.testvineshield.core.domain.backup.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

/** Fixed payload contract with a bounded writer and lexical guard before typed JSON decoding.
 * This validates source snapshots; destination remapping/field semantics remain the importer's job.
 */
internal object BackupPayloadCodec {
    const val MAX_BYTES = 32 * 1024 * 1024
    private const val MAX_ROWS = 100_000
    private const val MAX_CELLS = 2_000_000L
    private const val MAX_TEXT_BYTES = 32L * 1024 * 1024
    private const val MAX_SINGLE_TEXT = 4 * 1024 * 1024
    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        allowSpecialFloatingPointValues = false
        coerceInputValues = false
        explicitNulls = true
        classDiscriminator = "type"
    }

    fun encode(snapshot: OwnedBackupSnapshot, checkCancellation: () -> Unit = {}): ByteArray {
        validate(snapshot, checkCancellation)
        val out = BoundedBytes(MAX_BYTES)
        try {
            fun text(value: String) = out.append(json.encodeToString(value))
            out.append("{\"payloadVersion\":${snapshot.payloadVersion},\"sourceRoomVersion\":${snapshot.sourceRoomVersion}," +
                "\"sourceOwnerId\":${snapshot.sourceOwnerId},\"capturedAtMillis\":${snapshot.capturedAtMillis},\"tables\":[")
            snapshot.tables.forEachIndexed { index, table ->
                checkCancellation()
                if (index != 0) out.append(",")
                out.append("{\"name\":"); text(table.name); out.append(",\"columns\":[")
                table.columns.forEachIndexed { column, value -> if (column != 0) out.append(","); text(value) }
                out.append("],\"rows\":[")
                table.rows.forEachIndexed { number, row ->
                    checkCancellation()
                    if (number != 0) out.append(",")
                    out.append("[")
                    row.forEachIndexed { column, value ->
                        if (column != 0) out.append(",")
                        when (value) {
                            BackupValue.Null -> out.append("{\"type\":\"null\"}")
                            is BackupValue.Integer -> out.append("{\"type\":\"integer\",\"value\":${value.value}}")
                            is BackupValue.Real -> out.append("{\"type\":\"real\",\"value\":${value.value}}")
                            is BackupValue.Text -> { out.append("{\"type\":\"text\",\"value\":"); text(value.value); out.append("}") }
                        }
                    }
                    out.append("]")
                }
                out.append("]}")
            }
            out.append("]}")
            checkCancellation()
            return out.finish()
        } finally { out.clear() }
    }

    fun decode(bytes: ByteArray, checkCancellation: () -> Unit = {}): OwnedBackupSnapshot {
        limit(bytes.size <= MAX_BYTES)
        try {
            checkCancellation()
            val source = bytes.decodeToString(throwOnInvalidSequence = true)
            lexicalGuard(source, checkCancellation)
            val snapshot = json.decodeFromString<OwnedBackupSnapshot>(source)
            validate(snapshot, checkCancellation)
            return snapshot
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BackupPayloadException) { throw failure }
        catch (_: Exception) { invalid() }
    }

    private fun validate(snapshot: OwnedBackupSnapshot, checkCancellation: () -> Unit) {
        try {
            if (snapshot.tables.size !in 25..27 || snapshot.capturedAtMillis < 0) invalid()
            var rows = 0L
            var cells = 0L
            var textBytes = 0L
            for (table in snapshot.tables) {
                checkCancellation()
                if (table.columns.size > 64 || table.name.length > 128 || table.columns.any { it.length > 128 }) invalid()
                rows += table.rows.size
                limit(rows <= MAX_ROWS)
                for (row in table.rows) {
                    checkCancellation()
                    cells += row.size
                    limit(cells <= MAX_CELLS)
                    for ((column,cell) in row.withIndex()) if (cell is BackupValue.Text) {
                        val maximum=if(table.name=="risk_alert_archive" && table.columns.getOrNull(column)=="journal_payload") MAX_SINGLE_TEXT else 256*1024
                        limit(cell.value.length <= maximum)
                        val encoded = cell.value.encodeToByteArray(throwOnInvalidSequence = true)
                        try {
                            limit(encoded.size <= maximum)
                            textBytes += encoded.size
                            limit(textBytes <= MAX_TEXT_BYTES)
                        } finally { encoded.fill(0) }
                    }
                }
            }
            BackupSnapshotValidation.validate(snapshot, checkCancellation)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: BackupPayloadException) { throw failure }
        catch (_: Exception) { invalid() }
    }

    /** Bounded syntactic preflight; the serialization library still checks full JSON grammar/types.
     * Duplicate keys are checked after JSON string unescaping, so escaped aliases cannot overwrite.
     */
    private enum class ScalarKind { Text, Integer, Real, Other }
    private val integerToken = Regex("-?(0|[1-9][0-9]*)")
    private val numberToken = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    private fun lexicalGuard(source: String, checkCancellation: () -> Unit) {
        data class Frame(
            val objectFrame: Boolean, val keys: MutableSet<String> = HashSet(),
            var pendingKey: String? = null, var cellType: String? = null,
            var valueKind: ScalarKind? = null
        )
        val stack = ArrayList<Frame>()
        val rootNumbers = setOf("payloadVersion", "sourceRoomVersion", "sourceOwnerId", "capturedAtMillis")
        fun noteValue(kind: ScalarKind, text: String? = null) {
            val frame = stack.lastOrNull()?.takeIf { it.objectFrame } ?: return
            val key = frame.pendingKey ?: return
            if (key in rootNumbers && kind != ScalarKind.Integer) invalid()
            if (key == "type") {
                if (kind != ScalarKind.Text || text == null) invalid()
                frame.cellType = text
            }
            if (key == "value") frame.valueKind = kind
            frame.pendingKey = null
        }
        var objects = 0L
        var arrays = 0L
        var i = 0
        while (i < source.length) {
            if (i % 1024 == 0) checkCancellation()
            when (val char = source[i]) {
                ' ', '\t', '\r', '\n', ',', ':' -> i++
                '{', '[' -> {
                    noteValue(ScalarKind.Other)
                    limit(stack.size < 12)
                    if (char == '{') { objects++; limit(objects <= MAX_CELLS + 27) }
                    else { arrays++; limit(arrays <= MAX_ROWS + 105L) }
                    stack.add(Frame(char == '{')); i++
                }
                '}', ']' -> {
                    if (stack.isEmpty() || stack.last().objectFrame != (char == '}')) invalid()
                    val frame = stack.last()
                    if (stack.size == 1) {
                        val required = rootNumbers + "tables"
                        if (!frame.objectFrame || frame.keys != required) invalid()
                    }
                    frame.cellType?.let { type ->
                        val valid = when (type) {
                            "null" -> frame.keys == setOf("type")
                            "integer" -> frame.keys == setOf("type", "value") && frame.valueKind == ScalarKind.Integer
                            "real" -> frame.keys == setOf("type", "value") && frame.valueKind in setOf(ScalarKind.Integer, ScalarKind.Real)
                            "text" -> frame.keys == setOf("type", "value") && frame.valueKind == ScalarKind.Text
                            else -> false
                        }
                        if (!valid) invalid()
                    }
                    stack.removeAt(stack.lastIndex); i++
                }
                '"' -> {
                    val start = i++
                    var closed = false
                    while (i < source.length) {
                        limit(i - start <= MAX_SINGLE_TEXT * 6 + 2)
                        val next = source[i++]
                        if (next == '\\') {
                            if (i >= source.length) invalid()
                            i++
                        } else if (next == '"') { closed = true; break }
                        else if (next.code < 32) invalid()
                    }
                    if (!closed) invalid()
                    var after = i
                    while (after < source.length && source[after] in " \t\r\n") after++
                    if (after < source.length && source[after] == ':') {
                        if (i - start > 256 || stack.isEmpty() || !stack.last().objectFrame) invalid()
                        val key = json.decodeFromString<String>(source.substring(start, i))
                        if (!stack.last().keys.add(key)) invalid()
                        stack.last().pendingKey = key
                    } else {
                        val isType = stack.lastOrNull()?.pendingKey == "type"
                        if (isType && i - start > 128) invalid()
                        noteValue(ScalarKind.Text, if (isType) json.decodeFromString<String>(source.substring(start, i)) else null)
                    }
                }
                else -> {
                    val start = i
                    while (i < source.length && source[i] !in " \t\r\n,]}:") {
                        i++
                        if (i - start > 64) invalid()
                    }
                    if (i == start) invalid()
                    val token = source.substring(start, i)
                    noteValue(when {
                        integerToken.matches(token) -> ScalarKind.Integer
                        numberToken.matches(token) -> ScalarKind.Real
                        else -> ScalarKind.Other
                    })
                }
            }
        }
        if (stack.isNotEmpty()) invalid()
        checkCancellation()
    }

    private class BoundedBytes(private val maximum: Int) {
        private var bytes = ByteArray(4096)
        private var count = 0
        fun append(value: String) {
            val part = value.encodeToByteArray()
            try {
                limit(part.size <= maximum - count)
                val needed = count + part.size
                if (needed > bytes.size) {
                    val next = ByteArray(maxOf(needed, minOf(maximum, bytes.size * 2)))
                    bytes.copyInto(next, endIndex = count)
                    bytes.fill(0); bytes = next
                }
                part.copyInto(bytes, destinationOffset = count); count = needed
            } finally { part.fill(0) }
        }
        fun finish() = bytes.copyOf(count)
        fun clear() { bytes.fill(0); count = 0 }
    }
    private fun limit(condition: Boolean) { if (!condition) throw BackupPayloadException(BackupPayloadFailure.TooLarge) }
    private fun invalid(): Nothing = throw BackupPayloadException(BackupPayloadFailure.InvalidData)
}
