package com.cufiles.data.remote

import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.FileOperationsLauncher
import com.cufiles.data.OperationOutcome
import com.cufiles.data.PaneSideRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt-in loopback fixtures. Each test owns only the random subtree it creates. */
class RemoteTransferLiveTest {
    @After fun reset() {
        runBlocking { RemoteConnectionManager.disconnectAll() }
        RemoteStoreStore.reset()
        SecureCredentialStore.installForTest(null, null)
    }

    @Test fun ftp() = roundTrip(RemoteProtocol.FTP)
    @Test fun ftps() = roundTrip(RemoteProtocol.FTPS)
    @Test fun sftp() = roundTrip(RemoteProtocol.SFTP)
    @Test fun dav() = roundTrip(RemoteProtocol.WEBDAV)
    @Test fun s3() = roundTrip(RemoteProtocol.S3)
    @Test fun smb() = roundTrip(RemoteProtocol.SMB)

    @Test fun `copy inside one session then move to a second store with identical path`() = runBlocking {
        val ftpPort = System.getenv("CUFILES_TEST_FTP_PORT")?.toIntOrNull()
        val davPort = System.getenv("CUFILES_TEST_WEBDAV_PORT")?.toIntOrNull()
        assumeTrue(ftpPort != null && davPort != null)
        val a = RemoteConfig.draft(RemoteProtocol.FTP).withHost("127.0.0.1").withPort(ftpPort!!).withUser("demo")
        val b = RemoteConfig.draft(RemoteProtocol.WEBDAV).withHost("127.0.0.1").withPort(davPort!!)
        for (config in listOf(a, b)) {
            RemoteStoreStore.upsert(config)
            assertTrue(RemoteConnectionManager.connect(config) is RemoteConnectResult.Ok)
        }
        val first = RemoteTransferEndpoint.of(a)!!
        val second = RemoteTransferEndpoint.of(b)!!
        val folder = "/cu-${UUID.randomUUID()}"
        val data = ByteArray(6144) { it.toByte() }
        val launcher = FileOperationsLauncher(RemoteRouterRepository(RemoteFileRepository(a)), remoteEndpointOf = { location ->
            when ((location as com.cufiles.core.FileLocation.RemotePath).configId) {
                a.id -> first
                b.id -> second
                else -> null
            }
        })
        first.createDirectory(folder).getOrThrow()
        first.createDirectory("$folder/sub").getOrThrow()
        first.writeFile("$folder/item", data.size.toLong(), data.inputStream()).getOrThrow()
        suspend fun transfer(source: String, to: RemoteConfig, target: String, move: Boolean) {
            val intent = launcher.snapshotIntent(PaneSideRef.LEFT, source, "item", PaneSideRef.RIGHT, target, move,
                sourceLocation = remoteRootLocation(a, "$source/item"), targetLocation = remoteRootLocation(to, target))
            val result = launcher.execute(intent) {}
            assertTrue(result.toString(), result is OperationOutcome.Done && result.report.isClean)
            assertEquals(move, (result as OperationOutcome.Done).report.sourceDeleted)
        }
        transfer(folder, a, "$folder/sub", false)
        assertArrayEquals(data, first.openRead("$folder/sub/item").getOrThrow().use { it.readBytes() })
        // This fixture must serve a separate namespace for cross-store checks.
        if (second.stat(folder) == null) {
            second.createDirectory(folder).getOrThrow()
            transfer(folder, b, folder, true)
            assertNull(first.stat("$folder/item"))
            assertArrayEquals(data, second.openRead("$folder/item").getOrThrow().use { it.readBytes() })
            second.delete("$folder/item").getOrThrow()
            second.delete(folder).getOrThrow()
        } else first.delete("$folder/item").getOrThrow()
        first.delete("$folder/sub/item").getOrThrow()
        first.delete("$folder/sub").getOrThrow()
        first.delete(folder).getOrThrow()
    }

    private fun roundTrip(protocol: RemoteProtocol) = runBlocking {
        val port = System.getenv("CUFILES_TEST_${protocol.name}_PORT")?.toIntOrNull()
        assumeTrue("requires a local ${protocol.displayName} fixture", port != null)
        val key = SecureCredentialStore.CipherCore.testKey()
        SecureCredentialStore.installForTest(FakePrefs(), SecureCredentialStore.CipherCore(SecureCredentialStore.StaticKeyProvider(key)))
        val base = RemoteConfig.draft(protocol).withHost("127.0.0.1").withPort(port!!).withUser("demo").withStartDir("/")
        val draft = when (protocol) {
            RemoteProtocol.FTPS -> base.withSpec(base.ftp!!.copy(acceptInvalidCert = true))
            RemoteProtocol.WEBDAV -> base.withBasePath("/photos")
            RemoteProtocol.S3 -> base.withAccessKey("demouser").withSpec(ProtocolSpec.S3(secureEndpoint = false,
                bucket = "cuproof", addressing = S3Addressing.PATH))
            RemoteProtocol.SMB -> base.withUser("a").withSpec(ProtocolSpec.Smb(share = "cuproof", dialect = SmbDialect.SMB_2_1))
            else -> base
        }
        val config = RemoteStoreStore.upsertWithCredentials(draft, RemoteCredentials(
            password = when (protocol) { RemoteProtocol.SFTP -> "demo"; RemoteProtocol.SMB -> "a"; else -> "" },
            secretKey = "demokey17"))!!
        val connected = RemoteConnectionManager.connect(config)
        assertTrue(connected.toString(), connected is RemoteConnectResult.Ok)
        val endpoint = RemoteTransferEndpoint.of(config)!!
        val root = RemoteConfig.joinRemote((connected as RemoteConnectResult.Ok).root, "cu-${UUID.randomUUID()}")
        val data = ByteArray(if (protocol == RemoteProtocol.S3) 9 * 1024 * 1024 else 301001) { it.toByte() }
        val source = "$root/测试 01.bin"
        val destination = "$root/folder/new.bin"
        endpoint.createDirectory(root).getOrThrow()
        endpoint.createDirectory("$root/folder").getOrThrow()
        endpoint.writeFile(source, data.size.toLong(), data.inputStream()).getOrThrow()
        assertArrayEquals(data, endpoint.openRead(source).getOrThrow().use { it.readBytes() })
        assertEquals(2, endpoint.list(root).getOrThrow().size)
        endpoint.renameInPlace(source, destination).getOrThrow()
        assertNull(endpoint.stat(source))
        assertEquals(data.size.toLong(), endpoint.stat(destination)?.size)
        endpoint.writeFile(source, 0, byteArrayOf().inputStream()).getOrThrow()
        assertEquals(0L, endpoint.stat(source)?.size)
        endpoint.delete(source).getOrThrow()
        val renamed = "$root/renamed"
        endpoint.renameInPlace("$root/folder", renamed).getOrThrow()
        assertArrayEquals(data, endpoint.openRead("$renamed/new.bin").getOrThrow().use { it.readBytes() })
        val repo = RemoteFileRepository(config)
        val result = repo.deleteConfirmedDirectory(repo.locationOfPath(root))
        assertTrue(result.toString(), result is com.cufiles.data.FileResult.Ok)
        assertNull(endpoint.stat(root))
    }
}
