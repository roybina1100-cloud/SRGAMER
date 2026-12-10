package com.example.data.remote

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.database.FirebaseDatabase

/**
 * Central Firebase initializer & accessor bridging both:
 * 1) Primary [DEFAULT] FirebaseApp (from google-services.json if bundled), and
 * 2) User-configured "admin-panel-d48f2" Firebase project (Realtime Database + Analytics).
 */
object FirebaseManager {

    private const val TAG = "FirebaseManager"
    private const val ADMIN_APP_NAME = "admin-panel-d48f2"

    @Volatile
    private var analyticsInstance: FirebaseAnalytics? = null

    fun initialize(context: Context): FirebaseApp? {
        val appCtx = context.applicationContext
        val adminOptions = buildAdminPanelOptions(appCtx)

        // Ensure a [DEFAULT] FirebaseApp always exists (even if built without google-services.json).
        val defaultApp = runCatching {
            val apps = FirebaseApp.getApps(appCtx)
            if (apps.isEmpty()) {
                if (adminOptions != null) {
                    FirebaseApp.initializeApp(appCtx, adminOptions)
                } else {
                    FirebaseApp.initializeApp(appCtx)
                }
            } else {
                FirebaseApp.getInstance()
            }
        }.onFailure { err ->
            Log.w(TAG, "Default FirebaseApp initialization notice: ${err.message}")
        }.getOrNull()

        // Ensure a dedicated FirebaseApp pointing to "admin-panel-d48f2" is also registered if needed.
        if (adminOptions != null) {
            val defaultProjectId = defaultApp?.options?.projectId
            if (defaultProjectId != adminOptions.projectId) {
                runCatching {
                    val existing = FirebaseApp.getApps(appCtx).firstOrNull { it.name == ADMIN_APP_NAME }
                    existing ?: FirebaseApp.initializeApp(appCtx, adminOptions, ADMIN_APP_NAME)
                }.onFailure { err ->
                    Log.w(TAG, "Admin panel FirebaseApp init notice: ${err.message}")
                }
            }
        }

        // Initialize Firebase Analytics safely (reads google-services.json or XML tracking options).
        analytics(appCtx)
        return adminPanelApp(appCtx) ?: defaultApp
    }

    fun adminPanelApp(context: Context): FirebaseApp? {
        val appCtx = context.applicationContext
        val targetProjectId = appCtx.getString(R.string.admin_firebase_project_id).trim()
        val apps = runCatching { FirebaseApp.getApps(appCtx) }.getOrDefault(emptyList())
        return apps.firstOrNull { it.name == ADMIN_APP_NAME }
            ?: apps.firstOrNull { it.options.projectId == targetProjectId }
            ?: apps.firstOrNull()
    }

    fun realtimeDatabase(context: Context): FirebaseDatabase? {
        val appCtx = context.applicationContext
        val app = adminPanelApp(appCtx) ?: initialize(appCtx) ?: return null
        val dbUrl = appCtx.getString(R.string.admin_firebase_database_url).trim()
        return runCatching {
            if (dbUrl.isNotBlank()) {
                FirebaseDatabase.getInstance(app, dbUrl)
            } else {
                FirebaseDatabase.getInstance(app)
            }
        }.onFailure { err ->
            Log.w(TAG, "Realtime Database init failed: ${err.message}")
        }.getOrNull()
    }

    fun analytics(context: Context): FirebaseAnalytics? {
        analyticsInstance?.let { return it }
        val appCtx = context.applicationContext
        if (runCatching { FirebaseApp.getApps(appCtx).isEmpty() }.getOrDefault(true)) {
            return null
        }
        return runCatching {
            FirebaseAnalytics.getInstance(appCtx).also { analyticsInstance = it }
        }.onFailure { err ->
            Log.w(TAG, "Firebase Analytics unavailable: ${err.message}")
        }.getOrNull()
    }

    fun logEvent(context: Context, eventName: String, params: Map<String, String> = emptyMap()) {
        val fa = analytics(context) ?: return
        runCatching {
            val bundle = Bundle().apply {
                params.forEach { (k, v) -> putString(k.take(40), v.take(100)) }
            }
            fa.logEvent(eventName.take(40), bundle)
        }
    }

    private fun buildAdminPanelOptions(context: Context): FirebaseOptions? {
        return runCatching {
            val apiKey = context.getString(R.string.admin_firebase_api_key).trim()
            val appId = context.getString(R.string.admin_firebase_app_id).trim()
            val projectId = context.getString(R.string.admin_firebase_project_id).trim()
            val dbUrl = context.getString(R.string.admin_firebase_database_url).trim()
            val storageBucket = context.getString(R.string.admin_firebase_storage_bucket).trim()
            val senderId = context.getString(R.string.admin_firebase_messaging_sender_id).trim()
            val measurementId = context.getString(R.string.admin_firebase_measurement_id).trim()
            if (apiKey.isBlank() || appId.isBlank() || projectId.isBlank()) return null

            FirebaseOptions.Builder()
                .setApiKey(apiKey)
                .setApplicationId(appId)
                .setProjectId(projectId)
                .setDatabaseUrl(dbUrl)
                .setStorageBucket(storageBucket)
                .setGcmSenderId(senderId)
                .setGaTrackingId(measurementId)
                .build()
        }.getOrNull()
    }
}
