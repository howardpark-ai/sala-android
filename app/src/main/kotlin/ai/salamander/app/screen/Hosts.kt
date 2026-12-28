package ai.salamander.app.screen

import ai.salamander.app.BuildConfig

/**
 * The hosts and boards the app knows. The domain and the board names are a deployment's own, so they come in through [BuildConfig]
 * (app/build.gradle.kts). The build also reads the [BOARD_HOST] and [APP_HOST] lines of this file for the manifest's link filters.
 */
object Hosts {
    /**
     * The app-only board address (one address, one sign-in): no Cloudflare Access in front. The app signs in, updates, uploads and
     * unsubscribes here, so its sala cookie lives on this host; the board answers a visit with that cookie by its own session, so the Board tab needs no
     * Google sign-in of its own.
     */
    const val APP_HOST = "board-app.${BuildConfig.DOMAIN}"

    /** Sala's own app-only address. Its pages stay in the app and keep the native bridge; nothing is sent to it any more. */
    const val SALA_HOST = "sala-app.${BuildConfig.DOMAIN}"

    /** The hosts whose pages are sala pages: they open in the app and get the native bridge (see [SalaLogic.isSalaOrigin]). */
    val SALA_HOSTS: Set<String> = setOf(APP_HOST, SALA_HOST)

    /** The browser address (behind Cloudflare Access). The app never loads it; a link to it is external, its /oauth2/ paths count as sign-in. */
    const val BROWSER_HOST = "sala.${BuildConfig.DOMAIN}"

    /**
     * The board's browser address (behind Google-only Cloudflare Access): its pages open in the app's WebView but get no native bridge (it is not a
     * sala origin, see [SalaLogic.isSalaOrigin]).
     */
    const val BOARD_HOST = "stackshot.${BuildConfig.DOMAIN}"

    const val GOOGLE_SIGN_IN_HOST = "accounts.google.com"
    const val ACCESS_HOST_SUFFIX = ".cloudflareaccess.com"

    /** The boards whose addresses the app takes from a link. The manifest's https filter has one pair of path prefixes for each. */
    val BOARDS: List<String> = BuildConfig.BOARDS.split('|')
}
