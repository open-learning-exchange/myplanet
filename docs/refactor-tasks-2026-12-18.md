# myPlanet Refactor Round — Performance Quick Wins

date: 2026-12-18 · base commit: `8065180d0c0ea97d46481f4f30ec84c4f59c50ae` · open PRs checked: 12 recent (`#19246`, `#19245`, `#19244`, `#19240` [merge], `#19239` [merge], `#19238` [merge], `#19237`, `#19236`, `#19235` [merge], `#19234`, `#19233` [merge], `#19223` [merge]) + 30 older (`#19113`, `#19036`, `#19013`, `#18949`, `#18045`, `#18029`, `#17832`, `#17811`, `#17694`, `#16594`, `#15951`, `#15825`, `#15824`, `#15820`, `#15808`, `#15559`, `#15267`, `#15266`, `#15226`, `#15108`, `#14883`, `#14650`, `#14427`, `#13928`, `#13657`, `#13604`, `#13355`, `#13287`, `#10993`, `#4075`)

## Open PRs Checked (Off-Limits Recent Files)

Every file touched by the 12 open PRs updated within the last 7 days (2026-12-11 through 2026-12-18) is strictly excluded from all 10 tasks below:

- `#19246` (draft, small): `ResourceViewerFragment.kt`
- `#19245` (small): `InlineResourceAdapter.kt`, `InlineResourceAdapterTest.kt`
- `#19244` (small): `MyLibraryDao.kt`, `ResourcesRepositoryImpl.kt`, `ResourcesRepositoryImplTest.kt`
- `#19240` (merge, small/medium): `fragment_library_detail.xml`, `fragment_take_course.xml`, `TitleCasingLayoutTest.kt`
- `#19239` (merge, medium): `SharedPrefManager.kt`, `UserDataWorker.kt`, `BellDashboardFragment.kt`, `DashboardActivity.kt`, `SyncActivity.kt`, `SharedPrefManagerTest.kt`, `UserDataWorkerTest.kt`
- `#19238` (merge, medium): `PersonalsAdapter.kt`, `AddResourceFragment.kt`, `row_my_personal.xml`, `strings.xml` (default + translations), `PersonalsAdapterTest.kt`
- `#19237` (enormous/medium): `TeamCalendarFragment.kt`, `EditAchievementFragment.kt`, `WebLinkUtils.kt`, `edit_attachement.xml`, `fragment_edit_achievement.xml`, `WebLinkUtilsTest.kt`
- `#19236` (large/enormous): `Meetup.kt`, `EventsAdapter.kt`, `EventsDetailFragment.kt`, `TeamCalendarFragment.kt`, `TimeUtils.kt`, `strings.xml` (default + translations), `EventsAdapterTest.kt`, `MoveEndToStartIfEarlierTest.kt`
- `#19235` (merge, large): `Meetup.kt`, `EventsAdapter.kt`, `EventsDetailFragment.kt`, `TeamCalendarFragment.kt`, `TeamsTasksAdapter.kt`, `TeamsTasksFragment.kt`, `TeamsTasksViewModel.kt`, `TimeUtils.kt`, `MeetupTest.kt`, `TeamsTasksAdapterTest.kt`, `TimeUtilsTest.kt`
- `#19234` (small): `DashboardActivity.kt`, `colors.xml` (default + night)
- `#19233` (merge, large): `LearnerRegistrationActivity.kt`, `activity_learner_registration.xml`, `LearnerRegistrationActivityPasswordErrorTest.kt`
- `#19223` (merge, small): `TakeCourseFragment.kt`

---

### 1. Replace full-list chat-history load and sort with single-row lookup in `ChatViewModel.restoreChat` (roadmap 1+7; advances 9)

context: `ChatViewModel.kt:236` calls `chatRepository.getChatHistoryForUser(userName).firstOrNull { it._id == chatId }`
to restore a single saved conversation. `ChatRepositoryImpl.kt:170-185` loads every `chat_history` row for the user,
deserializes every row's embedded `conversations` JSON column (`ChatHistory.kt:26`), allocates date-keyed `Pair`s, and
sorts the entire list only to discard every row except one. `ChatDao.kt:18-19` already provides a `LIMIT 1` lookup
(`findByDocId(docId: String): ChatHistory?`), and exposing a targeted repository method keeps `ChatRepository` and
`ChatRepositoryImpl` platform-free with zero `android.*` imports (advancing roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/repository/ChatRepository.kt` (`interface ChatRepository`, around line 24)
- `app/src/main/java/org/ole/planet/myplanet/repository/ChatRepositoryImpl.kt` (`getChatHistoryForUser`, lines 170-185)
- `app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatViewModel.kt` (`restoreChat`, line 236)
- `app/src/test/java/org/ole/planet/myplanet/ui/chat/ChatViewModelTest.kt` (`restoreChat` tests, lines 71-120)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/data/room/dao/ChatDao.kt` (`findByDocId` already exists at line 18), `app/src/main/java/org/ole/planet/myplanet/model/ChatHistory.kt`.

steps:
1. Add `suspend fun getChatByIdForUser(chatId: String, userName: String?): ChatHistory?` to `ChatRepository` right after `getChatHistoryForUser`.
2. Implement `getChatByIdForUser` in `ChatRepositoryImpl` by returning `null` when `userName.isNullOrEmpty()` or `chatId.isBlank()`, otherwise calling `chatDao.findByDocId(chatId)?.takeIf { it.user == userName }`.
3. Update `ChatViewModel.restoreChat` (line 236) to call `chatRepository.getChatByIdForUser(chatId, userName) ?: return false` instead of `getChatHistoryForUser(userName).firstOrNull { it._id == chatId }`.
4. Update the `restoreChat` tests in `ChatViewModelTest.kt` (lines 71-120) to stub `chatRepository.getChatByIdForUser("chat1", "shika")` and verify `getChatHistoryForUser` is never called during `restoreChat`.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.chat.ChatViewModelTest" --tests "org.ole.planet.myplanet.repository.ChatRepositoryImplTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Reopening a previously saved AI chat thread restores the conversation, rev, and AI provider identically, and returns `false` when the thread belongs to another user.

size budget: ~25 changed lines across 4 files.

out of scope: No `ChatDao` schema or query changes, no changes to `ChatHistory` entity or `sortChats`, and no changes
to `ChatHistoryFragment` or chat pagination.

---

### 2. Batch user lookups per upload batch in `UploadConfigs` (`TeamTask`, `ExamResults`, `Submissions`) (roadmap 5+7; advances 9)

context: `UploadCoordinator.kt:105-140` (`queryItemsToUpload`) invokes `PayloadSerializer.Async` sequentially for every
item in a 50-item upload batch. In `UploadConfigs.kt`, `TeamTask` (line 93), `ExamResults` (line 272), and `Submissions`
(line 288) each call `userRepository.getUserById(...)` inside `PayloadSerializer.Async`, executing up to 50 individual
Room queries per batch—often for the exact same learner (or `""` for unassigned `TeamTask` rows)—and `Submissions` also
re-reads `planetCode`/`parentCode` per item (line 289). Adding a pure-Kotlin `PayloadSerializer.Batch` variant in
`UploadConfig.kt` eliminates these N+1 serialization queries while keeping the upload serializer abstraction free of
`android.*` imports (advancing roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/services/upload/UploadConfig.kt` (`PayloadSerializer`, lines 52-60)
- `app/src/main/java/org/ole/planet/myplanet/services/upload/UploadCoordinator.kt` (`queryItemsToUpload`, lines 105-140)
- `app/src/main/java/org/ole/planet/myplanet/services/upload/UploadConfigs.kt` (`TeamTask` lines 88-95, `ExamResults` lines 267-281, `Submissions` lines 283-295)
- `app/src/test/java/org/ole/planet/myplanet/services/upload/UploadConfigsTest.kt` (`setup` line 95 and new batch-serialization tests)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/services/upload/UploadPipelineConfig.kt`, `app/src/main/java/org/ole/planet/myplanet/services/upload/RoomUploadConfig.kt`, `app/src/main/java/org/ole/planet/myplanet/repository/UserRepositoryImpl.kt` (owned by Task 5), `app/src/test/java/org/ole/planet/myplanet/services/upload/UploadCoordinatorTest.kt`.

steps:
1. Add `data class Batch<T : Any>(val prepare: suspend (List<T>) -> (suspend (T) -> JsonObject)) : PayloadSerializer<T>()` to `PayloadSerializer` in `UploadConfig.kt`.
2. In `UploadCoordinator.queryItemsToUpload`, filter out `config.shouldFilter(item)` items into `eligible` first; when `config.serializer` is `PayloadSerializer.Batch`, call `serializer.prepare(eligible)` once for the batch (propagating `CancellationException`), then run the existing per-item `try/catch` serialization loop using the returned per-item serializer so single-item failures remain isolated.
3. Add a private helper in `UploadConfigs` that fetches distinct non-blank IDs via `userRepository.getUsersByIds(ids)` once (returning `emptyMap()` when `ids` is empty) and indexes each returned `UserEntity` by both `user.id` and `user._id` (matching `UserDao.getById` semantics).
4. Switch `TeamTask`, `ExamResults`, and `Submissions` in `UploadConfigs.kt` from `PayloadSerializer.Async` to `PayloadSerializer.Batch`, skipping blank `assignee`/`userId` lookups and reading `sharedPrefManager.getPlanetCode()` and `sharedPrefManager.getParentCode()` once per batch in `Submissions`.
5. Promote `userRepository` in `UploadConfigsTest.kt` (line 95) to a test property and add tests verifying that preparing a multi-item batch for `TeamTask`, `ExamResults`, and `Submissions` calls `userRepository.getUsersByIds` once (zero times when all IDs are blank) and never calls `userRepository.getUserById`.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.services.upload.UploadConfigsTest" --tests "org.ole.planet.myplanet.services.upload.UploadCoordinatorTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Uploading team tasks, exam results, and survey submissions produces identical JSON payloads and handles unassigned tasks or missing users identically.

size budget: ~75 changed lines across 4 files.

out of scope: Do not modify `AdoptedSurveys` (`getExamQuestions`), do not change `markUploaded` loops or
`UploadManager`, and do not change `UserRepository` signatures.

---

### 3. Pass existing `VoicesAdapter.PAYLOAD_LABELS_CHANGED` when custom labels update in `VoicesFragment` (roadmap 7+8)

context: `VoicesFragment.kt:121-127` observes `voicesViewModel.customLabels` and calls
`adapter.notifyItemRangeChanged(0, adapter.itemCount)` without a payload whenever custom labels arrive or change.
That forces a full `onBindViewHolder` rebind of every visible Voices post—re-running Markdown rendering, image loading,
Glide avatar binding, reactions, and chat history—even though `VoicesAdapter.kt:140` already defines
`PAYLOAD_LABELS_CHANGED` and `VoicesAdapter.kt:312-314` already handles it by calling `updateLabels(holder, news)` alone.
Reusing the existing partial-bind payload eliminates redundant UI work and visual flicker on Voices screen startup.

files:
- `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesFragment.kt` (`onViewCreated` `customLabels` collector, lines 121-127)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapter.kt` (`PAYLOAD_LABELS_CHANGED` is already defined at line 140 and handled at lines 312-314), `app/src/main/java/org/ole/planet/myplanet/services/VoicesLabelManager.kt` (`RenderedState` at line 73 already keys on `customLabels`), `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelper.kt` (owned by Task 10).

steps:
1. Open `VoicesFragment.kt` lines 121-127 inside the `collectLatestWhenStarted(voicesViewModel.customLabels)` block.
2. Guard the adapter notification with `if (adapter.itemCount > 0)` so an empty adapter does not emit a zero-length range change.
3. Replace `adapter.notifyItemRangeChanged(0, adapter.itemCount)` on line 125 with `adapter.notifyItemRangeChanged(0, adapter.itemCount, VoicesAdapter.PAYLOAD_LABELS_CHANGED)`.
4. Verify no unused imports are introduced (`VoicesAdapter` is already imported and referenced on line 99) and run the unit test suite.

acceptance: `./gradlew testDefaultDebugUnitTest` passes with zero regressions.
Opening the Voices tab and loading or updating team custom labels updates chip colors and label menus without flashing
post images, avatars, or Markdown text.

size budget: ~4 changed lines across 1 file.

out of scope: No edits to `VoicesAdapter.kt`, `VoicesLabelManager.kt`, or `VoicesViewModel.kt`, and no changes to how
`customLabels` are fetched or cached.

---

### 4. Use a partial-bind payload when `canRemoveResources` toggles in `TeamResourcesAdapter` (roadmap 7+8)

context: `TeamResourcesAdapter.kt:55-60` calls `notifyItemRangeChanged(0, itemCount)` without a payload whenever
`canRemoveResources` changes. Every full `onBindViewHolder` (`TeamResourcesAdapter.kt:99-172`) cancels each holder's
`previewJob` (line 109), clears the Glide preview back to the placeholder icon via `ResourcesCardBinder.showTypeIconOnly`
(line 110), and launches a new coroutine on `adapterScope` to re-run `ResourcesCardBinder.bindCover` (lines 133-149)—all
just to toggle `flRemoveContainer.visibility` (lines 156-157). Switching to a partial-bind payload eliminates cover
flicker and redundant disk/Glide work across every visible team resource row.

files:
- `app/src/main/java/org/ole/planet/myplanet/ui/teams/resources/TeamResourcesAdapter.kt` (`canRemoveResources` setter lines 55-60, `onBindViewHolder` lines 99-172, `companion object` lines 200-211)
- `app/src/test/java/org/ole/planet/myplanet/ui/teams/resources/TeamResourcesAdapterTest.kt` (`canRemoveResourcesChangeRebindsShownRows`, lines 110-131)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/ui/resources/ResourcesCardBinder.kt`, `app/src/main/java/org/ole/planet/myplanet/ui/teams/resources/TeamResourcesFragment.kt`.

steps:
1. Add `internal const val PAYLOAD_REMOVE_PERMISSION = "PAYLOAD_REMOVE_PERMISSION"` to `TeamResourcesAdapter.companion object`.
2. In the `canRemoveResources` setter (line 59), guard `if (itemCount > 0)` and call `notifyItemRangeChanged(0, itemCount, PAYLOAD_REMOVE_PERMISSION)`.
3. Override `onBindViewHolder(holder: ViewHolderTeamResources, position: Int, payloads: MutableList<Any>)` to flatten `payloads`, update only `holder.binding.flRemoveContainer.visibility = if (canRemoveResources) View.VISIBLE else View.GONE` when all payloads equal `PAYLOAD_REMOVE_PERMISSION`, and delegate to `super.onBindViewHolder(holder, position, payloads)` when `payloads` is empty or contains any unhandled payload.
4. Update `TeamResourcesAdapterTest.canRemoveResourcesChangeRebindsShownRows` to assert `PAYLOAD_REMOVE_PERMISSION` is delivered, and add a unit test verifying that calling 3-arg `onBindViewHolder` with `mutableListOf(TeamResourcesAdapter.PAYLOAD_REMOVE_PERMISSION)` toggles `flRemoveContainer.visibility` without cancelling an active `previewJob`.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.teams.resources.TeamResourcesAdapterTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Toggling leader/remove permissions on a team's Resources tab shows or hides the remove icon smoothly without flickering
resource cover thumbnails.

size budget: ~40 changed lines across 2 files.

out of scope: No changes to `ITEM_CALLBACK`, `ResourcesCardBinder`, `removeResourceAt`, or `TeamResourcesFragment`.

---

### 5. Deduplicate `teamDao` membership queries and batch admin lookups in `TeamsRepositoryImpl.getJoinedMembersWithVisitInfo` (roadmap 1+7; advances 9)

context: `TeamsRepositoryImpl.getJoinedMembersWithVisitInfo` (`TeamsRepositoryImpl.kt:1016-1055`) queries
`teamDao.getByTeamIdAndDocType(teamId, "membership")` twice—once via `getJoinedMembers(teamId)` at line 1017 (which
calls line 998) and a second time at line 1040 to compute `leaderIds`—and when community leaders are configured it also
runs an N+1 loop of `userRepository.getUserByName(name)` calls at lines 1030-1032. Adding a chunked batch `getByNames`
query to `UserDao` (matching existing `getGuestUsersByNames` at `UserDao.kt:50-55`) and reusing the single `memberships`
list eliminates both the duplicate membership query and all N+1 admin lookups on every team Members screen open, while
keeping `UserRepository` platform-free (advancing roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/data/room/dao/UserDao.kt` (around line 21 / lines 50-55)
- `app/src/main/java/org/ole/planet/myplanet/repository/UserRepository.kt` (around line 30)
- `app/src/main/java/org/ole/planet/myplanet/repository/UserRepositoryImpl.kt` (around line 122)
- `app/src/main/java/org/ole/planet/myplanet/repository/TeamsRepositoryImpl.kt` (`getJoinedMembersWithVisitInfo`, lines 1016-1055)
- `app/src/test/java/org/ole/planet/myplanet/repository/TeamsRepositoryImplTest.kt` (`getJoinedMembersWithVisitInfo` tests, lines 642-673)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/data/room/dao/TeamDao.kt`, `app/src/main/java/org/ole/planet/myplanet/repository/UserReadRepository.kt`, `app/src/main/java/org/ole/planet/myplanet/ui/teams/members/MembersAdapter.kt`.

steps:
1. Add `@Query("SELECT * FROM users WHERE name IN (:names)") suspend fun getByNamesInternal(names: List<String>): List<UserEntity>` and a chunked `suspend fun getByNames(names: List<String>): List<UserEntity>` helper (returning `emptyList()` if empty and chunking distinct names by 900, mirroring `getGuestUsersByNames` at `UserDao.kt:50-55`) to `UserDao`.
2. Add `suspend fun getUsersByNames(names: List<String>): List<UserEntity>` to `UserRepository` right after `getUserByName` (line 30), and implement it in `UserRepositoryImpl` (after line 124) by delegating to `userDao.getByNames(names)`.
3. In `TeamsRepositoryImpl.getJoinedMembersWithVisitInfo` (lines 1016-1044), call `val memberships = teamDao.getByTeamIdAndDocType(teamId, "membership")` once, build `members` from `memberships.filter { !it.isDeletePending }.mapNotNull { it.userId }.distinct()` via `mapUsersByAnyId`, and build `leaderIds` from the same `memberships` list instead of querying `teamDao` again on line 1040.
4. Replace lines 1030-1032 (`validAdmins.mapNotNull { ... userRepository.getUserByName(name) ... }`) with a single `userRepository.getUsersByNames(validAdmins.mapNotNull { it.name })` call mapped into a first-match `Map<String, UserEntity>` keyed by `user.name` (using `putIfAbsent` to preserve `LIMIT 1` tie semantics).
5. In `TeamsRepositoryImplTest.kt`, assert `coVerify(exactly = 1) { teamDao.getByTeamIdAndDocType(teamId, "membership") }` in the existing test and add a test with multiple community leaders verifying `userRepository.getUsersByNames` is called once and `userRepository.getUserByName` is called zero times.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.repository.TeamsRepositoryImplTest" --tests "org.ole.planet.myplanet.repository.UserRepositoryImplTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Opening a team's Members tab displays leaders first, followed by regular members and community-leader admins with
accurate visit counts and last-visit dates.

size budget: ~50 changed lines across 5 files.

out of scope: Do not modify `getJoinedMembers(teamId)`, `markMembershipsForLeave`, `UserReadRepository`, or any Room
entity/database version.

---

### 6. Filter courses before running the step-count `GROUP BY` query in `CoursesRepositoryImpl` (roadmap 1+7; advances 9)

context: `CoursesRepositoryImpl.filterCourses` (`CoursesRepositoryImpl.kt:315-323`) calls `mapCourses(courseDao.getAll())`
before applying its title, search, grade, subject, and tag filters; `getAllCourses` (`CoursesRepositoryImpl.kt:101-104`)
similarly runs `mapCourses(courseDao.getAll())` before filtering out untitled courses. Because `mapCourses`
(`CoursesRepositoryImpl.kt:901-909`) runs `courseStepDao.countByCourseIds(courseIds)` across every supplied course, each
search keystroke or filter change queries step counts for every course in the database even when only a handful—or zero—
match (unlike `search` at line 296, which already filters before calling `mapCourses`). Reordering the filter pipeline in
pure Kotlin removes wasted SQLite `GROUP BY` work on every filter refresh (and stays KMP-friendly for roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/repository/CoursesRepositoryImpl.kt` (`getAllCourses` lines 101-104, `filterCourses` lines 299-324)
- `app/src/test/java/org/ole/planet/myplanet/repository/CoursesRepositoryImplTest.kt` (`filterCourses` tests, lines 185-200)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/data/room/dao/CourseDao.kt`, `app/src/main/java/org/ole/planet/myplanet/data/room/dao/CourseStepDao.kt`, `app/src/main/java/org/ole/planet/myplanet/ui/courses/CoursesViewModel.kt`.

steps:
1. In `CoursesRepositoryImpl.getAllCourses` (lines 101-104), filter `courseDao.getAll()` with `.filter { !it.courseTitle.isNullOrEmpty() }` first and pass only the filtered list to `mapCourses(...)`.
2. In `CoursesRepositoryImpl.filterCourses` (lines 315-323), apply `.asSequence()`, all five `.filter` predicates (lines 317-321), and `.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.courseTitle ?: "" })` directly to `courseDao.getAll()`, materialize `.toList()`, and pass the resulting list to `mapCourses(...)`.
3. Verify `mapCourses` (`CoursesRepositoryImpl.kt:902`) already returns `emptyList()` when given an empty list so zero-match filters skip `courseStepDao.countByCourseIds`.
4. Add a unit test in `CoursesRepositoryImplTest.kt` verifying `filterCourses` passes only matching course IDs to `courseStepDao.countByCourseIds` and invokes `countByCourseIds` zero times when no courses match.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.repository.CoursesRepositoryImplTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Searching and filtering courses by title, grade, subject, or tags returns the same sorted courses and accurate step counts.

size budget: ~25 changed lines across 2 files.

out of scope: No changes to `CourseDao`, `CourseStepDao`, `mapCourses`, `search`, or `CoursesViewModel`.

---

### 7. Short-circuit empty survey lists and replace quadratic `parentId` prefix scan in `SurveysRepositoryImpl.getSurveyInfos` (roadmap 1+7; advances 9)

context: `SurveysRepositoryImpl.getSurveyInfos` (`SurveysRepositoryImpl.kt:309-340`) runs `submissionDao.getByTeamId(teamId)`
or `submissionDao.getByUserIdWithoutTeam(userId)` and scans every returned submission even when `surveys` is empty.
In addition, lines 325-328 resolve suffixed `parentId` values via `surveyIdsSet.find { pId.startsWith("$it@") }`, which is
O(submissions × surveys) and allocates a `"$it@"` string per comparison even though `parentId` always stores
`<examId>@<suffix>` (matching `SubmissionsPayloadBuilder.kt:22` `examIdFromParentId`). Fixing both in pure Kotlin removes
wasted DB reads on empty survey tabs and reduces parent-ID resolution to O(1) without introducing any platform dependency
(advancing roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/repository/SurveysRepositoryImpl.kt` (`getSurveyInfos`, lines 309-340)
- `app/src/test/java/org/ole/planet/myplanet/repository/SurveysRepositoryImplTest.kt` (`getSurveyInfos` tests, lines 327-383)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/data/room/dao/SubmissionDao.kt` (owned by Task 8), `app/src/main/java/org/ole/planet/myplanet/repository/SubmissionsPayloadBuilder.kt`, `app/src/main/java/org/ole/planet/myplanet/ui/surveys/SurveysViewModel.kt`.

steps:
1. At the start of `SurveysRepositoryImpl.getSurveyInfos` (line 315), return `emptyMap()` immediately when `surveys.isEmpty()` before querying `submissionDao`.
2. Build `val surveyIdsSet = surveys.mapTo(HashSet(surveys.size)) { it.id }` directly without creating the intermediate `surveyIds` list.
3. Replace `resolveParentId` (lines 325-328) with an O(1) lookup: return `pId` if `pId in surveyIdsSet`, otherwise compute `val atIndex = pId.indexOf('@')` and if `atIndex > 0` return `pId.substring(0, atIndex).takeIf { it in surveyIdsSet }` (eliminating `"$it@"` allocations while preserving exact bare and `@`-suffixed matching).
4. Add unit tests in `SurveysRepositoryImplTest.kt` verifying that an empty `surveys` list returns `emptyMap()` with zero `submissionDao` calls, and that both exact and `@`-suffixed `parentId` values (including non-matching prefixes like `survey10@suffix` when only `survey1` is requested) resolve accurately.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.repository.SurveysRepositoryImplTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Personal and team Survey tabs show identical submission counts and creation dates, and empty survey screens skip the
submissions query.

size budget: ~30 changed lines across 2 files.

out of scope: Do not modify `SubmissionDao`, `SurveyInfo`, `context.resources.getQuantityString` formatting, or other
methods in `SurveysRepositoryImpl`.

---

### 8. Replace full-row load and sort with SQL `EXISTS` in `SubmissionsRepositoryImpl.discardAbandonedSurveyRedo` (roadmap 1+7; advances 9)

context: `SubmissionsRepositoryImpl.discardAbandonedSurveyRedo` (`SubmissionsRepositoryImpl.kt:891-899`) checks whether a
survey has a prior completed attempt by calling
`submissionDao.getByParentUserAndStatus(draft.parentId, draft.userId, "complete").isNotEmpty()` on line 895.
`SubmissionDao.kt:39` implements `getByParentUserAndStatus` as
`SELECT * FROM submissions WHERE parentId IS :parentId AND userId IS :userId AND (:status IS NULL OR status = :status) ORDER BY startTime DESC`,
which reads, sorts, and hydrates every completed `Submission` row just to obtain a `Boolean`. Adding a dedicated
`SELECT EXISTS(...)` DAO query eliminates row allocation and sorting while keeping `SubmissionsRepository` unchanged and
platform-free (advancing roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/data/room/dao/SubmissionDao.kt` (around line 39)
- `app/src/main/java/org/ole/planet/myplanet/repository/SubmissionsRepositoryImpl.kt` (`discardAbandonedSurveyRedo`, line 895)
- `app/src/test/java/org/ole/planet/myplanet/repository/SubmissionsRepositoryImplTest.kt` (`discardAbandonedSurveyRedo` tests, lines 1465-1499)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/repository/SubmissionsRepository.kt`, and other callers of `getByParentUserAndStatus` (`SubmissionsRepositoryImpl.kt:372`, `:380`, `:396`) which need the full `Submission` entities.

steps:
1. Add `@Query("SELECT EXISTS(SELECT 1 FROM submissions WHERE parentId IS :parentId AND userId IS :userId AND status = :status)") suspend fun hasByParentUserAndStatus(parentId: String?, userId: String?, status: String): Boolean` to `SubmissionDao` right after `getByParentUserAndStatus` (line 39).
2. Replace line 895 of `SubmissionsRepositoryImpl.kt` with `val alreadyCompleted = submissionDao.hasByParentUserAndStatus(draft.parentId, draft.userId, "complete")`.
3. Update the three `discardAbandonedSurveyRedo` unit tests in `SubmissionsRepositoryImplTest.kt` (lines 1465-1499) to stub `submissionDao.hasByParentUserAndStatus(...)` returning `true`/`false` and assert `getByParentUserAndStatus` is not called.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.repository.SubmissionsRepositoryImplTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Backing out of a redo of an already-completed survey still discards the local draft, while backing out of a first survey
attempt keeps the draft resumable.

size budget: ~20 changed lines across 3 files.

out of scope: Do not modify `getByParentUserAndStatus`, `deleteSubmissionsWithAnswers`, `SubmissionsRepository`, or
`AppDatabase` indices.

---

### 9. Use a partial-bind payload when `visitCountsSyncing` toggles in `TeamsAdapter` (roadmap 7+8)

context: `TeamsAdapter.setVisitCountsSyncing` (`TeamsAdapter.kt:37-41`) calls `notifyItemRangeChanged(0, itemCount)`
without a payload whenever background visit-count syncing starts or finishes. Because only `noOfVisits.visibility` and
`visitsLoading.visibility` (`TeamsAdapter.kt:76-78`) depend on `visitCountsSyncing`, the payload-less notification forces
a full `onBindViewHolder` rebind of every visible team card—re-applying dates, titles, action icons, color filters, and
click listeners—and triggers `DefaultItemAnimator` cross-fade flicker across the list. Switching to a payload partial bind
matches the convention already used in `CoursesAdapter`, `ResourcesAdapter`, `MembersAdapter`, and
`EnterprisesReportsAdapter`.

files:
- `app/src/main/java/org/ole/planet/myplanet/ui/teams/TeamsAdapter.kt` (`setVisitCountsSyncing` lines 37-41, `onBindViewHolder` lines 67-101, `companion object` lines 177-184)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/ui/teams/TeamFragment.kt`, `app/src/main/java/org/ole/planet/myplanet/repository/TeamsRepositoryImpl.kt` (owned by Task 5).

steps:
1. Add `internal const val PAYLOAD_VISIT_COUNTS_SYNCING = "PAYLOAD_VISIT_COUNTS_SYNCING"` to `TeamsAdapter.companion object`.
2. Extract lines 76-78 of `TeamsAdapter.kt` into `private fun ItemTeamListBinding.bindVisitCountLoading(visitCount: Long)` that sets `noOfVisits.visibility` and `visitsLoading.visibility` from `visitCountsSyncing && visitCount == 0L`, and call it from `onBindViewHolder(holder, position)`.
3. Update `setVisitCountsSyncing` (line 40) to guard `if (itemCount > 0)` and call `notifyItemRangeChanged(0, itemCount, PAYLOAD_VISIT_COUNTS_SYNCING)`.
4. Override `onBindViewHolder(holder: TeamsViewHolder, position: Int, payloads: MutableList<Any>)` to flatten `payloads`, call `holder.binding.bindVisitCountLoading(getItem(position).visitCount)` when all payloads match `PAYLOAD_VISIT_COUNTS_SYNCING`, and fall back to `super.onBindViewHolder(holder, position, payloads)` otherwise.

acceptance: `./gradlew testDefaultDebugUnitTest` passes.
On the Teams screen, starting and finishing a sync toggles the visit-count spinner on zero-visit team cards without
flashing card titles, dates, or join/edit buttons.

size budget: ~30 changed lines across 1 file.

out of scope: No changes to `DIFF_CALLBACK`, `showActionButton`, `TeamFragment`, or visit-count syncing logic.

---

### 10. Replace per-attachment `Regex` compilation in `VoicesAdapterHelper.stripAttachedImages` with a single precompiled pass (roadmap 7+8; advances 9)

context: `VoicesAdapterHelper.stripAttachedImages` (`VoicesAdapterHelper.kt:54-63`) is invoked on the main thread during
`VoicesAdapter.onBindViewHolder` (`VoicesAdapter.kt:504`, `setMessageAndDate`) for every Voices post that has attached
images. Inside `for (id in resourceIds)` (lines 58-61), it compiles a brand-new
`Regex("!\\[[^]]*]\\(\\s*resources/${Regex.escape(id)}/[^)]*\\)")` and scans the entire message string once per
attachment ID, even though `stripUnavailableImages` right below it (`VoicesAdapterHelper.kt:83-89`) already demonstrates a
zero-allocation single-pass `Regex.replace` using a precompiled `Regex`. Replacing the loop with a precompiled `Regex`
removes main-thread regex compilation during scrolling and keeps this pure-Kotlin helper ready for KMP sharing (advancing
roadmap 9).

files:
- `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelper.kt` (precompiled regexes near line 23, `stripAttachedImages` lines 54-63)
- `app/src/test/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelperTest.kt` (`stripAttachedImages` tests, lines 83-105)
- Leave alone: `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapter.kt`, `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesFragment.kt` (owned by Task 3).

steps:
1. Add `private val attachedResourceImage = Regex("!\\[[^]]*]\\(\\s*resources/([^)/]+)/[^)]*\\)")` right after `inlineResourceImage` on line 23 of `VoicesAdapterHelper.kt` (preserving `[^)]*` so filenames containing spaces continue to match).
2. Rewrite `stripAttachedImages` (lines 54-63) to execute a single `attachedResourceImage.replace(text) { match -> if (match.groupValues[1] in resourceIds) "" else match.value }` pass, returning `if (result == text) text else result.trimEnd()`.
3. Add a unit test in `VoicesAdapterHelperTest.kt` covering multiple attached resource IDs in one message (including filenames with spaces and non-attached inline images interleaved) to verify identical output in a single pass.

acceptance: `./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.ui.voices.VoicesAdapterHelperTest" --tests "org.ole.planet.myplanet.ui.voices.VoicesAdapterImagesTest"` and `./gradlew testDefaultDebugUnitTest` pass.
Scrolling the Voices feed with multi-image posts strips duplicate inline attachment markdown identically while leaving
non-attached inline images intact.

size budget: ~25 changed lines across 2 files.

out of scope: Do not alter `inlineResourceImage`, `stripUnavailableImages`, `VoicesAdapter.kt`, or `VoicesFragment.kt`.

---

Signed: antigravity gemini (exact model tier and effort not exposed in runtime)
