package dev.lattice.edge

import android.app.Application
import dev.lattice.edge.chat.ChatRepository
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.SecretKey
import dev.lattice.edge.data.SecretStore
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.download.ModelImporter
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.engine.NanoEngine
import dev.lattice.edge.engine.OwuiConfig
import dev.lattice.edge.engine.OwuiEngine
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.net.AndroidNetworkMonitor
import dev.lattice.edge.router.Router
import dev.lattice.edge.tools.AndroidToolRunner
import dev.lattice.edge.tools.ConfirmationBroker
import dev.lattice.edge.tools.GemmaToolSet
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/** Manual dependency graph; one instance per process (see [LatticeApp]). */
class AppGraph(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db = AppDatabase.build(app)
    val settings = SettingsRepository(app)
    val secrets = SecretStore(app)
    val broker = ConfirmationBroker()
    val toolRunner = AndroidToolRunner(app, db.noteDao(), broker)

    val nano = NanoEngine()
    val gemma = GemmaEngine(app, settings, GemmaToolSet(toolRunner))
    @Volatile private var sendPhoneToolsCached = false
    @Volatile private var currentSessionIdCached = 0L

    init {
        settings.flow.onEach {
            sendPhoneToolsCached = it.sendPhoneToolsToOwui
            currentSessionIdCached = it.currentSessionId
        }.launchIn(appScope)
    }

    val owui = OwuiEngine(
        configProvider = ::owuiConfig,
        toolRunner = toolRunner,
        sendPhoneToolsToOwui = { sendPhoneToolsCached },
        sessionIdProvider = { currentSessionIdCached.takeIf { it > 0L }?.toString() ?: "default" },
    )

    val network = AndroidNetworkMonitor(app)
    val router = Router(
        engines = mapOf(EngineId.NANO to nano, EngineId.GEMMA to gemma, EngineId.OWUI to owui),
        network = network,
        tools = LocalTools.specs,
    )
    val chat = ChatRepository(db.messageDao(), db.sessionDao(), router, settings)
    val importer = ModelImporter(app, gemma, appScope)

    suspend fun owuiConfig(): OwuiConfig {
        val s = settings.snapshot()
        return OwuiConfig(
            baseUrl = s.owuiBaseUrl.trim(),
            cfClientId = secrets.get(SecretKey.CF_CLIENT_ID),
            cfClientSecret = secrets.get(SecretKey.CF_CLIENT_SECRET),
            apiKey = secrets.get(SecretKey.OWUI_API_KEY),
            model = s.owuiModel,
        )
    }
}
