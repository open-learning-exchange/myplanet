package org.ole.planet.myplanet.services

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import org.ole.planet.myplanet.model.User
import org.ole.planet.myplanet.utils.Constants.PREFS_NAME
import org.ole.planet.myplanet.utils.CurrencyFormat
import org.ole.planet.myplanet.utils.ListViewMode
import org.ole.planet.myplanet.utils.UrlUtils

@Singleton
class SharedPrefManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gson: Gson
) {
    private var pref: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val rawPreferences: SharedPreferences get() = pref

    companion object {
        private val userListType = object : TypeToken<List<User>>() {}.type
        private const val SAVED_USERS = "savedUsers"
        const val MANUAL_CONFIG = "manualConfig"
        private const val SELECTED_TEAM_ID = "selectedTeamId"
        const val FIRST_LAUNCH = "firstLaunch"
        private const val TEAM_NAME = "teamName"
        private const val SERVER_URL = "serverURL"
        private const val SERVER_PIN = "serverPin"
        private const val SERVER_PROTOCOL = "serverProtocol"
        private const val COMMUNITY_NAME = "communityName"
        private const val CONFIGURATION_ID = "configurationId"
        private const val COUCHDB_URL = "couchdbURL"
        private const val URL_USER = "url_user"
        private const val URL_PWD = "url_pwd"
        private const val URL_SCHEME = "url_Scheme"
        private const val URL_HOST = "url_Host"
        private const val ALTERNATIVE_URL = "alternativeUrl"
        private const val PROCESSED_ALTERNATIVE_URL = "processedAlternativeUrl"
        private const val IS_ALTERNATIVE_URL = "isAlternativeUrl"
        private const val PINNED_SERVER_URL = "pinnedServerUrl"
        private const val SWITCH_CLOUD_URL = "switchCloudUrl"
        private const val USER_ID = "userId"
        private const val PARENT_CODE = "parentCode"
        private const val PLANET_CODE = "planetCode"
        private const val CUSTOM_DEVICE_NAME = "customDeviceName"
        private const val PENDING_LANGUAGE_CHANGE = "pendingLanguageChange"
        private const val USER_NAME = "name"
        private const val COMMUNITY_LEADERS = "communityLeaders"
        private const val AUTO_SYNC = "autoSync"
        private const val AUTO_SYNC_INTERVAL = "autoSyncInterval"
        private const val AUTO_SYNC_POSITION = "autoSyncPosition"
        private const val FIRST_RUN = "firstRun"
        private const val EMBEDDED_USER_SCRUB_DONE = "embeddedUserScrubDone"
        private const val LAST_USAGE_UPLOADED = "lastUsageUploaded"
        private const val LAST_SYNC = "LastSync"
        private const val LAST_WIFI_ID = "LastWifiID"
        private const val LAST_WIFI_SSID = "LastWifiSSID"
        private const val HAS_SHOWN_CONGRATS = "has_shown_congrats"
        const val KEY_LOGIN = "isLoggedIn"
        private const val KEY_NOTIFICATION_SHOWN = "notification_shown"
        private const val VERSION_DETAIL = "versionDetail"
        private const val CONCATENATED_LINKS = "concatenated_links"
        private const val LIBRARY_VIEW_MODE = "libraryViewMode"
        private const val COURSE_VIEW_MODE = "courseViewMode"
        private const val CURRENCY_CODE = "currencyCode"
        private const val CURRENCY_SYMBOL = "currencySymbol"
        private const val CURRENCY_THOUSANDS_SEPARATOR = "currencyThousandsSeparator"
        private const val CURRENCY_DECIMAL_SEPARATOR = "currencyDecimalSeparator"
    }

    private data class SavedUsersCache(val raw: String?, val parsed: List<User>)

    @Volatile
    private var savedUsersCache: SavedUsersCache? = null

    /**
     * [User] is a data class with mutable properties, so a shallow copy of the list would still
     * expose the cached entries. Copy the elements too, both when handing the cache out and when
     * taking a caller's list in.
     */
    private fun List<User>.detach(): List<User> = map { it.copy() }

    fun getSavedUsers(): List<User> {
        val usersJson = pref.getString(SAVED_USERS, null)
        val cache = savedUsersCache
        if (cache != null && cache.raw == usersJson) {
            return cache.parsed.detach()
        }
        val parsed = if (usersJson != null) {
            gson.fromJson<List<User>>(usersJson, userListType) ?: emptyList()
        } else {
            emptyList()
        }
        savedUsersCache = SavedUsersCache(usersJson, parsed)
        return parsed.detach()
    }

    fun setSavedUsers(users: List<User>) {
        val json = gson.toJson(users)
        pref.edit { putString(SAVED_USERS, json) }
        savedUsersCache = SavedUsersCache(json, users.detach())
    }

    fun getManualConfig(): Boolean {
        return pref.getBoolean(MANUAL_CONFIG, false)
    }

    fun setManualConfig(manualConfig: Boolean) {
        pref.edit { putBoolean(MANUAL_CONFIG, manualConfig) }
    }

    fun getSelectedTeamId(): String {
        return pref.getString(SELECTED_TEAM_ID, "") ?: ""
    }

    fun setSelectedTeamId(selectedTeamId: String?) {
        pref.edit { putString(SELECTED_TEAM_ID, selectedTeamId) }
    }

    fun getFirstLaunch(): Boolean {
        return pref.getBoolean(FIRST_LAUNCH, false)
    }

    fun setFirstLaunch(firstLaunch: Boolean) {
        pref.edit { putBoolean(FIRST_LAUNCH, firstLaunch) }
    }

    fun getTeamName(): String {
        return pref.getString(TEAM_NAME, "") ?: ""
    }

    fun setTeamName(teamName: String?) {
        pref.edit { putString(TEAM_NAME, teamName) }
    }

    fun getCourseStepChatId(userName: String, stepId: String): String? =
        pref.getString(courseStepChatKey(userName, stepId), null)

    fun setCourseStepChatId(userName: String, stepId: String, chatId: String) = pref.edit {
        putString(courseStepChatKey(userName, stepId), chatId)
    }

    private fun courseStepChatKey(userName: String, stepId: String) =
        "course_step_chat_${userName}_${UUID.nameUUIDFromBytes(stepId.toByteArray())}"

    fun getNewLoginUsername(): String? {
        val encryptedUsername = pref.getString("new_login_username", null)
        return if (encryptedUsername != null) org.ole.planet.myplanet.utils.SecurePrefs.decryptString(context, encryptedUsername) else null
    }
    fun setNewLoginUsername(username: String?) = pref.edit {
        if (username != null) {
            putString("new_login_username", org.ole.planet.myplanet.utils.SecurePrefs.encryptString(context, username))
        } else {
            remove("new_login_username")
        }
    }

    fun getNewLoginPassword(): String? {
        val encryptedPassword = pref.getString("new_login_password", null)
        return if (encryptedPassword != null) org.ole.planet.myplanet.utils.SecurePrefs.decryptString(context, encryptedPassword) else null
    }
    fun setNewLoginPassword(password: String?) = pref.edit {
        if (password != null) {
            putString("new_login_password", org.ole.planet.myplanet.utils.SecurePrefs.encryptString(context, password))
        } else {
            remove("new_login_password")
        }
    }

    fun getServerUrl(): String = pref.getString(SERVER_URL, "") ?: ""
    fun setServerUrl(url: String) = pref.edit { putString(SERVER_URL, url) }

    fun getServerPin(): String = pref.getString(SERVER_PIN, "") ?: ""
    fun setServerPin(pin: String) = pref.edit { putString(SERVER_PIN, pin) }

    fun getServerProtocol(): String = pref.getString(SERVER_PROTOCOL, "") ?: ""
    fun setServerProtocol(protocol: String) = pref.edit { putString(SERVER_PROTOCOL, protocol) }

    fun getCommunityName(): String = pref.getString(COMMUNITY_NAME, "") ?: ""
    fun setCommunityName(name: String) = pref.edit { putString(COMMUNITY_NAME, name) }

    fun getConfigurationId(): String? = pref.getString(CONFIGURATION_ID, null)
    fun setConfigurationId(id: String) = pref.edit { putString(CONFIGURATION_ID, id) }

    fun getCouchdbUrl(): String = pref.getString(COUCHDB_URL, "") ?: ""

    fun getUrlUser(): String = pref.getString(URL_USER, "") ?: ""

    fun getUrlPwd(): String = pref.getString(URL_PWD, "") ?: ""

    fun getUrlScheme(): String = pref.getString(URL_SCHEME, "") ?: ""

    fun getUrlHost(): String = pref.getString(URL_HOST, "") ?: ""

    fun setAlternativeUrl(url: String) = pref.edit { putString(ALTERNATIVE_URL, url) }

    fun getProcessedAlternativeUrl(): String = pref.getString(PROCESSED_ALTERNATIVE_URL, "") ?: ""
    fun setProcessedAlternativeUrl(url: String) {
        pref.edit { putString(PROCESSED_ALTERNATIVE_URL, url) }
        UrlUtils.invalidateCaches()
    }

    fun isAlternativeUrl(): Boolean = pref.getBoolean(IS_ALTERNATIVE_URL, false)
    fun setIsAlternativeUrl(value: Boolean) {
        pref.edit { putBoolean(IS_ALTERNATIVE_URL, value) }
        UrlUtils.invalidateCaches()
    }

    fun saveServerConfig(
        serverPin: String,
        urlScheme: String,
        urlHost: String,
        serverUrl: String,
        couchdbUrl: String,
        urlUser: String,
        urlPwd: String
    ) {
        pref.edit {
            putString(SERVER_PIN, serverPin)
            putString(URL_SCHEME, urlScheme)
            putString(URL_HOST, urlHost)
            putString(SERVER_URL, serverUrl)
            putString(COUCHDB_URL, couchdbUrl)
            putString(URL_USER, urlUser)
            putString(URL_PWD, urlPwd)
        }
        UrlUtils.invalidateCaches()
    }

    fun saveAlternativeServerConfig(
        serverPin: String,
        urlUser: String,
        urlPwd: String,
        urlScheme: String,
        urlHost: String,
        alternativeUrl: String,
        processedAlternativeUrl: String,
        isAlternativeUrl: Boolean = true
    ) {
        pref.edit {
            putString(SERVER_PIN, serverPin)
            putString(URL_USER, urlUser)
            putString(URL_PWD, urlPwd)
            putString(URL_SCHEME, urlScheme)
            putString(URL_HOST, urlHost)
            putString(ALTERNATIVE_URL, alternativeUrl)
            putString(PROCESSED_ALTERNATIVE_URL, processedAlternativeUrl)
            putBoolean(IS_ALTERNATIVE_URL, isAlternativeUrl)
        }
        UrlUtils.invalidateCaches()
    }

    fun saveUserInfo(
        userId: String,
        userName: String,
        firstName: String?,
        lastName: String?,
        middleName: String?,
        isUserAdmin: Boolean?,
        lastLogin: Long
    ) {
        pref.edit {
            putString(USER_ID, userId)
            putString(USER_NAME, userName)
            remove("password")
            putString("firstName", firstName)
            putString("lastName", lastName)
            putString("middleName", middleName)
            if (isUserAdmin != null) {
                putBoolean("isUserAdmin", isUserAdmin)
            }
            putLong("lastLogin", lastLogin)
        }
    }

    fun getPinnedServerUrl(): String? = pref.getString(PINNED_SERVER_URL, null)
    fun setPinnedServerUrl(url: String) = pref.edit { putString(PINNED_SERVER_URL, url) }

    fun getSwitchCloudUrl(): Boolean = pref.getBoolean(SWITCH_CLOUD_URL, false)
    fun setSwitchCloudUrl(value: Boolean) = pref.edit { putBoolean(SWITCH_CLOUD_URL, value) }

    fun getUserId(): String = pref.getString(USER_ID, "") ?: ""

    fun getParentCode(): String = pref.getString(PARENT_CODE, "") ?: ""
    fun setParentCode(code: String) = pref.edit { putString(PARENT_CODE, code) }

    fun getPlanetCode(): String = pref.getString(PLANET_CODE, "") ?: ""

    fun getCustomDeviceName(): String = pref.getString(CUSTOM_DEVICE_NAME, "") ?: ""
    fun setCustomDeviceName(name: String) = pref.edit { putString(CUSTOM_DEVICE_NAME, name) }

    fun getPendingLanguageChange(): String? = pref.getString(PENDING_LANGUAGE_CHANGE, null)
    fun setPendingLanguageChange(language: String?) = pref.edit {
        if (language != null) putString(PENDING_LANGUAGE_CHANGE, language)
        else remove(PENDING_LANGUAGE_CHANGE)
    }

    fun getUserName(): String = pref.getString(USER_NAME, "") ?: ""

    fun getCommunityLeaders(): String = pref.getString(COMMUNITY_LEADERS, "") ?: ""
    fun setCommunityLeaders(json: String) = pref.edit { putString(COMMUNITY_LEADERS, json) }

    fun getAutoSync(): Boolean = pref.getBoolean(AUTO_SYNC, true)
    fun setAutoSync(value: Boolean) = pref.edit { putBoolean(AUTO_SYNC, value) }

    fun getAutoSyncInterval(): Int = pref.getInt(AUTO_SYNC_INTERVAL, 60 * 60)
    fun setAutoSyncInterval(interval: Int) = pref.edit { putInt(AUTO_SYNC_INTERVAL, interval) }

    fun setAutoSyncPosition(position: Int) = pref.edit { putInt(AUTO_SYNC_POSITION, position) }

    fun getFirstRun(): Boolean = pref.getBoolean(FIRST_RUN, true)
    fun setFirstRun(value: Boolean) = pref.edit { putBoolean(FIRST_RUN, value) }

    fun isEmbeddedUserScrubDone(): Boolean = pref.getBoolean(EMBEDDED_USER_SCRUB_DONE, false)
    fun setEmbeddedUserScrubDone(value: Boolean) = pref.edit { putBoolean(EMBEDDED_USER_SCRUB_DONE, value) }

    fun getLastUsageUploaded(): Long = pref.getLong(LAST_USAGE_UPLOADED, 0L)
    fun setLastUsageUploaded(time: Long) = pref.edit { putLong(LAST_USAGE_UPLOADED, time) }

    fun getLastSync(): Long = pref.getLong(LAST_SYNC, 0L)
    fun setLastSync(time: Long) = pref.edit { putLong(LAST_SYNC, time) }

    fun setLastWifiId(id: Int) = pref.edit { putInt(LAST_WIFI_ID, id) }

    fun setLastWifiSsid(ssid: String) = pref.edit { putString(LAST_WIFI_SSID, ssid) }

    fun getHasShownCongrats(): Boolean = pref.getBoolean(HAS_SHOWN_CONGRATS, false)
    fun setHasShownCongrats(value: Boolean) = pref.edit { putBoolean(HAS_SHOWN_CONGRATS, value) }

    fun isLoggedIn(): Boolean = pref.getBoolean(KEY_LOGIN, false)
    fun setLoggedIn(value: Boolean) = pref.edit { putBoolean(KEY_LOGIN, value) }

    fun setNotificationShown(value: Boolean) = pref.edit { putBoolean(KEY_NOTIFICATION_SHOWN, value) }

    fun getBetaAutoDownload(): Boolean {
        val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        return defaultPreferences.getBoolean("beta_auto_download", false)
    }

    fun setBetaAutoDownload(enabled: Boolean) {
        val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        defaultPreferences.edit { putBoolean("beta_auto_download", enabled) }
    }

    fun getVersionDetail(): String? = pref.getString(VERSION_DETAIL, null)
    fun setVersionDetail(json: String) = pref.edit { putString(VERSION_DETAIL, json) }

    fun getLibraryViewMode(): ListViewMode = ListViewMode.fromPref(pref.getString(LIBRARY_VIEW_MODE, null))
    fun setLibraryViewMode(mode: ListViewMode) = pref.edit { putString(LIBRARY_VIEW_MODE, mode.name) }

    fun getCourseViewMode(): ListViewMode = ListViewMode.fromPref(pref.getString(COURSE_VIEW_MODE, null))
    fun setCourseViewMode(mode: ListViewMode) = pref.edit { putString(COURSE_VIEW_MODE, mode.name) }

    fun getCurrencyFormat(): CurrencyFormat? {
        val code = pref.getString(CURRENCY_CODE, null) ?: return null
        return CurrencyFormat(
            code = code,
            symbol = pref.getString(CURRENCY_SYMBOL, null) ?: code,
            thousandsSeparator = pref.getString(CURRENCY_THOUSANDS_SEPARATOR, null) ?: ",",
            decimalSeparator = pref.getString(CURRENCY_DECIMAL_SEPARATOR, null) ?: "."
        )
    }

    fun setCurrencyFormat(format: CurrencyFormat?) = pref.edit {
        putString(CURRENCY_CODE, format?.code)
        putString(CURRENCY_SYMBOL, format?.symbol)
        putString(CURRENCY_THOUSANDS_SEPARATOR, format?.thousandsSeparator)
        putString(CURRENCY_DECIMAL_SEPARATOR, format?.decimalSeparator)
    }

    fun getConcatenatedLinks(): String? = pref.getString(CONCATENATED_LINKS, null)
    fun setConcatenatedLinks(json: String) = pref.edit { putString(CONCATENATED_LINKS, json) }

    fun getRawString(key: String, default: String = ""): String = pref.getString(key, default) ?: default
    fun setRawString(key: String, value: String) = pref.edit { putString(key, value) }
    fun getRawLong(key: String, default: Long = 0L): Long = pref.getLong(key, default)
    fun setRawLong(key: String, value: Long) = pref.edit { putLong(key, value) }

    fun getMediaPlaybackPosition(resourceKey: String): Long = pref.getLong("media_progress_$resourceKey", 0L)
    fun setMediaPlaybackPosition(resourceKey: String, positionMs: Long) {
        if (positionMs <= 0L) {
            removeKey("media_progress_$resourceKey")
        } else {
            pref.edit { putLong("media_progress_$resourceKey", positionMs) }
        }
    }

    fun getMediaPlaybackSpeed(): Float = pref.getFloat("media_playback_speed", 1.0f)
    fun setMediaPlaybackSpeed(speed: Float) = pref.edit { putFloat("media_playback_speed", speed) }

    fun removeKey(key: String) = pref.edit { remove(key) }
    fun clearPreferences() {
        val keysToKeep = setOf(FIRST_LAUNCH, MANUAL_CONFIG)
        val tempStorage = HashMap<String, Boolean>()
        for (key in keysToKeep) {
            tempStorage[key] = pref.getBoolean(key, false)
        }
        pref.edit {
            clear()
            tempStorage.forEach { (k, v) -> putBoolean(k, v) }
        }
        val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        defaultPreferences.edit { clear() }
        UrlUtils.invalidateCaches()
    }

}
