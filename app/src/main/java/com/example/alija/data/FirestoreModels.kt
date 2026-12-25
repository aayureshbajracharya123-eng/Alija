package com.example.alija.data

import android.util.Log
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

enum class PreferredLanguage(val code: String, val label: String, val shortLabel: String) {
    AUTO("auto", "Auto (English & Nepali)", "Auto"),
    ENGLISH("en", "English", "EN"),
    NEPALI("ne", "नेपाली (Nepali)", "नेपाली");

    companion object {
        fun fromCode(code: String?): PreferredLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class ResponseStyle(val code: String, val label: String, val hint: String) {
    CONCISE("concise", "Concise", "Short, direct answers"),
    BALANCED("balanced", "Balanced", "Clear and thorough"),
    DETAILED("detailed", "Detailed", "In-depth with examples");

    companion object {
        fun fromCode(code: String?): ResponseStyle =
            entries.firstOrNull { it.code == code } ?: BALANCED
    }
}

@Keep
@IgnoreExtraProperties
data class UserPreferences(
    val userId: String = "",
    val preferredLanguage: String = PreferredLanguage.AUTO.code,
    val autoSpeak: Boolean = false,
    val responseStyle: String = ResponseStyle.BALANCED.code,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val title: String = "New chat",
    val preview: String = "",
    val pinned: Boolean = false,
    val messageCount: Long = 0L,
    val language: String = PreferredLanguage.AUTO.code,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val content: String = "",
    val hasAttachment: Boolean = false,
    val attachmentLabel: String? = null,
    val attachmentType: String? = null,
    val sourceLinks: List<String> = emptyList(),
    val sourceTitles: List<String> = emptyList(),
    val modelUsed: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

data class WebSource(
    val title: String,
    val publisher: String,
    val pubDate: String,
    val link: String
)

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?
): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val currentUser = try {
        FirebaseAuth.getInstance().currentUser
    } catch (_: Exception) {
        null
    }

    val providerInfoList = currentUser?.providerData?.map { provider ->
        JSONObject().apply {
            put("providerId", provider.providerId)
            put("email", provider.email)
        }
    } ?: emptyList()

    val authInfoJson = JSONObject().apply {
        put("userId", currentUser?.uid)
        put("email", currentUser?.email)
        put("emailVerified", currentUser?.isEmailVerified)
        put("tenantId", currentUser?.tenantId)
        put("providerInfo", JSONArray(providerInfoList))
    }

    val errorInfoJson = JSONObject().apply {
        put("error", rootError.message ?: rootError.toString())
        put("operationType", operationType.value)
        put("path", path)
        put("authInfo", authInfoJson)
    }

    val jsonString = errorInfoJson.toString()
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    return jsonString
}
