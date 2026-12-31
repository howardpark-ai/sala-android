# The page contract

What the web pages and the app may rely on. The page side lives in the web app, in another repository. `PageBridgeDocTest` holds the names and
message shapes here to the app's code, so change both together.

## The user agent token

The app appends ` salaapp/<version>` to the WebView's user agent, last. A page reads the installed app's version from it; a browser has no such token.

## `window.salaApp`

Added with `WebViewCompat.addWebMessageListener` (not `addJavascriptInterface`) and allowed for the origins `https://board-app.<domain>` and
`https://sala-app.<domain>` only. The page calls `postMessage(string)` and hears answers on `onmessage`. It should test `window.salaApp` first: it
does not exist in a browser, nor in a WebView that cannot take page messages.

### Page to app

```json
{"type":"call"}
{"type":"push","do":"status","id":1}
{"type":"push","do":"on","id":2,"key":"<key>"}
{"type":"push","do":"off","id":3}
```

- `call` opens the call screen and starts the call, asking for the microphone and notification permissions first when they are not granted; nothing
  happens when a call is already running. The call notification opens the call screen; Back from it returns to the sala screen. No answer: the page
  learns that the call began only by the phone's own call UI. Whitespace outside the quotes is tolerated.
- `push` `status` asks whether notifications are on, `on` turns them on, `off` turns them off. `<key>` is the server's public push key (87 characters
  of base64url). `id` is a number of at most nine digits that the answer repeats.
- The page writes the push messages with `JSON.stringify` (`static/v3-push.js` in salamander): they are matched with their keys in this order.
- Everything else is ignored (no reply, nothing happens): any other text or type, extra keys, a string over 256 characters, a message from a frame
  other than the main frame, or from any other origin. The app logs that it ignored one (character count only).

### App to page

Every `push` message is answered:

```json
{"type":"push","id":2,"on":true,"subscription":{"endpoint":"...","keys":{"p256dh":"...","auth":"..."}},"withdraw":true,"error":"failed"}
```

- `subscription` and `withdraw` are absent when the app holds no subscription. `withdraw` says the app takes a withdrawn notice.
- `error` is there only when `on` failed: `blocked` (Android blocks the notifications) or `failed`.

## `window.SalaAppBridge`

The app's own update, driven from the web sidebar. It is added with `addJavascriptInterface`, because the page needs an answer at once, so every method
first checks that the WebView's main frame is on the sala origin.

| Method | Does | Returns |
|---|---|---|
| `state()` | reads the updater | the JSON below |
| `check()` | starts a check | `ok` |
| `install()` | does the button's action: update when one waits, a new check after a result, nothing while busy | `ok` |

`check()` and `install()` run on the main thread, later. Anywhere but the sala origin, `check()` and `install()` return `none` and do nothing, and
`state()` returns the JSON with an empty version and no update.

```json
{"version":"1.2.3","code":4,"update":"downloading","latest":"1.2.4","percent":50,"text":"...","action":"..."}
```

- `update` is one of `none`, `checking`, `available`, `downloading`, `verifying`, `permission`, `installing`, `failed`.
- `percent` is 0 to 100 while downloading, else -1.
- `text` and `action` are the app's own lines, to show as they are.

## A photo the app puts into the composer

When the page that asked for a camera photo is gone ([Attaching files](sala-screen.md#attaching-files)), the app reaches the new page through these, so the page keeps them:

- `#file-input`, the composer's any-file input: the app sets its files and fires `change`.
- The `.compose-row` around it, laid out while the composer is on the screen.
- `SalaHost.now` and `SalaHost.nowName`, the shown chat's machine and session; `nowName` is empty until a session is chosen. They must name the same chat again after a reload, or the photo keeps waiting.
- `#send-status`, the composer's status line.

The app's part ends when `change` is fired. The upload after it, holding Send while it runs, and keeping the chip across a reload or a closed app are the page's part: without them a photo already handed over can still be lost.
