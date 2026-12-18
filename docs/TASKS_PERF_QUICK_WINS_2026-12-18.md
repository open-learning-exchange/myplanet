# myPlanet refactor round: performance quick wins (10 work orders)

date: 2026-12-18 · base commit: `8065180` (`master`, "all: smoother importing (fixes #19225) (#19226)")
open PRs checked (42, all open at writing time): #19246 #19245 #19244 #19240 #19239 #19238 #19237
#19236 #19235 #19234 #19233 #19223 #19113 #19036 #19013 #18949 #18045 #18029 #17832 #17811 #17694
#16594 #15951 #15825 #15824 #15820 #15808 #15559 #15267 #15266 #15226 #15108 #14883 #14650 #14427
#13928 #13657 #13604 #13355 #13287 #10993 #4075

**Off-limits rule used.** This plan excludes every file touched by any open PR (1,021 paths), not
only the week-old "merge"/review-ready ones (#19223 #19233 #19235 #19238 #19239 #19240). The hot
files named below as "leave alone" are all owned by an open PR.

**Focus.** Performance quick wins: per-bind work on hot RecyclerViews, regex recompilation, and
independent suspend reads that run one after another. The data layer was swept first: every free
DAO already batches `IN` queries and chunks them, so no N+1 or "load a list to count it" bug is left
in the files these tasks may touch.

**Rules for every task.**
- Each task is independent and mergeable in any order.
- No file appears in two tasks.
- No new dependencies, no new Gradle modules, no `AppDatabase.VERSION` bump.
- Test conventions are in `docs/TESTING.md`: MockK, `runTest` with `MainDispatcherRule`/`TestDispatcherProvider`, and Robolectric for views.
- PR title format (`merge-prepping` skill): `scope: smoother thing doing (fixes #N)`.

---

### 1. Hoist the two per-call `Regex` objects out of `CourseSubjectClassifier.classify` (roadmap 7, 8; moves 9)

context: `CourseSubjectClassifier.classify` compiles two regexes on every call.
- `app/src/main/java/org/ole/planet/myplanet/utils/CourseSubjectClassifier.kt:53`: `.replace(Regex("\\p{M}+"), "")`
- `:55`: `text.split(Regex("[^a-z0-9]+"))`

It runs once per row bind on every course list:
- `ui/courses/CoursesAdapter.kt:340` and `:390`
- `ui/teams/courses/TeamCoursesAdapter.kt:43`

So scrolling compiles two `Pattern`s per row on the main thread. The class is pure Kotlin (only
`java.text.Normalizer`), so keeping it allocation-light also keeps it ready for the shared KMP core (9).

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/utils/CourseSubjectClassifier.kt` (`object CourseSubjectClassifier`, `fun classify`)
- edit: `app/src/test/java/org/ole/planet/myplanet/utils/CourseSubjectClassifierTest.kt`
- leave alone: `ui/courses/CoursesAdapter.kt` (open PR owns it), `ui/teams/courses/TeamCoursesAdapter.kt`, `utils/StringUtils.kt`

steps:
1. Add two `private val` fields to the object, next to `words`, holding `Regex("\\p{M}+")` and `Regex("[^a-z0-9]+")`. Mirror `DIACRITICS_REGEX` in `utils/StringUtils.kt:8`.
2. Make `classify` use those fields at lines 53 and 55. Change nothing else in the function.
3. Add one test to `CourseSubjectClassifierTest` that classifies the same accented title twice, for example "Matemáticas básicas" twice → `MATHEMATICS` both times. It proves the shared regex has no per-call state.
4. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.utils.CourseSubjectClassifierTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- Every existing `CourseSubjectClassifierTest` case passes unchanged.
- The My Courses and Team → Courses lists still show the same subject icons and colours as before.

size budget: ~12 changed lines, 2 files.

out of scope: Do not change the stem or word tables or the classification rules. Do not touch the adapters that call `classify`.

---

### 2. Strip attached-image markdown in one precompiled pass in `VoicesAdapterHelper` (roadmap 7, 8; moves 9)

context: `VoicesAdapterHelper.stripAttachedImages` builds one new `Regex` per attached resource id
and rescans the whole message once per id:
`app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelper.kt:58-61`,
`for (id in resourceIds) { val pattern = Regex("!\\[[^]]*]\\(\\s*resources/${Regex.escape(id)}/[^)]*\\)") ...`

It runs on every voice-row bind (`ui/voices/VoicesAdapter.kt:504`, `setMessageAndDate`). A post with
N image attachments compiles N patterns and scans its text N times per scroll.

The same file already shows the right shape twice:
- a precompiled `inlineResourceImage` (`:23`)
- a single lambda `replace` in `stripUnavailableImages` (`:85`)

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelper.kt` (`object VoicesAdapterHelper`, `fun stripAttachedImages`)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelperTest.kt`
- leave alone: `ui/voices/VoicesAdapter.kt` and `ui/teams/voices/TeamsVoicesViewModel.kt`, which call the helper

steps:
1. Add one `private val` regex next to `inlineResourceImage`. It must match `![alt]( resources/<id>/<anything but ')'> )` and capture `<id>` (the text up to the next `/`) in group 1. It must keep the current shape exactly: optional whitespace after `(`, and a required `/` after the id.
2. Rewrite the body of `stripAttachedImages` as a single replace. A match whose group 1 is in `resourceIds` becomes `""`; every other match is kept unchanged.
3. Keep the two early returns (empty ids, no `"!["`) and the final `if (result == text) text else result.trimEnd()` exactly as they are.
4. Add tests to `VoicesAdapterHelperTest`:
   - two attachments plus one non-attached inline image in one message: both attached copies are removed and the other image is kept
   - an id containing regex metacharacters (for example `a.b+c`) is matched literally and does not match `axb+c`
5. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.voices.VoicesAdapterHelperTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- The existing `stripAttachedImagesRemovesInlineCopyOfAttachment` and `stripAttachedImagesKeepsImagesThatAreNotAttachments` pass unchanged.
- In Voices, a post with two attached photos still shows each photo once (in the gallery, not duplicated inline).

size budget: ~35 changed lines, 2 files.

out of scope: Do not change `stripUnavailableImages`, `inlineResourcePaths` or `referencedResourceIds`. Do not touch `VoicesAdapter`.

---

### 3. Cache parsed Markdown for finished AI replies in `ChatAdapter` (roadmap 7, 6)

context: `ChatAdapter.ResponseViewHolder.bind` re-runs the full Markwon parse on the main thread every
time a reply row binds:
- `app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatAdapter.kt:77`: `MarkdownUtils.parseMarkdown(context, response)` for `RESPONSE_SOURCE_NETWORK`
- `:106`: `MarkdownUtils.setMarkdownText(...)` for `RESPONSE_SOURCE_SHARED_VIEW_MODEL`, which covers every restored history message

AI replies are long, with tables and lists, so scrolling a conversation back and forth parses the
same text again and again. `ui/notifications/NotificationsAdapter.kt:38` already shows the house
pattern: an `android.util.LruCache` of parsed text keyed by the raw string.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatAdapter.kt`
  - `class ChatAdapter`, `onCreateViewHolder` (~line 212)
  - `class ResponseViewHolder`, `fun bind` (lines 73-114)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/chat/ChatAdapterTest.kt`
- leave alone: `utils/MarkdownUtils.kt` (its `parseMarkdown` (`:82`) and `setParsedMarkdown` (`:87`) are used as they are) and `ui/voices/VoicesAdapter.kt`, which builds a `ChatAdapter` (open PR owns it)

steps:
1. Add a `LruCache<String, Spanned>` (about 50 entries) to `ChatAdapter`. Pass it to `ResponseViewHolder` through a new constructor parameter, wired in `onCreateViewHolder`.
2. In the NETWORK branch, read `rendered` from the cache, falling back to `MarkdownUtils.parseMarkdown` and storing the result. The typing animation keeps working on that same `rendered`.
3. In the SHARED_VIEW_MODEL branch, replace `setMarkdownText(view, response)` with `setParsedMarkdown(view, cached-or-parsed)`. `setParsedMarkdown` reschedules image spans and sets the same link movement method.
4. Leave the STREAM branch (`:100-103`) uncached, because its text changes on every token. Clear the cache in `clearData()`.
5. Add a Robolectric test to `ChatAdapterTest`. It binds the same NETWORK reply twice through two holders and asserts that both show identical formatted text without raw `**` markers. Keep the existing seven tests green.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- In Chat, a long reply with a table still renders formatted.
- Scrolling up and down a 20-message history no longer stutters on reply rows.
- Long-press still copies the raw reply text.

size budget: ~40 changed lines, 2 files.

out of scope: Do not move parsing off the main thread. Do not change the streaming or typing-animation behaviour or `MarkdownUtils`.

---

### 4. Stop re-parsing survey descriptions on every bind and on "show more" (roadmap 7, 6)

context: `SurveysAdapter.SurveysViewHolder.bindDescription` calls
`MarkdownUtils.setMarkdownText(tvDescription, description)` on every bind
(`app/src/main/java/org/ole/planet/myplanet/ui/surveys/SurveysAdapter.kt:107`), which runs a full
Markwon parse each time.

Tapping "show more" or "show less" only flips `maxLines`. But it calls `notifyItemChanged(pos)`
(`:78`), so the same description is parsed again just to change a line limit. The surveys list is
shown on the dashboard, on the Surveys tab and inside teams.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/surveys/SurveysAdapter.kt` (`class SurveysAdapter`, `inner class SurveysViewHolder`, `fun bindDescription`, the `tvDescriptionToggle` click listener)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/surveys/SurveysAdapterTest.kt`
- leave alone: `utils/MarkdownUtils.kt`, `ui/submissions/SubmissionsAdapter.kt` (its `openSurvey` is called here) and `ui/surveys/SurveyFragment.kt`

steps:
1. Add an adapter-level `LruCache<String, Spanned>` (about 100 entries) keyed by the description text. Copy the `NotificationsAdapter.kt:38` pattern.
2. In `bindDescription`, get the `Spanned` from the cache, falling back to `MarkdownUtils.parseMarkdown(context, description)`, and apply it with `MarkdownUtils.setParsedMarkdown`.
3. Make the toggle click call `notifyItemChanged(pos, PAYLOAD_EXPANSION)`. Add a payload-aware `onBindViewHolder(holder, position, payloads)` that, for that payload, only updates `maxLines` and the toggle text and visibility; anything else falls through to a full bind.
4. Keep the post-layout `isTruncated` check behaviour identical for collapsed rows.
5. Add a Robolectric test to `SurveysAdapterTest`. It expands one row through the toggle and asserts that `maxLines` becomes `Int.MAX_VALUE` and the toggle reads "show less", while the description text is unchanged. Keep the five existing tests green.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- On the Surveys tab a long description still collapses with "show more", expands in place without flicker, and collapses again.
- A recycled row without a description still hides the previous row's text.

size budget: ~45 changed lines, 2 files.

out of scope: Do not change the layout `row_survey.xml` or the truncation threshold `COLLAPSED_DESCRIPTION_LINES`, and do not touch any other adapter.

---

### 5. Memoise label options and chip styling in `VoicesLabelManager` (roadmap 7, 5)

context: `VoicesLabelManager.allLabelOptions()` builds a fresh `LinkedHashMap(Constants.LABELS)`.
For each custom team label it scans every option case-insensitively and runs the regex-based
`formatLabelValue`
(`app/src/main/java/org/ole/planet/myplanet/services/VoicesLabelManager.kt:125-132`).

That runs every time `showChips` rebuilds a row, through `updateAddLabelVisibility` (`:144`), even
though `customLabels` rarely changes. Each rebuild also does two more things:
- makes a new `ContextThemeWrapper` (`:81`)
- resolves `ContextCompat.getColorStateList(context, R.color.voice_label_text)` once per chip (`:87`)

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/services/VoicesLabelManager.kt`
  - `var customLabels` (`:33`)
  - `fun allLabelOptions`, `fun showChips`, `fun updateAddLabelVisibility`
- edit: `app/src/test/java/org/ole/planet/myplanet/services/VoicesLabelManagerTest.kt`
- leave alone: `ui/voices/VoicesAdapter.kt`, which owns the manager, and `utils/Constants.kt`

steps:
1. Give `customLabels` a custom setter that stores the list and clears a `private var cachedOptions: Map<String, String>?`.
2. Make `allLabelOptions()` return `cachedOptions`, building it once with today's exact loop when it is null.
3. Hoist the chip `ContextThemeWrapper(context, R.style.Theme_App_Chip)` and the `voice_label_text` `ColorStateList` into `by lazy` properties. Use them in `showChips`.
4. Keep `RenderedState` and the `renderedStateCache` early-return exactly as they are.
5. Add tests to `VoicesLabelManagerTest`:
   - after `customLabels` is reassigned, the add-label menu offers the new custom label, which proves the cache is invalidated
   - a second `showChips` with unchanged state adds no chips
6. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.services.VoicesLabelManagerTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green, with all 23 existing tests unchanged.
- In a team's Voices, custom-coloured labels still show their fill and ink colours.
- After a leader adds a custom label, it appears in the "+" menu right away.

size budget: ~30 changed lines, 2 files.

out of scope: Do not change `formatLabelValue`, the label constants or the menu UI. Do not move label logic into a ViewModel in this task.

---

### 6. Load chat share targets in parallel and alongside chat history (roadmap 7, 3)

context: `ChatViewModel.loadShareTargets` runs three independent DB reads one after another
(`app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatViewModel.kt:194-203`):
- `teamsRepository.getTeamSummaries(userId)`
- `getShareableEnterpriseSummaries(userId)`
- `getTeamSummaryById(id)`

`loadChatHistoryScreenData` also starts it only after the parallel shares/history block (`:149-153`)
has finished (`:154`). The Chat History screen therefore waits for five sequential round trips where
two parallel waves are enough.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatViewModel.kt` (`fun loadChatHistoryScreenData`, `private suspend fun loadShareTargets`)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/chat/ChatViewModelTest.kt`
- leave alone: `repository/TeamsRepositoryImpl.kt` (open PRs own it) and `ui/chat/ChatHistoryFragment.kt`

steps:
1. In `loadShareTargets`, wrap the three reads in `coroutineScope { }`. Use one `async` each for teams, for enterprises and, when `communityId != null`, for the community summary. Keep the `?: TeamSummary(...)` fallback exactly as it is.
2. In `loadChatHistoryScreenData`, start a third `async` for the targets inside the existing `coroutineScope` (`:149`), only when `cachedShareTargets == null`. Await it after shares and history, and assign `cachedShareTargets` as today.
3. Keep `RetryUtils.retry` wrapping the whole block, so a failure still retries all reads.
4. Extend `ChatViewModelTest` with a test using the `:290-317` setup. Make the team and enterprise mocks suspend with `delay`, and assert that `loadChatHistoryScreenData` completes in about one delay of virtual time rather than two. The existing `coVerify(exactly = 0)` cache test at `:429` must stay green.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- The Chat History share dialog still lists teams, enterprises and the community.
- A second open of the screen still reuses the cached targets: no repository calls, as `:429` asserts.

size budget: ~35 changed lines, 2 files.

out of scope: Do not add repository methods or change `ChatShareTargets`. Do not touch the search index logic (`applySearch`).

---

### 7. Drop the redundant user read and parallelise independent reads in `HealthExaminationViewModel.loadData` (roadmap 7, 3)

context: `HealthExaminationViewModel.loadData`
(`app/src/main/java/org/ole/planet/myplanet/ui/health/HealthExaminationViewModel.kt:70-93`) reads the
same user three times:
- `:74`: `userRepository.getUserById(userId)`
- `:77`: `ensureUserSecurityKeys(userId)`, which calls `getUserById` again and re-reads the row after its upsert (`repository/UserRepositoryImpl.kt:408-416`, `:333-336`)

The `:74` result is then overwritten. These reads do not depend on each other but run in sequence:
- `getUserModel()` (`:71`)
- `getByIdOrUserId` (`:75`)
- `getExaminationById` (`:89`)

This delays every open of the Add Examination screen.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/health/HealthExaminationViewModel.kt` (`fun loadData`)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/health/HealthExaminationViewModelTest.kt`
- leave alone: `repository/UserRepositoryImpl.kt`, `repository/HealthRepositoryImpl.kt` (open PRs own them) and `ui/health/HealthExaminationActivity.kt`

steps:
1. Delete the `:74` read and assign `user = userRepository.ensureUserSecurityKeys(userId)` directly. The method already returns `null` when the user does not exist, matching today's outcome.
2. Inside the existing `withContext(dispatcherProvider.io)`, run these in a `coroutineScope` with `async`:
   - `getUserModel()`
   - `getByIdOrUserId(userId)` and `ensureUserSecurityKeys(userId)`, when `userId != null`
   - `getExaminationById(examinationId)`, when it is non-null
3. Keep `getDecryptedHealth`, `initHealth` and `getExaminationConditions` after the awaits, in today's order.
4. Update the tests that stub `getUserById` (`:63`, `:96`, `:315`, `:345`, `:364`) so they no longer need it. Add `coVerify(exactly = 0) { userRepository.getUserById(any()) }` to one load test.
5. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.health.HealthExaminationViewModelTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- Opening My Health → Add Examination for a patient still pre-fills their vitals history.
- Saving still encrypts with the patient's key: the existing `saveExamination` tests pass unchanged.

size budget: ~40 changed lines, 2 files.

out of scope: Do not change `ensureUserSecurityKeys`, which upserts even when keys exist; that belongs in `UserRepositoryImpl`, which an open PR owns. Do not change the save path.

---

### 8. Fetch linked course ids and the course catalogue concurrently in `TeamCoursesViewModel.getAvailableCourses` (roadmap 7, 3)

context: `TeamCoursesViewModel.getAvailableCourses` runs two independent reads in sequence
(`app/src/main/java/org/ole/planet/myplanet/ui/teams/courses/TeamCoursesViewModel.kt:71-76`):
- `teamsRepository.getTeamCourseIds(teamId)`
- `coursesRepository.getAllCourses()`, which loads the whole catalogue

This runs each time a leader opens "Add course" on a team. `loadCourses` in the same file (`:34-48`)
already runs its two reads with `coroutineScope { async { } }`, so this brings the second function
in line.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/teams/courses/TeamCoursesViewModel.kt` (`suspend fun getAvailableCourses`)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/teams/courses/TeamCoursesViewModelTest.kt`
- leave alone: `ui/teams/courses/TeamCoursesFragment.kt`, `ui/teams/courses/TeamCoursesAdapter.kt`, and `repository/CoursesRepositoryImpl.kt` (open PR owns it)

steps:
1. Inside the existing `withContext(dispatcherProvider.io)`, open `coroutineScope`. Start `async { teamsRepository.getTeamCourseIds(teamId).toSet() }` and `async { coursesRepository.getAllCourses() }`.
2. Await both and return `allCourses.filter { it.courseId !in existingIds }`, with the same filter as today.
3. Add a test next to the existing ``getAvailableCourses filters out existing course ids`` (`:210`). Both mocks suspend with `delay(100)`, and the test asserts the call finishes after 100 ms of virtual time, not 200.
4. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.teams.courses.TeamCoursesViewModelTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green, and both existing `getAvailableCourses` tests pass unchanged.
- On a team's Courses tab, "Add course" still lists only courses not yet linked to the team.

size budget: ~15 changed lines, 2 files.

out of scope: Do not replace `getAllCourses()` with a SQL `NOT IN` query; that needs `CourseDao` and `CoursesRepositoryImpl`, which an open PR owns. Do not change `loadCourses`.

---

### 9. Reuse the file-length cache for the PDF existence check in `ResourcesCardBinder` (roadmap 7)

context: `ResourcesCardBinder.showPdfPreview` makes an uncached IO-dispatcher hop plus a disk stat on
every PDF card bind
(`app/src/main/java/org/ole/planet/myplanet/ui/resources/ResourcesCardBinder.kt:131`):
`val exists = withContext(params.dispatcherProvider.io) { file.exists() }`

For images and videos, the sibling `showMediaPreview` (`:111`) already goes through the shared
memoised helper `cachedFileLength(file, dispatcherProvider, fileLengthCache)` (`:207-215`), so a
scrolled-back card costs no IO. PDF cards in the library list pay the hop every time.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/ui/resources/ResourcesCardBinder.kt` (`private suspend fun showPdfPreview`)
- edit: `app/src/test/java/org/ole/planet/myplanet/ui/resources/ResourcesCardBinderTest.kt`
- leave alone: `utils/PdfThumbnailLoader.kt` and `ui/resources/ResourcesAdapter.kt`, which owns `fileLengthCache`

steps:
1. Replace line 131 with `val exists = cachedFileLength(file, params.dispatcherProvider, params.fileLengthCache) != null`.
2. Remove `withContext` from the imports only if nothing else in the file still uses it (`showHtmlPreview` and `partialDownloadPercent` do, so it most likely stays).
3. Add a test to `ResourcesCardBinderTest` that calls `cachedFileLength` twice on the same path with a shared map. It deletes the file between the calls and asserts that the second call returns the cached length, which is the contract `showPdfPreview` now relies on.
4. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.resources.ResourcesCardBinderTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- In Library, downloaded PDFs still show their first-page thumbnail, and PDFs not yet downloaded still show the type icon.

size budget: ~15 changed lines, 2 files.

out of scope: Do not change the `PdfThumbnailLoader` disk cache, the Glide calls or the HTML-cover path.

---

### 10. Load the team and the membership flag concurrently in `BaseTeamFragment` (roadmap 7, 3)

context: `BaseTeamFragment.loadTeamDetails` awaits `teamsRepository.getTeamById(teamId)` (`:61`) and
only then calls `teamsRepository.isMember(user?.id, teamId)` (`:74`)
(`app/src/main/java/org/ole/planet/myplanet/base/BaseTeamFragment.kt:54-82`).

The two reads are independent: `user` is already resolved by `ensureUserResolved()` before
`loadTeamDetails()` runs (`:46-49`). This runs in `onCreate` of every team-tab fragment, so every tab
switch inside a team pays two sequential queries before `teamFlow`/`isMemberFlow` emit.

files:
- edit: `app/src/main/java/org/ole/planet/myplanet/base/BaseTeamFragment.kt` (`private fun loadTeamDetails`)
- edit: `app/src/test/java/org/ole/planet/myplanet/base/BaseTeamFragmentTest.kt`
- leave alone: `ui/teams/TeamDetailFragment.kt` and `ui/teams/TeamFragment.kt` (open PR owns them), and all subclasses

steps:
1. Inside the `loadTeamJob` launch, wrap the body in `coroutineScope`. Start `async { teamsRepository.isMember(user?.id, teamId) }` before the team lookup. Then run the existing team lookup (`shouldQueryTeam` branch with the `IllegalArgumentException` catch, otherwise `existingTeam`).
2. Keep the early `return@launch` when `shouldQueryTeam && teamResult == null`. Cancel the membership `async` there, or let `coroutineScope` cancel it, so nothing is emitted.
3. Await membership and assign `team`, `_teamFlow` and `_isMemberFlow` in today's order.
4. Add a Robolectric test to `BaseTeamFragmentTest`. With `getTeamById` and `isMember` mocked (`isMember` returns true), it asserts that `isMemberFlow` becomes true and `teamFlow` holds the team. Add a second test where `getTeamById` returns null and asserts that `teamFlow` stays null.
5. Run `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.base.BaseTeamFragmentTest"`.

acceptance:
- `./gradlew testDefaultDebugUnitTest` stays green.
- Opening a team still shows member-only tabs to members and the join button to non-members.
- Switching tabs shows no flash of the wrong state.

size budget: ~30 changed lines, 2 files.

out of scope: Do not move this logic into a ViewModel (a later roadmap-3 task). Do not change `shouldQueryTeamLocally` or any subclass.

---

## self-check

- [x] 10 tasks, each independently mergeable.
- [x] No file appears in two tasks (20 distinct files).
- [x] Every cited path, class, function and line was opened at `8065180`.
- [x] Every task has all 7 template sections and is at least 15 lines.
- [x] No task touches a file of any open PR, which is stricter than "week-old merge/review-ready PRs only".
- [x] No new dependencies, no TODO placeholders, no implementation code.

signed: claude code · claude opus 5.5 · effort low
