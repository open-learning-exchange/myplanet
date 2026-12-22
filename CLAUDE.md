# CLAUDE.md - AI Assistant Guide for myPlanet

## Project Overview

**myPlanet** is an Android mobile application serving as an offline extension of the Open Learning Exchange's Planet Learning Management System. It enables learners to access educational resources (books, videos, courses) without continuous internet connectivity.

### Key Characteristics
- **Primary Language**: Kotlin (100% — no Java sources remain)
- **Min SDK**: 26 (Android 8.0)
- **Target SDK**: 36 (Android 16); **Compile SDK**: 37
- **Current Version**: 0.77.89 (versionCode: 7789)
- **Build System**: Gradle 9.8.2 (wrapper) with Android Gradle Plugin 9.3.1
- **Local Database**: Room (AndroidX) 2.8.5 — the only local persistence store
- **License**: AGPL v3

### Build Flavors
- **default**: Full-featured version
- **lite**: Lightweight version with reduced features (removes `REQUEST_INSTALL_PACKAGES`; `-lite` version-name suffix)

### Documentation Map

| Document | Read it when… |
|----------|---------------|
| `CLAUDE.md` (this file) | You need the codebase layout, architecture, build/CI facts, or task recipes |
| `docs/DOMAIN_MODEL.md` | You need to understand the learning domain — roles, courses, teams, surveys, sync concepts |
| `docs/CODE_STYLE_GUIDE.md` | You're writing code — naming, imports, coroutines, Room, Hilt, UI conventions |
| `docs/TESTING.md` | You're writing or fixing tests — patterns to copy per layer |
| `agents-summoning` skill — `.agents/skills/agents-summoning/SKILL.md` (or the `agents-summoning@summoning` plugin in a Claude Code session) | You're summoning another AI agent (`@coderabbitai` `@codex` `@copilot` `@devin` `@jules` `@openhands` `@dependabot`) on a PR or issue — who answers, how fast, with what side effects, and why a summon went silent. Dated receipts in the same skill's `NOTES.md`; connection checklists in its `references/connecting.md` |
| `kotlin-importing` skill — `.agents/skills/kotlin-importing/SKILL.md` (or the `kotlin-importing@importing` plugin) | You're sorting, cleaning up, or organizing imports in `.kt` files, or removing unused imports without ktlint. Bundles `kotlin-importing.py`; run `python3 .agents/skills/kotlin-importing/kotlin-importing.py --check app/src` to preview, drop `--check` to apply |
| `merge-prepping` skill — `.agents/skills/merge-prepping/SKILL.md` (or the `merge-prepping@prepping` plugin) | You're writing a PR title or getting a PR ready to merge — the house style `scope: smoother thing doing (fixes #N)`, and attaching the tracking issue so it closes on merge |
| `branch-overtaking` skill — the `branch-overtaking@overtaking` plugin | This session opened on a branch that isn't `master` — see **Branch Strategy** below |

**These skills live in git submodules.** A fresh clone leaves `.agents/skills/*` empty, and
the `extraKnownMarketplaces` plugins in `.claude/settings.json` only load once Claude Code has
installed them — so in a remote/web session neither path is guaranteed. Run
`git submodule update --init --recursive` to populate them, then read the `SKILL.md` directly.

Reviewers speak; doers act — an unleashed doer mention (`@openhands`, `@devin`,
`@copilot`) defaults to commits on your branch, so add "comment only" when that
isn't wanted.

---

## Codebase Structure

### Directory Layout

```
myplanet/
├── .github/                    # CI/CD workflows and Dependabot config
│   └── workflows/
│       ├── automerge.yml      # Manually-dispatched queue drainer for `automerge`-labelled PRs
│       ├── build.yml          # Build workflow for all branches
│       ├── labels.yml         # Size-labels each PR on open and on every push
│       ├── playstore.yml      # Hand-started publish of a release the Play Store quota refused
│       ├── release.yml        # Release and Play Store publishing
│       └── test.yml           # Unit test workflow
├── app/                       # Main application module
│   ├── src/
│   │   ├── main/
│   │   │   ├── java/org/ole/planet/myplanet/
│   │   │   │   ├── MainApplication.kt       # App entry point with Hilt
│   │   │   │   ├── base/                    # Base classes for activities/fragments
│   │   │   │   ├── callback/                # Event listeners and interfaces
│   │   │   │   ├── data/                    # Data services, API, and Room (room/, api/, auth/)
│   │   │   │   ├── di/                      # Dependency injection modules
│   │   │   │   ├── model/                   # Room @Entity models + DTOs (102 files)
│   │   │   │   ├── repository/              # Repository pattern implementations
│   │   │   │   ├── services/                # Background services and workers
│   │   │   │   ├── ui/                      # UI components (28 packages)
│   │   │   │   └── utils/                   # Helper utilities
│   │   │   ├── res/                         # Android resources
│   │   │   │   ├── layout/                  # 195 layout files
│   │   │   │   ├── values/                  # Strings, colors, styles
│   │   │   │   ├── values-{lang}/           # Translations (ar, es, fr, ne, so)
│   │   │   │   └── drawable*/               # Images and icons
│   │   │   └── AndroidManifest.xml
│   │   └── lite/
│   │       └── AndroidManifest.xml          # Lite variant manifest
│   ├── build.gradle                         # Module build config
│   └── proguard-rules.pro
├── gradle/
│   └── libs.versions.toml                   # Centralized dependency versions
├── build.gradle.kts                         # Root build config
├── settings.gradle                          # Project settings
├── gradle.properties                        # Gradle configuration
└── README.md
```

### Package Organization (`org.ole.planet.myplanet`)

| Package | Purpose | Files | Key Items |
|---------|---------|-------|-----------|
| `base/` | Base classes for common functionality | 19 | BaseActivity, BaseRecyclerFragment, BasePermissionActivity, BaseContainerFragment, BaseDashboardFragment, BaseResourceFragment, BaseTeamFragment, BaseExamFragment, BaseMemberFragment, BaseDialogFragment, BaseVoicesFragment, BaseRecyclerParentFragment, BaseBindingFragment, BaseBindingDialogFragment, BaseBindingBottomSheetFragment, BaseSortFragment, BaseAdapterFactory, FragmentBindingHolder, ResourcesAccessViewModel |
| `callback/` | Event listeners and interfaces | 24 | OnLibraryItemSelectedListener, OnSyncListener, OnTeamUpdateListener, OnChatItemClickListener, OnNewsItemClickListener, and more |
| `data/` | Data access, Room persistence, and API | 47 | NetworkResult.kt; `room/` (AppDatabase, Converters, `entity/DictionaryEntity`, 37 DAO interfaces one-per-file in `room/dao/`), `api/` (AllowlistFactory, ApiInterface, ApiClient, ChatApiService, RetryInterceptor), `auth/` (AuthSessionUpdater) |
| `di/` | Hilt dependency injection | 9 | 7 modules (NetworkModule, RoomModule, RepositoryModule, ServiceModule, SharedPreferencesModule, DispatcherModule, TimeModule) + 2 entry points (CoreDependenciesEntryPoint, ServiceDependenciesEntryPoint) |
| `model/` | Room `@Entity` models and DTOs | 102 | 37 `@Entity` classes (MyCourse, MyLibrary, News, Submission, TeamTask, UserEntity, …; the 38th `@Entity` is `DictionaryEntity` in `data/room/entity/`) + DTOs (ChatMessage, ChatRequest, ChatResponse, CourseProgressData, Download, ServerAddress, User) |
| `repository/` | Repository pattern implementations | 74 | 27 domain Interface + Impl pairs + 14 interfaces with no Impl of their own (sync views, sync writers, the four `TeamsRepository` parents, two `UserRepository` parents, VoicesEditor, VoicesShareRepository) + 6 helper/mapper/exporter classes (DictionaryFileReader, DictionaryMapper, LifeCache, SubmissionsPayloadBuilder, SubmissionsRepositoryExporter, SurveysPublicMapper) |
| `services/` | Background services and workers | 45 | 23 root-level + `sync/` (7), `upload/` (13), `retry/` (2) |
| `ui/` | User interface components | 222 | 28 feature packages (courses, resources, teams, chat, etc.); 62 `*ViewModel.kt` across the app |
| `utils/` | Helper functions | 71 | NetworkUtils, ImageUtils, DialogUtils, FileUploader, AuthUtils, SecurePrefs, ANRWatchdog, and more |

### UI Sub-packages (28 feature packages, 222 files)

| Package | Files | Key Components |
|---------|-------|----------------|
| `ui/calendar/` | 2 | CalendarFragment |
| `ui/chat/` | 9 | ChatDetailFragment, ChatHistoryFragment, ChatViewModel |
| `ui/community/` | 10 | CommunityTabFragment, LeadersFragment |
| `ui/components/` | 9 | CustomSpinner, MarkdownDialogFragment, FragmentNavigator |
| `ui/courses/` | 24 | CourseDetailFragment, TakeCourseFragment, ProgressViewModel |
| `ui/dashboard/` | 14 | DashboardActivity, DashboardViewModel, BellDashboardViewModel |
| `ui/dictionary/` | 2 | DictionaryActivity |
| `ui/enterprises/` | 6 | EnterprisesViewModel, FinancesFragment, ReportsFragment |
| `ui/events/` | 4 | EventsDetailFragment, EventsAdapter |
| `ui/exam/` | 4 | ExamTakingFragment, UserInformationFragment |
| `ui/feedback/` | 8 | FeedbackFragment, FeedbackDetailActivity, FeedbackListViewModel |
| `ui/health/` | 8 | MyHealthFragment, AddExaminationActivity |
| `ui/life/` | 4 | LifeFragment, LifeAdapter |
| `ui/maps/` | 1 | OfflineMapsActivity |
| `ui/notifications/` | 3 | NotificationsFragment, NotificationsViewModel |
| `ui/onboarding/` | 2 | OnboardingActivity, OnboardingAdapter |
| `ui/personals/` | 3 | PersonalsFragment, PersonalsAdapter |
| `ui/ratings/` | 2 | RatingsFragment, RatingsViewModel |
| `ui/references/` | 2 | ReferencesFragment, ReferencesAdapter |
| `ui/resources/` | 17 | ResourcesFragment, AddResourceFragment, CollectionsFragment |
| `ui/settings/` | 7 | SettingsActivity, SettingsViewModel, StorageBreakdownFragment, StorageCategoryDetailFragment |
| `ui/submissions/` | 10 | SubmissionsFragment, SubmissionViewModel |
| `ui/surveys/` | 6 | SurveyFragment, SendSurveyFragment |
| `ui/sync/` | 11 | LoginActivity, LoginViewModel, SyncActivity, SyncConfigurationCoordinator, ProcessUserDataActivity |
| `ui/teams/` | 29 | TeamFragment, TeamDetailFragment, TeamViewModel (largest UI package) |
| `ui/user/` | 11 | UserProfileFragment, UserProfileViewModel, BecomeMemberActivity |
| `ui/viewer/` | 5 | ResourceViewerActivity, ResourceViewerFragment, ResourceViewerViewModel, WebViewActivity (all media types render through the shared resource viewer) |
| `ui/voices/` | 9 | VoicesFragment, NewsViewModel, ReplyActivity |

### Critical Files to Understand

1. **`MainApplication.kt`** (~498 lines)
   - Application initialization with Hilt DI
   - WorkManager scheduling (AutoSyncWorker, TaskNotificationWorker, NetworkMonitorWorker, RetryQueueWorker)
   - Server reachability checking with alternative URL mapping
   - Theme/locale management, ANR watchdog, uncaught exception handling
   - Location: `app/src/main/java/org/ole/planet/myplanet/MainApplication.kt`

2. **`AppDatabase.kt`** (~165 lines) — the Room database
   - `@Database` with 38 entities, `version = AppDatabase.VERSION` (21), `exportSchema = false`, `@TypeConverters(Converters::class)`
   - Declares all 37 DAO accessors; provisioned by `RoomModule` with a **drop-and-resync** (`fallbackToDestructiveMigration`) strategy — data is re-pulled from CouchDB after a schema bump — plus one in-place `MIGRATION_20_21` that only adds `my_library` indices, so an index-only bump doesn't wipe unsynced rows
   - Location: `app/src/main/java/org/ole/planet/myplanet/data/room/AppDatabase.kt`

3. **`SyncManager.kt`** (~513 lines)
   - Orchestrates data synchronization with server via StateFlow-based state management (`SyncStatus` Idle/Syncing/Success/Error)
   - Delegates per-table pulls to TransactionSyncManager; notifies UI via RealtimeSyncManager's SharedFlow; batch sizing via AdaptiveBatchProcessor
   - Location: `app/src/main/java/org/ole/planet/myplanet/services/sync/SyncManager.kt`

4. **`UploadManager.kt`** (~264 lines)
   - File and data uploads, chunked by `UploadConstants.BATCH_SIZE` (= 50)
   - Integrates with UploadCoordinator for orchestrated uploads
   - Handles activities, submissions, photos, news uploads
   - Location: `app/src/main/java/org/ole/planet/myplanet/services/UploadManager.kt`

5. **`TeamsRepositoryImpl.kt`** (~1440 lines — largest file; `UserRepositoryImpl` is next at ~1291, both candidates for splitting by responsibility)
   - Team management with reactive Flow-based queries
   - Team creation, task management, membership roles
   - Location: `app/src/main/java/org/ole/planet/myplanet/repository/TeamsRepositoryImpl.kt`

6. **`ApiInterface.kt`** (~71 lines)
   - All REST API endpoint definitions (file downloads/uploads, document CRUD, version checking, health access, AI/chat endpoints)
   - Location: `app/src/main/java/org/ole/planet/myplanet/data/api/ApiInterface.kt`

---

## Technology Stack

### Core Technologies

| Category | Technology | Version | Purpose |
|----------|-----------|---------|---------|
| **Language** | Kotlin | 2.4.21 | Primary development language |
| **Build System** | Gradle | 9.8.2 | Build automation (wrapper) |
| **Build Plugin** | Android Gradle Plugin | 9.3.1 | Android build tooling |
| **DI Framework** | Dagger Hilt | 2.60.1 | Dependency injection |
| **Database** | Room (AndroidX) | 2.8.5 | Local SQLite object database |
| **Networking** | Retrofit | 3.0.0 | REST API client |
| **HTTP Client** | OkHttp | 5.5.1 | HTTP communication |
| **JSON** | Gson | 2.15.0 | JSON serialization |
| **Async** | Kotlin Coroutines | 1.11.0 | Asynchronous programming |
| **Background Tasks** | AndroidX Work | 2.12.0 | Background job scheduling |
| **UI Framework** | Material Design 3 | 1.14.0 | UI components |
| **Image Loading** | Glide | 5.0.9 | Image loading and caching |
| **Media Playback** | Media3 (ExoPlayer) | 1.11.1 | Audio/video playback |
| **Markdown** | Markwon | 4.6.2 | Markdown rendering |
| **Maps** | OSMDroid | 6.1.20 | OpenStreetMap integration |
| **Encryption** | Tink | 1.24.0 | Cryptographic operations |
| **Serialization** | Kotlin Serialization | 1.12.0 | Kotlin-native serialization |
| **CSV** | OpenCSV | 5.12.0 | CSV file parsing |

### Build Configuration

**Gradle Plugins** (declared in `app/build.gradle` — only these four):
- `com.android.application`
- `com.google.devtools.ksp` (KSP 2.3.13) — the **only** annotation-processing path (`kapt` was removed entirely); Room, Glide, and all Hilt compilers run through KSP (`ksp`/`kspTest`/`kspAndroidTest`)
- `com.google.dagger.hilt.android`
- `org.jetbrains.kotlin.plugin.serialization`

Kotlin itself is applied via AGP's built-in Kotlin support (no `kotlin-android` plugin alias).

**Compiler Settings:**
- Java Compatibility: 17
- Kotlin JVM Target: 17
- View Binding: Enabled; Data Binding: **not** enabled
- BuildConfig: Enabled; `resValues` enabled (the flavors write `app_version` through it)

---

## Architecture Patterns

### 1. Layered Architecture

```
UI Layer (Activities/Fragments + 62 ViewModels)
    ↓
Repository Layer (27 domains, Interface + Impl pairs, Flow-based queries)
    ↓
Service Layer (ApiInterface, SyncManager, UploadCoordinator)
    ↓
Data Sources (Room local DB via DAOs, REST API, SharedPreferences)
```

### 2. Repository Pattern

**Convention**: Each data domain has an interface and implementation. Implementations inject the **Room DAOs** they need (plus `ApiInterface`, `DispatcherProvider`, other repositories as needed) and return plain `@Entity`/data-class instances. Multi-DAO atomic work uses Room's `withTransaction` on the `AppDatabase`.

```kotlin
// Real example — repository/CommunityRepositoryImpl.kt
class CommunityRepositoryImpl @Inject constructor(
    private val apiInterface: ApiInterface,
    private val communityDao: CommunityDao
) : CommunityRepository {
    override suspend fun getAllSorted(): List<Community> = communityDao.getAllSorted()
}

// Dispatcher discipline — repository/DownloadRepositoryImpl.kt
class DownloadRepositoryImpl @Inject constructor(
    private val apiInterface: ApiInterface,
    private val dispatcherProvider: DispatcherProvider
) : DownloadRepository {
    override suspend fun downloadFileResponse(url: String, authHeader: String): DownloadResult =
        withContext(dispatcherProvider.io) { ... }
}
```

**All 27 Domain Repositories** (each an `Interface` + `Impl` pair):
Activities, Chat, Community, Configurations, Courses, Diagnostics, Dictionary, Download, Enterprises, Events, Feedback, Health, Life, Notifications, Personals, Progress, Ratings, Resources, Retry, Submissions, Surveys, Sync, Tags, Teams, Upload, User, Voices

**Interfaces with no `Impl` of their own (14 total)** — each is satisfied by one of the 27 above, so bind that `Impl`, never write a second implementation:
- `TeamsSyncRepository`, `UserSyncRepository` — narrow sync views on `TeamsRepositoryImpl` / `UserRepositoryImpl`
- `ChatSyncWriter`, `EventsSyncWriter`, `FeedbackSyncWriter`, `ResourcesSyncWriter` — write-side seams the sync managers depend on, implemented by the matching `*RepositoryImpl`
- `TeamsFinancesRepository`, `TeamsMembersRepository`, `TeamsNotificationsRepository`, `TeamsShareRepository` — `TeamsRepository` extends all four, splitting that large surface by concern
- `UserAchievementsRepository`, `UserReadRepository` — `UserRepository` extends both, splitting user read and achievement operations
- `VoicesEditor`, `VoicesShareRepository` — narrow slices `VoicesRepository` extends (`VoicesAdapter` depends on `VoicesEditor`'s three methods instead of the whole repository)

**Helper, mapper, and exporter classes in `repository/` (6 total)**:
`DictionaryFileReader`, `DictionaryMapper`, `LifeCache`, `SubmissionsPayloadBuilder`, `SubmissionsRepositoryExporter` (concrete `@Inject` PDF exporter off the submission DAOs, injected into `SubmissionsRepositoryImpl`), and `SurveysPublicMapper`.

There is no generic base repository; each implementation talks to its Room DAO(s) directly.

**Location**: `app/src/main/java/org/ole/planet/myplanet/repository/`

### 3. Dependency Injection (Hilt)

**Module Structure (7 modules):**
- `NetworkModule.kt` - Provides Retrofit, OkHttp
- `RoomModule.kt` - Builds the `AppDatabase` (`addMigrations(MIGRATION_20_21)` + `fallbackToDestructiveMigration`) and provides every DAO
- `RepositoryModule.kt` - Binds repository interfaces to implementations
- `ServiceModule.kt` - Provides service dependencies
- `SharedPreferencesModule.kt` - Provides SharedPreferences
- `DispatcherModule.kt` - Provides coroutine dispatchers and `@ApplicationScope`
- `TimeModule.kt` - Provides time/clock abstractions

**Entry Points for Workers (2 entry point files):** `CoreDependenciesEntryPoint`, `ServiceDependenciesEntryPoint`. Workers can't use constructor injection, so they fetch dependencies via `EntryPointAccessors.fromApplication(applicationContext, CoreDependenciesEntryPoint::class.java)`.

**Location**: `app/src/main/java/org/ole/planet/myplanet/di/`

### 4. Base Classes for Code Reuse (19 files)

| Base Class / Helper | Purpose |
|---------------------|---------|
| `BaseActivity` | Common activity functionality (permission handling, dialogs) |
| `BasePermissionActivity` | Runtime permission request handling |
| `BaseBindingFragment` | Generic `Fragment` base managing `ViewBinding` lifecycle via `FragmentBindingHolder` |
| `BaseBindingDialogFragment` | Generic `DialogFragment` base managing `ViewBinding` lifecycle |
| `BaseBindingBottomSheetFragment` | Generic `BottomSheetDialogFragment` base managing `ViewBinding` lifecycle |
| `FragmentBindingHolder` | Internal helper clearing `ViewBinding` on `onDestroyView` |
| `BaseSortFragment` | Reusable bottom-sheet sort options fragment |
| `BaseRecyclerFragment` | List-based fragments (pagination, filtering, search) |
| `BaseRecyclerParentFragment` | Parent fragment for recycler views |
| `BaseContainerFragment` | Navigation containers (fragment transactions) |
| `BaseDashboardFragment` | Dashboard-specific base functionality |
| `BaseResourceFragment` | Resource handling (download, view, share) |
| `ResourcesAccessViewModel` | Shared `@HiltViewModel` for resource access and HTML attachment checks (`HtmlOpenOutcome`) |
| `BaseTeamFragment` | Team-specific base functionality |
| `BaseExamFragment` | Exam-specific base functionality |
| `BaseMemberFragment` | Member management base functionality |
| `BaseDialogFragment` | Dialog base class |
| `BaseVoicesFragment` | Voices/news-specific base functionality |
| `BaseAdapterFactory` | Interface for building `ResourcesAdapter` / `CoursesAdapter`, so fragments don't own their construction |

**Location**: `app/src/main/java/org/ole/planet/myplanet/base/`

### 5. Background Processing

**AndroidX Work for Scheduled Tasks:**
- `AutoSyncWorker` - Periodic data synchronization
- `NetworkMonitorWorker` - Network state monitoring
- `ServerReachabilityWorker` - Server availability checking
- `TaskNotificationWorker` - Task deadline notifications
- `DownloadWorker` - Background file downloads
- `FreeSpaceWorker` - Disk space monitoring
- `UserDataWorker` - Background processing of pulled user data
- `HeavyTableSyncWorker` - Large-table background sync (`services/sync/`)
- `RetryQueueWorker` - Retries failed operations (`services/retry/`)

**Services and Managers (23 root-level files):**
- `SyncManager` - Manual synchronization (`services/sync/`)
- `UploadManager` - File upload coordination (extends FileUploader)
- `UploadToShelfService` - Shelf upload operations
- `UserDataUploadScheduler` - Schedules user data uploads
- `UploadCoordinator` - Upload orchestration (`services/upload/`)
- `AudioRecorder` - Audio recording
- `BroadcastService` - Service broadcasting
- `SharedPrefManager` - SharedPreferences management
- `UserSessionManager` - User session handling
- `ThemeManager` - App theming
- `FileUploader` - File upload utilities
- `DownloadService` - Background file download service (foreground service)
- `ResourceDownloadCoordinator` - Orchestrates resource downloads
- `SubmissionUploadExecutor` - Executes submission uploads
- `VoicesLabelManager` - Voice/discussion forum label management
- `SubmissionsUploader` - Injectable submission-upload entry point (used by `ui/exam/UserInformationFragment`)
- `ChallengePrompter` - Challenge prompt generation
- `NotificationActionReceiver` - Broadcast receiver for notification actions

**Sync Sub-package (`services/sync/` - 7 files):**
- `SyncManager` (~513) - Orchestrates sync via StateFlow; the entry point for full syncs
- `TransactionSyncManager` (~475) - Per-table paginated pulls from CouchDB with checkpoint/resume
- `LoginSyncManager` (~146) - Sync triggered around the login flow
- `ServerUrlMapper` (~135) - Maps primary server URLs to alternative/clone URLs
- `HeavyTableSyncWorker` (~71) - WorkManager worker for large-table background sync
- `AdaptiveBatchProcessor` (~37) - Batch-size tuning used by SyncManager
- `RealtimeSyncManager` (~32) - SharedFlow of `TableDataUpdate` events; UI collects `dataUpdateFlow` (via `RealtimeSyncHelper`/`collectWhenStarted`)

**Upload Sub-package (`services/upload/` - 13 files):**
- `UploadCoordinator` (~328) - Central orchestration for all upload operations with batch processing and retry
- `AutoSyncUploadRunner` - Runs upload steps during auto-sync
- `UploadConfigs` - Configuration objects for different upload types (NewsActivities, Submissions, Photos, etc.)
- `UploadConfig` / `RoomUploadConfig` / `UploadPipelineConfig` - Generic template, Room-DAO-backed variant, and pipeline wiring
- `UploadResult` - Result wrapper with success/failure/empty states
- `UploadConstants` - Shared upload constants
- `PhotoUploader`, `AchievementUploader`, `TeamsUploader`, `VoicesUploader` - Type-specific uploaders
- `BulkDocsUploader` - Batches a `{"docs": [...]}` payload through `UploadRepository.postUploadArray` and reports a per-document `Accepted`/`Rejected`/`RequestFailed` outcome

**Retry Sub-package (`services/retry/` - 2 files):**
- `RetryQueue` - Queue-based retry mechanism for failed operations
- `RetryQueueWorker` - Background worker for processing retries

**Location**: `app/src/main/java/org/ole/planet/myplanet/services/`

---

## Development Workflows

### Building and Running

```bash
# Build debug APK (default / lite flavor)
./gradlew assembleDefaultDebug
./gradlew assembleLiteDebug

# Build release
./gradlew assembleDefaultRelease bundleDefaultRelease

# Install and run on a device/emulator
./gradlew installDefaultDebug && adb shell am start -n org.ole.planet.myplanet/.ui.onboarding.OnboardingActivity
```

### Branch Strategy

**Important**: Always work on branches starting with `claude/` and matching the session ID format. Always use `-u` on the first push:

```bash
git checkout -b claude/feature-name-sessionid
# ...develop, commit with descriptive messages (fix:/feat:/refactor: prefixes)...
git push -u origin claude/feature-name-sessionid
```

See `docs/CODE_STYLE_GUIDE.md` → "Branch & PR Standards" for commit-message and PR conventions.

**Session opened on a branch that isn't `master`?** That's a takeover of someone else's PR branch: the web UI binds its PR panel to this session's auto-minted `claude/…` outcome branch instead, and the PR's CI failures and review comments never arrive. Call `get_session` first, then follow the `overtaking` skill — wired as a plugin in `.claude/settings.json` — to bind a session to the branch and subscribe to the PR. If the plugin didn't load (an empty `~/.claude/plugins/installed_plugins.json` is the tell), clone the marketplace repo listed there and read its `SKILL.md`.

### CI/CD Pipeline

**Doc-only pushes start no code workflow.** `build.yml` and `test.yml` share `paths-ignore: ['docs/**', '**/*.md']`, so a push touching nothing outside those paths runs neither. A documentation-only PR therefore collects only the myPlanet labels check, and that one green check is its complete CI state — there is no build or test run pending behind it.

**Build Workflow** (`.github/workflows/build.yml`)
- Triggers: push to every branch except `master` (release.yml already builds there; so `claude/**`, `codex/**`, `dependabot/**`, `jules/**` all build), minus the doc-only exclusion above; no manual dispatch. `permissions: contents: read`
- Ubuntu 24.04, 10-min job timeout; `default` + `lite` matrix with `fail-fast: false`; a new push to the same ref cancels the run in flight
- Build command: `./gradlew assemble${FLAVOR^}Debug --configuration-cache-problems=warn --warning-mode all --stacktrace --parallel --max-workers=4`

**Test Workflow** (`.github/workflows/test.yml`)
- Triggers: push to every branch **including `master`**, minus the doc-only exclusion above, plus manual dispatch; `permissions: contents: read`. Ubuntu 24.04, 15-min job timeout. A branch run is cancelled by the next push to that ref; `master` runs are keyed per `run_id` and never cancel each other
- Runs `./gradlew testDefaultDebugUnitTest` — **fails the build on any unit-test failure**. `default` flavor only (the `lite` flavor's unit tests are not run in CI), and no instrumented (`androidTest`) execution anywhere in CI
- **Two shards, prioritizing wall clock.** `app/build.gradle` `testOptions` implements `-PtestShardTotal=N -PtestShardIndex=I` (each top-level test class is hashed by class-file path into a shard; inner classes follow their outer class; an out-of-range index aborts at configuration time; shards verified disjoint and exactly covering). CI runs `shard: [1, 2]`: measured on this branch, shards were equal-or-faster in every cache regime (warm source change ~3:03–3:37 vs ~3:57–4:14 unsharded; cold ~4:53 vs ~6:25; no-change ties at ~0:45) at the cost of a second runner per push. Drop the matrix entry to fall back to one job if runner budget outranks wall time
- Passes `-ProbolectricOffline=true`, which makes Gradle stage Robolectric's `android-all-instrumented` jars into `build/robolectric-sdks` (see `robolectricSdkJars` in `app/build.gradle`) instead of letting each test fork download them at runtime — concurrent forks fetching the same jar were poisoning one fork's Robolectric sandbox (`AndroidVersions.CURRENT` null, then `NoSuchFieldError` on framework fields) and costing a rerun. Adding a `@Config(sdk = [N])` for a new API level means adding its jar to that map
- Both `test.yml` and `build.yml` cache `app/build` + `.gradle` per job (`actions/cache`, ~60–75 MB, keyed on the SHA and falling back to the newest earlier run), and every branch saves its own. The Gradle home (dependencies, transforms, local build cache; ~1–2 GB) is written **only by `master`** runs of `test.yml` and `release.yml`; branches restore it read-only (`cache-read-only`). Don't switch branches back to `false`: a branch can't read a sibling's entries, so each cold push saved its own ~3.6 GB, about three of them filled the 10 GB repository quota and evicted master's copy, and then every push started cold — 2026-12-18 to 12-22, median test run 5 → 9 min. The tell is `Gradle User Home cache not found` in the `setup gradle` step. Cold vs warm medians: startup 91s vs 21s, compile 231s vs 69s, tests ~145s either way
- `GRADLE_BUILD_CACHE_URL/USER/PASS` are currently **empty secrets**, so `settings.gradle` leaves `buildCache.remote` unconfigured (local cache only) and `GRADLE_BUILD_CACHE_PUSH` is inert; all cache hits today come from the Actions-cached Gradle home. `settings.gradle` also reads these from `local.properties` (`gradle.buildCache.url/user/pass/push`) for local use

**Release Workflow** (`.github/workflows/release.yml`)
- Triggers: `master` branch push or manual dispatch
- Builds signed APK and AAB for both flavors
- Signs with keystore credentials via GitHub Secrets
- Generates SHA256 checksums for integrity verification
- Publishes to Google Play Store (internal track) with fallback retry; a refused upload (usually `Daily save quota exceeded.`) only warns, and the warning links `playstore.yml`, which publishes that bundle later without a rebuild
- Creates GitHub release with artifacts (tag: `v${VERSION}`)
- Sends Discord notifications via Treehouses CLI

**Playstore Workflow** (`.github/workflows/playstore.yml`)
- Menu: `resume_automerge` (default **on** — unsticking the drain is why this gets pressed), `wait_minutes`, `dry_run`. `PLAYSTORE_TRACK`, `PLAYSTORE_DAILY_LIMIT` and `RETRY_MINUTES` are constants in the job's `env:`
- **Never scheduled** — the *Run workflow* button (linked from the release warning and the automerge stop), `gh workflow run playstore.yml`, or a `repository_dispatch` with `event_type: playstore`, which carries no inputs and so never resumes the drain
- If the track is behind the newest GitHub release, re-uploads that release's signed `myPlanet-lite.aab`: no rebuild, no new version code. It reads the track rather than trusting the newest `release.yml` run's warning — a track read opens an edit and deletes it unsaved, so it spends no save quota, and a release run that died before uploading leaves the same silence as one that published. The run decides two things only: wait while one is in flight, and, when the track cannot be read at all, upload blind if it warned. Logic in `.github/scripts/playstore.sh`
- The quota is ~50 slots, each freeing 24h after its own use rather than at midnight (6514 refused 02:57 Pacific on 2026-08-18 after 10 saves that day, run 32123984765; 6714 refused on 2026-08-26 as the 51st release in its window, run 32930850241) — at ~6 min per release a drain eats it in an afternoon. `playstore-quota.sh` estimates the next slot as the oldest still held + 24h + a measured ~300s lag (6714 refused 08:11:16Z, accepted 08:12:17Z, where crisp-24h predicted 08:07:27Z); `forecast` prints the next 10 in eastern time

**Automerge Workflow** (`.github/workflows/automerge.yml`)
- Manually dispatched queue drainer for PRs labelled `automerge`, ordered by priority tier then PR number: PRs also labelled `priority` (`PRIORITY_LABEL`, blank = no tier) drain first
- Per PR: merge the base in, bump the version, wait for build + test on that prepared commit, squash-merge
- Two ways a PR leaves the queue without stopping the drain — it loses `automerge`, gains a mark, and the queue moves on. **conflict** (`CONFLICT_LABEL`): `mergeable: CONFLICTING`, or the real `git merge` failing. **failing** (`FAILING_LABEL`, dark red): build or test red on the prepared commit, which is a verdict on that PR alone. Fix it and re-add `automerge`
- What stops the drain instead: no verdict at all on the prepared commit (no run appeared, or the wait timed out — that says nothing about the PR), a red base, or a release that never reached the Play Store, whose stop names the next save slot and links `playstore.yml`
- A red workflow gets one re-run before it counts, on the base and on a prepared commit alike (`retries`, default 1): each passed build + test on its own minutes earlier, so the first failure of the two together is treated as flaky until it repeats
- Menu: `dry_run` (default `false`, so a dry run is the deliberate tick), `max_merges`, `labels` (`queue,priority,conflict,failing` in one comma-separated field — empty slot = that label goes unused, missing slot = the script's default) and `retries` (0–3). Every other setting is in the workflow's `env:`, so changing one is a reviewable diff and `playstore.yml`'s handover inherits it
- Logic in `.github/scripts/automerge.sh`; needs `AUTOMERGE_TOKEN` (the default `GITHUB_TOKEN` cannot push to the protected base)

**Labels Workflow** (`.github/workflows/labels.yml`)
- Runs on `pull_request_target` (`opened`, `synchronize`, `reopened`, `ready_for_review`), so it re-labels on every push and works on fork and Dependabot PRs, where a `pull_request` token would be read-only. It never checks out PR code — it only reads diff numbers through the API
- Two independent rules, both from `.github/scripts/labels.sh`:
  - **size** from additions + deletions — `small` ≤ 60, `medium` ≤ 100, `large` ≤ 200, `enormous` above that (`SMALL_MAX`/`MEDIUM_MAX`/`LARGE_MAX`)
  - **`less`** when the PR only removes code (0 additions, some deletions). It sits *alongside* the size label (`small` + `less`), matching how the label has been used by hand
- Two exclusions, and both are load-bearing. `EXCLUDE_PATHS` drops `values-*/strings.xml`, because one translated string lands in all five and would count 6×. The version-only lines `automerge.sh` writes into `app/build.gradle` are discounted, because that bump takes a pure deletion from 0 additions to 2 — without the discount, draining the queue would strip `less` from exactly the PRs that earned it

**Dependabot** (`.github/dependabot.yml`) — all three ecosystems checked daily
- GitHub Actions at `/`, max 10 open PRs, commit prefix `actions:`
- Gradle at `/` and `/app`, max 15 open PRs, commit prefix `all:`
- Git submodules at `/`, max 5 open PRs, commit prefix `all:` — these are the `.agents/skills/*` skill repos in `.gitmodules`

### Adding New Features

1. **Identify the Layer**
   - UI change? → `ui/` package
   - Data model? → `model/` package
   - Business logic? → `repository/` or `services/`
   - Network API? → `data/api/ApiInterface.kt`

2. **Create Necessary Components**
   - Model class (Room `@Entity` + a DAO if persistent)
   - Repository interface + implementation
   - UI components (Activity/Fragment)
   - Layout XML files

3. **Wire everything up**
   - New dependencies go in `gradle/libs.versions.toml`, referenced from `app/build.gradle`
   - Register new activities (and permissions) in `AndroidManifest.xml`
   - Provide/bind new dependencies in the appropriate `di/` module (`RepositoryModule` for repositories)

---

## Key Conventions

> Full coding conventions live in **`docs/CODE_STYLE_GUIDE.md`** (naming, imports, null safety, coroutines, Hilt, UI, resources, error handling). The rules below are the project-specific ones that most often trip up newcomers.

**File Naming:**
- Activities/Fragments/ViewModels/Adapters/Workers: `*Activity.kt`, `*Fragment.kt`, `*ViewModel.kt`, `*Adapter.kt`, `*Worker.kt`
- Repositories: `*Repository.kt` (interface) and `*RepositoryImpl.kt`
- Room DAOs: `*Dao.kt` in `data/room/dao/` (e.g., `RatingDao.kt`, `CourseDao.kt` — 37 DAO interfaces, one per file)
- Models/Entities: plain names in `model/` (e.g., `MyCourse.kt`, `Submission.kt` — the old `Realm*` prefix is gone)
- Layouts: `activity_*.xml`, `fragment_*.xml`, `row_*.xml` / `item_*.xml`, `dialog_*.xml`

### Room Database Conventions

> All **structured domain data** goes through Room — the `AppDatabase` (`data/room/AppDatabase.kt`), its DAOs (`data/room/dao/`), and `Converters` (`data/room/Converters.kt`). There is no other database, so reach for DAOs (multi-DAO atomic work via `AppDatabase.withTransaction`), never a raw SQLite or third-party-DB API. (Key-value settings live in `SharedPreferences`, and sensitive preferences in the Tink-backed `SecurePrefs` — see Security Considerations.)

**Entity (model) Classes:**
```kotlin
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "courses", indices = [Index("courseId"), Index("_id")])
open class MyCourse(
    @PrimaryKey @JvmField var id: String = "",
    @ColumnInfo(name = "_id") var _id: String? = null,
    var courseTitle: String? = null,
    var description: String? = null,
    var createdDate: Long = 0,
    // ... other fields
) {
    @Ignore var courseSteps: MutableList<CourseStep>? = null   // non-persisted helper
}
```

**Key Points:**
- Entities live in `model/` and are annotated with `@Entity(tableName = "...")` (e.g. `MyCourse`, `MyLibrary`, `News`, `Submission`, `UserEntity`, `TeamTask`).
- Use `@PrimaryKey` for the key; add `@Index`/`indices` for frequently queried columns.
- `@ColumnInfo(name = "_id")` maps the CouchDB `_id`/`_rev` fields to Kotlin-friendly property names.
- Non-persisted, computed, or in-memory-only fields use `@Ignore` (and often `@Transient`).
- Multi-valued fields (`List<String>`, nested objects, `Date`) are persisted via `@TypeConverters(Converters::class)` — the converters serialize them to JSON strings with Gson.

**Database Operations — use DAOs (preferred pattern):**

Repositories inject the **DAO(s)** they need directly (provided by `RoomModule`) and call `suspend` DAO functions. Reactive queries return `Flow<…>` (non-suspend, per Room's requirement) — 12 of the 37 DAO files expose them, named either `observe*` (e.g. `CourseDao.observeAll()`) or `*Flow` (e.g. `NewsDao.getTopLevelFlow()`).

```kotlin
// Real DAO examples
// data/room/dao/CourseDao.kt — @Upsert style
@Dao
interface CourseDao {
    @Query("SELECT * FROM courses") suspend fun getAll(): List<MyCourse>
    @Query("SELECT * FROM courses") fun observeAll(): Flow<List<MyCourse>>
    @Upsert suspend fun upsertAll(items: List<MyCourse>)
}

// data/room/dao/RatingDao.kt — IS for nullable params, = for non-null
@Query("SELECT * FROM rating WHERE type IS :type AND item IS :item")
suspend fun getByTypeAndItem(type: String?, item: String?): List<Rating>

@Insert(onConflict = OnConflictStrategy.REPLACE)
suspend fun upsertAll(items: List<Rating>)
```

**Rules:**
- Inject the specific DAO into a repository. For an atomic multi-DAO transaction, use Room's `withTransaction` on the `AppDatabase`.
- DAO methods are `suspend` (Room runs the query off the main thread via its own executors, so they're safe to call from any dispatcher) or `Flow`-returning — never block the main thread with DB work. `DictionaryActivity` also uses a DAO (`DictionaryDao`) now; there is no raw-DB escape hatch.
- Use `IS` (not `=`) in DAO `@Query` predicates when a `null` argument should match `NULL` rows (`=` never matches `NULL` in SQL).
- **Migration strategy is drop-and-resync**: `RoomModule` builds the DB with `fallbackToDestructiveMigration(true)`. On any schema change bump `AppDatabase.VERSION` (check `master` first — two branches claiming the same number merge cleanly and then crash). There is one hand-written migration, `MIGRATION_20_21` (index-only, keeps unsynced rows); a bump with no new migration falls back to drop-and-resync, so either add the next link in the chain or remove the stale one — `AppDatabaseMigrationTest` fails until you do. Otherwise data is re-pulled from the Planet/CouchDB server on the **next sync** (login-triggered or scheduled auto-sync; the rebuild itself does not start one). ⚠️ The rebuild also discards **unsynced local writes** (pending uploads, drafts) — a schema bump ships that loss to any device that hasn't synced, so treat version bumps as releases that need pending data uploaded first.
- Inject `DispatcherProvider` (don't hard-code `Dispatchers.IO`) so tests can substitute deterministic dispatchers.

### Localization

Supported languages: English (default) + Arabic (ar), Spanish (es), French (fr), Nepali (ne), Somali (so). Add new strings to `app/src/main/res/values/strings.xml` and add the translation to each `values-{lang}/strings.xml`.

---

## Common Tasks

### Adding a New Data Model

1. **Create the Entity**
   ```kotlin
   // app/src/main/java/org/ole/planet/myplanet/model/MyNewModel.kt
   @Entity(tableName = "my_new_models")
   open class MyNewModel(
       @PrimaryKey var _id: String = "",
       var title: String? = null,
       var createdDate: Long = 0,
   )
   ```

2. **Create a DAO**
   ```kotlin
   // app/src/main/java/org/ole/planet/myplanet/data/room/dao/MyNewModelDao.kt
   @Dao
   interface MyNewModelDao {
       @Query("SELECT * FROM my_new_models")
       suspend fun getAll(): List<MyNewModel>

       @Insert(onConflict = OnConflictStrategy.REPLACE)
       suspend fun insertAll(items: List<MyNewModel>)
   }
   ```

3. **Register the entity + DAO in `AppDatabase`** and provide the DAO in `RoomModule`
   ```kotlin
   // AppDatabase.kt: add MyNewModel::class to @Database(entities = [...]) and BUMP `version`
   abstract fun myNewModelDao(): MyNewModelDao
   // RoomModule.kt
   @Provides fun provideMyNewModelDao(db: AppDatabase) = db.myNewModelDao()
   ```

4. **Add the endpoint** in `data/api/ApiInterface.kt` if the model syncs with the server.

5. **Create Repository** (interface + Impl injecting the DAO) and **bind it** in `di/RepositoryModule.kt`:
   ```kotlin
   @Binds
   abstract fun bindMyNewModelRepository(impl: MyNewModelRepositoryImpl): MyNewModelRepository
   ```

### Adding a New Screen

1. Create layout XML in `res/layout/activity_my_feature.xml`
2. Create `@AndroidEntryPoint` Activity/Fragment extending appropriate base class with view binding
3. Register in `AndroidManifest.xml`
4. Navigate with `Intent(context, MyFeatureActivity::class.java)`

### Implementing Offline Sync

1. **Download**: Fetch from API, upsert into Room via a DAO `@Insert(onConflict = REPLACE)` (see `TransactionSyncManager` for the paginated per-table pulls)
2. **Upload**: Query unsynced items via a DAO (`... WHERE synced = 0`), POST each to server through `UploadCoordinator`, mark synced on success

### Adding Background Work

1. Create `CoroutineWorker` subclass with `doWork()` returning `Result.success()` or `Result.retry()`; fetch dependencies via `CoreDependenciesEntryPoint`/`ServiceDependenciesEntryPoint`
2. Schedule with `PeriodicWorkRequestBuilder<MyWorker>(interval, unit)` + network constraints + `WorkManager.enqueueUniquePeriodicWork`

---

## Testing Guidelines

> Full testing patterns (what to copy per layer, shared infra, naming) live in **`docs/TESTING.md`**.

### Current State
- **A real unit-test suite exists**: 389 Kotlin files in `app/src/test/`, 385 of them carrying `@Test` cases (3,169 `@Test` methods). There is currently **no** `app/src/androidTest/` (instrumented) source set.
- **Stack**: JUnit4, **MockK** (`mockk` / `mockk-android`), **Robolectric**, `kotlinx-coroutines-test`, AndroidX Test (`core`/`ext`/`runner`/`arch-core-testing`), **Room testing** (`room-testing`), and **Hilt testing** (`hilt-android-testing` with `kspTest`). Dependencies are declared in `app/build.gradle` (test block) and `gradle/libs.versions.toml`.
- **Coverage**: nearly all 27 repositories, the sync managers (`services/sync/`), upload/retry services, most ViewModels, many `utils/`, several Room entities/DAOs, DI modules, and the API/auth layer.
- **Shared test infra**: `MainDispatcherRule`, `TestDispatcherProvider` (inject deterministic dispatchers — production code uses an injectable `DispatcherProvider`, so avoid hard-coding `Dispatchers.*` in new code).
- **CI enforcement**: `.github/workflows/test.yml` runs `./gradlew testDefaultDebugUnitTest` on every push except doc-only ones (`docs/**`, `**/*.md`) and fails the build on any test failure. (Instrumented tests are **not** run in CI.)

### Running Tests

```bash
# Unit tests (default flavor) — what CI runs
./gradlew testDefaultDebugUnitTest

# Unit tests (lite flavor) — NOT covered by CI; run locally when touching flavor-specific code
./gradlew testLiteDebugUnitTest

# A single test class
./gradlew testDefaultDebugUnitTest --tests "org.ole.planet.myplanet.repository.CoursesRepositoryImplTest"
```

**Core conventions**: MockK (not Mockito), `runTest { }` + `MainDispatcherRule` for coroutine code, `TestDispatcherProvider` instead of real dispatchers, Robolectric for Android framework classes, and mirror the `main` package path (an organizational convention — Gradle discovers tests from the compiled test source set regardless of package).

### Manual Testing Checklist

When making changes, verify:
- [ ] App builds successfully
- [ ] Feature works in offline mode
- [ ] Synchronization works correctly
- [ ] UI renders on different screen sizes
- [ ] Dark theme works correctly (if applicable)
- [ ] All supported languages display correctly
- [ ] Permissions are requested appropriately
- [ ] Background sync continues to work

---

## Security Considerations

### Sensitive Data Handling

**Never hardcode:** API keys, passwords, server URLs / server PINs, user credentials.

> ⚠️ **KNOWN ISSUE — secrets currently committed.** `gradle.properties` is **tracked in git** (it is *not* gitignored) and holds real `PLANET_*_URL` / `PLANET_*_PIN` values. `app/build.gradle` bakes each into `BuildConfig`, and since `minifyEnabled=false` they are trivially recoverable from any shipped APK. These PINs are real CouchDB `satellite` credentials (used in `UrlUtils.header`, `ConfigurationsRepositoryImpl.buildCouchdbUrl`, and the `/healthaccess` PIN). **Do not add new secrets here.** Remediation: rotate the exposed PINs server-side, move values to an untracked file / CI secrets, gitignore `gradle.properties`, and purge it from git history.

**Preferred pattern** — inject config via untracked properties (`local.properties` / `secrets.properties`); in CI use the provider's secret store (`-P` flags are for non-secret config only — command-line values can surface in logs and build scans). Expose only **non-secret** configuration (public URLs like `BuildConfig.PLANET_LEARNING_URL`) as `BuildConfig` fields — anything in `BuildConfig` is recoverable from the shipped APK regardless of where it came from, so PINs/passwords need a runtime authentication mechanism, not a build-time constant.

### Other Security Facts

- **Network security config**: `app/src/main/res/xml/network_security_config.xml` (trusted certs, cleartext policy)
- **Encrypted storage**: `SecurePrefs` (Tink-based) for sensitive preferences
- **Password verification**: PBKDF2 in `AndroidDecrypter.androidDecrypter()` (HmacSHA1, per-user salt) — not where the names suggest: `Sha256Utils` only computes SHA-512 **file checksums**, and `AuthUtils` contains no hashing
- **ProGuard/R8**: `minifyEnabled` is currently `false` for both debug and release builds

---

## Troubleshooting

**Issue: Room schema mismatch / "Room cannot verify the data integrity"**
- The app uses drop-and-resync: bump `AppDatabase.VERSION` after any entity change. `RoomModule` already builds with `fallbackToDestructiveMigration(true)`, so with no migration path the local DB is rebuilt and re-pulled from the server. If a `Migration` does cover the old version, Room validates the result against every entity — a migration that misses a changed table throws `Migration didn't properly handle: <table>` at startup.

**Issue: KSP annotation processing errors**
- `./gradlew clean`, remove `.gradle/`, rebuild.

**Issue: Hilt dependency not found**
- Ensure `@AndroidEntryPoint` annotation is present; verify a module provides the dependency; check injection point (constructor vs field).

**Issue: Blocking the main thread on DB access**
- Room DAO methods in this project are `suspend` (apart from the `Flow`-returning ones); Room executes the query off the main thread through its own executors. Call them from a coroutine (`viewLifecycleOwner.lifecycleScope.launch`) — never run DB work synchronously on the main thread.

**Issue: Push fails with 403**
- Ensure branch name starts with `claude/` and ends with the matching session ID; use `git push -u origin <branch-name>` (see **Branch Strategy** above for details).

---

## Additional Resources

### External Documentation
- [myPlanet Manual](https://open-learning-exchange.github.io/#!pages/manual/myplanet/overview.md)
- [Room Documentation](https://developer.android.com/training/data-storage/room)
- [Hilt Documentation](https://developer.android.com/training/dependency-injection/hilt-android)

### Community
- [Discord Server](https://discord.gg/BVrFEeNtQZ)
- [GitHub Issues](https://github.com/open-learning-exchange/myplanet/issues)

### Key File References

| Purpose | File Path | Line Count |
|---------|-----------|------------|
| Main entry point | `app/src/main/java/org/ole/planet/myplanet/MainApplication.kt` | ~498 |
| REST API endpoints | `app/src/main/java/org/ole/planet/myplanet/data/api/ApiInterface.kt` | ~71 |
| Room database | `app/src/main/java/org/ole/planet/myplanet/data/room/AppDatabase.kt` | ~165 |
| Sync orchestration | `app/src/main/java/org/ole/planet/myplanet/services/sync/SyncManager.kt` | ~513 |
| Upload handling | `app/src/main/java/org/ole/planet/myplanet/services/UploadManager.kt` | ~264 |
| Upload orchestration | `app/src/main/java/org/ole/planet/myplanet/services/upload/UploadCoordinator.kt` | ~328 |
| Team management | `app/src/main/java/org/ole/planet/myplanet/repository/TeamsRepositoryImpl.kt` | ~1440 |
| User management | `app/src/main/java/org/ole/planet/myplanet/repository/UserRepositoryImpl.kt` | ~1291 |
| Build configuration | `app/build.gradle` | ~306 |
| Dependency versions | `gradle/libs.versions.toml` | ~136 |

---

## Codebase Inventory Summary

### Source Files (614 total Kotlin files in `app/src/main/java`) + 389 unit-test files in `app/src/test` (no `app/src/androidTest` source set)

| Component | Files | Purpose |
|-----------|-------|---------|
| `model/` | 102 | Room `@Entity` models + DTOs |
| `repository/` | 74 | Data access abstraction (27 domain Interface+Impl pairs + 14 Impl-less interfaces + 6 helper/mapper/exporter classes) |
| `ui/` | 222 | User interface across 28 feature packages |
| `services/` | 45 | Background tasks & managers (23 root-level + sync/upload/retry sub-packages) |
| `di/` | 9 | Dependency injection (7 modules + 2 entry points) |
| `base/` | 19 | Reusable base classes and binding holders |
| `callback/` | 24 | Event listeners and interfaces |
| `data/` | 47 | Data services, Room (AppDatabase, Converters, `entity/DictionaryEntity`, 37 DAO interfaces one-per-file), API, auth |
| `utils/` | 71 | Helper utilities |
| Root | 1 | MainApplication.kt |

### Resource Files

| Category | Count |
|----------|-------|
| Layout files (main) | 195 |
| Translation languages | 5 (ar, es, fr, ne, so) |
| Menu files | 2 |
| XML config files | 4 |

### AndroidManifest Permissions (15 `<uses-permission>` in the main manifest)

**Network**: INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, CHANGE_WIFI_STATE, CHANGE_NETWORK_STATE
**Device**: CAMERA, RECORD_AUDIO, WAKE_LOCK, BLUETOOTH (`android:required="false"` — Wi-Fi P2P resource sharing, see `NetworkUtils`/`DialogUtils`)
**System**: REQUEST_INSTALL_PACKAGES (default flavor only — `app/src/lite/AndroidManifest.xml` is a three-line manifest whose sole job is `tools:node="remove"` on it); PACKAGE_USAGE_STATS (`tools:ignore="ProtectedPermissions"` — used by `MyPlanet.queryUsageStats` and checked at runtime in `BasePermissionActivity`)
**Notifications**: POST_NOTIFICATIONS, C2DM RECEIVE
**Foreground services**: FOREGROUND_SERVICE_DATA_SYNC (FOREGROUND_SERVICE appears only as the `android:permission` attribute on the DownloadService `<service>` element, not as a `<uses-permission>`)
**Other**: SEND_DOWNLOAD_COMPLETED_INTENTS

Not declared: SYSTEM_ALERT_WINDOW, REQUEST_WRITE_PERMISSION (not a real Android permission — both removed from the manifest; older revisions of this doc still listed them).

---

**Last Updated**: 2026-11-09 (counts verified against `3d02e24`)
**Version**: 0.77.89
**Maintainer**: Open Learning Exchange
