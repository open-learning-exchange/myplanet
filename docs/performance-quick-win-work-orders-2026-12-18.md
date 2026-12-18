# myPlanet performance quick-win work orders — 2026-12-18

date: 2026-12-18
base commit: 8065180d0c0ea97d46481f4f30ec84c4f59c50ae
open PRs checked: #19246, #19245, #19244, #19240, #19239, #19238, #19237, #19236, #19235, #19234, #19233, #19223, #19113, #19036, #19013, #18949, #18045, #18029, #17832, #17811, #17694, #16594, #15951, #15825, #15824, #15820, #15808, #15559, #15267, #15266, #15226, #15108, #14883, #14650, #14427, #13928, #13657, #13604, #13355, #13287, #10993, #4075
collision filter applied: files touched by open PRs created since 2026-12-11 are off-limits. No task below touches those files.

### 1. Batch course-survey existence checks (roadmap 1+7)
context: `SubmissionsRepositoryImpl.kt:418-435` loops through every course survey and calls `hasSubmission` once per survey.
Each iteration performs a question-count query and then a submission-count query (`SubmissionsRepositoryImpl.kt:221-242`), so a course with N surveys can cost 2N Room round trips on course and dashboard rendering paths.
`QuestionDao.kt:28-38` already exposes grouped counts, but submissions have no equivalent batched parent lookup.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/repository/SubmissionsRepositoryImpl.kt` — `hasUnfinishedSurveys`, `hasPendingSurvey`, and one new private helper.
- touch `app/src/main/java/org/ole/planet/myplanet/data/room/dao/SubmissionDao.kt` — one batched parent-id query and chunking wrapper.
- touch `app/src/test/java/org/ole/planet/myplanet/repository/SubmissionsRepositoryImplTest.kt` and `app/src/test/java/org/ole/planet/myplanet/data/room/dao/SubmissionDaoTest.kt` — focused regression tests.
- leave alone `hasSubmission`, the two existing single-parent count methods, and `QuestionDao.countByExamIds` for their other callers.
steps:
1. In `SubmissionDao`, add a distinct-parent-id query filtered by user, exact parent ids, and type; expose it through the same 900-item chunking pattern already used by `getByIds` and `getByParentIdsAndTeamId`.
2. In `SubmissionsRepositoryImpl`, add one private helper that accepts the surveys and the exact course-id selector needed by the caller.
3. Preserve the current negative-result semantics exactly: because `hasSubmission` returns false for a blank user, blank survey id, blank course id, or zero-question survey, any such survey makes the public result true.
4. Batch question counts with `questionDao.countByExamIds` for the otherwise valid survey ids, return true if any counted survey has zero questions, construct the same `surveyId@courseId` parent ids used today, batch-fetch submitted parent ids once, and return true when any required parent id is absent.
5. Rewire `hasUnfinishedSurveys` to pass the method argument `courseId`, and `hasPendingSurvey` to pass each survey's own `courseId`, matching the current difference exactly.
6. Add tests for multiple surveys with one missing submission, zero-question surveys, blank user ids, blank course ids, chunked parent ids if practical, and the exact-parent SQL behavior.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.data.room.dao.SubmissionDaoTest --tests org.ole.planet.myplanet.repository.SubmissionsRepositoryImplTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Course-step and dashboard survey indicators produce exactly the current true/false results for completed, missing, blank-credential, blank-parent, and zero-question survey cases.
size budget: ~90-130 changed lines including tests, 4 files.
out of scope: do not change submission status semantics, `isStepCompleted`, or the broad `countCompletedByUserAndExamId` LIKE query; do not add a schema migration or index.

---

### 2. Overlap independent course-progress reads (roadmap 1+7)
context: `ProgressRepositoryImpl.kt:37-48` performs four independent reads sequentially: step counts, progress rows, task rows, and finished submission parent ids.
Course lists and dashboard progress wait for the sum of those latencies even though none of the reads consumes another read's output.
The CPU-side grouping and progress calculation already happens after all four values are present, so this is a narrow structured-concurrency change rather than a redesign.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/repository/ProgressRepositoryImpl.kt` — `getCourseProgress` only.
- leave alone `finishedParentIds`, `calculateCurrentProgress`, `getCourseProgressRows`, and every DAO interface.
- leave alone `app/src/test/java/org/ole/planet/myplanet/repository/ProgressRepositoryImplTest.kt` unless an existing mock strictly depends on call ordering; ordering itself is not part of the contract.
steps:
1. Keep the existing `withContext(dispatcherProvider.default)` boundary and the empty-course fast path behavior.
2. Inside a `coroutineScope`, start the four independent reads with `async`: `courseStepDao.countByCourseIds`, `courseProgressDao.getByUserAndCourseIds`, `courseStepDao.getTasksByCourseIds`, and `finishedParentIds(userId)`.
3. Await the four deferred values, then run the existing grouping and per-course calculation in the same order as today.
4. Preserve cancellation propagation by using structured concurrency only; do not swallow exceptions or convert failures to empty maps.
5. Remove no logging and add no synchronization; Room and the repository calls are already suspending and thread-safe.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.repository.ProgressRepositoryImplTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Course progress percentages, current-step counts, and max-step counts remain identical in the course list and dashboard.
size budget: ~25-45 changed lines, 1 file.
out of scope: do not batch or redesign the underlying DAO queries, and do not parallelize the later per-course calculation loop.

---

### 3. Reuse membership rows when building team member visit info (roadmap 1+7)
context: `TeamsRepositoryImpl.kt:1016-1043` first calls `getJoinedMembers(teamId)`, which internally queries membership rows, then queries the same membership rows again just to compute `leaderIds`.
On member screens this duplicates a DAO scan for every load.
The rows needed for ordering and leader detection are the same active membership rows, while the separate community-admin validation query has different semantics and must remain separate.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/repository/TeamsRepositoryImpl.kt` — `getJoinedMembers`, `getJoinedMembersWithVisitInfo`, and one private membership-row helper.
- touch `app/src/test/java/org/ole/planet/myplanet/repository/TeamsRepositoryImplTest.kt` — strengthen the existing `getJoinedMembersWithVisitInfo aggregates member visit logs correctly in single pass` coverage.
- leave alone `getAllByTeamId` usage for community-admin validation, `mapUsersByAnyId`, and all membership write operations.
steps:
1. Extract a private helper that loads `teamDao.getByTeamIdAndDocType(teamId, "membership")` once without changing row ordering; let callers apply whichever filtering semantics they already use.
2. Make `getJoinedMembers` use that helper and keep its current `isDeletePending` filter, distinct-user-id mapping, and `mapUsersByAnyId` behavior unchanged.
3. In `getJoinedMembersWithVisitInfo`, call the helper once; derive active user ids after applying the current filter, derive `leaderIds` from the unfiltered rows exactly as the current second query does, and call `mapUsersByAnyId` directly instead of calling `getJoinedMembers`.
4. Keep the separate `teamDao.getAllByTeamId(teamId)` call used for community-leader validation; it has different semantics and is not part of this optimization.
5. Extend or adjust the existing repository test to verify the membership DAO query happens once while leaders still sort first and visit counts remain correct; include a delete-pending row if needed to pin the current leader-id semantics.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.repository.TeamsRepositoryImplTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Team member lists still show leaders first, correct leader badges, visit counts, and last-visit dates.
size budget: ~45-75 changed lines including tests, 2 files.
out of scope: do not change community-admin synthesis, team membership write operations, or the shape of `JoinedMemberData`.

---

### 4. Resolve survey parent ids without scanning every survey (roadmap 1+7)
context: `SurveysRepositoryImpl.kt:324-328` checks every submission parent id against `surveyIdsSet.find`, so grouping submissions costs submissions × surveys worst-case work.
Parent ids in the normal path already use the exam id before the first `@`.
The scan is pure CPU waste in survey list loading and grows with adoption and submission history.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/repository/SurveysRepositoryImpl.kt` — `getSurveyInfos` only.
- touch `app/src/test/java/org/ole/planet/myplanet/repository/SurveysRepositoryImplTest.kt` — extend the existing `getSurveyInfos` tests.
- leave alone `getSurveyFormState`, `parseParentExamId`, team-versus-personal submission selection, and all DAO methods.
steps:
1. Keep the exact-match fast path against `surveyIdsSet` unchanged.
2. Detect once whether any survey id itself contains `@`; those legacy composite ids can make prefix ordering ambiguous.
3. When no survey id contains `@`, resolve a non-exact parent id by taking the segment before its first `@` and testing that segment in `surveyIdsSet` in constant time.
4. When any survey id does contain `@`, retain the existing linear prefix scan for non-exact lookups so first-match ordering and legacy behavior remain bit-for-bit compatible.
5. Use the resolved id in the existing grouping logic exactly as today; do not alter completion status filtering or date selection, and add regression coverage for an `examId@courseId` parent, an exact parent id, unrelated submissions, and a composite-id ordering case.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.repository.SurveysRepositoryImplTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Survey rows still show the same taken counts, last submission dates, and creation dates.
size budget: ~35-60 changed lines including tests, 2 files.
out of scope: do not normalize or rewrite stored parent ids, and do not change team versus personal submission selection.

---

### 5. Strip duplicated voice attachment markdown in one pass (roadmap 7+8)
context: `VoicesAdapterHelper.kt:54-62` compiles a new regex for every attachment id and rescans the whole message once per id.
Voice posts can carry several attachments, so feed binding performs repeated regex compilation and repeated string copies for one message.
The file already has a hoisted markdown-image regex at `VoicesAdapterHelper.kt:23`, and the same object is already covered by focused pure-Kotlin tests.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelper.kt` — `stripAttachedImages` and one private hoisted regex.
- touch `app/src/test/java/org/ole/planet/myplanet/ui/voices/VoicesAdapterHelperTest.kt` — extend existing `stripAttachedImages` tests.
- leave alone `inlineResourcePaths`, `stripUnavailableImages`, `referencedResourceIds`, attachment downloading, and markdown rendering.
steps:
1. Add one object-level regex that matches inline markdown images under `resources/`, captures the first path segment as the resource id, and requires the slash after that id just as the current per-id pattern does.
2. Keep the same whitespace and closing-parenthesis behavior as the current per-id pattern; do not silently narrow matches by reusing `inlineResourceImage` if its capture rules are stricter.
3. Replace the per-id loop with a single regex `replace` pass over the message.
4. In the replacement predicate, remove only matches whose captured resource id is in `resourceIds`; keep every other image markdown unchanged.
5. Preserve the current result contract exactly: null becomes empty text, no attachment ids short-circuits, and a changed result is trimmed only at the end.
6. Add coverage for two attachments in one message, mixed attachment/non-attachment images, special regex characters in ids, and unchanged trailing-space behavior.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.ui.voices.VoicesAdapterHelperTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Voice posts still hide inline copies of attached images while unrelated inline images render as before.
size budget: ~30-55 changed lines including tests, 2 files.
out of scope: no broader markdown parser migration, no attachment-download changes, and no changes to image availability checks.

---

### 6. Serialize submission upload JSON without double format conversion (roadmap 5+7)
context: `Answer.kt:35-48` parses each stored choice with Gson, converts it to kotlinx serialization, then converts the containing array back to Gson; `Answer.kt:50-62` repeats the round trip for every answer object.
`ExamQuestion.kt:57-63` and `ExamQuestion.kt:121-133` do the same for correct choices/questions, and `StepExam.kt:84-107` embeds them during every submission upload.
This is avoidable allocation and CPU work in an already network-bound upload pipeline.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/model/Answer.kt` — `valueChoicesArray`, `serializeAnswer`, `createObject`.
- touch `app/src/main/java/org/ole/planet/myplanet/model/ExamQuestion.kt` — `correctChoiceArray`, `serializeQuestions`.
- touch `app/src/main/java/org/ole/planet/myplanet/model/StepExam.kt` — `serializeExam`.
- leave alone `insertExamQuestions`, `insertCourseStepsExams`, their kotlinx parsing paths, and the existing `AnswerTest`, `ExamQuestionTest`, and `StepExamTest` files unless a missing edge case must be added.
steps:
1. In `Answer.valueChoicesArray`, build a Gson `JsonArray` directly, parse each choice exactly as today, and preserve the current null-choice representation.
2. In `Answer.serializeAnswer` and `createObject`, build Gson arrays/objects directly while preserving every key omission rule: text value wins over choices, grade is omitted when null, and questionId is omitted when blank.
3. In `ExamQuestion.correctChoiceArray` and `serializeQuestions`, build Gson structures directly from the persisted fields and already-Gson choice arrays.
4. In `StepExam.serializeExam`, build the outer Gson object directly, attach the questions array without conversion, and keep `addDocumentOrigin` as the final mutation.
5. Remove only imports made unused by these edits; do not remove kotlinx types still needed for ingestion parsing.
6. Compare serialized output against the existing tests and add one choices-array assertion only if current coverage does not already catch shape regressions.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.model.AnswerTest --tests org.ole.planet.myplanet.model.ExamQuestionTest --tests org.ole.planet.myplanet.model.StepExamTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Uploaded submission, exam, question, answer, and multi-select payload JSON keeps the same keys and values accepted by the server.
size budget: ~70-110 changed lines, 3 files.
out of scope: do not migrate ingestion parsing away from kotlinx, do not touch `UserEntity` or `News`, and do not change upload batching or network retry behavior.

---

### 7. Count every PDF thumbnail as nonzero memory (roadmap 7+8)
context: `PdfThumbnailLoader.kt:19-21` sizes the memory cache in KiB but uses integer division `bitmap.byteCount / 1024`.
Any thumbnail smaller than one KiB is weighted as zero, so the cache can retain an unbounded number of small bitmaps without counting their memory.
Correct cache accounting matters on low-memory offline devices, and the fix is confined to the existing weight calculation.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/utils/PdfThumbnailLoader.kt` — the anonymous `LruCache.sizeOf` only.
- leave alone `app/src/test/java/org/ole/planet/myplanet/utils/PdfThumbnailLoaderTest.kt`, disk-cache naming, disk trimming, rendering dimensions, and `evictAll`.
- leave alone all callers; the cache contract and bitmap lifecycle do not change.
steps:
1. Change the memory weight to a positive ceiling conversion from bytes to KiB rather than truncating division.
2. Keep the cache capacity units unchanged; do not accidentally convert the max-memory calculation to bytes.
3. Avoid overflow-prone arithmetic by using a safe integer formulation suitable for bitmap byte counts.
4. Verify by inspection that a nonzero bitmap byte count can never produce a zero weight after the edit.
5. Run the existing PDF loader tests to confirm rendering and disk fallback behavior did not change.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.utils.PdfThumbnailLoaderTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. PDF first-page thumbnails still render and reload from memory/disk, while small thumbnails now participate in LRU eviction pressure.
size budget: ~3-8 changed lines, 1 file.
out of scope: do not resize thumbnails, change JPEG quality, alter disk-cache limits, expose cache internals for tests, or replace Glide/PdfRenderer usage.

---

### 8. Hoist invariant course-classifier regexes (roadmap 7+8)
context: `CourseSubjectClassifier.kt:52-55` constructs `Regex("\\p{M}+")` and `Regex("[^a-z0-9]+")` every time a course title is classified.
Regex compilation is much more expensive than the short title scan, and classification can run repeatedly while course data is mapped or filtered.
Both expressions are invariant in a singleton object, so hoisting them preserves behavior exactly.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/utils/CourseSubjectClassifier.kt` — `classify` plus two private object-level values.
- leave alone the `stems` and `words` tables, subject precedence, normalization form, and `CourseSubject` enum.
- leave alone `app/src/test/java/org/ole/planet/myplanet/utils/CourseSubjectClassifierTest.kt`; its multilingual expectations are the regression oracle.
steps:
1. Promote the diacritic-strip regex to a private object-level value with a precise name.
2. Promote the alphanumeric-token split regex to a second private object-level value.
3. Replace both inline constructions in `classify` with those reused values.
4. Do not alter lowercase, normalization, stem precedence, or whole-word fallback behavior.
5. Run the existing multilingual and abbreviation tests as the regression oracle.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.utils.CourseSubjectClassifierTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Course subject classification and subject-filter results remain exactly the same for English, Spanish, French, accented, and abbreviated titles.
size budget: ~6-12 changed lines, 1 file.
out of scope: do not rewrite the classifier, change subject mappings, introduce a cache, or add natural-language dependencies.

---

### 9. Load independent course-step reads concurrently (roadmap 1+7)
context: `CoursesRepositoryImpl.kt:540-547` fetches a step and then sequentially waits for resources, course exams, surveys, and shelf membership even though those four reads are independent once the step row exists.
Opening a course step therefore pays the sum of local query latencies before dependent exam/submission checks can even start.
This is a data-layer latency fix with no interface or schema blast radius.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/repository/CoursesRepositoryImpl.kt` — `getCourseStepData` only.
- touch `app/src/test/java/org/ole/planet/myplanet/repository/CoursesRepositoryImplTest.kt` — add direct `getCourseStepData` aggregation coverage.
- leave alone `CourseStepData`, `isMyCourse`, submission-status logic in other methods, all DAO interfaces, and all course ViewModels.
steps:
1. Keep the initial `courseStepDao.getById(stepId)` lookup and the exact `IllegalStateException("Step not found")` missing-step behavior unchanged.
2. After the step exists, use structured concurrency to start the resource query, course-exam query, survey query, and `isMyCourse(userId, step.courseId)` read concurrently.
3. Await those four values without changing their types, ordering, filtering, or empty-list behavior.
4. Derive `hasExam` and `hasSurvey` exactly as today from the first exam/survey row, `step.courseId`, `userId`, the same submission type, and `finishedOnly = true`; when both checks are needed, run those two independent submission reads concurrently as well.
5. Preserve the existing false result whenever the corresponding exam or survey list is empty, and construct `CourseStepData` with the same field values as today.
6. Add deterministic repository tests for populated resources/exams/surveys/membership and for absent exam/survey rows; do not write timing-based concurrency assertions.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.repository.CoursesRepositoryImplTest --tests org.ole.planet.myplanet.ui.courses.CoursesStepsViewModelTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Course steps still show the same resources, exam/survey availability, completion state, and join/shelf behavior.
size budget: ~45-75 changed lines including tests, 2 files.
out of scope: do not batch or redesign submission queries, change DAO interfaces, alter progress calculation, or measure performance with wall-clock assertions.

---

### 10. Load chat share targets concurrently (roadmap 3+7)
context: `ChatViewModel.kt:194-217` waits for team summaries, then enterprise summaries, then the community lookup even though none of those repository reads depends on another result.
Opening chat sharing therefore pays the sum of three independent local-data latencies.
The file already imports structured-concurrency primitives at `ChatViewModel.kt:9-11`, so this does not require a new pattern or dependency.
files:
- touch `app/src/main/java/org/ole/planet/myplanet/ui/chat/ChatViewModel.kt` — `loadShareTargets` only.
- leave alone the `TeamSummary` fallback construction, `ChatShareTargets` shape, share UI adapters, and `TeamsShareRepository` interface.
- leave alone `app/src/test/java/org/ole/planet/myplanet/ui/chat/ChatViewModelTest.kt`; use its existing coverage rather than adding a flaky timing test.
steps:
1. Wrap the body of `loadShareTargets` in structured concurrency with `coroutineScope`.
2. Start `getTeamSummaries` and `getShareableEnterpriseSummaries` concurrently with `async`.
3. Compute the community id exactly as today; when present, start `getTeamSummaryById` concurrently as a third deferred value, otherwise represent it as null without launching a query.
4. Await the values, apply the existing community fallback after the lookup completes, and return the same `ChatShareTargets` ordering of fields.
5. Keep cancellation and exceptions structured so one failed read cancels the sibling reads instead of leaking them.
acceptance: `./gradlew testDefaultDebugUnitTest --tests org.ole.planet.myplanet.ui.chat.ChatViewModelTest` passes.
`./gradlew testDefaultDebugUnitTest` stays green. Chat sharing still lists the same teams, enterprises, and community target, including the synthetic community fallback when no stored row exists.
size budget: ~20-35 changed lines, 1 file.
out of scope: do not change share-target filtering, repository interfaces, or sharing actions, and do not add timing-dependent tests.

signed: devin devin medium
