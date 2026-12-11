package com.example.automation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.model.ActionType
import com.example.model.AssistantAction
import com.example.model.ExecutedActionLog
import com.example.model.ExecutionStatus

private const val TAG = "AlexDeviceExecutor"

data class InstalledAppInfo(
    val label: String,
    val packageName: String
)

class AlexDeviceExecutor(private val context: Context) {

    private val knownPackageAliases = mapOf(
        "instagram" to "com.instagram.android",
        "insta" to "com.instagram.android",
        "ig" to "com.instagram.android",
        "whatsapp" to "com.whatsapp",
        "wa" to "com.whatsapp",
        "whatsapp business" to "com.whatsapp.w4b",
        "facebook" to "com.facebook.katana",
        "fb" to "com.facebook.katana",
        "messenger" to "com.facebook.orca",
        "telegram" to "org.telegram.messenger",
        "youtube" to "com.google.android.youtube",
        "yt" to "com.google.android.youtube",
        "spotify" to "com.spotify.music",
        "snapchat" to "com.snapchat.android",
        "tiktok" to "com.zhiliaoapp.musically",
        "twitter" to "com.twitter.android",
        "x" to "com.twitter.android",
        "chrome" to "com.android.chrome",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "google maps" to "com.google.android.apps.maps"
    )

    fun getInstalledLauncherApps(): List<InstalledAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        return try {
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { resolveInfo ->
                    val pkg = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                    val label = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty()
                    if (label.isNotEmpty()) InstalledAppInfo(label, pkg) else null
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query launcher apps", e)
            emptyList()
        }
    }

    fun executeActions(
        actions: List<AssistantAction>,
        autoSendAccessibility: Boolean
    ): List<ExecutedActionLog> {
        return actions.map { action ->
            executeSingle(action, autoSendAccessibility)
        }
    }

    fun executeSingle(
        action: AssistantAction,
        autoSendAccessibility: Boolean
    ): ExecutedActionLog {
        return try {
            when (action.type) {
                ActionType.OPEN_APP -> executeOpenApp(action)
                ActionType.SEND_INSTAGRAM_DM -> executeInstagramDm(action, autoSendAccessibility)
                ActionType.SEND_WHATSAPP -> executeWhatsApp(action, autoSendAccessibility)
                ActionType.SEND_SMS -> executeSms(action)
                ActionType.MAKE_CALL -> executeCall(action)
                ActionType.SEND_EMAIL -> executeEmail(action)
                ActionType.SET_ALARM -> executeSetAlarm(action)
                ActionType.SET_TIMER -> executeSetTimer(action)
                ActionType.WEB_SEARCH -> executeWebSearch(action)
                ActionType.OPEN_URL -> executeOpenUrl(action)
                ActionType.PLAY_MEDIA -> executePlayMedia(action)
                ActionType.OPEN_CAMERA -> executeOpenCamera(action)
                ActionType.OPEN_SETTINGS -> executeOpenSettings(action)
                ActionType.COPY_TEXT -> executeCopyText(action)
                ActionType.NONE -> ExecutedActionLog(action, ExecutionStatus.EXECUTED, "Completed")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Action failed: ${action.type}", e)
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = e.localizedMessage ?: "Could not launch action on this device."
            )
        }
    }

    private fun executeOpenApp(action: AssistantAction): ExecutedActionLog {
        val pkg = resolvePackageName(action.packageName, action.appName)
        if (pkg != null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.EXECUTED,
                    statusDetail = "Opened ${action.appName.ifBlank { pkg }}"
                )
            }
        }

        val targetName = action.appName.ifBlank { action.packageName }
        return ExecutedActionLog(
            action = action,
            status = ExecutionStatus.FAILED,
            statusDetail = "$targetName is not installed on this device."
        )
    }

    private fun executeInstagramDm(
        action: AssistantAction,
        autoSendAccessibility: Boolean
    ): ExecutedActionLog {
        val instagramPkg = "com.instagram.android"
        val message = action.messageText
        val recipient = action.recipient

        if (message.isNotBlank()) {
            copyToClipboard("Instagram message for $recipient", message)
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(instagramPkg)
        if (launchIntent == null) {
            // Fallback: open Instagram web profile/login if app isn't installed
            val webUrl = if (recipient.isNotBlank() && !recipient.contains(" ")) {
                "https://www.instagram.com/${recipient.removePrefix("@")}/"
            } else {
                "https://www.instagram.com/direct/inbox/"
            }
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = startActivitySafely(webIntent)
            return if (started) {
                ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.PARTIAL_INTENT,
                    statusDetail = "Instagram app not found; opened web Instagram & copied '$message'."
                )
            } else {
                ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.FAILED,
                    statusDetail = "Instagram is not installed on this device."
                )
            }
        }

        val accessibilityActive = AlexAccessibilityService.isServiceEnabled(context)
        if (accessibilityActive && recipient.isNotBlank()) {
            AutomationCoordinator.enqueueTask(
                targetPackage = instagramPkg,
                recipient = recipient,
                message = message,
                autoSend = autoSendAccessibility
            )
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            val modeText = if (autoSendAccessibility) {
                "Hands-free active: opening Instagram to send '$message' to $recipient."
            } else {
                "Hands-free active: opening Instagram to fill '$message' for $recipient."
            }
            return ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = modeText
            )
        }

        // Standard Intent launch + clipboard ready
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        val detail = buildString {
            append("Opened Instagram")
            if (message.isNotBlank()) append(" & copied \"$message\"")
            if (recipient.isNotBlank()) append(" for $recipient")
            append(". Turn on Hands-Free Auto-Tap in Control for automatic search & typing.")
        }
        return ExecutedActionLog(
            action = action,
            status = ExecutionStatus.PARTIAL_INTENT,
            statusDetail = detail,
            needsAccessibilityHint = true
        )
    }

    private fun executeWhatsApp(
        action: AssistantAction,
        autoSendAccessibility: Boolean
    ): ExecutedActionLog {
        val whatsappPkg = when {
            isPackageInstalled("com.whatsapp") -> "com.whatsapp"
            isPackageInstalled("com.whatsapp.w4b") -> "com.whatsapp.w4b"
            else -> null
        }

        if (whatsappPkg == null) {
            return ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "WhatsApp is not installed on this device."
            )
        }

        val message = action.messageText
        val recipient = action.recipient
        if (message.isNotBlank()) {
            copyToClipboard("WhatsApp message", message)
        }

        // 1. Check if recipient is already digits or can be resolved from Contacts
        val directPhone = normalizePhoneDigits(recipient)
            ?: lookupPhoneNumberForContact(recipient)

        if (directPhone != null) {
            val encodedText = Uri.encode(message)
            val waUri = Uri.parse("https://api.whatsapp.com/send?phone=$directPhone&text=$encodedText")
            val waIntent = Intent(Intent.ACTION_VIEW, waUri).apply {
                setPackage(whatsappPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafely(waIntent)) {
                return ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.EXECUTED,
                    statusDetail = "Opened WhatsApp chat with $recipient & pre-filled \"$message\"."
                )
            }
        }

        // 2. If Accessibility Service is enabled, automate WhatsApp search & typing
        if (AlexAccessibilityService.isServiceEnabled(context) && recipient.isNotBlank()) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(whatsappPkg)
            if (launchIntent != null) {
                AutomationCoordinator.enqueueTask(
                    targetPackage = whatsappPkg,
                    recipient = recipient,
                    message = message,
                    autoSend = autoSendAccessibility
                )
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.EXECUTED,
                    statusDetail = "Hands-free active: opening WhatsApp for $recipient."
                )
            }
        }

        // 3. Fallback: ACTION_SEND targeted to WhatsApp with text pre-filled so user picks contact
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, message)
            setPackage(whatsappPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val missingContacts = !hasContactsPermission() && recipient.isNotBlank() && normalizePhoneDigits(recipient) == null
        return if (startActivitySafely(sendIntent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.PARTIAL_INTENT,
                statusDetail = if (missingContacts) {
                    "Opened WhatsApp with \"$message\". Grant Contacts or Hands-Free in Control to auto-pick $recipient."
                } else {
                    "Opened WhatsApp with \"$message\" ready to send."
                },
                needsAccessibilityHint = !AlexAccessibilityService.isServiceEnabled(context),
                needsContactsHint = missingContacts
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Could not launch WhatsApp share sheet."
            )
        }
    }

    private fun executeSms(action: AssistantAction): ExecutedActionLog {
        val phone = normalizePhoneDigits(action.recipient)
            ?: lookupPhoneNumberForContact(action.recipient)
        val uri = Uri.parse("smsto:${phone.orEmpty()}")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra("sms_body", action.messageText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val missingContacts = !hasContactsPermission() && action.recipient.isNotBlank() && phone == null
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = if (phone != null || action.recipient.isBlank()) ExecutionStatus.EXECUTED else ExecutionStatus.PARTIAL_INTENT,
                statusDetail = if (phone != null) {
                    "Prepared SMS to ${action.recipient}: \"${action.messageText}\""
                } else {
                    "Opened Messages with \"${action.messageText}\" ready to send."
                },
                needsContactsHint = missingContacts
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "No SMS app found on this device."
            )
        }
    }

    private fun executeCall(action: AssistantAction): ExecutedActionLog {
        val phone = normalizePhoneDigits(action.recipient)
            ?: lookupPhoneNumberForContact(action.recipient)
        val intent = Intent(Intent.ACTION_DIAL).apply {
            if (!phone.isNullOrBlank()) {
                data = Uri.parse("tel:$phone")
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val missingContacts = !hasContactsPermission() && action.recipient.isNotBlank() && phone == null
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = if (phone != null) ExecutionStatus.EXECUTED else ExecutionStatus.PARTIAL_INTENT,
                statusDetail = if (phone != null) {
                    "Opened Dialer for ${action.recipient} ($phone)."
                } else {
                    "Opened Dialer. Grant Contacts access to auto-fill ${action.recipient}'s number."
                },
                needsContactsHint = missingContacts
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "No Phone Dialer available on this device."
            )
        }
    }

    private fun executeEmail(action: AssistantAction): ExecutedActionLog {
        val email = if (action.recipient.contains("@")) {
            action.recipient.trim()
        } else {
            lookupEmailForContact(action.recipient).orEmpty()
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")).apply {
            if (action.subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, action.subject)
            if (action.messageText.isNotBlank()) putExtra(Intent.EXTRA_TEXT, action.messageText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened Email draft${if (email.isNotBlank()) " to $email" else ""}."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "No Email app installed."
            )
        }
    }

    private fun executeSetAlarm(action: AssistantAction): ExecutedActionLog {
        val hour = action.hour.coerceIn(0, 23)
        val minute = action.minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            if (action.hour in 0..23) putExtra(AlarmClock.EXTRA_HOUR, hour)
            if (action.minute in 0..59) putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (action.subject.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, action.subject)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened Clock to set alarm for ${String.format("%02d:%02d", hour, minute)}."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Clock app could not handle alarm intent."
            )
        }
    }

    private fun executeSetTimer(action: AssistantAction): ExecutedActionLog {
        val seconds = if (action.durationSeconds > 0) action.durationSeconds else 60
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (action.subject.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, action.subject)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened Clock timer for ${seconds}s."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Clock app could not handle timer intent."
            )
        }
    }

    private fun executeWebSearch(action: AssistantAction): ExecutedActionLog {
        val query = action.queryOrUrl.ifBlank { action.messageText }
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(webIntent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Searching Google for \"$query\"."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "No browser available to search."
            )
        }
    }

    private fun executeOpenUrl(action: AssistantAction): ExecutedActionLog {
        var url = action.queryOrUrl.trim()
        if (url.isNotBlank() && !url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://$url"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened $url"
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Could not open URL $url."
            )
        }
    }

    private fun executePlayMedia(action: AssistantAction): ExecutedActionLog {
        val query = action.queryOrUrl.ifBlank { action.messageText }
        val targetApp = action.appName.lowercase()
        if (targetApp.contains("spotify") && isPackageInstalled("com.spotify.music")) {
            val spotifyIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(query)}")).apply {
                setPackage("com.spotify.music")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (startActivitySafely(spotifyIntent)) {
                return ExecutedActionLog(
                    action = action,
                    status = ExecutionStatus.EXECUTED,
                    statusDetail = "Searching \"$query\" in Spotify."
                )
            }
        }

        val ytUrl = "https://www.youtube.com/results?search_query=${Uri.encode(query)}"
        val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(ytUrl)).apply {
            if (isPackageInstalled("com.google.android.youtube")) {
                setPackage("com.google.android.youtube")
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(ytIntent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened YouTube search for \"$query\"."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Could not launch media player."
            )
        }
    }

    private fun executeOpenCamera(action: AssistantAction): ExecutedActionLog {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened Camera."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Camera app could not be opened."
            )
        }
    }

    private fun executeOpenSettings(action: AssistantAction): ExecutedActionLog {
        val target = action.queryOrUrl.lowercase()
        val settingsAction = when {
            "wifi" in target || "wi-fi" in target -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" in target -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" in target || "brightness" in target -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" in target || "volume" in target -> Settings.ACTION_SOUND_SETTINGS
            "battery" in target -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "access" in target -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "app" in target -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(settingsAction).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (startActivitySafely(intent)) {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.EXECUTED,
                statusDetail = "Opened ${action.queryOrUrl.ifBlank { "Device" }} Settings."
            )
        } else {
            ExecutedActionLog(
                action = action,
                status = ExecutionStatus.FAILED,
                statusDetail = "Could not open Settings."
            )
        }
    }

    private fun executeCopyText(action: AssistantAction): ExecutedActionLog {
        val text = action.messageText.ifBlank { action.queryOrUrl }
        copyToClipboard("Alex Clipboard", text)
        return ExecutedActionLog(
            action = action,
            status = ExecutionStatus.EXECUTED,
            statusDetail = "Copied \"$text\" to clipboard."
        )
    }

    private fun resolvePackageName(explicitPackage: String, appName: String): String? {
        if (explicitPackage.isNotBlank() && isPackageInstalled(explicitPackage)) {
            return explicitPackage
        }
        val normalized = appName.trim().lowercase()
        val aliasPkg = knownPackageAliases[normalized]
        if (aliasPkg != null && isPackageInstalled(aliasPkg)) {
            return aliasPkg
        }
        val installed = getInstalledLauncherApps()
        return installed.firstOrNull { it.label.equals(appName, ignoreCase = true) }?.packageName
            ?: installed.firstOrNull { it.label.contains(appName, ignoreCase = true) }?.packageName
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun startActivitySafely(intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startActivitySafely failed", e)
            false
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun normalizePhoneDigits(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val hasDigits = trimmed.count { it.isDigit() } >= 6
        val onlyPhoneChars = trimmed.all { it.isDigit() || it in setOf('+', '-', ' ', '(', ')') }
        return if (hasDigits && onlyPhoneChars) {
            trimmed.filter { it.isDigit() || it == '+' }
        } else {
            null
        }
    }

    private fun lookupPhoneNumberForContact(name: String): String? {
        if (name.isBlank() || !hasContactsPermission()) return null
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        return try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%${name.trim()}%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val numberIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (numberIndex >= 0) {
                        val rawNumber = cursor.getString(numberIndex)
                        rawNumber?.filter { it.isDigit() || it == '+' }?.takeIf { it.isNotBlank() }
                    } else null
                } else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Contacts phone lookup failed", e)
            null
        }
    }

    private fun lookupEmailForContact(name: String): String? {
        if (name.isBlank() || !hasContactsPermission()) return null
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Email.ADDRESS
        )
        return try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME} LIKE ?",
                arrayOf("%${name.trim()}%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val emailIndex = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    if (emailIndex >= 0) cursor.getString(emailIndex) else null
                } else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Contacts email lookup failed", e)
            null
        }
    }
}
