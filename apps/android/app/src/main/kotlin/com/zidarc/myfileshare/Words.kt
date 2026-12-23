// What the app says about an item. No Android here, so it can be tested on its own. The laptop's twin is apps/desktop/src/items.ts.
package com.zidarc.myfileshare

import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Connection
import com.zidarc.myfileshare.core.Item
import com.zidarc.myfileshare.core.METERED_LIMIT
import com.zidarc.myfileshare.core.State
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date

/** One line in the list: a single item, or files that were sent together. */
class Row(val items: List<Item>) {
    val first = items.first()
    val sent = first.sent
    val text = first.text
    val state = listOf(State.MOVING, State.WAITING, State.FAILED, State.DONE, State.STOPPED).first { state -> items.any { it.state == state } }
    val size = items.sumOf { it.size }
    val moved = items.sumOf { it.moved }
    val progress = if (size == 0L) 0f else moved.toFloat() / size
    val key = (first.batch ?: first.id).toString()
    val title = if (items.size > 1) "${first.count ?: items.size} files" else first.text?.trim() ?: first.name

    fun waitsForWifi(metered: Boolean) = metered && sent && items.any { it.state == State.WAITING && it.size > METERED_LIMIT && !it.force }
}

fun rows(items: List<Item>) = items.groupBy { it.batch ?: it.id }.values.map(::Row)

private val LINK = Regex("\\s*https?://\\S+\\s*", RegexOption.IGNORE_CASE)
fun isLink(text: String) = LINK.matches(text)

fun size(bytes: Long): String {
    val units = listOf("bytes", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 999.5 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = if (unit > 0 && value < 9.95) 1 else 0 }
    return "${number.format(value)} ${units[unit]}"
}

fun moment(time: Long): String {
    val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    return if (day == LocalDate.now()) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time)) else DateTimeFormatter.ofPattern("d MMM").format(day)
}

fun status(computer: Computer) = when {
    computer.outdated -> "One of the two apps is too old. Update both."
    computer.link == Connection.WIFI -> "Connected over Wi-Fi"
    computer.link == Connection.INTERNET -> "Connected over the internet"
    computer.link == Connection.AWAY -> "${computer.name} is away. What you send will wait."
    else -> "No connection. What you send will wait."
}

/** What is happening right now, for the notification. */
fun activity(computer: Computer): String? {
    val row = rows(computer.items).find { it.state == State.MOVING } ?: return null
    return "${if (row.sent) "Sending" else "Receiving"} ${row.title}, ${(row.progress * 100).toInt()}%"
}

/** Why something failed and what to do about it. */
fun problem(item: Item, computer: String) = when (item.why) {
    "no space" -> if (item.sent) "Not enough space on $computer. Free some up, then try again." else "Not enough space on this phone. Free some up, then send it again."
    "gone" -> if (item.sent) "The file isn't there any more." else "The file isn't on $computer any more."
    "changed" -> if (item.sent) "The file changed while it was sent. Try again." else "The file was changed on $computer."
    else -> if (item.sent) "Something went wrong. Try again." else "Something went wrong. Send it again from $computer."
}

fun detail(row: Row, computer: Computer): String {
    val many = row.items.size > 1
    val connected = computer.link == Connection.WIFI || computer.link == Connection.INTERNET
    return when (row.state) {
        State.MOVING -> {
            val done = row.items.count { it.state == State.DONE }
            "${size(row.moved)} of ${size(row.size)}" + if (many) ", $done of ${row.first.count ?: row.items.size} ${if (row.sent) "sent" else "here"}" else ""
        }
        State.WAITING -> when {
            row.waitsForWifi(computer.metered) -> "${size(row.size)}, waiting for Wi-Fi to save your mobile data"
            !row.sent -> "Paused. Continues when ${computer.name} is back."
            connected -> "Next"
            else -> "Waiting for ${computer.name}"
        }
        State.DONE -> {
            val how = if (row.sent) "sent" else "from ${computer.name}"
            ((if (row.text == null) "${size(row.size)}, " else "") + "$how, ${moment(row.first.time)}").replaceFirstChar(Char::uppercase)
        }
        State.STOPPED -> "Cancelled"
        State.FAILED -> problem(row.items.first { it.state == State.FAILED }, computer.name)
    }
}
