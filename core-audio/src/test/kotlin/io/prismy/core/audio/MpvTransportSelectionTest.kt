package io.prismy.core.audio

import io.prismy.core.platform.OperatingSystem
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MpvTransportSelectionTest {
    @Test
    fun `windows selects named pipe and unix selects socket client`() {
        assertIs<NamedPipeMpvIpcClient>(
            NamedPipeMpvIpcClient.forCurrentOs(Path.of("\\\\.\\pipe\\prismy-mpv-test"), OperatingSystem.WINDOWS),
        )
        assertIs<UnixSocketMpvIpcClient>(
            NamedPipeMpvIpcClient.forCurrentOs(Path.of("/tmp/mpv.sock"), OperatingSystem.LINUX),
        )
        assertIs<UnixSocketMpvIpcClient>(
            NamedPipeMpvIpcClient.forCurrentOs(Path.of("/tmp/mpv.sock"), OperatingSystem.MACOS),
        )
    }

    @Test
    fun `named pipe path is stable and Windows-shaped`() {
        val path = NamedPipeMpvIpcClient.pipePathFor("abc")
        assertEquals("\\\\.\\pipe\\prismy-mpv-abc", path.toString())
        assertTrue(path.toString().contains("\\\\.\\pipe\\"))
    }
}
