package dev.carlink.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.service.media.MediaBrowserService

/** Optional media-browser connection when the installed app authorizes this launcher. */
internal class YandexMediaConnection(private val context: Context) {
    private var browser: MediaBrowser? = null
    var controller: MediaController? = null
        private set
    private var generation = 0
    var queueItems: List<MediaBrowser.MediaItem> = emptyList()
        private set
    private var queueParent: String? = null
    var playlists: List<MediaBrowser.MediaItem> = emptyList()
        private set
    var wave: MediaBrowser.MediaItem? = null
        private set
    private var playlistParent: String? = null

    private fun normalized(value: String) = value.trim().lowercase(java.util.Locale.ROOT)
        .replace('_', ' ').replace('-', ' ')

    private fun observeLibrary(candidate: MediaBrowser, token: Int, children: List<MediaBrowser.MediaItem>) {
        fun valid() = generation == token && browser === candidate
        fun names(item: MediaBrowser.MediaItem) = listOf(
            normalized(item.mediaId.orEmpty()), normalized(item.description.title?.toString().orEmpty()))
        wave = children.firstOrNull { it.isPlayable && names(it).any { name ->
            name in setOf("моя волна", "my wave", "mywave")
        } }
        val parent = children.firstOrNull { it.isBrowsable && names(it).any { name ->
            name in setOf("playlists", "my playlists", "плейлисты", "мои плейлисты")
        } }?.mediaId
        if (parent == playlistParent) return
        playlistParent?.let { runCatching { candidate.unsubscribe(it) } }
        playlistParent = parent
        playlists = emptyList()
        if (!parent.isNullOrBlank()) runCatching {
            candidate.subscribe(parent, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                    if (valid() && playlistParent == parentId)
                        playlists = children.filter { it.isPlayable || it.isBrowsable }
                }
                override fun onError(parentId: String) {
                    if (valid() && playlistParent == parentId) playlists = emptyList()
                }
            })
        }
    }

    fun openPlaylist(id: String, callback: (List<MediaBrowser.MediaItem>) -> Unit) {
        val candidate = browser ?: return
        val token = generation
        if (!candidate.isConnected || playlists.none { it.mediaId == id && it.isBrowsable }) return
        runCatching {
            candidate.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                    if (generation == token && browser === candidate) callback(children.filter { it.isPlayable })
                    runCatching { candidate.unsubscribe(parentId, this) }
                }
                override fun onError(parentId: String) {
                    if (generation == token && browser === candidate) callback(emptyList())
                    runCatching { candidate.unsubscribe(parentId, this) }
                }
            })
        }
    }

    private fun isQueue(value: String): Boolean {
        val normalized = value.trim().lowercase(java.util.Locale.ROOT)
            .replace('_', ' ').replace('-', ' ')
        return normalized in setOf("queue", "play queue", "playback queue", "current queue",
            "now playing queue", "очередь", "очередь треков", "очередь воспроизведения")
    }

    private fun observeQueue(candidate: MediaBrowser, token: Int) {
        fun valid() = generation == token && browser === candidate
        fun subscribeQueue(parent: String) {
            if (!valid() || queueParent == parent) return
            queueParent?.let { runCatching { candidate.unsubscribe(it) } }
            queueParent = parent
            queueItems = emptyList()
            runCatching {
                candidate.subscribe(parent, object : MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                        if (valid() && queueParent == parentId)
                            queueItems = children.filter { it.isPlayable }
                    }

                    override fun onError(parentId: String) {
                        if (valid() && queueParent == parentId) queueItems = emptyList()
                    }
                })
            }
        }
        runCatching {
            val root = candidate.root
            if (isQueue(root)) {
                subscribeQueue(root)
            } else {
                candidate.subscribe(root, object : MediaBrowser.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                        if (!valid()) return
                        observeLibrary(candidate, token, children)
                        val queue = children.firstOrNull {
                            it.isBrowsable && (isQueue(it.mediaId.orEmpty()) ||
                                isQueue(it.description.title?.toString().orEmpty()))
                        }
                        val queueId = queue?.mediaId
                        if (!queueId.isNullOrBlank()) {
                            subscribeQueue(queueId)
                        } else {
                            queueParent?.let { runCatching { candidate.unsubscribe(it) } }
                            queueParent = null
                            queueItems = emptyList()
                        }
                    }

                    override fun onError(parentId: String) {
                        if (!valid()) return
                        queueParent?.let { runCatching { candidate.unsubscribe(it) } }
                        queueParent = null
                        queueItems = emptyList()
                    }
                })
            }
        }
    }

    private fun clearQueue() {
        queueItems = emptyList()
        queueParent = null
        playlists = emptyList()
        wave = null
        playlistParent = null
    }

    fun connect() {
        if (browser != null) return
        val services = context.packageManager.queryIntentServices(
            Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(MusicAccess.MUSIC), 0
        ).mapNotNull { result ->
            result.serviceInfo?.takeIf { it.exported && it.enabled }?.let { ComponentName(it.packageName, it.name) }
        }.distinct()
        val token = ++generation
        connectNext(services.iterator(), token)
    }

    private fun connectNext(remaining: Iterator<ComponentName>, token: Int) {
        if (generation != token || !remaining.hasNext()) return
        val component = remaining.next()
        lateinit var candidate: MediaBrowser
        val callback = object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                if (generation != token) return
                controller = runCatching { MediaController(context, candidate.sessionToken) }.getOrNull()
                clearQueue()
                observeQueue(candidate, token)
            }

            override fun onConnectionFailed() {
                if (generation != token) return
                browser = null
                controller = null
                clearQueue()
                runCatching { candidate.disconnect() }
                connectNext(remaining, token)
            }

            override fun onConnectionSuspended() {
                if (generation != token) return
                controller = null
                clearQueue()
            }
        }
        try {
            candidate = MediaBrowser(context, component, callback, null)
            browser = candidate
            candidate.connect()
        } catch (_: Exception) {
            browser = null
            connectNext(remaining, token)
        }
    }

    fun close() {
        generation++
        controller = null
        clearQueue()
        runCatching { browser?.disconnect() }
        browser = null
    }
}
