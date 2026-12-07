package com.sankaku.nativ

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

val Context.dataStore by preferencesDataStore("settings")

object PrefKeys {
    val theme = stringPreferencesKey("theme") // system | light | dark
    val ratings = stringSetPreferencesKey("ratings") // s, q, e
    val columns = intPreferencesKey("columns")
    val blacklist = stringSetPreferencesKey("blacklist")
    // ponytail: whole Post JSON cached, so signed image URLs (?e=&expires=) go
    // stale. Unfixable by re-fetching: /posts/{id} only accepts the obfuscated id
    // that authenticated calls return, and these are all anonymous numeric ids.
    // Superseded by account favourites when signed in; CachedThumb shows the
    // expired state honestly.
    val favs = stringSetPreferencesKey("favs") // Post JSON, keyed by id
    val history = stringSetPreferencesKey("history") // DlEntry JSON, keyed by post id
    val authToken = stringPreferencesKey("auth_token")
    val tokenType = stringPreferencesKey("token_type")
    val accountName = stringPreferencesKey("account_name")
    val accountEmail = stringPreferencesKey("account_email")
    // sankakuapi.com rejects the login-host token with common_unauthorized, so it
    // needs its own; without it the app can only ever load page 1.
    val apiToken = stringPreferencesKey("api_token")
    // SAF tree uri the user picked; empty means the stock Downloads folder
    val downloadTree = stringPreferencesKey("download_tree")
    // JSON array of ViewEntry, newest first, capped at 200
    val viewHistory = stringPreferencesKey("view_history")
}

@Serializable
data class DlEntry(
    val id: String,
    val filename: String,
    val mime: String,
    val uri: String,
    val bytes: Long,
    val at: Long,
) : java.io.Serializable

@Serializable
data class Account(val name: String, val email: String = "")

@Serializable
data class ViewEntry(val post: Post, val at: Long) : java.io.Serializable

class PrefsStore(private val ctx: Context) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    val theme: Flow<String> = ctx.dataStore.data.map { it[PrefKeys.theme] ?: "system" }
    val ratings: Flow<Set<String>> = ctx.dataStore.data.map { it[PrefKeys.ratings] ?: setOf("s", "q", "e") }
    val columns: Flow<Int> = ctx.dataStore.data.map { it[PrefKeys.columns] ?: 2 }
    val blacklist: Flow<Set<String>> = ctx.dataStore.data.map { it[PrefKeys.blacklist] ?: emptySet() }
    val favs: Flow<List<Post>> = ctx.dataStore.data.map { prefs ->
        (prefs[PrefKeys.favs] ?: emptySet()).mapNotNull {
            runCatching { json.decodeFromString<Post>(it) }.getOrNull()
        }.sortedBy { it.id }
    }
    val history: Flow<List<DlEntry>> = ctx.dataStore.data.map { prefs ->
        (prefs[PrefKeys.history] ?: emptySet()).mapNotNull {
            runCatching { json.decodeFromString<DlEntry>(it) }.getOrNull()
        }.sortedByDescending { it.at }
    }
    // ponytail: token in plain DataStore; EncryptedFile if this ever holds more than a booru login
    val authHeader: Flow<String?> = ctx.dataStore.data.map { prefs ->
        val t = prefs[PrefKeys.authToken]
        if (t.isNullOrBlank()) null else "${prefs[PrefKeys.tokenType] ?: "Bearer"} $t"
    }
    val account: Flow<Account?> = ctx.dataStore.data.map { prefs ->
        val n = prefs[PrefKeys.accountName]
        if (n.isNullOrBlank()) null else Account(n, prefs[PrefKeys.accountEmail] ?: "")
    }
    val apiTokenFlow: Flow<String?> = ctx.dataStore.data.map {
        it[PrefKeys.apiToken]?.takeIf { t -> t.isNotBlank() }
    }
    val downloadTree: Flow<String?> = ctx.dataStore.data.map {
        it[PrefKeys.downloadTree]?.takeIf { t -> t.isNotBlank() }
    }
    val viewHistory: Flow<List<ViewEntry>> = ctx.dataStore.data.map { prefs ->
        val raw = prefs[PrefKeys.viewHistory] ?: return@map emptyList()
        runCatching { json.decodeFromString(ListSerializer(ViewEntry.serializer()), raw) }.getOrDefault(emptyList())
    }
    suspend fun setTheme(v: String) { ctx.dataStore.edit { it[PrefKeys.theme] = v } }
    suspend fun setRatings(v: Set<String>) { ctx.dataStore.edit { it[PrefKeys.ratings] = v } }
    suspend fun setColumns(v: Int) { ctx.dataStore.edit { it[PrefKeys.columns] = v } }
    suspend fun setBlacklist(v: Set<String>) { ctx.dataStore.edit { it[PrefKeys.blacklist] = v } }

    /** Explicit set, not a toggle — bulk selection needs "make these favourites",
     *  which a toggle would invert for anything already hearted. */
    suspend fun setFav(post: Post, fav: Boolean) {
        ctx.dataStore.edit { prefs ->
            val cur = (prefs[PrefKeys.favs] ?: emptySet()).toMutableSet()
            cur.removeAll { runCatching { json.decodeFromString<Post>(it).id == post.id }.getOrDefault(false) }
            if (fav) cur.add(json.encodeToString(Post.serializer(), post))
            prefs[PrefKeys.favs] = cur
        }
    }

    suspend fun toggleFav(post: Post) {
        val cur = ctx.dataStore.data.first()[PrefKeys.favs]
        val was = cur?.any { runCatching { json.decodeFromString<Post>(it).id == post.id }.getOrDefault(false) } == true
        setFav(post, !was)
    }

    suspend fun addHistory(e: DlEntry) {
        ctx.dataStore.edit { prefs ->
            val cur = (prefs[PrefKeys.history] ?: emptySet())
                .filterNot { runCatching { json.decodeFromString<DlEntry>(it).id == e.id }.getOrDefault(false) }
                .toMutableSet()
            cur.add(json.encodeToString(DlEntry.serializer(), e))
            prefs[PrefKeys.history] = cur
        }
    }

    suspend fun removeHistory(id: String) {
        ctx.dataStore.edit { prefs ->
            prefs[PrefKeys.history] = (prefs[PrefKeys.history] ?: emptySet())
                .filterNot { runCatching { json.decodeFromString<DlEntry>(it).id == id }.getOrDefault(false) }
                .toSet()
        }
    }

    suspend fun clearHistory() {
        ctx.dataStore.edit { it.remove(PrefKeys.history) }
    }

    suspend fun saveAccount(token: String, type: String, name: String, email: String) {
        ctx.dataStore.edit {
            it[PrefKeys.authToken] = token
            it[PrefKeys.tokenType] = type
            it[PrefKeys.accountName] = name
            it[PrefKeys.accountEmail] = email
        }
    }

    /** Mints the sankakuapi.com token from the same credentials. */
    suspend fun saveApiToken(token: String) {
        ctx.dataStore.edit { it[PrefKeys.apiToken] = token }
    }

    suspend fun setDownloadTree(uri: String?) {
        ctx.dataStore.edit {
            if (uri == null) it.remove(PrefKeys.downloadTree) else it[PrefKeys.downloadTree] = uri
        }
    }

    suspend fun recordView(post: Post) {
        ctx.dataStore.edit { prefs ->
            val cur = prefs[PrefKeys.viewHistory]
                ?.let { runCatching { json.decodeFromString(ListSerializer(ViewEntry.serializer()), it) }.getOrNull() }
                ?: emptyList()
            val next = (listOf(ViewEntry(post, System.currentTimeMillis())) + cur.filterNot { it.post.id == post.id })
                .take(200)
            prefs[PrefKeys.viewHistory] = json.encodeToString(ListSerializer(ViewEntry.serializer()), next)
        }
    }

    suspend fun updateViewHistoryFav(id: String, fav: Boolean) {
        ctx.dataStore.edit { prefs ->
            val raw = prefs[PrefKeys.viewHistory] ?: return@edit
            val cur = runCatching { json.decodeFromString(ListSerializer(ViewEntry.serializer()), raw) }.getOrNull()
                ?: return@edit
            if (cur.none { it.post.id == id }) return@edit
            val next = cur.map { if (it.post.id == id) it.copy(post = it.post.copy(isFavorited = fav)) else it }
            prefs[PrefKeys.viewHistory] = json.encodeToString(ListSerializer(ViewEntry.serializer()), next)
        }
    }

    suspend fun clearViewHistory() {
        ctx.dataStore.edit { it.remove(PrefKeys.viewHistory) }
    }

    suspend fun clearAccount() {
        ctx.dataStore.edit {
            it.remove(PrefKeys.authToken)
            it.remove(PrefKeys.tokenType)
            it.remove(PrefKeys.accountName)
            it.remove(PrefKeys.accountEmail)
            it.remove(PrefKeys.apiToken)
        }
    }
}
