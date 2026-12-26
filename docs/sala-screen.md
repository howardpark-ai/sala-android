# The sala screen

## Notifications

The app shows a notification for each message sala's chat shows, also when the app is closed, and a tap opens sala at that chat. Android's WebView cannot receive Web Push, so the app receives it itself: the UnifiedPush connector (`org.unifiedpush.android:connector`) with its embedded FCM distributor (`org.unifiedpush.android:embedded-fcm-distributor`) gets a standard Web Push address and keys from Google's push service. There is no Firebase project, account or key file; Cloud Messaging has no charge. It needs Google Play services on the phone. The sala server (salamander, `web/readme/225-notifications.md`) sends to it as it sends to a browser, and decides what is sent and when.

- **Turning it on:** the Notifications switch in sala's sidebar, inside the app. It asks for Android's notification permission if the app does not have it yet (a past call may have granted it). The page gets the subscription from the app through the bridge and registers it with the server with its own signed-in session, so the app holds no key for the server. The server then drops the subscription of a browser on a phone, so one phone does not ring twice.
- **Each time the page opens or comes back** it asks the app to register again and sends the result to the server. An address that Google changes while the app is closed reaches the server at the next opening.
- **A message** arrives encrypted (RFC 8291), the connector decrypts it, and `SalaPushService` shows it in the channel for messages. A newer message of the same chat replaces the older notification. A sala address opens in the app, and so does a board item (the board's browser address is rewritten to the app's); an address on another site opens in the browser.
- **Not covered:** an app that was force-stopped in Android's settings receives nothing until it is opened again.
- **Logcat:** `adb logcat -s SalaApp`, lines that start with `push:` (registering, registered or why not, message received, shown). No line holds the address or a key.

**Handled notices leave.** A notification goes once its matter is handled on any device. The server sends a silent `{"withdraw": true, "gone": [tag]}` to a subscription that said `withdraw` (the bridge's push reply), a notice that does show carries `gone` too, and each time the app comes up with a notification on the phone it asks `GET /sessions/api/push/gone` with the WebView's cookie (`PushGone`).

## Board links

A link to a board item or canvas opens it in the app's signed-in session, wherever it is tapped. `SalaLogic.boardPage` takes an exact list: https, the host `stackshot.<domain>` or `board-app.<domain>`, the boards `alpha`, `beta-dev` and `gamma-team`, and the two forms of each address (`/<board>/items/<n>` (also with `/brief`) and `/?item=<board>/<n>`; `/<board>/canvas/<n>[/versions/<id>]` and `/?board=<board>&canvas=<n>[&v=<id>]`). A trailing slash and further query parameters do not matter (`/alpha/items/5/?x=1`, `/?board=a,b&item=alpha/5`): they are dropped. It answers with the `/?` form on `board-app.<domain>`, built from the matched parts.

- **Tapped in the app** (a chat message): only a main-frame link to the browser host is moved to the app's host; Back returns to the chat. A link to the Shell's page (`/sessions/terminal?arg=<session>`, a board step's) is moved the same way; who may see it is the server's check.
- **Tapped outside** (Slack, mail): the manifest's `autoVerify` filter offers the browser host's item and canvas paths of the three boards, and the path `/`. Before Android 15 a filter cannot match a query, so every `/?...` address of that host comes to the app too: one that is no item or canvas opens the board's home (`SalaLogic.outsidePage`, which also opens the item or canvas that a longer path is under). The sign-in pages (`/ui/login`, `/authorize`, `/consent`) are not offered.
- **A tapped notification** goes through the same mapping.
- **From a tap or an outside link to the page (0.5.14):** the app's own loading screen (`TapCover`) covers the old page at once and comes down when the tapped page is on the screen; also on the retry screen, a sign-in, the signed-out screen, Back; after 6 s it hides even so (what is under it shows, the load goes on, and the app logs why). A chat notice's address names its message in a `#m=` fragment: with the chat already on the screen the page moves there itself, with no load and no loading screen. A server redirect of the load is followed, and the board's addresses for one item (`/<board>/items/<n>`, `.../brief`, `/?item=<board>/<n>`) count as one page. A screen the system had stopped does not restore its previous page first. **Back** from that page goes to the chat, whatever was on the screen before the tap; a second Back leaves the app.
- **The target is kept** (`KeptTarget`) until its page is on the screen (an error page under its address does not count), also in the saved instance state, so the board's redirect to sign-in does not lose it. A log out drops it.
- **Verification needs** `https://stackshot.<domain>/.well-known/assetlinks.json` to name `hp.ops.calltest` and the release certificate's SHA-256, served with no Cloudflare Access redirect (Android's verifier cannot sign in). Until that passes, Android 12 and later open the link in the browser unless the app is allowed by hand in Android's settings for the app. `adb shell pm get-app-links hp.ops.calltest` shows the state.

## The page bridge

The sala screen talks with the page through `window.salaApp`, added with `WebViewCompat.addWebMessageListener` (not `addJavascriptInterface`) and allowed for the origins `https://board-app.<domain>` and `https://sala-app.<domain>` only. The app's update has a second object, `window.SalaAppBridge` (see [Records and updates](records-and-updates.md)).

- **Name:** `window.salaApp` (constant `SalaBridge.NAME`). The page calls `postMessage(string)` and hears answers on `onmessage`. It should test `window.salaApp` first: it does not exist in a browser, nor in a WebView that cannot take page messages.
- **Call:** the string `{"type":"call"}` (whitespace outside the quotes is tolerated). The call screen opens and starts the call, asking for the microphone and notification permissions first when they are not granted; nothing happens when a call is already running. The call notification opens the call screen; Back from it returns to the sala screen. No answer: the page learns that the call began only by the phone's own call UI.
- **Notifications** (`static/v3-push.js` in salamander), written by `JSON.stringify` with the keys in this order, `id` a number the answer repeats:
  - `{"type":"push","do":"status","id":1}`: are they on?
  - `{"type":"push","do":"on","id":2,"key":"<the server's public push key>"}`: turn them on.
  - `{"type":"push","do":"off","id":3}`: turn them off.
- **Answer:** `{"type":"push","id":2,"on":true,"subscription":{"endpoint":"...","keys":{"p256dh":"...","auth":"..."}}}`. `subscription` is absent when the app holds none. A failed `on` adds `"error"`: `"blocked"` (Android blocks the notifications) or `"failed"`.
- **Everything else is ignored** (no reply, nothing happens): any other text or type, extra keys, a string over 256 characters, a message from a frame other than the main frame, or from any other origin. The app logs that it ignored one (character count only) under `SalaApp` in logcat and in the probe panel.

## Attaching files

The composer's paperclip opens Android's file picker (`onShowFileChooser` in `SalaActivity.kt`, rules in `FileChooser.kt`). "Photos and videos" is limited to images and videos, "Files and camera" takes any file, and both allow several at once.

An input that takes any file or any image (both of the composer's) gets a chooser that also offers the phone's camera app, for one photo at a time; there is no video recording. The camera writes into the app's cache (`camera/`, shared through the FileProvider). A canceled or unused file is deleted at once, and a photo handed to the page is deleted after a day, at the next start or chooser. The app declares no `CAMERA` permission: the intent does not need it, and declaring it would require a runtime grant.

**Photo picker (0.3.1):** an input whose `accept` holds only `image/*` and/or `video/*` (the composer's "Photos and videos") opens Android's photo picker (a grid of the phone's photos and videos, Google Photos among its sources) through the `PickVisualMedia` / `PickMultipleVisualMedia` contracts of `androidx.activity`, with no camera. Any other `accept` (none, `*/*`, `.pdf`, `image/png`, a mix) keeps the documents chooser with the camera. If the picker cannot open, the documents chooser opens instead. The rule is `FileChooserLogic.photoPickerMedia`.

The probe bar logs `file chooser: opened (...)` (`opened (photo picker, image+video, multiple)` for the picker; `photo picker could not open (...)` before the fallback), then `file chooser: N file(s) picked` (0 when canceled) or `file chooser: could not open (...)`.
