package ai.salamander.app.screen

import ai.salamander.app.files.CameraPhotos
import ai.salamander.app.files.Stranded
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The page now in the WebView, as [PhotoDelivery] reaches it. */
class ComposerPage(
    val url: () -> String?,
    val testOrigin: () -> String?,
    val evaluate: (String, (String?) -> Unit) -> Unit,
)

/** What [PhotoDelivery] writes into the composer's status line. */
class PhotoWords(val notAttached: String, val attaching: String, val waiting: String)

/**
 * Puts a camera photo into the composer of its chat when the input that asked for it is gone, and
 * says in the composer's status line what became of it. It waits for that composer to be on the
 * screen: the photo goes into the composer's own file input, so the page shows and sends it as any
 * other.
 */
class PhotoDelivery(
    private val page: ComposerPage,
    private val later: Later,
    private val words: PhotoWords,
    private val aloud: (String) -> Unit,
    private val log: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) : Stranded {
    private class Pending(
        val file: File,
        val chat: String,
        val takenAt: Long,
        val finished: () -> Unit,
    ) {
        var delay = RETRY_MS
        var waited = 0L
        var said = false
    }

    // read by the WebView's request thread
    private val served = ConcurrentHashMap<String, File>()

    private var stops = 0 // a line asked for before the latest stop is not written after it

    /** A document is on its way: what a script did to the old one would be lost with it. */
    var loading = false

    /** The answer to the page's request for a kept photo, null for any other request. */
    fun serve(url: String, path: String?): Served? {
        val name = path?.takeIf { it.startsWith(PATH) }?.removePrefix(PATH)
        if (name == null || !SalaLogic.isAppPage(url, page.testOrigin())) return null
        val bytes = try {
            served[name]?.readBytes()
        } catch (_: IOException) {
            null
        }
        return if (bytes == null) {
            Served(NOT_FOUND, "Not Found", "text/plain", ByteArray(0))
        } else {
            Served(OK, "OK", "image/jpeg", bytes)
        }
    }

    override fun chat(answer: (String?) -> Unit) {
        page.evaluate(CHAT_SCRIPT) { found -> answer(found?.takeIf { it.startsWith("\"") }) }
    }

    override fun attach(photo: File, chat: String, takenAt: Long, finished: () -> Unit) {
        served[photo.name] = photo
        poll(Pending(photo, chat, takenAt, finished))
    }

    override fun notAttached() = say(words.notAttached, TRIES)

    override fun stop(lost: Boolean) {
        stops++
        served.clear()
        if (lost) aloud(words.notAttached)
    }

    // goes on until the composer of its chat has the photo, or the photo is gone or too old
    private fun poll(photo: Pending) {
        val name = photo.file.name
        when {
            !served.containsKey(name) -> Unit

            photo.file.length() == 0L || now() - photo.takenAt > CameraPhotos.KEEP_MILLIS -> {
                log("photo: given up")
                served.remove(name)
                notAttached()
                photo.finished()
            }

            !ready -> again(photo, null)

            else -> {
                val script = attachScript(
                    name,
                    photo.chat,
                    JSONObject.quote(words.attaching),
                    JSONObject.quote(words.waiting),
                    origins,
                )
                page.evaluate(script) { answer ->
                    if (answer == "\"done\"") {
                        log("photo: put into the composer")
                        served.remove(name)
                        photo.finished()
                    } else {
                        again(photo, answer)
                    }
                }
            }
        }
    }

    // while another chat is shown the asks grow apart; the person is told once, the photo stays
    private fun again(photo: Pending, answer: String?) {
        photo.delay = if (answer == "\"other\"") {
            minOf(photo.delay * 2, OTHER_CHAT_RETRY_MS)
        } else {
            RETRY_MS
        }
        photo.waited += photo.delay
        if (!photo.said && (answer == "\"error\"" || photo.waited >= WAITING_AFTER_MS)) {
            photo.said = true
            say(words.waiting, TRIES, photo.file.name)
        }
        later.post(photo.delay) { poll(photo) }
    }

    // [waitingFor] names the photo a waiting line is about: it is dropped once that photo is in
    private fun say(text: String, tries: Int, waitingFor: String? = null) {
        val asked = stops
        fun attempt(left: Int) {
            fun again() {
                if (left > 1) later.post(RETRY_MS) { attempt(left - 1) } else aloud(text)
            }
            when {
                asked != stops -> Unit

                waitingFor != null && !served.containsKey(waitingFor) -> Unit

                !ready -> again()

                else -> {
                    val script = sayScript(JSONObject.quote(text), origins, waitingFor)
                    page.evaluate(script) { answer -> if (answer != "\"done\"") again() }
                }
            }
        }
        attempt(tries)
    }

    private val ready: Boolean
        get() = !loading && SalaLogic.isAppPage(page.url(), page.testOrigin())

    private val origins: String
        get() = page.testOrigin()
            ?.let { SalaLogic.ORIGINS_JS.dropLast(1) + ",\"$it\"]" } ?: SalaLogic.ORIGINS_JS

    companion object {
        const val PATH = "/__sala_photo/"
        private const val RETRY_MS = 500L
        private const val OTHER_CHAT_RETRY_MS = 2000L
        private const val WAITING_AFTER_MS = 60_000L
        private const val OK = 200
        private const val NOT_FOUND = 404
        const val TRIES = 120 // a minute

        // the composer is there, on the screen, and its session is chosen
        private const val COMPOSER =
            "var i=document.querySelector('#file-input'),r=i&&i.closest('.compose-row');"
        private const val SHOWN =
            "r&&r.getClientRects().length&&(!window.SalaHost||window.SalaHost.nowName)"

        // the chat on the screen: the origin, the machine and the session's name
        private const val CHAT =
            "JSON.stringify([location.origin,(window.SalaHost&&window.SalaHost.now)||''," +
                "(window.SalaHost&&window.SalaHost.nowName)||''])"

        const val CHAT_SCRIPT = "(function(){$COMPOSER return $SHOWN?$CHAT:null})()"

        /**
         * [name] is a file name [CameraPhotos] made; [chat] is what [CHAT_SCRIPT] answered, and
         * [attaching] and [waiting] are words; all three are JavaScript string literals.
         */
        fun attachScript(
            name: String,
            chat: String,
            attaching: String,
            waiting: String,
            origins: String,
        ) =
            "(function(){if($origins.indexOf(location.origin)<0)return 'wait';" +
                "var k='__salaPhoto_$name',v=window[k];" +
                "if(v){if(v==='error')delete window[k];return v}" +
                COMPOSER +
                "if(!($SHOWN))return 'wait';if($CHAT!==$chat)return 'other';" +
                "var s=document.querySelector('#send-status'),a=$attaching;" +
                "if(s){s.textContent=a;s.className=''}" +
                "var clear=function(){" +
                "if(s&&(s.textContent===a||s.textContent===$waiting))s.textContent=''};" +
                "window[k]='busy';" +
                "fetch('$PATH$name',{cache:'no-store'})" +
                ".then(function(q){if(!q.ok)throw 0;return q.blob()})" +
                ".then(function(b){var d=new DataTransfer();" +
                "d.items.add(new File([b],'$name',{type:'image/jpeg'}));i.files=d.files;" +
                "i.dispatchEvent(new Event('change',{bubbles:true}));clear();window[k]='done'})" +
                ".catch(function(){clear();window[k]='error'});return 'busy'})()"

        /**
         * [quoted] is a JavaScript string literal. With [waitingFor], nothing is written once
         * that photo is on its way into the composer.
         */
        fun sayScript(quoted: String, origins: String, waitingFor: String? = null) =
            "(function(){if($origins.indexOf(location.origin)<0)return 'wait';" +
                waitingFor?.let {
                    "var v=window['__salaPhoto_$it'];if(v==='busy'||v==='done')return 'done';"
                }.orEmpty() +
                COMPOSER +
                "if(!($SHOWN))return 'wait';" +
                "var s=document.querySelector('#send-status');if(!s)return 'wait';" +
                "s.textContent=$quoted;s.className='error';return 'done'})()"
    }
}
