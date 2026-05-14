import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

const val TOTAL_USERS = 500

val users = CopyOnWriteArrayList<User>()
val totalSent = AtomicLong(0)
val delivered = AtomicLong(0)
val msgId = AtomicLong(0)
@Volatile var active = false

val names = listOf("Ana", "Luis", "Sofía", "Mateo", "Sebas", "Dani", "Valeria", "Nico")
val texts = listOf("Hola", "¿Estás ahí?", "Mensaje recibido", "Listo", "Confirmado", "En camino")

val simScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

data class Message(
    val id: Long, val from: String, val to: String, val text: String,
    var status: String, var time: String = LocalTime.now().withNano(0).toString()
)

class User(val id: Int, val name: String) {
    val inbox = Channel<Message>(100)
    val messages = CopyOnWriteArrayList<Message>()
    val sent = AtomicLong(0)
    val received = AtomicLong(0)
}

fun startSimulation() {
    if (active) return
    active = true
    users.clear()
    totalSent.set(0)
    delivered.set(0)
    msgId.set(0)

    simScope.launch {
        for (i in 0 until TOTAL_USERS) {
            if (!active) break
            val u = User(i, "${names[i % names.size]}_$i")
            users.add(u)

            launch { receiver(u) }
            launch { sender(u) }
            delay(15)
        }
    }
}

fun stopSimulation() {
    active = false
    simScope.coroutineContext.cancelChildren()
    users.clear()
    System.gc()
}

suspend fun receiver(u: User) {
    while (active) {
        try {
            val msg = withTimeoutOrNull(300) { u.inbox.receive() }
            if (msg != null) {
                msg.status = "ENTREGADO"
                msg.time = LocalTime.now().withNano(0).toString()

                u.messages.add(0, msg)
                if (u.messages.size > 50) u.messages.removeLast()

                u.received.incrementAndGet()
                delivered.incrementAndGet()
            }
        } catch (e: Exception) {}
    }
}

suspend fun sender(u: User) {
    while (active) {
        try {
            delay((500..2100).random().toLong())
            if (users.size < 2) continue
            val to = users.random()
            if (to.id == u.id) continue

            val msg = Message(
                msgId.incrementAndGet(), u.name, to.name, texts.random(), "ENVIADO"
            )

            val result = to.inbox.trySend(msg)
            if (result.isSuccess) {
                u.sent.incrementAndGet()
                totalSent.incrementAndGet()
            }
        } catch (e: Exception) {}
    }
}

fun getRealRAMMB(): Double {
    return try {
        val pid = ProcessHandle.current().pid()
        val p = ProcessBuilder("powershell", "-Command", "[math]::Round((Get-Process -Id $pid).WorkingSet64/1MB,2)").start()
        p.inputStream.bufferedReader().readLine()?.trim()?.replace(",", ".")?.toDouble() ?: -1.0
    } catch (e: Exception) { -1.0 }
}

fun getJavaThreads(): Int = Thread.activeCount()

fun String.escape() = this.replace("\\", "\\\\").replace("\"", "\\\"")

fun getMetricsJson(): String {
    val usersJson = users.joinToString(",", "[", "]") { u ->
        """{"id":${u.id},"name":"${u.name.escape()}","sent":${u.sent.get()},"received":${u.received.get()}}"""
    }
    return """
        {"active": $active, "threads": ${getJavaThreads()}, "realRAMMB": ${getRealRAMMB()},
        "users": $usersJson, "totalUsers": $TOTAL_USERS, "totalSent": ${totalSent.get()}, "delivered": ${delivered.get()}}
    """.trimIndent()
}

fun getInboxJson(id: Int): String {
    val u = users.find { it.id == id } ?: return "[]"
    return u.messages.joinToString(",", "[", "]") { m ->
        """{"id":${m.id},"from":"${m.from.escape()}","to":"${m.to.escape()}","text":"${m.text.escape()}","status":"${m.status.escape()}","time":"${m.time.escape()}"}"""
    }
}

fun main() {
    val server = HttpServer.create(InetSocketAddress(8082), 0)

    server.createContext("/api/start") { e ->
        startSimulation()
        e.responseHeaders.add("Content-Type", "text/plain; charset=UTF-8")
        e.sendResponseHeaders(200, 2)
        e.responseBody.use { it.write("ok".toByteArray()) }
    }

    server.createContext("/api/stop") { e ->
        stopSimulation()
        e.responseHeaders.add("Content-Type", "text/plain; charset=UTF-8")
        e.sendResponseHeaders(200, 2)
        e.responseBody.use { it.write("ok".toByteArray()) }
    }

    server.createContext("/api/metrics") { e ->
        val json = getMetricsJson().toByteArray(Charsets.UTF_8)
        e.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
        e.sendResponseHeaders(200, json.size.toLong())
        e.responseBody.use { it.write(json) }
    }

    server.createContext("/api/inbox") { e ->
        val query = e.requestURI.query ?: ""
        val id = if (query.startsWith("id=")) query.removePrefix("id=").toIntOrNull() ?: 0 else 0
        val json = getInboxJson(id).toByteArray(Charsets.UTF_8)
        e.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
        e.sendResponseHeaders(200, json.size.toLong())
        e.responseBody.use { it.write(json) }
    }

    server.createContext("/") { e ->
        val file = File("public/index.html")
        if (!file.exists()) {
            val msg = "No existe public/index.html".toByteArray()
            e.responseHeaders.add("Content-Type", "text/plain; charset=UTF-8")
            e.sendResponseHeaders(404, msg.size.toLong())
            e.responseBody.use { it.write(msg) }
            return@createContext
        }
        val html = Files.readAllBytes(file.toPath())
        e.responseHeaders.add("Content-Type", "text/html; charset=UTF-8")
        e.sendResponseHeaders(200, html.size.toLong())
        e.responseBody.use { it.write(html) }
    }

    server.start()
    println("Demo Kotlin disponible en:")
    println("http://localhost:8082")
}