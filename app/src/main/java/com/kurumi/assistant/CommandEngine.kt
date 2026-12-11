package com.kurumi.assistant

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings

/**
 * Central command layer shared by the foreground UI and the background voice service.
 * Contact lookup and the dialer never run unless the activity is in the foreground.
 * A call is never placed: the user confirms, then the phone app opens with the number filled in.
 */
class CommandEngine(private val context: Context) {

    data class Session(
        val choices: List<PhoneController.Contact> = emptyList(),
        val choicesAreCalls: Boolean = false,
        val pendingDial: PhoneController.Contact? = null,
    )

    sealed class Action {
        data class OpenApp(val appName: String) : Action()
        data object OpenSettings : Action()
        data class ChangeVolume(val direction: Int, val response: String) : Action()
        data class CreateAlarm(val hour: Int, val minute: Int) : Action()
        data class ContactRequest(val name: String, val shouldCall: Boolean, val labelHint: String?) : Action()
        data class Unsupported(val message: String) : Action()
        data class Unknown(val original: String) : Action()
    }

    data class Result(
        val message: String,
        val executed: Boolean,
        val requiresForeground: Boolean = false,
        val requiresContactsPermission: Boolean = false,
        val choices: List<PhoneController.Contact> = emptyList(),
        val choiceIntentCall: Boolean = false,
        val pendingDial: PhoneController.Contact? = null,
    )

    fun execute(
        rawCommand: String,
        allowActivityLaunch: Boolean,
        session: Session = Session(),
    ): Result {
        val original = rawCommand.trim()
        val command = ContactMatch.commandText(original)
        if (command.isBlank()) return Result("Ainda não tenho uma ação configurada para: ${original.ifBlank { "comando vazio" }}", false)

        val action = parse(command, original)
        if (action is Action.Unknown) {
            resolveSession(command, session, allowActivityLaunch)?.let { return it }
        }
        return dispatch(action, allowActivityLaunch)
    }

    fun presentChoice(contact: PhoneController.Contact, shouldCall: Boolean): Result {
        return if (shouldCall) askConfirm(contact) else speakNumber(contact)
    }

    fun openDialer(contact: PhoneController.Contact): Result {
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", contact.number, null))
        return launchIntent(
            dialIntent,
            "Abri o discador para ${contact.name}. Confira o número e toque em ligar. Eu não inicio a chamada.",
        )
    }

    private fun dispatch(action: Action, allowActivityLaunch: Boolean): Result {
        return when (action) {
            is Action.ChangeVolume -> {
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    action.direction,
                    AudioManager.FLAG_SHOW_UI,
                )
                Result(action.response, executed = true)
            }
            is Action.OpenApp -> {
                if (!allowActivityLaunch) {
                    Result(
                        "Reconheci o pedido para abrir ${action.appName}, mas preciso que o aplicativo esteja em primeiro plano para abrir outra tela.",
                        false,
                        requiresForeground = true,
                    )
                } else {
                    openApp(action.appName)
                }
            }
            is Action.ContactRequest -> executeContactRequest(action, allowActivityLaunch)
            is Action.Unsupported -> Result(action.message, false)
            Action.OpenSettings -> {
                if (!allowActivityLaunch) {
                    Result("Reconheci o pedido para abrir as configurações. Abra a Kurumi para concluir.", false, true)
                } else {
                    launchIntent(Intent(Settings.ACTION_SETTINGS), "Abrindo as configurações.")
                }
            }
            is Action.CreateAlarm -> {
                if (!allowActivityLaunch) {
                    Result("O horário foi reconhecido. Abra a Kurumi para confirmar a criação do alarme.", false, true)
                } else {
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, "Alarme da Kurumi")
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                    launchIntent(intent, "Preparando o alarme para ${"%02d:%02d".format(action.hour, action.minute)}.")
                }
            }
            is Action.Unknown -> Result("Ainda não tenho uma ação configurada para: ${action.original}", false)
        }
    }

    fun parse(rawCommand: String): Action {
        val original = rawCommand.trim()
        val command = ContactMatch.commandText(original)
        if (command.isBlank()) return Action.Unknown(original.ifBlank { "comando vazio" })
        return parse(command, original)
    }

    private fun parse(command: String, original: String): Action {
        when {
            command.contains("aumentar volume") || command.contains("aumente o volume") ||
                command.contains("aumenta o volume") || command == "volume mais" ->
                return Action.ChangeVolume(AudioManager.ADJUST_RAISE, "Aumentando o volume.")

            command.contains("diminuir volume") || command.contains("diminua o volume") ||
                command.contains("abaixar volume") || command.contains("abaixe o volume") ||
                command == "volume menos" ->
                return Action.ChangeVolume(AudioManager.ADJUST_LOWER, "Diminuindo o volume.")

            command.contains("silenciar") || command.contains("volume mudo") || command == "mudo" ->
                return Action.ChangeVolume(AudioManager.ADJUST_MUTE, "Áudio silenciado.")

            command.contains("tirar do mudo") || command.contains("ativar som") ||
                command.contains("reativar volume") ->
                return Action.ChangeVolume(AudioManager.ADJUST_UNMUTE, "Som reativado.")

            command.contains("configuracoes") || command == "configuracao" ||
                command.contains("abrir ajustes") -> return Action.OpenSettings
        }

        parseContactRequest(command)?.let { return it }

        if (command.contains("alarme")) {
            val time = Regex("\\b(\\d{1,2})(?:[:h](\\d{2}))?\\b").find(command)
                ?: return Action.Unknown(original)
            val hour = time.groupValues[1].toIntOrNull() ?: return Action.Unknown(original)
            val minute = time.groupValues[2].takeIf { it.isNotBlank() }?.toIntOrNull() ?: 0
            if (hour !in 0..23 || minute !in 0..59) return Action.Unknown(original)
            return Action.CreateAlarm(hour, minute)
        }

        val appRequest = when {
            command.startsWith("quero abrir ") -> command.removePrefix("quero abrir ")
            command.startsWith("abrir ") -> command.removePrefix("abrir ")
            command.startsWith("abra ") -> command.removePrefix("abra ")
            command.startsWith("abre ") -> command.removePrefix("abre ")
            command.startsWith("iniciar ") -> command.removePrefix("iniciar ")
            command.startsWith("executar ") -> command.removePrefix("executar ")
            else -> null
        }?.removePrefix("o ")?.removePrefix("a ")?.trim()

        if (!appRequest.isNullOrBlank()) return Action.OpenApp(appRequest)

        return when (command) {
            "youtube" -> Action.OpenApp("youtube")
            "whatsapp", "whats app" -> Action.OpenApp("whatsapp")
            "whatsapp business" -> Action.OpenApp("whatsapp business")
            "zap", "zapzap", "whats" -> Action.OpenApp("whatsapp")
            "instagram" -> Action.OpenApp("instagram")
            "chrome", "google chrome" -> Action.OpenApp("chrome")
            "contatos", "contato", "agenda", "minha agenda" -> Action.OpenApp("contatos")
            else -> Action.Unknown(original)
        }
    }

    private fun parseContactRequest(command: String): Action.ContactRequest? {
        val callPrefixes = listOf(
            "quero ligar para ", "quero ligar pra ", "ligar para ", "ligar pra ",
            "ligue para ", "ligue pra ", "fazer ligacao para ", "telefonar para ", "telefonar pra ",
        )
        val lookupPrefixes = listOf(
            "qual e o telefone de ", "qual o telefone de ", "qual e o telefone da ",
            "qual e o telefone do ", "qual o telefone da ", "qual o telefone do ",
            "qual e o numero de ", "qual o numero de ", "qual e o numero da ",
            "qual e o numero do ", "qual o numero da ", "qual o numero do ",
            "encontre o contato ", "encontre contato ", "procure o contato ",
            "procure contato ", "buscar contato ", "pesquisar contato ", "encontre ",
        )
        for (prefix in callPrefixes) {
            if (command.startsWith(prefix)) {
                val (name, hint) = ContactMatch.splitLabel(command.removePrefix(prefix))
                if (name.isNotBlank()) return Action.ContactRequest(name, shouldCall = true, labelHint = hint)
            }
        }
        for (prefix in lookupPrefixes) {
            if (command.startsWith(prefix)) {
                val (name, hint) = ContactMatch.splitLabel(command.removePrefix(prefix))
                if (name.isNotBlank()) return Action.ContactRequest(name, shouldCall = false, labelHint = hint)
            }
        }
        return null
    }

    private fun resolveSession(command: String, session: Session, allowActivityLaunch: Boolean): Result? {
        if (session.pendingDial != null && command in YES) {
            if (!allowActivityLaunch) {
                return Result("Abra a Kurumi para confirmar a abertura do discador.", false, requiresForeground = true)
            }
            return openDialer(session.pendingDial)
        }
        if (session.pendingDial != null && command in NO) {
            return Result("Cancelei. O discador não foi aberto.", executed = true)
        }
        if (session.choices.isEmpty()) return null

        val index = ContactMatch.choiceIndex(command)
        if (index != null) {
            if (index !in session.choices.indices) {
                return Result(
                    "Não existe a opção ${index + 1}. Escolha de 1 a ${session.choices.size}.",
                    executed = false,
                    choices = session.choices,
                    choiceIntentCall = session.choicesAreCalls,
                )
            }
            return presentChoice(session.choices[index], session.choicesAreCalls)
        }

        uniqueChoice(command, session.choices)?.let { return presentChoice(it, session.choicesAreCalls) }
        return null
    }

    private fun uniqueChoice(command: String, choices: List<PhoneController.Contact>): PhoneController.Contact? {
        val (name, hint) = ContactMatch.splitLabel(command)
        val query = ContactMatch.prepareQuery(name)
        if (query.isBlank()) return null
        val ranked = choices.map { it to ContactMatch.nameTier(ContactMatch.normalize(it.name), query) }
            .filter { it.second > 0 }
        if (ranked.isEmpty()) return null
        val best = ranked.maxOf { it.second }
        var top = ranked.filter { it.second == best }.map { it.first }
        if (hint != null) {
            val narrowed = top.filter { ContactMatch.canonicalHint(it.label) == hint }
            if (narrowed.isNotEmpty()) top = narrowed
        }
        return top.singleOrNull()
    }

    private fun executeContactRequest(action: Action.ContactRequest, allowActivityLaunch: Boolean): Result {
        if (!allowActivityLaunch) {
            val verb = if (action.shouldCall) "ligar" else "consultar o contato"
            return Result(
                "Para $verb, abra a Kurumi e repita o pedido. A escuta em segundo plano não acessa a agenda nem o discador.",
                executed = false,
                requiresForeground = true,
            )
        }

        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return Result(
                "Preciso da sua autorização para pesquisar seus contatos. Os dados são consultados no próprio celular.",
                executed = false,
                requiresContactsPermission = true,
            )
        }

        return when (val lookup = PhoneController(context).findContact(action.name, action.labelHint)) {
            is PhoneController.LookupResult.Found -> {
                if (action.shouldCall) askConfirm(lookup.contact) else speakNumber(lookup.contact)
            }
            is PhoneController.LookupResult.Multiple -> {
                val spoken = lookup.contacts.mapIndexed { index, contact -> formatChoiceSpoken(index, contact) }
                    .joinToString(". ")
                Result(
                    "Encontrei ${lookup.contacts.size} contatos parecidos. $spoken. Diga o número da opção.",
                    executed = false,
                    choices = lookup.contacts,
                    choiceIntentCall = action.shouldCall,
                )
            }
            PhoneController.LookupResult.NotFound -> Result("Não encontrei um contato chamado ${action.name}.", false)
            PhoneController.LookupResult.Unavailable -> Result(
                "Não consegui consultar os contatos. Verifique a permissão do Android.",
                false,
            )
        }
    }

    private fun askConfirm(contact: PhoneController.Contact): Result {
        return Result(
            "Encontrei ${describe(contact)}. Confirma para eu abrir o discador? A ligação só começa se você tocar em ligar no telefone.",
            executed = false,
            pendingDial = contact,
        )
    }

    private fun speakNumber(contact: PhoneController.Contact): Result {
        val kind = contact.label.ifBlank { "telefone" }.lowercase()
        return Result(
            "O $kind de ${contact.name} é ${contact.number}. Diga sim se quiser que eu abra o discador.",
            executed = true,
            pendingDial = contact,
        )
    }

    private fun describe(contact: PhoneController.Contact): String {
        val kind = contact.label.ifBlank { "telefone" }.lowercase()
        return "${contact.name}, $kind ${contact.number}"
    }

    private fun formatChoiceSpoken(index: Int, contact: PhoneController.Contact): String {
        val kind = contact.label.ifBlank { "telefone" }.lowercase()
        val tail = ContactMatch.digits(contact.number).takeLast(4)
        val ending = if (tail.isNotEmpty()) ", final $tail" else ""
        return "${index + 1}: ${contact.name}, $kind$ending"
    }

    private fun openApp(requestedName: String): Result {
        val wanted = ContactMatch.normalize(requestedName)

        if (wanted in setOf("contato", "contatos", "agenda", "minha agenda", "lista de contatos", "meus contatos")) {
            val contactsIntent = Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
            return launchIntent(contactsIntent, "Abrindo seus contatos.")
        }

        val packageCandidates = when {
            wanted.contains("whatsapp business") -> listOf("com.whatsapp.w4b", "com.whatsapp")
            wanted.contains("whatsapp") || wanted in setOf("zap", "zapzap", "whats", "whats app") ->
                listOf("com.whatsapp", "com.whatsapp.w4b")
            wanted.contains("youtube") -> listOf("com.google.android.youtube")
            wanted.contains("instagram") -> listOf("com.instagram.android")
            wanted.contains("chrome") -> listOf("com.android.chrome")
            else -> emptyList()
        }
        val directIntent = packageCandidates.firstNotNullOfOrNull {
            context.packageManager.getLaunchIntentForPackage(it)
        }
        if (directIntent != null) {
            val displayName = if (wanted.contains("whatsapp") || wanted in setOf("zap", "zapzap", "whats", "whats app")) {
                "WhatsApp"
            } else {
                requestedName
            }
            return launchIntent(directIntent, "Abrindo $displayName.")
        }

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = try {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(launcherIntent, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (_: Exception) {
            emptyList()
        }
        val match = matches
            .map { info ->
                val label = info.loadLabel(context.packageManager).toString()
                val normalized = ContactMatch.normalize(label)
                val score = when {
                    normalized == wanted -> 3
                    normalized.startsWith(wanted) -> 2
                    normalized.contains(wanted) -> 1
                    else -> 0
                }
                info to score
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .firstOrNull()
            ?.first
            ?: return Result("Não encontrei um aplicativo chamado $requestedName. Verifique se ele está instalado.", false)

        val launch = context.packageManager.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return Result("Não consegui abrir $requestedName.", false)
        val label = match.loadLabel(context.packageManager).toString()
        return launchIntent(launch, "Abrindo $label.")
    }

    private fun launchIntent(intent: Intent, successMessage: String): Result {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Result(successMessage, executed = true)
        } catch (_: ActivityNotFoundException) {
            Result("Não há um aplicativo compatível para essa ação.", false)
        } catch (_: SecurityException) {
            Result("O Android bloqueou essa ação por segurança.", false)
        } catch (_: Exception) {
            Result("Não foi possível executar essa ação.", false)
        }
    }

    companion object {
        private val YES = setOf(
            "sim", "confirmar", "confirma", "confirmo", "confirma a ligacao",
            "pode", "pode sim", "pode abrir", "pode abrir o discador",
            "abrir o discador", "abrir discador", "ok", "isso", "isso mesmo",
            "ligar", "pode ligar",
        )
        private val NO = setOf(
            "nao", "nao obrigado", "cancelar", "cancela", "deixa",
            "deixa pra la", "nao ligar", "negativo",
        )
    }
}
