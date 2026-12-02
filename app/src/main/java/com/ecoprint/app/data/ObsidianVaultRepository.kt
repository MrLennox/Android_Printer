package com.ecoprint.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

private val Context.vaultDataStore: DataStore<Preferences> by preferencesDataStore(name = "ecoprint_vault_prefs")

data class VaultInfo(
    val rootUri: Uri,
    val displayName: String
)

data class VaultEntry(
    val uri: Uri,
    val name: String,
    val isDirectory: Boolean,
    val relativePath: String,
    val lastModifiedMs: Long,
    val sizeBytes: Long
)

interface VaultAssetResolver {
    fun resolveImageUri(reference: String, currentNoteDirUri: Uri? = null): Uri?
}

class MapVaultAssetResolver(
    private val byRelativePath: Map<String, Uri>,
    private val byFileNameLower: Map<String, Uri>
) : VaultAssetResolver {
    override fun resolveImageUri(reference: String, currentNoteDirUri: Uri?): Uri? {
        val cleaned = reference.trim().removePrefix("./").replace('\\', '/')
        byRelativePath[cleaned.lowercase()]?.let { return it }
        val fileName = cleaned.substringAfterLast('/').lowercase()
        return byFileNameLower[fileName]
    }
}

class ObsidianVaultRepository(private val context: Context) {

    private object Keys {
        val VAULT_ROOT_URI = stringPreferencesKey("obsidian_vault_root_uri")
        val VAULT_DISPLAY_NAME = stringPreferencesKey("obsidian_vault_display_name")
    }

    val linkedVault: Flow<VaultInfo?> = context.vaultDataStore.data.map { prefs ->
        val uriStr = prefs[Keys.VAULT_ROOT_URI] ?: return@map null
        val name = prefs[Keys.VAULT_DISPLAY_NAME] ?: "Obsidian Vault"
        runCatching { VaultInfo(Uri.parse(uriStr), name) }.getOrNull()
    }

    suspend fun linkVault(treeUri: Uri): VaultInfo {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name?.takeIf { it.isNotBlank() } ?: "Obsidian Vault"
        context.vaultDataStore.edit { prefs ->
            prefs[Keys.VAULT_ROOT_URI] = treeUri.toString()
            prefs[Keys.VAULT_DISPLAY_NAME] = displayName
        }
        return VaultInfo(treeUri, displayName)
    }

    suspend fun unlinkVault() {
        context.vaultDataStore.edit { prefs ->
            prefs.remove(Keys.VAULT_ROOT_URI)
            prefs.remove(Keys.VAULT_DISPLAY_NAME)
        }
    }

    suspend fun listDirectory(dirUri: Uri, baseRelativePath: String = ""): List<VaultEntry> =
        withContext(Dispatchers.IO) {
            val dir = DocumentFile.fromTreeUri(context, dirUri) ?: return@withContext emptyList()
            val children = dir.listFiles()
            val folders = mutableListOf<VaultEntry>()
            val notes = mutableListOf<VaultEntry>()

            for (child in children) {
                val name = child.name ?: continue
                if (name.startsWith(".")) continue
                val rel = if (baseRelativePath.isBlank()) name else "$baseRelativePath/$name"
                if (child.isDirectory) {
                    folders.add(
                        VaultEntry(
                            uri = child.uri,
                            name = name,
                            isDirectory = true,
                            relativePath = rel,
                            lastModifiedMs = child.lastModified(),
                            sizeBytes = 0L
                        )
                    )
                } else if (name.endsWith(".md", ignoreCase = true) || name.endsWith(".markdown", ignoreCase = true)) {
                    notes.add(
                        VaultEntry(
                            uri = child.uri,
                            name = name,
                            isDirectory = false,
                            relativePath = rel,
                            lastModifiedMs = child.lastModified(),
                            sizeBytes = child.length()
                        )
                    )
                }
            }

            folders.sortedBy { it.name.lowercase() } + notes.sortedBy { it.name.lowercase() }
        }

    suspend fun searchMarkdownFiles(rootUri: Uri, query: String): List<VaultEntry> =
        withContext(Dispatchers.IO) {
            val root = DocumentFile.fromTreeUri(context, rootUri) ?: return@withContext emptyList()
            val needle = query.trim().lowercase()
            val results = mutableListOf<VaultEntry>()
            val queue = ArrayDeque<Pair<DocumentFile, String>>()
            queue.add(root to "")

            while (queue.isNotEmpty()) {
                val (dir, relBase) = queue.removeFirst()
                val files = dir.listFiles()
                for (child in files) {
                    val name = child.name ?: continue
                    if (name.startsWith(".")) continue
                    val rel = if (relBase.isBlank()) name else "$relBase/$name"
                    if (child.isDirectory) {
                        queue.add(child to rel)
                    } else if (name.endsWith(".md", ignoreCase = true) || name.endsWith(".markdown", ignoreCase = true)) {
                        if (needle.isEmpty() || rel.lowercase().contains(needle)) {
                            results.add(
                                VaultEntry(
                                    uri = child.uri,
                                    name = name,
                                    isDirectory = false,
                                    relativePath = rel,
                                    lastModifiedMs = child.lastModified(),
                                    sizeBytes = child.length()
                                )
                            )
                        }
                    }
                }
            }

            results.sortedBy { it.relativePath.lowercase() }
        }

    suspend fun buildAssetLookupIndex(vaultRootUri: Uri): VaultAssetResolver =
        withContext(Dispatchers.IO) {
            val root = DocumentFile.fromTreeUri(context, vaultRootUri)
                ?: return@withContext MapVaultAssetResolver(emptyMap(), emptyMap())

            val byRel = HashMap<String, Uri>()
            val byFile = HashMap<String, Uri>()
            val queue = ArrayDeque<Pair<DocumentFile, String>>()
            queue.add(root to "")
            val imageExts = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

            while (queue.isNotEmpty()) {
                val (dir, relBase) = queue.removeFirst()
                for (child in dir.listFiles()) {
                    val name = child.name ?: continue
                    if (name.startsWith(".")) continue
                    val rel = if (relBase.isBlank()) name else "$relBase/$name"
                    if (child.isDirectory) {
                        queue.add(child to rel)
                    } else {
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in imageExts) {
                            byRel[rel.lowercase()] = child.uri
                            byFile.putIfAbsent(name.lowercase(), child.uri)
                        }
                    }
                }
            }

            MapVaultAssetResolver(byRel, byFile)
        }

    fun readTextFromUri(uri: Uri): String {
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.bufferedReader(Charsets.UTF_8).readText()
        } ?: ""
    }
}
