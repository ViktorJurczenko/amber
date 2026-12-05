<a id="top"></a>

<p align="center">
  <img src="docs/amber_banner_lightMode.png#gh-light-mode-only" alt="Amber" width="600">
  <img src="docs/amber_banner_darkMode.png#gh-dark-mode-only" alt="Amber" width="600">
</p>

> Memories, people and places at hand, to help elderly people stay active and independent, and give their loved ones peace of mind.

**[Figma](https://www.figma.com/design/wHW7M7HObl4S22BM02lFiK/View?node-id=0-1&t=pVwS4cfDWgUvTzio-1)**: Design mockups of the Amber app, showing the screens and navigation for both family members and elderly users.

**[Amber Presentation (PDF)](Amber%20Presentation.pdf)**: document presenting the Amber app, written for the healthcare professionals and families we are in contact with.

**Contents:** [App Description](#app-description) · [Research Background](#research-background) · [Architecture](#architecture) · [Using Amber](#using-amber) · [Sensor Use](#sensor-use) · [Offline Mode](#offline-mode) · [Setup](#setup) · [Contribution Guidelines](#contribution-guidelines) · [Team and Contact](#team)

---

## App Description

Memory declines with age, and recent memories are usually the first to fade, while older ones, from childhood, family life or travels, remain accessible much longer. Revisiting these memories with loved ones is a recognised way to stay mentally active and socially connected. **Amber** is an Android app inspired by two established approaches, reminiscence and cognitive stimulation. Loved ones, whether family members, friends or other people close to the person, build a shared collection of memories: they take photos with the **camera**, record voice memos with the **microphone**, and **location** tagging anchors each memory to where it happened. Their loved one then revisits these memories through simple, interactive photo stories. Beyond memories, Amber supports everyday independence: a calendar with appointment reminders, a board presenting the people of the circle, a map of memories, and step-by-step walking guidance to familiar places.

Amber is designed as a **prevention tool**. It targets elderly people, such as grandparents, with no memory troubles or only early signs of dementia, who already own a smartphone and are comfortable using it. Early adoption is essential: as memory troubles progress, learning to use a new tool becomes increasingly difficult. Amber is therefore aimed at today's and future generations of elderly people, who are familiar with smartphones, and is not designed for the moderate or severe stages of dementia.

Amber targets two user groups, represented by two fictional personas: elderly people like **Arthur**, who want an easy and enjoyable way to revisit their memories and stay mentally active, and their loved ones, such as family members and friends, like **Priya**, who want a simple way to share photos and voice memos of the memories they have in common. Amber is meant for all the loved ones rather than a single designated person, and is not here to replace medical attention. It's a tool to facilitate connection between the elderly person and their loved ones.

### Personas

*The personas below are fictional examples that represent our target users; they are not real people.*

|                   | Arthur: Elderly persona                                                                                 | Priya: Loved one persona                                                           |
|-------------------|---------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------|
| **Age**           | 74                                                                                                      | 45                                                                                 |
| **Situation**     | Retired, no diagnosis, occasional memory lapses; uses his Android phone daily                           | Arthur's daughter, with a busy schedule but close to her father                    |
| **Needs**         | An easy, frustration-free way to revisit his memories and stay mentally active                          | A simple way to share photos and voice memos of shared memories with her father    |
| **Uses Amber to** | Browse photo stories, listen to voice memos, check his appointments and find his way to familiar places | Share photos, voice memos and texts, and save the places that matter to her father |

---

## Research Background

Amber draws on **reminiscence**, which uses personal photos and voice memos as cues to evoke autobiographical memories. Our design choices are based on the scientific literature summarised below and on discussions with healthcare professionals. Amber is meant to *support* everyday life and family ties, not to diagnose, treat or prevent any disease.

**Target.** Elderly people, such as grandparents, with no memory troubles or only early signs of dementia, who already use an Android smartphone. Most of the evidence below comes from studies of people already living with dementia, mainly Alzheimer's disease (the most common form, roughly 40-60% of cases). Amber applies these findings earlier, as a preventive tool, and makes no claim to prevent dementia.

### What the evidence supports

- **Remote memories are preserved longer.** Old autobiographical memories often remain accessible after recent memory has declined, so reminiscence draws on abilities that still work instead of asking the person to learn something new. Amber therefore favours old memories over recent ones.
- **Recommended, with modest benefits.** Clinical guidelines recommend considering reminiscence for people with early to moderate dementia. Systematic reviews report small positive effects on cognition, mood, communication and quality of life, and no evidence of harm. These effects are modest and do not always last without continued stimulation.
- **Multisensory, personalised cues work best.** Photos, voices and places from the person's own life, revisited regularly.
- **Emotion outlasts memory.** People can stay happier after a pleasant experience even if they forget it.
- **Loved ones matter.** Involving relatives improves quality of life, and social isolation increases dementia risk.

### Known risks and how Amber addresses them

We also looked specifically for drawbacks. The evidence suggests that viewing photos does not directly "damage" memories (there is no direct evidence of this in dementia), but photos can interact with vulnerabilities that are already present.

| Risk                                  | Why it matters                                                                                                                | Design response                                                                                                                                                                                                                                                  |
|---------------------------------------|-------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Source confusion / false memories** | With memory troubles, people may struggle to tell what they remembered from what they were told (e.g. a loved one's caption). | The person only browses; all content is added by loved ones. Captions should stay factual (correct dates and places), and information from loved ones should remain distinguishable from the person's own memories. **Planned:** dates and places can be hidden. |
| **Distressing photos**                | Emotions can persist after the event is forgotten; photos of bereavement or conflict may upset.                               | Only circle members can add content. Moderation (approval before the person sees a memory) and photo/word filtering are **planned**.                                                                                                                             |
| **Pressure to perform**               | Memory tests ("Don't you remember?") can cause frustration and a feeling of failure.                                          | The experience is limited to looking and listening, with no scoring and no correction. Any future question would be optional, simple and low-pressure.                                                                                                           |
| **Temporal confusion and grief**      | Old events may feel recent, so photos of deceased relatives can resurface grief.                                              | **Planned:** loved ones can hide photos that repeatedly cause distress.                                                                                                                                                                                          |

**Confidence.** The idea that a reactivated memory becomes temporarily modifiable (reconsolidation) is a theoretical mechanism, supported by experiments on healthy adults but not by studies in dementia. Source confusion is the better-supported risk, which is why we focus on it.

**Sources.** This section summarises the scientific literature we consulted but does not list references. If you would like the sources behind a specific claim, please [contact us](#team) and we will be happy to share them.

---

## Architecture

### Split-App Model

Amber has **no separately hosted backend**. It is a fully native Android client backed by managed Firebase services, including project-owned server-side Cloud Functions:

| Service                      | Role                                                                                                                                                                                                                                                                                          |
|------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Firebase Authentication**  | User identification, login flows and role management                                                                                                                                                                                                                                          |
| **Cloud Firestore**          | Storage of user profiles, roles, care circles and memberships, people without an account, saved places, invitations, stories, appointments, and *metadata* about media (description, author, `storagePath`, …), but not the files themselves; access is protected by Firestore Security Rules |
| **Firebase Storage**         | Storage of photos, voice memos and profile photos (Firestore only keeps their paths)                                                                                                                                                                                                          |
| **Firebase Cloud Functions** | Server-side operations for redeeming invitations, deleting accounts and their associated data, provisioning a dedicated Storage bucket for each care circle, and computing walking routes (the Routes API key stays on the server)                                                            |

### Code Architecture

The app follows the **MVVM** pattern: composables render the UI, ViewModels hold the UI state and handle events, and repositories manage all external access. ViewModels never depend on Firebase directly; only the data layer communicates with it, which allows each layer to be tested with fakes.

TODO: add the architecture diagram 

### Multi-User Support

- **Authentication:** Firebase Authentication provides secure sign-in.
- **Roles:** each account is either a loved one (**Caregiver**) or the elderly person (**Patient**), each with its own permissions and interface.
- **Care circles:** each circle gathers a single elderly person and any number of loved ones. A loved one can belong to several circles and switch between them.
- **Isolation:** Firestore and Firebase Storage Security Rules restrict each care circle's data to its own members, so profiles, photos and stories are never visible across circles.

---

## Using Amber

Amber is available in English and French, and follows the language of the phone.

### Getting started

1. Open Amber, tap **Sign in with Google**, and accept the Terms of Service and the Privacy Policy.
2. On the first sign-in, create a profile with a name, a surname, an optional nickname and an optional profile photo, then choose **Caregiver** (loved one) or **Patient** (elderly person).
3. Join a care circle:
   - A **Caregiver** creates a new care circle or enters an invitation code to join an existing one.
   - A **Patient** enters an invitation code received from a loved one.
   - To invite someone, a caregiver opens **Setting > Create Invitation**, generates a code and shares it. Each code can be used once and expires after 30 days.

### As a loved one

- **Add memories** from the **Upload** tab: **Upload Picture** takes a photo with the phone's camera app or chooses one from the gallery, **Upload Audio** records a voice memo, and **Upload Text** adds a written story with a title. Each memory has a description and, optionally, a date, a place, and the people involved, including people who have no Amber account. Uploads can be queued offline and are sent when the phone reconnects.
- **Follow appointments** on the calendar of the **Home** screen, which highlights the days with an appointment. 
- **Save places** that matter, such as home, the doctor or the pharmacy, from **Setting > Saved places**, either by searching an address or by using the current position. Saved places can be renamed or deleted.
- **See the people** of the circle from **Setting > All people in my care circle**.
- **Manage care circles** from **Setting**: create a new circle, join another one with an invitation code, or switch the active circle with **Switch Care Circle**.

### As the elderly person

- **Revisit memories** from the **Medias** tab, with **See Pictures** (photos can be zoomed in), **See Audios** and **See Texts**. Each memory can display its date, its place, who added it and who appears in it; tapping a person shows all the memories shared with them.
- **See loved ones** with **See my loved ones** on the **Home** screen, which presents the people of the circle with their photos.
- **Check appointments** on the calendar of the **Home** screen.
- **Explore the map** from the **Map** tab: memories are pinned where they happened, the user's position is shown, and memories within about 100 m are pointed out. Places can also be looked up by name.
- **Go somewhere** from the **Home** screen or the map: the user chooses a destination among today's appointments, the saved places, the places of memories, or a searched address. Amber then guides them on foot step by step, finds a new route if they take a wrong turn, and announces their arrival.

### For everyone

- **Appointment reminders:** the elderly person and the loved ones attending an appointment can set a notification before it.
- **Sign out** or **Delete account** from **Setting**. Account deletion is available to both roles and requires confirming the Google account. It is permanent and removes everything the user uploaded; Amber warns the user first if they are the last member of a circle or its last **Caregiver**.

## Sensor Use

Loved ones use the phone's camera and microphone to add memories to a care circle. Location services help the elderly person revisit memories by the place where they happened and find their way to familiar places.

| Sensor or feature  | How Amber uses it                                                                                                                                                                                                                                                                          |
|--------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Camera**         | Loved ones take a picture with the phone's camera app, or choose an existing one from the gallery, before uploading it. Every user can also take a profile photo.                                                                                                                          |
| **Microphone**     | Loved ones record a voice memo in the app and upload it with a description for the circle.                                                                                                                                                                                                 |
| **Place search**   | Places are suggested by name or address when tagging a memory, saving a place, looking up a place on the map, or choosing a destination. Amber uses Android's Geocoder to suggest places.                                                                                                  |
| **Location (GPS)** | The memories map shows the user's position and points out the memories within about 100 m; guidance follows the user's position along the walking route; **I'm here now** saves the current position as a saved place. The position on the map works without internet, as it uses the GPS. |
| **Notifications**  | Amber shows reminder notifications before appointments, at the scheduled time, even after the phone restarts.                                                                                                                                                                              |

Amber asks for microphone permission the first time a loved one records a voice memo, and for location permission when the map, the guidance, or **I'm here now** first needs it. Taking a picture opens the phone's own camera app, so Amber needs no camera permission. Searching for places and finding a walking route require a network connection.

Amber reads the position only when it is needed: while the memories map is on screen (it stops a few seconds after the map is closed or the app goes to the background), while locating a saved place, and during guidance, which keeps running when the phone is locked and stops on arrival or when the user ends it. Without location permission, the map still works, without the user's position. To compute a walking route, Amber sends the starting point and the destination to its Cloud Function, which requests the route from Google's Routes API without storing the position. Apart from this, the position stays on the phone and is never shared with the care circle: loved ones cannot see where the elderly person is, as Amber has no such feature.

## Offline Mode

- **Viewing:** story and media metadata are cached by Firestore's built-in offline persistence. Photos and voice memos already opened or added on this phone are kept in an on-device media cache, which removes the least recently used ones first when it is full. This lets the elderly person keep browsing their memories without a connection. **Coil** only decodes and displays these files; it doesn't download them or keep them on disk.
- **Adding:** a new photo, voice memo or text is first saved on the phone, in an **outbox** that is never cleared to free space, so it can be added offline. **WorkManager** sends it once connectivity returns, even if the app was closed in the meantime: the file goes to Firebase Storage before its metadata goes to Firestore, so a media item never points at a missing file.
- **Guidance:** the last walking route found is kept on the phone, so the guidance can continue if the connection drops; finding a new route requires a connection.
- **Privacy:** signing out or deleting the account erases from the phone the cached media, the outbox, the profile photos, the last walking route and the appointment reminders. Media not sent yet would be lost, so the app warns first.

---

## Setup

> The use of this code requires our prior permission - please [contact us](#team).

### Prerequisites

- **Android Studio** (recent version) with **JDK 17** or later
- An Android phone or emulator running **Android 9 (API 28)** or later
- **Node.js 22** and the **Firebase CLI** (`npm install --global firebase-tools`), to run the Firebase emulators and the Cloud Functions tests
- The project's **`google-services.json`** and a **Google Maps API key**, which are not included in the repository and can be requested from the team

### Build and run

1. Clone the repository and open it in Android Studio:
   ```bash
   git clone https://github.com/Amber-2-0/amber.git
   ```
2. Place `google-services.json` in the `app/` folder.
3. Add the Maps key to `local.properties` at the root of the project (without it, the app still builds but the map shows no tiles):
   ```properties
   MAPS_API_KEY=your_key
   ```
   Walking routes are computed by a Cloud Function, whose Google Routes API key (`ROUTES_API_KEY`) is stored as a Firebase secret and is only needed to deploy the functions.
4. Once Gradle has synced, run the `app` configuration on your phone or emulator (or run `./gradlew installDebug`).

### Run the checks

The tests never access the production Firebase project; they rely on test doubles or on the local Firebase emulators.

```bash
# Formatting (CI fails if the code isn't formatted)
./gradlew ktfmtFormat

# Build, lint and unit tests, with the Firestore and Storage emulators for the rules tests
firebase emulators:exec --only firestore,storage './gradlew check'

# Instrumented (UI) tests, on a connected phone or emulator
firebase emulators:exec --project demo-amber --only auth,firestore,functions './gradlew connectedCheck'

# Cloud Functions tests
npm ci --prefix functions && npm test --prefix functions
```

---

## Contribution Guidelines

External contributions require our prior permission: please [contact us](#team) before opening an issue or a pull request. Team members follow the rules below.

- **Branches:** create a branch from `main` named after its purpose (`feature/...`, `fix/...`, `style/...`, `chore/...`), and never push directly to `main`.
- **Small, focused PRs:** aim for around 500 lines or fewer for UI changes and 200 to 500 lines for logic changes. Keep a feature's code and its tests in the same PR.
- **Commits:** start messages with their type, e.g. `fix:`, `test:`, `refactor:`, `doc:`.
- **Architecture:** follow MVVM; ViewModels must never import Firebase, only the data layer does.
- **Text and translation:** user-visible text goes in `strings.xml` with its French version in `values-fr`, never hardcoded in Kotlin. See `UI_CONVENTIONS_AGENT.md` for the UI conventions.
- **Tests:** add unit tests and UI tests for new behaviour, using fakes or mocks for repositories; tests must never reach the network or live services. UI tests check elements through test tags.
- **Checks:** format with `ktfmtFormat` and make sure the CI passes (build, lint, tests and coverage) before asking for a review.
- **Pull requests:** fill in the PR template, with screenshots and a navigation video for UI changes, and get a review from a teammate before merging.
- **Credits:** add a credit line at the top of each file you write or modify, e.g. `// Written by [author], with assistance from [AI agent, if any]` or `// Modified by [author], with assistance from [AI agent, if any]`, and keep existing credits.
- **AI agents:** coding agents follow `AGENTS.md`.

---

## Team

Amber is a **student project**. Its code, name and manually designed logo may not be used, copied or adapted without our permission. 
For any request, including the sources behind our research or feedback on the app, please contact us at **amber.committees@gmail.com**.

| Member                                                 | Role                                             |
|--------------------------------------------------------|--------------------------------------------------|
| [@Alaabrine](https://github.com/Alaabrine)             | Backend + Frontend                               |
| [@camomille299](https://github.com/camomille299)       | Frontend + External communication                |
| [@feiyang2521](https://github.com/feiyang2521)         | Frontend                                         |
| [@LaMaier](https://github.com/LaMaier)                 | Frontend + Logo + support External communication |
| [@MeiliV](https://github.com/MeiliV)                   | Frontend + External communication                |
| [@nehachak1](https://github.com/nehachak1)             | Backend + support Frontend                       |
| [@ViktorJurczenko](https://github.com/ViktorJurczenko) | Backend                                          |

---
<p align="center">
  <a href="#top">↑ Back to top</a>
</p>
