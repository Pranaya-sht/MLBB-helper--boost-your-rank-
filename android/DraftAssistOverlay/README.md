# DraftAssistOverlay (Android)

Floating overlay for MLBB draft advice. A user-approved one-frame scan reads the
top blue/red ban strips, left blue ally picks, and right red enemy picks. The
review panel lists proposed hero names by slot and lets you correct or omit each
one. Tap **Get Advice** to use the reviewed scan and show recommendations first.

## Limits (this build)
- Scan supports the Pad 6 landscape draft layout and 133 distinct heroes with local icons and collected portrait samples. Recent icons are from MLBBDex / Mobile Legends Wiki (CC BY-SA). Skins may still need manual correction.
- Filled ban slots and visible pick portraits appear in separate blue/red review rows. Uncertain names must be checked and corrected; a blank name can be typed or its row unchecked. Loading and gameplay screens are not draft inputs.
- Screen capture consent is requested for every scan. Frames are sent only to the configured API and are not saved by the app.
- No memory reads / input injection / automation

## First draft-pick test

1. Start the API on your PC:
   ```powershell
   cd "c:\Users\prana\OneDrive\Desktop\mlbb helper"
   .\.venv\Scripts\python.exe -m uvicorn api_server:app --host 0.0.0.0 --port 8000
   ```
2. Open `android/DraftAssistOverlay` in Android Studio. Sync Gradle with **JDK 17**;
   the project includes a Gradle 8.2 wrapper and uses Android SDK 34. If Studio
   asks to install SDK 34 or its Build Tools, accept. Set the Gradle JDK in
   **Settings → Build, Execution, Deployment → Build Tools → Gradle**.
3. Select a device and press **Run**:
   - **Emulator:** Device Manager → Create Virtual Device → choose a phone and
     download a system image. Enter `http://10.0.2.2:8000` as the API URL.
   - **Real phone:** enable Developer options and USB debugging, connect by USB,
     approve the phone's debugging prompt, then select it in Android Studio.
     Keep phone and PC on the same Wi-Fi. Use `ipconfig` to find the PC's LAN IPv4
     address and enter `http://<PC-IP>:8000` in the app.
4. Tap **Test API connection**. It should show the hero count and model status.
   If it fails on a real phone, open `http://<PC-IP>:8000/health` in the phone's
   browser and check the PC firewall's private-network access for port 8000.
5. Tap **Start Draft Assist**, grant **Display over other apps**, then tap Start
   again. Return to MLBB. The overlay begins as a small **Draft | Scan | Open**
   bar; drag **Draft** to move it. During a draft, tap **Scan** and approve the
   Android capture dialog. The review panel opens with blue/red ban and pick
   rows. Correct each name, uncheck any row you cannot verify, then tap
   **Get Advice**. You can also enter
   any hero manually by tapping the search field. Tap **Close** to return to
   the small bar. Use **Undo last** or **Clear draft** to correct entries.
6. For a quick check, add **Tigreal** as Ally, **Layla** as Enemy, and **Fanny**
   as Ban. Select your team's side and tap **Get Advice**. Suggested picks and
   bans should appear. **Stop** removes the overlay and notification.

The emulator is a virtual phone; it does not need to be connected to a physical
phone. `10.0.2.2` is the emulator's address for the host PC's loopback service.

## Bundled data
Hero/item JSON is copied from the Python catalogs into `app/src/main/assets/`.
Refresh with:
```powershell
.\.venv\Scripts\python.exe scripts\sync_android_assets.py
```

## Credits
Visible in-app under **Credits / About**:
- Game data © Moonton
- Item metadata via MLBB-API / RoneAI (BSD-3-Clause)
- Win model trained on Liquipedia tournament drafts (ladder meta may differ)
