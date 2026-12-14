package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Success
import enterprises.legitimate.rabbitears.api.models.ActiveOccasion
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.FavoriteKind
import enterprises.legitimate.rabbitears.api.models.FolderInput
import enterprises.legitimate.rabbitears.api.models.HomeRow
import enterprises.legitimate.rabbitears.api.models.HomeRowKind
import enterprises.legitimate.rabbitears.api.models.HomeRowSetting
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.LibraryInput
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.Platform
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryInput
import enterprises.legitimate.rabbitears.api.models.PlaylistKind
import enterprises.legitimate.rabbitears.api.models.SetupRequest
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.StationProgram
import enterprises.legitimate.rabbitears.api.models.UpNext
import enterprises.legitimate.rabbitears.api.models.WatchStateInput
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A real server at openapi.yaml's version: scripts/downloads-e2e.sh starts one and sets
 * RABBIT_EARS_E2E to its address. A fresh sign-in fills the replica, and what the server ships is
 * what this build reads.
 */
class SyncEndToEndTest {
    private val base = System.getenv("RABBIT_EARS_E2E")

    @Test
    fun aFreshSignInFillsTheReplicaWithWhatThisBuildReads() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-replica").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e replica", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            // A device at Who's watching is locked, and the server syncs none.
            app.choose(app.profiles.first { it.id == app.me!!.account.id })
            waitOutTheLockedPass(session)
            session.engine.catchUp()

            assertFalse("the snapshot is in", session.replica.isEmpty)
            assertFalse(session.engine.unsupported)
            val me = app.me!!
            val held =
                session.replica.read { db ->
                    db.rows("SELECT id FROM account WHERE id = ?", Uid.bytes(me.account.id)) {
                        Uid.text(it.getBlob(0))
                    }
                }
            assertEquals("the household's adult is in it", listOf(me.account.id), held)
            val synced =
                session.replica.read { db ->
                    db.rows("SELECT s.version = m.version FROM sync_state s, replica_meta m") {
                        it.getLong(0)
                    }
                }
            assertEquals("caught up from the snapshot's version", listOf(1L), synced)
            assertFalse("it holds every table, view and column", session.replica.dropOutdated())

            val served = app.api!!.call { sync.getSyncSnapshot(1) }
            val declared =
                ReplicaFixture.driver.open(served.path).use { db ->
                    db.rows(
                        "SELECT m.name, p.name FROM sqlite_master m, pragma_table_info(m.name) p " +
                            "WHERE m.type IN ('table', 'view')",
                    ) {
                        it.getText(0) to it.getText(1)
                    }
                }
            served.delete()
            assertEquals(
                "the server ships what ReplicaShipped says; run scripts/replica-schema.sh",
                Replica.shipped,
                declared.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() },
            )
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A mark made with the server out of reach waits in the queue, goes once it is back, and the
     * replica ends with the server's row, not the guess it applied.
     */
    @Test
    fun anActionQueuedOfflineReplaysOnReconnectAndTheReplicaTakesTheServersRow() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        var offline = false
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (offline) throw IOException("offline")
                    chain.proceed(chain.request())
                }
                .build()
        val directory = Files.createTempDirectory("e2e-queue").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e queue", http, replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            val movie = DownloadsEndToEndTest().scannedMovie(app.api!!)
            // A play by another test may have left a state; none is found otherwise.
            runCatching {
                app.api!!.call { profiles.deleteWatchState(profileId = profile, itemId = movie) }
            }
            waitOutTheLockedPass(session)
            session.engine.catchUp()

            offline = true
            session.queue.putWatchState(
                false,
                positionMs = 61_000,
                item = movie,
                profileId = profile,
            )
            assertEquals(ActionQueue.Flush.Offline, session.queue.flush())
            assertEquals("it waits", listOf(1L), count(session, "queue.action"))
            // Only the server's row can put this right.
            session.replica.write { it.execute("UPDATE watch_state SET position_ms = 1") }

            offline = false
            session.engine.catchUp()

            assertEquals("it went", listOf(0L), count(session, "queue.action"))
            val served =
                app.api!!.call { profiles.getWatchState(profileId = profile, itemId = movie) }
            val held =
                session.replica.read { db ->
                    db.rows(
                        "SELECT position_ms, watched, play_count, changed_at, edition_id " +
                            "FROM watch_state WHERE account_id = ? AND item_id = ?",
                        Uid.bytes(profile),
                        Uid.bytes(movie),
                    ) {
                        listOf(
                            it.getLong(0),
                            it.getLong(1) == 1L,
                            it.getLong(2).toInt(),
                            it.getLong(3),
                            if (it.isNull(4)) null else Uid.text(it.getBlob(4)),
                        )
                    }
                }
            assertEquals(61_000L, served.positionMs)
            assertEquals(
                listOf(
                    listOf(
                        served.positionMs,
                        served.watched,
                        served.playCount,
                        served.changedAt.toInstant().toEpochMilli(),
                        served.editionId,
                    ),
                ),
                held,
            )
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * An audience set and cleared through the queue is the server's, and the replica's after it.
     */
    @Test
    fun anAudienceMarkedThroughTheQueueIsTheServersAndTheReplicasRow() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-audience").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e audience", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            waitOutTheLockedPass(session)
            val held = suspend {
                session.replica.read { db ->
                    db.rows("SELECT audience FROM item WHERE id = ?", Uid.bytes(movie)) {
                        if (it.isNull(0)) null else it.getText(0)
                    }
                }
            }
            for (audience in listOf(Audience.everyone, null)) {
                session.queue.setAudience(audience, movie, profile)
                assertEquals(ActionQueue.Flush.Done, session.queue.flush())
                session.engine.catchUp()
                assertEquals(audience, api.call { items.getItem(movie) }.audience)
                assertEquals(listOf(audience?.value), held())
            }
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** The catalog read from the replica holds the titles the server lists to the same profile. */
    @Test
    fun theCatalogReadFromTheReplicaIsWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-catalog").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e catalog", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.profiles.first { it.id == app.me!!.account.id }
            app.choose(profile)
            waitOutTheLockedPass(session)
            session.engine.catchUp()
            val api = app.api!!
            DownloadsEndToEndTest().scannedMovie(api)
            session.engine.catchUp()

            val model =
                CatalogModel(
                    api,
                    session.replica,
                    session.queue,
                    profile.id,
                    hideKidsContent = profile.hideKidsContent == true,
                )
            model.load()

            assertNull(model.error)
            val c = model.catalog
            val shows = c.grid(ItemKind.show)
            val read =
                mapOf(
                    ItemKind.movie to c.grid(ItemKind.movie),
                    ItemKind.show to shows,
                    ItemKind.season to shows.flatMap { c.seasons(it.id) },
                    ItemKind.episode to shows.flatMap { c.episodes(it.id) },
                )
            assertTrue(
                "a catalog with nothing in it agrees with any server",
                read.getValue(ItemKind.movie).isNotEmpty(),
            )
            for ((kind, held) in read) {
                val listed = pages { offset ->
                    api.call {
                            items.listItems(
                                kind = kind,
                                limit = Paging.PAGE,
                                offset = offset ?: 0,
                            )
                        }
                        .let { it.items to it.nextOffset }
                }
                assertEquals(
                    "$kind",
                    listed.map(::shown).sortedBy { it.id },
                    held.sortedBy { it.id },
                )
            }
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A playlist made and filled through the queue reads from the replica as the server lists it to
     * the same profile, with its entries and play order.
     */
    @Test
    fun playlistsReadFromTheReplicaAreWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-playlists").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e playlists", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            session.engine.catchUp()

            val model = PlaylistsModel(api, session.replica, session.queue, profile)
            model.load()
            val made = model.create("e2e ${System.nanoTime()}", PlaylistKind.movies)!!
            if (!model.add(movie, made.id)) model.add(movie, made.id, model.editions.first().id)
            assertNull(model.error)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            session.engine.catchUp()
            model.load()

            val listed = pages { offset ->
                api.call { playlists.listPlaylists(profileId = profile, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(listed.sortedBy { it.id }, model.playlists.sortedBy { it.id })
            val entries = pages { offset ->
                api.call {
                        playlists.listPlaylistEntries(
                            profileId = profile,
                            playlistId = made.id,
                            offset = offset ?: 0,
                        )
                    }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(
                entries.map { it.copy(item = it.item?.let(::shown), show = it.show?.let(::shown)) },
                model.entries(made.id),
            )
            val order = pages { offset ->
                api.call {
                        playlists.listPlaylistPlayOrder(
                            profileId = profile,
                            playlistId = made.id,
                            offset = offset ?: 0,
                        )
                    }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(
                order.map { it.copy(item = it.item?.let(::shown), show = it.show?.let(::shown)) },
                model.playOrder(made.id),
            )

            assertTrue(model.delete(model.playlists.first { it.id == made.id }))
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** A star made through the queue reads from the replica as the server lists the favorites. */
    @Test
    fun favoritesReadFromTheReplicaAreWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-favorites").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e favorites", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            session.engine.catchUp()

            val model = FavoritesModel(session.replica, session.queue, profile)
            model.set(movie, true)
            assertNull(model.error)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            session.engine.catchUp()
            model.load()

            val listed = pages { offset ->
                api.call { profiles.listFavorites(profileId = profile, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertTrue(listed.any { it.itemId == movie })
            for (kind in
                FavoriteKind.entries.filter {
                    it != FavoriteKind.unknown_default_open_api
                }) assertEquals(
                "$kind",
                listed.filter { it.kind == kind }.map { it.itemId },
                model.of(kind),
            )

            model.set(movie, false)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** A request sent from the Friends screen reads from the replica as the server lists it. */
    @Test
    fun friendsReadFromTheReplicaAreWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-friends").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e friends", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            session.engine.catchUp()
            val api = app.api!!

            val model =
                FriendsModel(api, session.replica, session.queue, session.engine, profile, true)
            assertNull(model.send("e2e-${System.nanoTime()}@example.test"))
            model.load()

            val requests = api.call { profiles.listFriendRequests() }
            assertTrue(requests.outgoing.isNotEmpty())
            assertEquals(requests.outgoing, model.sent)
            assertEquals(requests.incoming, model.received)
            val listed = pages { offset ->
                api.call { profiles.listFriends(offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(listed.map { it.id to it.name }, model.friends.map { it.id to it.name })

            for (request in model.sent) model.withdraw(request)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** An offer sent from the Friends screen reads from the replica as the server lists it. */
    @Test
    fun offersReadFromTheReplicaAreWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-offers").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e offers", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            session.engine.catchUp()
            val api = app.api!!

            val model =
                FriendsModel(api, session.replica, session.queue, session.engine, profile, true)
            model.load()
            assertTrue("the adult may offer themself", model.offerable.any { it.id == profile })
            assertNull(
                model.offer(model.offerable.first(), "e2e-${System.nanoTime()}@example.test"),
            )
            model.load()

            val offers = api.call { profiles.listProfileOffers() }
            assertTrue(offers.outgoing.isNotEmpty())
            assertEquals(offers.outgoing, model.offersSent)
            assertEquals(offers.incoming, model.offersReceived)

            for (offer in model.offersSent) model.withdrawOffer(offer)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            assertTrue(api.call { profiles.listProfileOffers() }.outgoing.isEmpty())
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A station made through the queue, given the scanned movie and scheduled by the server, reads
     * from the replica as the server lists it to the same profile, with its day's schedule.
     */
    @Test
    fun theStationsReadFromTheReplicaAreWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-stations").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e stations", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            session.engine.catchUp()
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            val model = StationsModel(api, session.replica, session.queue, profile)
            val made = model.create("E2E Station", PlaylistKind.movies)!!
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            api.call {
                playlists.addPlaylistEntry(
                    profileId = profile,
                    playlistId = made.playlistId,
                    playlistEntryInput = PlaylistEntryInput(itemId = movie),
                )
            }
            api.call { stations.rescheduleStation(made.id) }
            session.engine.catchUp()

            model.load()
            assertNull(model.error)
            val listed = pages { offset ->
                api.call { stations.listStations(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            val next = listed.single { it.id == made.id }.onAir.next
            assertNotNull("the made station has programs", next)
            assertEquals(listed.map(::station), model.stations.map(::station))
            // A movie station starts on the hour, so late in the evening its first is tomorrow's.
            val day = next!!.startsAt.atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()
            val schedule = pages { offset ->
                api.call {
                        stations.listStationSchedule(
                            stationId = made.id,
                            date = day,
                            limit = 200,
                            offset = offset ?: 0,
                        )
                    }
                    .let { it.items to it.nextOffset }
            }
            assertTrue(schedule.isNotEmpty())
            assertEquals(schedule.map(::program), model.schedule(made.id, day)?.map(::program))
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * The occasions in season today and each occasion's members read from the replica as the server
     * answers them to the same profile.
     */
    @Test
    fun theOccasionsReadFromTheReplicaAreWhatTheServerAnswers() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-occasions").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e occasions", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            session.engine.catchUp()
            val api = app.api!!
            DownloadsEndToEndTest().scannedMovie(api)
            session.engine.catchUp()

            val today = LocalDate.now()
            val model = OccasionsModel(session.replica, profile) { today }
            val active =
                api.call { profiles.listActiveOccasions(profileId = profile, date = today) }.items
            val held = session.replica.read { OccasionsModel.active(today, profile, it) }
            assertEquals(active.map(::occasion), held.map(::occasion))

            val occasions = pages { offset ->
                api.call { items.listOccasions(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertTrue("the server seeds its occasions", occasions.isNotEmpty())
            for (occasion in occasions) {
                val members = pages { offset ->
                    api.call {
                            items.listItems(
                                occasionId = occasion.id,
                                limit = 200,
                                offset = offset ?: 0,
                            )
                        }
                        .let { it.items to it.nextOffset }
                }
                assertEquals(
                    occasion.name,
                    members.map { it.id },
                    model.members(occasion.id)?.map { it.id },
                )
            }
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** The music read from the replica is what the server lists to the same profile. */
    @Test
    fun theMusicReadFromTheReplicaIsWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-music").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e music", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val album = DownloadsEndToEndTest().scannedAlbum(api)
            session.engine.catchUp()

            val model = MusicModel(api, session.replica, profile)
            model.loadAlbums()
            model.loadArtists()
            model.loadSongs()
            assertNull(model.error)
            assertTrue("the scanned album is in it", model.albums!!.any { it.id == album })
            val albums = pages { offset ->
                api.call { music.listMusicAlbums(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(albums, model.albums)
            val artists = pages { offset ->
                api.call { music.listMusicArtists(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(artists, model.artists)
            val songs = pages { offset ->
                api.call { music.listMusicSongs(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(songs, model.songs)
            val tracks = pages { offset ->
                api.call {
                        music.listMusicSongs(albumId = album, limit = 200, offset = offset ?: 0)
                    }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(tracks, model.album(album)?.songs)
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * The channels and videos read from the replica are what the server lists to the same profile.
     */
    @Test
    fun theYouTubeReadFromTheReplicaIsWhatTheServerLists() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-youtube").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e youtube", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            scannedChannels(api)
            session.engine.catchUp()

            val model = YouTubeModel(api, session.replica, session.queue, profile)
            model.loadChannels()
            assertNull(model.error)
            val channels = pages { offset ->
                api.call { youtube.listYouTubeChannels(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertTrue("the fixtures' channels are in it", channels.size >= 2)
            // forKids is deprecated; this build reads audience alone.
            assertEquals(channels.map { it.copy(forKids = null) }, model.channels)
            for (sort in VideoSort.entries) {
                val videos = pages { offset ->
                    api.call {
                            youtube.listYouTubeVideos(
                                sort = sort.api,
                                limit = 200,
                                offset = offset ?: 0,
                            )
                        }
                        .let { it.items to it.nextOffset }
                }
                assertEquals("$sort", videos, model.videos(sort))
            }
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /** Search over the replica finds what the server's search answers the same profile. */
    @Test
    fun theSearchOfTheReplicaIsWhatTheServerAnswers() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-search").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e search", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            withArt(api, DownloadsEndToEndTest().scannedMovie(api))
            DownloadsEndToEndTest().scannedAlbum(api)
            scannedChannels(api)
            session.engine.catchUp()

            val model = CatalogModel(api, session.replica, session.queue, profile)
            for (query in listOf("the", "light", "gear", "bench", "toy")) {
                val served = api.call { items.search(q = query, limit = CatalogModel.SEARCH_LIMIT) }
                assertFalse("$query finds something", served.isEmpty)
                assertEquals(
                    query,
                    served.copy(
                        movies = served.movies.map(::shown),
                        shows = served.shows.map(::shown),
                        episodes = served.episodes.map(::shown),
                        channels = served.channels.map { it.copy(forKids = null) },
                    ),
                    model.search(query),
                )
            }
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * The collections, a collection's movies and a film's related rows read from the replica are
     * what the server answers the same profile.
     */
    @Test
    fun theCollectionsReadFromTheReplicaAreWhatTheServerAnswers() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-collections").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e collections", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            withArt(api, movie)
            session.engine.catchUp()

            val model = CollectionsModel(session.replica, profile)
            model.load()
            assertNull(model.error)
            val listed = pages { offset ->
                api.call { collections.listCollections(offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            assertEquals(listed, model.collections)
            for (collection in listed) {
                val movies = pages { offset ->
                    api.call {
                            collections.listCollectionMovies(
                                collectionId = collection.id,
                                offset = offset ?: 0,
                            )
                        }
                        .let { it.items to it.nextOffset }
                }
                assertEquals(collection.name, movies.map(::shown), model.movies(collection.id))
            }
            assertEquals(
                api.call { items.getItem(movie) }.collections.orEmpty(),
                model.ofMovie(movie),
            )
            val related = api.call { items.getItemRelated(movie) }
            assertEquals(
                related.copy(
                    collections =
                        related.collections.map { c -> c.copy(items = c.items.map(::shown)) },
                    previous = related.previous?.let(::shown),
                    next = related.next?.let(::shown),
                ),
                CatalogModel(api, session.replica, session.queue, profile).related(movie),
            )
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * Waits for the art a scan names for [movie] a moment after its file, which a replica holds.
     */
    private suspend fun withArt(api: Api, movie: String) {
        repeat(DownloadsEndToEndTest.SCAN_TRIES) {
            val item = api.call { items.getItem(movie) }
            if (item.posterUrl != null && item.backdropUrl != null) return
            delay(1_000)
        }
        error("the film's art was never named")
    }

    /** Up next read from the replica is what the server answers the same profile for each title. */
    @Test
    fun theUpNextReadFromTheReplicaIsWhatTheServerAnswers() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        val directory = Files.createTempDirectory("e2e-up-next").toFile()
        try {
            val app = AppModel(MemoryCredentialStore(), "e2e up next", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            scannedChannels(api)
            session.engine.catchUp()

            val videos = pages { offset ->
                api.call { youtube.listYouTubeVideos(limit = 200, offset = offset ?: 0) }
                    .let { it.items to it.nextOffset }
            }
            val titles = videos.map { it.id } + movie
            var followed = 0
            for (id in titles) {
                val answer = api.call {
                    profiles.getUpNextWithHttpInfo(
                        profileId = profile,
                        itemId = id,
                        playlistId = null,
                        collectionId = null,
                        index = null,
                    )
                }
                val served =
                    ((answer as? Success<*>)?.data as? UpNext)?.let {
                        UpNextPlay(it.title, it.itemId, null, it.editionId)
                    }
                if (served != null) followed++
                assertEquals(id, served, upNext(session.replica, profile, id, null))
            }
            assertTrue("some video has one after it", followed > 0)
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * Home's rows are the server's answer to the same profile, a title in progress among them, and
     * stand as kept with the server gone.
     */
    @Test
    fun homeIsTheServersAnswerAndStandsWithTheServerGone() = runBlocking {
        assumeTrue("needs scripts/downloads-e2e.sh", base != null)
        setUp()
        var offline = false
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (offline) throw IOException("offline")
                    chain.proceed(chain.request())
                }
                .build()
        val directory = Files.createTempDirectory("e2e-home").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "e2e home", http, replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, DownloadsEndToEndTest.EMAIL, DownloadsEndToEndTest.PASSWORD)
            val session = app.sync!!
            val profile = app.me!!.account.id
            app.choose(app.profiles.first { it.id == profile })
            waitOutTheLockedPass(session)
            val api = app.api!!
            val movie = DownloadsEndToEndTest().scannedMovie(api)
            scannedChannels(api)
            api.call {
                profiles.putWatchState(
                    profileId = profile,
                    itemId = movie,
                    watchStateInput = WatchStateInput(watched = false, positionMs = 10_000),
                )
            }
            session.engine.catchUp()

            val today = LocalDate.now()
            val model = HomeModel(api, session.replica, profile) { today }
            model.load()
            val served = api.call { profiles.getHome(profileId = profile, date = today) }.rows
            fun HomeRow.ids() = propertyEntries.map {
                it.item?.id ?: it.video?.id ?: it.station?.id
            }
            assertEquals(served.map { it.kind to it.ids() }, model.rows.map { it.kind to it.ids() })
            assertEquals(
                served.map { row -> row.propertyEntries.map { it.watchState?.positionMs } },
                model.rows.map { row -> row.propertyEntries.map { it.watchState?.positionMs } },
            )
            val resuming = model.rows.first { it.kind == HomeRowKind.continue_watching }
            assertEquals(movie, resuming.propertyEntries.first().item?.id)
            assertTrue(model.rows.any { it.kind == HomeRowKind.new_videos })

            offline = true
            val next = HomeModel(api, session.replica, profile) { today }
            next.load()
            assertEquals(model.rows, next.rows)
            offline = false

            // Rows set through the queue, as the profile's Preferences sets them.
            val set =
                HomeRowSetting.Kind.entries
                    .filter { it != HomeRowSetting.Kind.unknown_default_open_api }
                    .map { HomeRowSetting(it, it != HomeRowSetting.Kind.recently_added) }
                    .let { it.takeLast(1) + it.dropLast(1) }
            session.queue.setHomeRows(set, profile)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            assertEquals(set, api.call { auth.getMe() }.account.homeRows)
            val arranged = api.call { profiles.getHome(profileId = profile, date = today) }.rows
            assertEquals(
                listOf(HomeRowKind.continue_watching, HomeRowKind.new_videos),
                arranged.map { it.kind }.distinct().take(2),
            )
            assertTrue(arranged.none { it.kind == HomeRowKind.recently_added })
            session.engine.catchUp()
            model.load()
            assertEquals(
                arranged.map { it.kind to it.ids() },
                model.rows.map { it.kind to it.ids() },
            )
            session.queue.setHomeRows(emptyList(), profile)
            assertEquals(ActionQueue.Flush.Done, session.queue.flush())
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A YouTube library over the fixtures, once its scan has finished with both channels' videos.
     */
    private suspend fun scannedChannels(api: Api) {
        if (api.call { libraries.listLibraries() }.items.none { it.kind == LibraryKind.youtube }) {
            val library = api.call {
                libraries.createLibrary(LibraryInput("YouTube", LibraryKind.youtube))
            }
            api.call {
                libraries.addLibraryFolder(
                    libraryId = library.id,
                    folderInput = FolderInput("${System.getenv("RABBIT_EARS_FIXTURES")}/youtube"),
                )
            }
        }
        repeat(DownloadsEndToEndTest.SCAN_TRIES) {
            // Channels and their videos appear mid-scan; only the stamp says the scan is over.
            val scanned =
                api.call { libraries.listLibraries() }
                    .items
                    .any { it.kind == LibraryKind.youtube && it.lastScannedAt != null }
            val channels = api.call { youtube.listYouTubeChannels() }.items
            if (scanned && channels.size >= 2 && channels.all { it.videoCount > 0 }) return
            delay(1_000)
        }
        error("the fixtures' channels were never scanned")
    }

    /** A station as both read it, what is on as of the read left out. */
    private fun station(it: Station) =
        listOf(
            it.copy(
                onAir =
                    it.onAir.copy(positionMs = null, now = null, next = null, upNext = emptyList()),
            ),
            it.onAir.now?.let(::program),
            it.onAir.next?.let(::program),
            it.onAir.upNext.map(::program),
        )

    private fun program(it: StationProgram) =
        listOf(
            it.itemId,
            it.editionId,
            it.kind,
            it.startsAt,
            it.endsAt,
            it.durationMs,
            it.editionName,
            it.show?.id,
            it.song?.id,
        )

    /** An occasion as both answer it, its headline a random pick of its phrases. */
    private fun occasion(it: ActiveOccasion) = it.copy(headline = null)

    /**
     * [item] as the replica holds it: no file path, no fetch instant, audit instants its addedAt,
     * art in the server's store by file name, as the server answers anyone but an admin, and none
     * of the deprecated kidsContentOverride, which this build does not read.
     */
    private fun shown(item: Item): Item {
        fun name(path: String?) = path?.takeIf { it.startsWith("/") }?.let(::File)?.name ?: path
        return item.copy(
            path = null,
            kidsContentOverride = null,
            createdAt = item.addedAt,
            modifiedAt = item.addedAt,
            metadata =
                item.metadata?.let {
                    it.copy(
                        fetchedAt = null,
                        posterPath = name(it.posterPath),
                        backdropPath = name(it.backdropPath),
                    )
                },
        )
    }

    /** The household the tests sign in to, made on a fresh server. */
    private suspend fun setUp() {
        val endpoint = ServerEndpoint.parse(base!!)!!
        val open = Api(endpoint, null)
        if (open.call { system.getHealth() }.setupRequired)
            open.call {
                auth.setup(
                    SetupRequest(
                        "Den",
                        "Ada",
                        DownloadsEndToEndTest.EMAIL,
                        DownloadsEndToEndTest.PASSWORD,
                        "e2e",
                        Platform.android,
                    ),
                )
            }
    }

    /**
     * The pass a sign-in starts runs while the device is locked and is refused; a catch-up made
     * while it runs joins it, so the next one is the first to run unlocked.
     */
    private suspend fun waitOutTheLockedPass(session: SyncSession) {
        runCatching { session.engine.catchUp() }
    }

    private suspend fun count(session: SyncSession, table: String) =
        session.replica.read { db -> db.rows("SELECT count(*) FROM $table") { it.getLong(0) } }
}
