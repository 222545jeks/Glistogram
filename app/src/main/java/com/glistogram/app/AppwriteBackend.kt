package com.glistogram.app

import android.content.Context
import io.appwrite.Client
import io.appwrite.services.Account

/**
 * Appwrite client configuration for the backend migration.
 *
 * The old backend remains active until the Appwrite database, storage bucket,
 * permissions and server functions have been provisioned and tested.
 */
internal object AppwriteBackend {
    const val ENDPOINT = "https://fra.cloud.appwrite.io/v1"
    const val PROJECT_ID = "6b259fc50015d51e286d"

    @Volatile
    private var initialized = false

    lateinit var client: Client
        private set

    lateinit var account: Account
        private set

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return
        client = Client(context.applicationContext)
            .setEndpoint(ENDPOINT)
            .setProject(PROJECT_ID)
        account = Account(client)
        initialized = true
    }
}
