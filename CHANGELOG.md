# Changelog

Newest first.
The list is partial: it holds the changes that this repository's history, documents and code comments tie to a version.
This repository's history starts at 0.5.16.

## 0.5.21

- Restores the code of 0.5.19, which 0.5.20 left out, as versionCode 33.

## 0.5.20

- The code of 0.5.18 again, as versionCode 32, to go back from 0.5.19.

## 0.5.19

- Back from a tapped notification or link no longer walks the pages seen before it.

## 0.5.18

- The browser sign-in gets its answer on a verified app link instead of a custom scheme that another app could claim. Where the phone has not verified the link, the sign-in says so and stops.

## 0.5.17

- A tapped link to the Shell's page opens on the app's signed-in address.

## 0.5.14

- A loading screen covers the old page from a tap, or a link from outside, until the tapped page shows.

## 0.5.13

- A launch while a browser sign-in was still open shows the "sign in" button instead of a blank screen.

## 0.5.10

- A first page that fails to load shows a screen with a retry button.

## 0.5.9

- The app's own address moved to `board-app.<domain>`: sign-in, update, upload and notification unsubscribe go there.

## 0.5.7

- The signed-out screen has a check-for-update button.

## 0.5.6

- The sign-in browser tab is no longer ephemeral by default.

## 0.5.5

- The sign-in browser tab became ephemeral.

## 0.5.3

- The update is started from sala's web sidebar; the 0.5.2 update strip and its update line were removed. The current app shows a strip again once an update is started (see [docs/records-and-updates.md](docs/records-and-updates.md)).

## 0.5.2

- The browser sign-in picks an installed browser that supports Auth Tab, not only the default one.
- The sign-in in flight is stored, so it survives a restart of the app's process.

## 0.4.0

- The browser sign-in is back, as a fallback when the native sign-in cannot start.

## 0.3.1

- A file input for photos or videos opens Android's photo picker.

## 0.0.6

- Native Google sign-in through Credential Manager; the browser sign-in was removed.

## 0.0.3

- Browser sign-in (used until 0.0.5).
