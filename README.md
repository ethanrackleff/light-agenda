# Agenda for Light Phone III

Agenda brings Notion Calendar to the Light Phone III. Open a date to see the events and dated Notion pages from your selected calendars. Agenda checks for updates every 30 minutes and keeps recent months available offline. You can leave your computer at home after pairing.

**0.1.2** · Independent community tool · [Build and install](#build-and-install) · [Connect Notion](#connect-once) · [Using Agenda](#read-the-calendar)

<p align="center">
  <a href="docs/screenshots/month.png"><img src="docs/screenshots/month.png" width="32%" alt="Agenda month view with May 12 circled and dots under dates on the Events calendar"></a>
  <a href="docs/screenshots/day.png"><img src="docs/screenshots/day.png" width="32%" alt="May 12 agenda with a morning run, design review, lunch and book club"></a>
  <a href="docs/screenshots/event.png"><img src="docs/screenshots/event.png" width="32%" alt="Book club details showing the time, library room and source calendar"></a>
</p>
<p align="center"><em>Month, day and event details · Light SDK previews with sample events</em></p>

Agenda is read-only and installs alongside Light’s Calendar tool. This repository distributes the source. You’ll need a Mac to run the included pairing helper.

## Build and install

Install JDK 17, Android SDK Platform 36, Android SDK Build Tools 36.0.0 and Apple’s Command Line Tools. The project includes Light SDK 0.4.8 and the Gradle wrapper. The first build downloads dependencies, including packages from JitPack.

On your Mac, run these commands in Terminal. If you’ve already cloned the repository, start in its root and skip the first two lines.

```sh
git clone https://github.com/ethanrackleff/light-agenda.git
cd light-agenda
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
./build.command
/usr/bin/python3 -B scripts/pair_test.py
```

The build runs the Kotlin tests, creates a signing key on your Mac and generates two files in `build/`. Keep the private key in `.signing/` for future updates. Never upload it.

1. Enable Developer Mode for your phone in the [Light dashboard](https://dashboard.thelightphone.com/). Connect the phone to your Mac with a USB data cable.
2. On the phone, open **Settings → Developer → Tool Manager**. In Chrome, open the full address shown on your phone and enter its pairing code.
3. For a first install, open **Developer → Developer Keys** and upload `Agenda-0.1.2-developer-key.txt`. This is the public certificate fingerprint. Trusting it allows installation of tools signed with your key.
4. In **Developer → Upload Tools**, choose `Agenda-0.1.2-debug.apk`. Once the upload succeeds, exit Tool Manager and open **Agenda** in the Toolbox.

For updates, build with the same signing key and upload the new APK. The package name is `dev.rackleff.calendar`.

## Connect once

1. With the phone online, open **Agenda → Connect → Scan Code** and allow camera access.
2. On the Mac, double-click **pair.command** or run `/bin/sh ./pair.command` from the repository root. Keep the adjacent **scripts** directory in place.
3. In the browser, choose the workspace linked to your Notion Calendar. Review Notion’s permissions. Its user authorization can cover other workspace content and allow writes. Agenda only calls the calendar event listing tool.
4. Scan the code in the Mac’s Agenda window. Treat it as private. The window closes after 90 seconds or when it loses focus. If the code expires, run the helper again.
5. Check for a sync time and the expected calendars on the phone. Go back to the month. The Mac can now go offline.

<p align="center">
  <a href="docs/screenshots/connect.png"><img src="docs/screenshots/connect.png" width="36%" alt="Notion Calendar setup showing the Scan Code button"></a>
  <a href="docs/screenshots/sync.png"><img src="docs/screenshots/sync.png" width="36%" alt="Connected calendars, last sync time and the Sync Now button"></a>
</p>
<p align="center"><em>Before and after pairing · Light SDK previews with sample calendars</em></p>

The helper uses a local browser callback, OAuth and PKCE. It passes a one-time code and verifier to the phone. The phone exchanges them directly with Notion and stores the rotating tokens with the calendar in a private, encrypted file protected by Android Keystore. The Mac helper never receives the access or refresh tokens. There is no companion server.

## Read the calendar

- A solid circle highlights today. A dot appears only on dates with an entry from a calendar named **Events**. Tap any date, including an unmarked one, to see entries from all selected calendars.
- Tap an entry for its full title, date, time, source and location when available. Use the bottom arrows to change months or days and the top-left back arrow to return.
- Change events and calendar selections in Notion Calendar. Agenda skips hidden or deselected calendars, cancelled events and declined invitations. All-day entries keep their dates across time zones. Timed events follow the phone’s time zone.
- The gear opens the sync time, source list and **Sync Now**. The tool schedules the current month and the month being viewed every 30 minutes. Android may postpone background work while asleep. Opening a month also fetches it if missing or at least 30 minutes old.
- Up to four months remain available offline. A failed or incomplete refresh keeps the previous data. **Sync issue** opens settings. For an expired grant, scan a fresh code. If Notion reports a calendar error, check the connected accounts in Notion Calendar.
- **Disconnect** clears this phone’s stored data and stops scheduled sync. To revoke the authorization at Notion as well, remove Agenda from the connected workspace in **Settings → Notion MCP**.

## Implementation

[Calendar sources](tool/src/main/kotlin/dev/rackleff/calendar) · [Tests](tool/src/test/kotlin/dev/rackleff/calendar) · [Tool metadata](tool/lighttool.toml)

The phone sends a date range and time zone to [Notion’s hosted MCP service](https://developers.notion.com/guides/mcp/build-mcp-client). Its only tool call is [notion-calendar-list-events](https://developers.notion.com/guides/mcp/tools-calendars-reference). Each reply includes the calendar selection flags. Only event identifiers, titles, times, locations and calendar labels are retained. Agenda does not operate on invites, send messages, or add another set of alerts.

[Agenda license](LICENSE) · [Light SDK license](LICENSE-light-sdk) · [Light sideloading guide](https://github.com/lightphone/light-sdk/blob/main/docs/sideloading/README.md)
