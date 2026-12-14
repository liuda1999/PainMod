package com.wangzan101.mika.backup.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.R
import com.wangzan101.mika.backup.BackupEngine
import com.wangzan101.mika.backup.BackupException
import com.wangzan101.mika.backup.BackupManifest
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.io.ByteArrayInputStream
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wangzan101.mika.settings.ui.models.use

/**
 * Backup & data: export everything to a passphrase-encrypted backup file, or restore from one.
 *
 * Since 2026-12-14 the export requires a passphrase: the whole ZIP is sealed with AES-256-GCM
 * (see [BackupEngine]), because it holds every secret in plaintext. Legacy unencrypted ZIPs
 * are still importable. Export only works while this install is still installed: only it holds
 * the KeyStore keys that can decrypt the data. After an import the app must restart, because
 * providers, chats and memory are loaded once at startup and cached in memory; the root shows
 * [BackupRestoredDialog] from the moment an import succeeds until the app is closed.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { BackupEngine.create(context) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    // 导出口令(2026-12-14,M1):导出必须设口令,整个 ZIP 封进 AES-GCM 容器
    var showExportPass by remember { mutableStateOf(false) }
    var exportPass by remember { mutableStateOf("") }
    var pendingExportPass by remember { mutableStateOf<CharArray?>(null) }
    // 导入加密包:先读文件判定是加密容器,要口令才解
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingManifest by remember { mutableStateOf<BackupManifest?>(null) }
    var pendingImportBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingImportPass by remember { mutableStateOf<CharArray?>(null) }
    var showImportPass by remember { mutableStateOf(false) }
    var importPass by remember { mutableStateOf("") }

    suspend fun doImport(bytes: ByteArray, replace: Boolean, pass: CharArray?) {
        try {
            withContext(Dispatchers.IO) {
                // 导入成功后引擎记下这个进程已恢复过备份:根界面据此只留「关闭 PainMod」一个出口(见 [BackupRestoreGate])
                engine.import(ByteArrayInputStream(bytes), replace, pass)
            }
        } catch (e: BackupException) {
            status = e.message ?: context.getString(R.string.backup_import_failed)
        } catch (_: Exception) {
            status = context.getString(R.string.backup_import_failed)
        }
    }

    fun runImport(bytes: ByteArray, replace: Boolean, pass: CharArray?) {
        scope.launch {
            busy = true
            status = null
            try {
                doImport(bytes, replace, pass)
            } finally {
                busy = false
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pass = pendingExportPass
        if (pass == null || pass.size < MIN_PASSPHRASE) {
            status = context.getString(R.string.backup_passphrase_short)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true
            status = null
            try {
                val manifest = withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { engine.export(it, pass) }
                        ?: throw java.io.IOException("Could not open the file")
                }
                val skipped = manifest.skippedProviderKeys.size + manifest.skippedPrefs.values.sumOf { it.size }
                status = if (skipped > 0) {
                    context.getString(R.string.backup_exported_skipped, manifest.entries.size, skipped)
                } else {
                    context.getString(R.string.backup_exported, manifest.entries.size)
                }
            } catch (_: Exception) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                status = context.getString(R.string.backup_export_failed)
            } finally {
                pass.fill('\u0000')
                pendingExportPass = null
                busy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            status = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw java.io.IOException("Could not open the backup file")
                }
                if (engine.isEncryptedContainer(bytes)) {
                    // 加密容器:先要口令再验,不给口令就解不了
                    pendingImportUri = uri
                    pendingImportBytes = bytes
                    showImportPass = true
                } else {
                    val manifest = engine.inspect(ByteArrayInputStream(bytes))
                    if (engine.hasExistingData()) {
                        pendingImportUri = uri
                        pendingManifest = manifest
                    } else {
                        doImport(bytes, replace = false, pass = null)
                    }
                }            } catch (e: BackupException) {
                status = e.message ?: context.getString(R.string.backup_import_failed)
            } catch (_: Exception) {
                status = context.getString(R.string.backup_import_failed)
            } finally {
                busy = false
            }
        }
    }

    PageScaffold(stringResource(R.string.backup_title), onBack) {
        StateCard(
            MikaIcons.Shield,
            stringResource(R.string.backup_warning_title),
            stringResource(R.string.backup_warning_body),
            TileTone.Warn,
        )

        GroupLabel(stringResource(R.string.backup_included_label))
        Text(stringResource(R.string.backup_included_body), style = MikaType.Caption, color = MikaTheme.colors.ink2)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.backup_excluded_body), style = MikaType.Caption, color = MikaTheme.colors.ink2)
        Spacer(Modifier.height(12.dp))

        GroupCard {
            ListRow(
                MikaIcons.Download, stringResource(R.string.backup_export),
                first = true, onClick = {
                    if (!busy) {
                        exportPass = ""
                        showExportPass = true
                    }
                },
            ) { }
            ListRow(
                MikaIcons.Archive, stringResource(R.string.backup_import),
                onClick = { if (!busy) importLauncher.launch(arrayOf("application/zip")) },
            ) { }
        }

        status?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = MikaType.Caption, color = MikaTheme.colors.ink2)
        }
        Text(
            stringResource(R.string.backup_restart_note),
            Modifier.padding(top = 12.dp),
            style = MikaType.Hint, color = MikaTheme.colors.ink3,
        )
    }

    // 导出口令:必填,≥6 位;确定后进系统保存对话框
    if (showExportPass) {
        MikaDialog(
            onDismissRequest = { showExportPass = false; exportPass = "" },
            title = { Text(stringResource(R.string.backup_passphrase_title)) },
            text = { Column {
                Text(stringResource(R.string.backup_passphrase_export_body), style = MikaType.Caption, color = MikaTheme.colors.ink2)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    exportPass, { exportPass = it },
                    modifier = Modifier.padding(top = 4.dp),
                    label = { Text(stringResource(R.string.backup_passphrase_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            } },
            confirmButton = {
                TextButton({
                    if (exportPass.length >= MIN_PASSPHRASE) {
                        pendingExportPass = exportPass.toCharArray()
                        showExportPass = false
                        val name = "mika-backup-${BuildConfig.VERSION_NAME}-${LocalDate.now()}.zip"
                        exportLauncher.launch(name)
                    } else {
                        status = context.getString(R.string.backup_passphrase_short)
                    }
                }) { Text(stringResource(R.string.ok_got_it)) }
            },
            dismissButton = {
                TextButton({ showExportPass = false; exportPass = "" }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // 导入加密包的口令;确定后验包 → 走替换确认
    if (showImportPass) {
        MikaDialog(
            onDismissRequest = { showImportPass = false; importPass = ""; pendingImportBytes = null; pendingImportUri = null },
            title = { Text(stringResource(R.string.backup_passphrase_title)) },
            text = { Column {
                Text(stringResource(R.string.backup_passphrase_import_body), style = MikaType.Caption, color = MikaTheme.colors.ink2)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    importPass, { importPass = it },
                    modifier = Modifier.padding(top = 4.dp),
                    label = { Text(stringResource(R.string.backup_passphrase_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
            } },
            confirmButton = {
                TextButton({
                    val bytes = pendingImportBytes
                    val uri = pendingImportUri
                    val passChars = importPass.toCharArray()
                    showImportPass = false
                    importPass = ""
                    if (bytes == null) return@TextButton
                    runCatching {
                        engine.inspect(ByteArrayInputStream(bytes), passChars)
                    }.fold(
                        onSuccess = { manifest ->
                            if (engine.hasExistingData() && uri != null) {
                                // 口令在验包时已确认:替换确认后用它解包导入
                                pendingImportUri = uri
                                pendingImportBytes = bytes
                                pendingImportPass = passChars
                                pendingManifest = manifest
                            } else {
                                pendingImportPass = null
                                runImport(bytes, replace = false, pass = passChars)
                            }
                        },
                        onFailure = { e ->
                            status = (e as? BackupException)?.message ?: context.getString(R.string.backup_import_failed)
                            pendingImportBytes = null
                            pendingImportUri = null
                            pendingImportPass = null
                        },
                    )
                }) { Text(stringResource(R.string.ok_got_it)) }
            },
            dismissButton = {
                TextButton({
                    showImportPass = false; importPass = ""
                    pendingImportBytes = null; pendingImportUri = null
                }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    // Import over existing data: replace everything, or cancel.
    if (pendingManifest != null) {
        MikaDialog(
            onDismissRequest = { pendingManifest = null; pendingImportUri = null },
            title = { Text(stringResource(R.string.backup_import_confirm_title)) },
            text = { Text(stringResource(R.string.backup_import_confirm_body)) },
            confirmButton = {
                TextButton({
                    val bytes = pendingImportBytes
                    val pass = pendingImportPass
                    pendingManifest = null
                    pendingImportUri = null
                    pendingImportBytes = null
                    pendingImportPass = null
                    if (bytes != null) runImport(bytes, replace = true, pass = pass)
                }) { Text(stringResource(R.string.backup_replace)) }
            },
            dismissButton = {
                TextButton({
                    pendingManifest = null; pendingImportUri = null
                    pendingImportBytes = null; pendingImportPass = null
                }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** 导出口令的最短长度。 */
private const val MIN_PASSPHRASE = 6

/**
 * Import done: show what came back, then close the app so the fresh data loads.
 *
 * Closing PainMod is the only way out: there is no Cancel, and neither a tap outside nor the back button
 * dismisses this dialog, because the process still holds the pre-import providers, chats and projects
 * (see [BackupRestoreGate]). Shown by the root above every page, so no page can be reached behind it.
 */
@Composable
fun BackupRestoredDialog(manifest: BackupManifest, onCloseApp: () -> Unit) {
    val context = LocalContext.current
    MikaDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.backup_imported_title)) },
        text = {
            Column {
                Text(context.getString(R.string.backup_imported_body, manifest.entries.size))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.backup_after_import_body))
            }
        },
        confirmButton = {
            TextButton(onCloseApp) { Text(stringResource(R.string.backup_close_app)) }
        },
    )
}
