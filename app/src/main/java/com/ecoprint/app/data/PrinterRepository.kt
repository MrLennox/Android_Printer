package com.ecoprint.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ecoprint.app.domain.model.DiscoveredPrinter
import com.ecoprint.app.domain.model.PrintJobConfig
import com.ecoprint.app.domain.model.PrintJobRecord
import com.ecoprint.app.domain.model.RecentDocumentItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.printerDataStore: DataStore<Preferences> by preferencesDataStore(name = "ecoprint_prefs")

class PrinterRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val SAVED_PRINTERS = stringPreferencesKey("saved_printers_json")
        val SELECTED_PRINTER_ID = stringPreferencesKey("selected_printer_id")
        val RECENT_DOCUMENTS = stringPreferencesKey("recent_documents_json")
        val JOB_HISTORY = stringPreferencesKey("job_history_json")
        val DEFAULT_SETTINGS = stringPreferencesKey("default_print_settings_json")
    }

    val savedPrinters: Flow<List<DiscoveredPrinter>> = context.printerDataStore.data.map { prefs ->
        prefs[Keys.SAVED_PRINTERS]?.let { raw ->
            runCatching { json.decodeFromString<List<DiscoveredPrinter>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    val selectedPrinterId: Flow<String?> = context.printerDataStore.data.map { prefs ->
        prefs[Keys.SELECTED_PRINTER_ID]
    }

    val recentDocuments: Flow<List<RecentDocumentItem>> = context.printerDataStore.data.map { prefs ->
        prefs[Keys.RECENT_DOCUMENTS]?.let { raw ->
            runCatching { json.decodeFromString<List<RecentDocumentItem>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    val jobHistory: Flow<List<PrintJobRecord>> = context.printerDataStore.data.map { prefs ->
        prefs[Keys.JOB_HISTORY]?.let { raw ->
            runCatching { json.decodeFromString<List<PrintJobRecord>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    val defaultPrintSettings: Flow<PrintJobConfig> = context.printerDataStore.data.map { prefs ->
        prefs[Keys.DEFAULT_SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<PrintJobConfig>(raw) }.getOrDefault(PrintJobConfig())
        } ?: PrintJobConfig()
    }

    suspend fun getSelectedPrinter(): DiscoveredPrinter? {
        val printers = savedPrinters.first()
        val id = selectedPrinterId.first()
        return printers.firstOrNull { it.id == id } ?: printers.firstOrNull()
    }

    suspend fun upsertPrinter(printer: DiscoveredPrinter, selectIfNone: Boolean = true) {
        context.printerDataStore.edit { prefs ->
            val current = prefs[Keys.SAVED_PRINTERS]?.let {
                runCatching { json.decodeFromString<List<DiscoveredPrinter>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()

            val updated = current.filterNot { it.id == printer.id || it.ipAddress == printer.ipAddress } + printer
            prefs[Keys.SAVED_PRINTERS] = json.encodeToString(updated.sortedByDescending { it.lastSeenEpochMs })

            if (selectIfNone && prefs[Keys.SELECTED_PRINTER_ID].isNullOrBlank()) {
                prefs[Keys.SELECTED_PRINTER_ID] = printer.id
            }
        }
    }

    suspend fun selectPrinter(printerId: String) {
        context.printerDataStore.edit { prefs ->
            prefs[Keys.SELECTED_PRINTER_ID] = printerId
        }
    }

    suspend fun removePrinter(printerId: String) {
        context.printerDataStore.edit { prefs ->
            val current = prefs[Keys.SAVED_PRINTERS]?.let {
                runCatching { json.decodeFromString<List<DiscoveredPrinter>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()
            val updated = current.filterNot { it.id == printerId }
            prefs[Keys.SAVED_PRINTERS] = json.encodeToString(updated)
            if (prefs[Keys.SELECTED_PRINTER_ID] == printerId) {
                prefs[Keys.SELECTED_PRINTER_ID] = updated.firstOrNull()?.id ?: ""
            }
        }
    }

    suspend fun addRecentDocument(item: RecentDocumentItem) {
        context.printerDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_DOCUMENTS]?.let {
                runCatching { json.decodeFromString<List<RecentDocumentItem>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()
            val updated = (listOf(item) + current.filterNot { it.id == item.id }).take(20)
            prefs[Keys.RECENT_DOCUMENTS] = json.encodeToString(updated)
        }
    }

    suspend fun recordPrintJob(record: PrintJobRecord) {
        context.printerDataStore.edit { prefs ->
            val current = prefs[Keys.JOB_HISTORY]?.let {
                runCatching { json.decodeFromString<List<PrintJobRecord>>(it) }.getOrDefault(emptyList())
            } ?: emptyList()
            val updated = (listOf(record) + current).take(30)
            prefs[Keys.JOB_HISTORY] = json.encodeToString(updated)
        }
    }

    suspend fun saveDefaultSettings(config: PrintJobConfig) {
        context.printerDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_SETTINGS] = json.encodeToString(config)
        }
    }
}
