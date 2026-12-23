package com.zidarc.myfileshare

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Notification
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Size
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.zidarc.myfileshare.core.Item
import com.zidarc.myfileshare.core.Snapshot
import java.io.IOException

private const val LINK = "link"
private const val NEWS = "news"

class Notices(private val app: App) {
    private val manager = NotificationManagerCompat.from(app)
    private var shown: Pair<String?, String?>? = null
    private var shownAt = 0L
    private var next = 100

    init {
        manager.createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(LINK, NotificationManagerCompat.IMPORTANCE_LOW).setName("Connection").setDescription("Shows whether your laptop is connected").setShowBadge(false).build(),
                // Seen but not heard: the user sent it, so they are waiting for it.
                NotificationChannelCompat.Builder(NEWS, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Files and texts").setDescription("When something arrives from your laptop, or didn't").setSound(null, null).build(),
            ),
        )
    }

    // --- The one that is always there ---

    private fun words(snapshot: Snapshot?): Pair<String?, String?> {
        val computer = snapshot?.computers?.firstOrNull() ?: return null to null
        return status(computer) to (activity(computer) ?: computer.name)
    }

    fun connection(snapshot: Snapshot?): Notification {
        val (title, text) = words(snapshot)
        val moving = snapshot?.computers?.firstOrNull()?.let { rows(it.items) }?.find { it.state == com.zidarc.myfileshare.core.State.MOVING }
        return notice(LINK, title ?: "Connecting", text.orEmpty()).setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE).setContentIntent(opens())
            .addAction(0, "Send what I copied", screen(Intent(app, SendActivity::class.java).setAction(SEND_COPIED)))
            .apply { if (moving != null) setProgress(100, (moving.progress * 100).toInt(), false) }.build()
    }

    /** At most once a second: Android ignores apps that update more often, and nobody reads faster. */
    fun update(snapshot: Snapshot) {
        val now = SystemClock.elapsedRealtime()
        val words = words(snapshot)
        if (words == shown || (words.first == shown?.first && now - shownAt < 1000 && activity(snapshot.computers.first()) != null)) return
        shown = words
        shownAt = now
        post(CONNECTION, connection(snapshot))
    }

    // --- News ---

    fun received(computer: String, items: List<Item>) {
        val item = items.first()
        val text = item.text
        val files = items.mapNotNull { it.ref }.map(Uri::parse)
        val notice = when {
            text != null && isLink(text) -> notice(NEWS, "Link from $computer. Tap to open it", text.trim()).setContentIntent(screen(Intent(Intent.ACTION_VIEW, Uri.parse(text.trim()))))
            text != null -> notice(NEWS, "Text from $computer, ready to paste", text.trim().take(500)).setContentIntent(opens())
            items.size == 1 -> notice(NEWS, item.name, "From $computer. Tap to open it").setContentIntent(screen(view(files.first())))
            else -> notice(NEWS, "${items.size} files from $computer", items.joinToString(", ") { it.name }.take(300)).setContentIntent(opens())
        }
        files.firstNotNullOfOrNull(::picture)?.let { notice.setLargeIcon(it).setStyle(NotificationCompat.BigPictureStyle().bigPicture(it).bigLargeIcon(null as Bitmap?)) }
            ?: notice.setStyle(NotificationCompat.BigTextStyle())
        post(next++, notice.build())
    }

    fun failed(item: Item) {
        val name = item.name.ifEmpty { "A text" }
        post(next++, notice(NEWS, if (item.sent) "$name was not sent" else "$name did not arrive", problem(item, "your laptop")).setStyle(NotificationCompat.BigTextStyle()).setContentIntent(opens()).build())
    }

    fun unpaired(computer: String) = post(next++, notice(NEWS, "$computer disconnected from this phone", "Tap to connect it again.").setContentIntent(opens()).build())

    // --- Parts ---

    private fun notice(channel: String, title: String, text: String) = NotificationCompat.Builder(app, channel).setSmallIcon(R.drawable.ic_notice)
        .setColor(ContextCompat.getColor(app, R.color.amber)).setContentTitle(title).setContentText(text).setAutoCancel(channel == NEWS)

    private fun post(id: Int, notice: Notification) {
        if (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(POST_NOTIFICATIONS) == PERMISSION_GRANTED) manager.notify(id, notice)
    }

    private fun opens() = screen(Intent(app, MainActivity::class.java))
    private fun screen(intent: Intent): PendingIntent =
        PendingIntent.getActivity(app, if (intent.data == null) 0 else next, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT)

    private fun picture(file: Uri): Bitmap? = try {
        if (app.contentResolver.getType(file)?.startsWith("image/") == true) app.contentResolver.loadThumbnail(file, Size(800, 800), null) else null
    } catch (_: IOException) { // not a picture after all
        null
    }

    companion object {
        const val CONNECTION = 1
    }
}

/** Opens a received file with whatever app the user has for it. */
fun view(file: Uri): Intent = Intent(Intent.ACTION_VIEW, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
