# Play declaration: ACCESS_BACKGROUND_LOCATION

Paste-ready text for Play Console ▸ App content ▸ Sensitive app permissions ▸ Location permissions, and the demo video the owner will record. The in-app disclosure is already built (`BackgroundLocationDisclosure`, `android/feature/settings/src/main/kotlin/com/mwbm/clearlist/feature/settings/StoreLocations.kt`). Its strings are `stores_background_title`, `stores_background_message`, `stores_background_not_now` and `stores_background_continue`.

The privacy policy quotes the same sentence (`web/src/pages/Legal.tsx`, still marked `DRAFT, NOT YET APPROVED`). The phone's live position for store arrival is processed on the device and is not sent to ClearList's servers. Data safety ticks Approximate and Precise location for place coordinates that do leave the phone (`PLAY_CONSOLE_ANSWERS.md` §2.2), not for this live position.

<a id="what-the-disclosure-says"></a>

## What the disclosure says

Shown after foreground location is granted, and before Android's "Allow all the time" page. Only Continue goes on to that page. Not Now, Back, or a tap outside asks for nothing.

```
Location in the Background

ClearList uses your location in the background, even when the app is closed, to notice when you arrive at a store you saved and remind you of its list.

[Not Now]  [Continue]
```

<a id="declaration"></a>

## Declaration

| Field | Paste |
|---|---|
| Permission | `android.permission.ACCESS_BACKGROUND_LOCATION` |
| Does your app access location in the background? | Yes |
| Feature name | `Store arrival reminders` |
| Is the feature core / does the user expect it? | Yes. It is off until the user turns it on in Settings › Features › Store Locations, and the disclosure above is shown before the system prompt. |
| Why background access is required | Android reports a geofence entry only to an app allowed location all the time, and the arrival happens when the app is closed. |

Feature description (447 characters):

```
Store arrival reminders: when the user arrives at a store they saved in ClearList, the app shows a notification reminding them of the list linked to that store, even when the app is closed. It is off until they turn it on in Settings > Features > Store Locations. Android reports a geofence entry only to an app allowed location all the time. The phone's live position for this reminder is processed on the device and is never sent to our servers.
```

How the user turns it off, if the form asks: Not Now on the disclosure; turn arrival alerts off under Settings › Features › Store Locations; delete the saved stores; or set ClearList's location permission to anything other than "Allow all the time" in Android settings.

<a id="demo-video-script"></a>

## Demo video script

About a minute. Record on an Android 11 or newer device (or an emulator of that version) with a fresh install, a list named Groceries, and the starting position away from the store you will save. Android 11 and later show the "Allow all the time" step as the app's location settings page, which is what the disclosure leads into. On an emulator, keep Google Maps open in the background so Play services' geofencer receives the moves. Captions in brackets are on-screen text, not spoken over the disclosure: hold that screen long enough to read.

1. **[Store arrival reminders]** Open ClearList. On the Lists screen, tap **Settings** (the sliders at the top right).
2. Scroll to **Features** and tap **Store Locations**. The banner says location access is required.
3. Tap **Enable Location**. If Android asks about notifications, tap **Allow**.
4. Android's location prompt: choose **Precise** and **While using the app**.
5. **[Prominent disclosure, before the system prompt]** ClearList shows its own dialog, not Android's. The title is **Location in the Background**. The message is: "ClearList uses your location in the background, even when the app is closed, to notice when you arrive at a store you saved and remind you of its list." The buttons are **Not Now** and **Continue**. Hold so both can be read. Say, if you narrate, that Not Now would stop here and would not ask Android for background location. Tap **Continue**.
6. Only then does Android's location page for ClearList appear. Choose **Allow all the time**, then return to the app. The banner is gone.
7. Tap **+**, name the store Tesco Extra, and tap **Use Current Location**. The store appears under Saved Stores. Set **Linked List** to Groceries.
8. **[The app is closed]** Leave ClearList: home screen, then Recents, and swipe ClearList away.
9. Move the device from somewhere else to the store (emulator: Extended controls ▸ Location, two points or a route). **[Arriving at the saved store]**
10. The notification arrives with the app closed: title **You're at Tesco Extra**, text **Start shopping for Groceries?**
11. Tap the notification. ClearList opens on Groceries. End.

That is the feature in use: the disclosure first, then the geofence reminder while the app is not open.
