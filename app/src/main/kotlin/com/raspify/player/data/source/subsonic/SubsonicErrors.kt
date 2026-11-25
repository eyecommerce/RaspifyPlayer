package com.raspify.player.data.source.subsonic

import com.raspify.player.data.source.SourceException
import com.raspify.player.data.source.SourceException.Reason
import org.json.JSONException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/*
 * Maps every failure mode of a Subsonic server to a [SourceException] with a clear Italian message.
 * The data layer has no Context, so the texts live here rather than in string resources.
 */

/** Subsonic error codes (see the API docs; 42-44 are OpenSubsonic additions). */
internal object SubsonicErrorCode {
    const val GENERIC = 0
    const val MISSING_PARAMETER = 10
    const val CLIENT_TOO_OLD = 20
    const val SERVER_TOO_OLD = 30
    const val WRONG_CREDENTIALS = 40
    const val TOKEN_AUTH_UNSUPPORTED = 41
    const val AUTH_MECHANISM_UNSUPPORTED = 42
    const val CONFLICTING_AUTH = 43
    const val INVALID_API_KEY = 44
    const val NOT_AUTHORIZED = 50
    const val TRIAL_EXPIRED = 60
    const val NOT_FOUND = 70
}

/** Maps a Subsonic `error` element ([code] plus the server's own [serverMessage]) to a [SourceException]. */
internal fun subsonicError(code: Int, serverMessage: String?, legacyAuth: Boolean): SourceException {
    val detail = serverMessage?.trim().orEmpty()
    return when (code) {
        SubsonicErrorCode.WRONG_CREDENTIALS ->
            SourceException("Nome utente o password non corretti", Reason.AUTH)
        SubsonicErrorCode.TOKEN_AUTH_UNSUPPORTED, SubsonicErrorCode.AUTH_MECHANISM_UNSUPPORTED ->
            if (legacyAuth) {
                SourceException("Il server non accetta questo metodo di autenticazione", Reason.AUTH)
            } else {
                SourceException(
                    "Il server non supporta l'autenticazione con token: attiva \"Autenticazione legacy\" " +
                        "nelle impostazioni del server",
                    Reason.AUTH,
                )
            }
        SubsonicErrorCode.CONFLICTING_AUTH, SubsonicErrorCode.INVALID_API_KEY ->
            SourceException("Credenziali non accettate dal server", Reason.AUTH)
        SubsonicErrorCode.NOT_AUTHORIZED ->
            SourceException("Utente non autorizzato per questa operazione", Reason.AUTH)
        SubsonicErrorCode.NOT_FOUND ->
            SourceException("Elemento non trovato sul server", Reason.NOT_FOUND)
        SubsonicErrorCode.MISSING_PARAMETER ->
            SourceException(withDetail("Richiesta non valida per il server", code, detail), Reason.SERVER)
        SubsonicErrorCode.CLIENT_TOO_OLD ->
            SourceException("Il server richiede una versione più recente dell'app", Reason.SERVER)
        SubsonicErrorCode.SERVER_TOO_OLD ->
            SourceException("Versione del server non compatibile: aggiorna il server", Reason.SERVER)
        SubsonicErrorCode.TRIAL_EXPIRED ->
            SourceException("Funzione non disponibile: la licenza del server è scaduta", Reason.SERVER)
        else ->
            SourceException(withDetail("Errore del server", code, detail), Reason.SERVER)
    }
}

/**
 * HTTP statuses with which a gateway in front of the server (nginx, Caddy, Cloudflare) says the server behind it cannot
 * be reached: 502, 503, 504 and Cloudflare's origin-unreachable codes 521-524 and 530.
 */
private fun isGatewayUnreachable(status: Int): Boolean = status in 502..504 || status in 521..524 || status == 530

/**
 * Maps an HTTP status that is not 2xx (and carries no Subsonic error document) to a [SourceException]. A gateway
 * reporting the server unreachable ([isGatewayUnreachable]) is a NETWORK failure, like a timeout: the server is down
 * behind its reverse proxy, so the offline library and the recovery loops apply. Other 5xx stay SERVER.
 */
internal fun httpError(status: Int): SourceException = when {
    isGatewayUnreachable(status) -> SourceException(
        "Server non raggiungibile tramite il proxy (HTTP $status): riprova più tardi",
        Reason.NETWORK,
    )
    else -> httpErrorOther(status)
}

private fun httpErrorOther(status: Int): SourceException = when (status) {
    401, 403 -> SourceException("Accesso negato dal server (HTTP $status): controlla le credenziali", Reason.AUTH)
    404 -> SourceException(
        "Nessun server Subsonic a questo indirizzo (HTTP 404): controlla l'URL",
        Reason.SERVER,
    )
    in 500..599 -> SourceException("Il server ha un problema (HTTP $status): riprova più tardi", Reason.SERVER)
    else -> SourceException("Risposta inattesa dal server (HTTP $status)", Reason.SERVER)
}

/** Maps a transport failure (DNS, refused connection, timeout, TLS...) to a [SourceException] NETWORK. */
internal fun networkError(cause: IOException): SourceException {
    val message = when (cause) {
        is UnknownHostException -> "Server non trovato: controlla l'indirizzo e la connessione"
        is SocketTimeoutException -> "Il server non risponde (tempo scaduto)"
        is ConnectException -> "Impossibile connettersi al server: è acceso e raggiungibile?"
        is SSLException -> "Errore nella connessione sicura (HTTPS) con il server"
        else -> "Errore di rete: impossibile contattare il server"
    }
    return SourceException(message, Reason.NETWORK, cause)
}

/** The body is not a Subsonic JSON document: wrong URL, a web page, or a captive portal login page. */
internal fun notSubsonicError(cause: Throwable? = null): SourceException = SourceException(
    "Risposta non valida: l'indirizzo non sembra un server Subsonic/Navidrome " +
        "(URL errato o pagina di accesso della rete?)",
    Reason.PARSE,
    cause,
)

/** A Subsonic document whose content is missing or malformed. */
internal fun malformedError(cause: Throwable? = null): SourceException =
    SourceException("Risposta del server incompleta o non valida", Reason.PARSE, cause)

/**
 * Converts anything thrown while performing a request into a [SourceException]. Errors (OOM etc.) and
 * unrecognized throwables are rethrown untouched.
 */
internal fun Throwable.toSourceException(): SourceException = when (this) {
    is SourceException -> this
    is IOException -> networkError(this)
    is JSONException -> malformedError(this)
    is RuntimeException -> SourceException("Errore imprevisto durante la richiesta al server", Reason.UNKNOWN, this)
    else -> throw this
}

private fun withDetail(message: String, code: Int, detail: String): String =
    if (detail.isEmpty()) "$message (codice $code)" else "$message (codice $code): $detail"
