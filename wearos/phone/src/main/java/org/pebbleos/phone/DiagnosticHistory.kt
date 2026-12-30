package org.pebbleos.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.text.DateFormat
import java.util.Base64

internal data class SavedDiagnostic(
    val measuredAt: Long,
    val phoneBuild: Int,
    val report: DiagnosticReport
) {
    val time: String
        get() = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(measuredAt)

    fun asText(): String = "$time\n${report.asText(phoneBuild)}"

    fun encode(): String {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.writeLong(measuredAt)
            output.writeInt(phoneBuild)
            output.writeUTF(report.cpu)
            output.writeUTF(report.interval)
            output.writeUTF(report.note)
            output.writeInt(report.sections.size)
            report.sections.forEach { (heading, entries) ->
                output.writeUTF(heading)
                output.writeInt(entries.size)
                entries.forEach { (label, value) ->
                    output.writeUTF(label)
                    output.writeUTF(value)
                }
            }
        }
        return Base64.getEncoder().encodeToString(buffer.toByteArray())
    }

    companion object {
        fun decode(value: String): SavedDiagnostic {
            val data = Base64.getDecoder().decode(value)
            DataInputStream(ByteArrayInputStream(data)).use { input ->
                val measuredAt = input.readLong()
                val phoneBuild = input.readInt()
                val cpu = input.readUTF()
                val interval = input.readUTF()
                val note = input.readUTF()
                val sections = buildMap {
                    repeat(input.readInt().also { require(it in 1..16) }) {
                        val heading = input.readUTF()
                        val rows = List(input.readInt().also { require(it in 1..64) }) {
                            input.readUTF() to input.readUTF()
                        }
                        put(heading, rows)
                    }
                }
                require(input.available() == 0)
                return SavedDiagnostic(measuredAt, phoneBuild, DiagnosticReport(cpu, interval, note, sections))
            }
        }
    }
}

internal data class DiagnosticHistory(
    val records: List<SavedDiagnostic> = emptyList(),
    val selected: Int = 0,
    val reference: Int? = null
) {
    val primary: SavedDiagnostic? get() = records.getOrNull(selected)
    val secondary: SavedDiagnostic? get() = reference?.let { records.getOrNull(it) }

    fun save(record: SavedDiagnostic) = DiagnosticHistory((listOf(record) + records).take(LIMIT))

    fun asText(all: Boolean = false): String {
        val selection = if (all) { records } else { listOfNotNull(primary, secondary) }
        return selection.joinToString("\n\n") { it.asText() }
    }

    fun encode(): String = records.joinToString("\n") { it.encode() }

    companion object {
        const val LIMIT = 10

        fun decode(encoded: String): DiagnosticHistory {
            val records = encoded.lineSequence().filter { it.isNotBlank() }.take(LIMIT).mapNotNull {
                runCatching { SavedDiagnostic.decode(it) }.getOrNull()
            }
            return DiagnosticHistory(records.toList())
        }
    }
}
