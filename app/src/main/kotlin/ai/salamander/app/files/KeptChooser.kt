package ai.salamander.app.files

import ai.salamander.app.signin.BrowserSignIn
import java.io.File

/** What the screen does when the input that asked for a file is gone or gets none. */
interface Stranded {
    /**
     * Which chat's composer is on the screen, for [attach] to find again; null when it cannot be
     * told.
     */
    fun chat(answer: (String?) -> Unit)

    /**
     * Puts a taken [photo] into the composer of [chat], whenever that is on the screen. [finished]
     * once the composer has it or it never will; a lost one is said in words first.
     */
    fun attach(photo: File, chat: String, takenAt: Long, finished: () -> Unit)

    /** Says in words that nothing was attached. */
    fun notAttached()

    /**
     * Drops every photo not yet attached, at a sign-out. [lost] says so over the app, as the
     * composer is then covered.
     */
    fun stop(lost: Boolean)
}

/** A photo the camera took that no composer has yet. */
class Waiting(val name: String, val takenAt: Long, val chat: String?)

/**
 * The one preference record: the chooser that is open (its registry key, the camera's file and the
 * chat it was opened in) and the taken photos that still wait for their composer.
 */
class ChooserRecords(private val store: BrowserSignIn.KeyValue) {
    val key: String? get() = store.read(KEY)
    val photo: String? get() = store.read(PHOTO)
    val chat: String? get() = store.read(CHAT)

    // one line each: name, time, chat; a chat is a JSON string, so it holds no tab or line break
    val waiting: List<Waiting>
        get() = store.read(WAITING).orEmpty().lines().mapNotNull { line ->
            val parts = line.split('\t')
            val takenAt = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            Waiting(parts[0], takenAt, parts.getOrNull(2)?.takeIf { it.isNotEmpty() })
        }

    fun save(key: String?, photo: String?, chat: String?, waiting: List<Waiting> = this.waiting) {
        val lines = waiting.joinToString("\n") { "${it.name}\t${it.takenAt}\t${it.chat.orEmpty()}" }
        val values = listOf(KEY to key, PHOTO to photo, CHAT to chat, WAITING to lines)
            .mapNotNull { (name, value) -> value?.takeIf { it.isNotEmpty() }?.let { name to it } }
            .toMap()
        store.write(values.ifEmpty { null })
    }

    private companion object {
        const val KEY = "key"
        const val PHOTO = "photo"
        const val CHAT = "chat"
        const val WAITING = "waiting"
    }
}

/**
 * The chooser's answer when the input that asked is gone, because Android closed the screen or the
 * page loaded anew while it was up: a taken photo still reaches the composer of its chat through
 * [stranded], and anything else is said to be lost. Main thread only.
 */
class KeptChooser(
    private val device: ChooserDevice,
    private val ownPackage: String,
    store: BrowserSignIn.KeyValue,
    private val stranded: Stranded,
    private val log: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val records = ChooserRecords(store)

    fun keep(request: Int, photo: Photo?) {
        val key = device.key(request)
        val name = photo?.file?.name
        records.save(key, name, null)
        if (name != null) {
            stranded.chat { chat -> if (records.key == key) records.save(key, name, chat) }
        }
    }

    /** The open chooser was answered where it was asked, or has nothing left to give. */
    fun clear() = records.save(null, null, null)

    /**
     * A new screen: the waiting photos are tried again. Returns the name to hear the last screen's
     * chooser under, or null when no answer is to come. [restored] is false for a screen Android
     * did not bring back: no answer reaches it, and what the camera may have written is not known
     * to be a photo the person kept, so it is dropped and, if it wrote anything, said to be lost.
     */
    fun resume(restored: Boolean): String? {
        records.waiting.forEach(::attach)
        val key = records.key ?: return null
        if (!restored) {
            val wrote = cameraWrote()
            photo()?.file?.delete()
            clear()
            if (wrote) stranded.notAttached()
        }
        return key.takeIf { restored }
    }

    /** The answer to the chooser of an earlier screen ([resume]). */
    fun restoredResult(ok: Boolean, data: String?, clip: List<String?>) {
        if (records.key == null) return
        val photo = photo()
        val bytes = photo?.file?.length() ?: 0
        val picked = FileChooserLogic.answer(ok, photo?.uri, bytes, data, clip, ownPackage)
        log("file chooser: ${picked.size} file(s) picked after the screen was closed")
        stray(photo, picked)
        if (ok && picked.isEmpty()) stranded.notAttached()
    }

    /** A chooser's answer that no input takes. */
    fun stray(photo: Photo?, picked: List<String>) {
        if (photo != null && photo.uri in picked) {
            val taken = Waiting(photo.file.name, now(), records.chat)
            records.save(null, null, null, records.waiting + taken)
            attach(taken)
        } else {
            photo?.file?.delete()
            clear()
            if (picked.isNotEmpty()) stranded.notAttached()
        }
    }

    /** The person signs out or changes account: no photo of theirs stays. */
    fun forget() {
        val had = records.waiting.isNotEmpty() || cameraWrote()
        stranded.stop(had)
        device.photoFolder().listFiles()?.forEach { it.delete() }
        records.save(null, null, null, emptyList())
    }

    // false for a chooser with no camera, and for a camera that was closed without a photo
    private fun cameraWrote() =
        records.photo?.let { File(device.photoFolder(), it).length() > 0 } == true

    private fun attach(taken: Waiting) {
        val drop = {
            val left = records.waiting.filter { it.name != taken.name }
            records.save(records.key, records.photo, records.chat, left)
        }
        if (taken.chat == null) {
            stranded.notAttached()
            drop()
        } else {
            val file = File(device.photoFolder(), taken.name)
            stranded.attach(file, taken.chat, taken.takenAt, drop)
        }
    }

    private fun photo(): Photo? {
        val name = records.photo ?: return null
        val file = File(device.photoFolder(), name)
        return try {
            Photo(file, device.share(file))
        } catch (e: IllegalArgumentException) {
            log("file chooser: the kept photo cannot be shared (${e.javaClass.simpleName})")
            null
        }
    }
}
