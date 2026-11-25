package com.j2team.fileserver.feature.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewRouterTest {
    @Test
    fun routesEverySupportedExtensionCaseInsensitively() {
        val cases = mapOf(
            PreviewKind.Image to listOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heif", "heic", "avif"),
            PreviewKind.Pdf to listOf("pdf"),
            PreviewKind.Comic to listOf("cbz", "cbr", "cbt", "cb7"),
            PreviewKind.Text to listOf(
                "txt", "md", "markdown", "py", "pyw", "json", "xml", "yaml", "yml", "toml", "ini", "conf", "cfg",
                "log", "csv", "tsv", "kt", "kts", "java", "c", "h", "cpp", "hpp", "cs", "js", "jsx", "ts", "tsx",
                "html", "htm", "css", "scss", "sql", "sh", "bash", "zsh", "ps1", "bat", "gradle", "properties", "env",
                "dockerfile",
            ),
            // `.ts` is ambiguous (TypeScript vs. MPEG transport stream); extension-only routing treats it as source text.
            PreviewKind.Video to listOf("mp4", "m4v", "mkv", "mov", "webm", "wmv", "avi", "m2ts", "mts", "flv", "3gp", "3g2", "mpeg", "mpg", "vob", "ogv"),
            PreviewKind.Audio to listOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr", "aiff", "aif", "mka"),
        )

        cases.forEach { (kind, extensions) ->
            extensions.forEach { extension ->
                assertEquals(kind, PreviewRouter.kind("sample.$extension"))
                assertEquals(kind, PreviewRouter.kind("sample.${extension.uppercase()}"))
            }
        }
    }

    @Test
    fun routesExtensionlessNamesAsText() {
        assertEquals(PreviewKind.Text, PreviewRouter.kind("README"))
        assertEquals(PreviewKind.Text, PreviewRouter.kind("Dockerfile"))
        assertTrue(PreviewRouter.canPreview("LICENSE"))
    }

    @Test
    fun detectsExtensionlessUtf8TextWithoutRoutingBinaryAsText() {
        assertEquals(PreviewKind.Text, PreviewRouter.kind("server-output", "ready\n".toByteArray()))
        assertEquals(PreviewKind.Unsupported, PreviewRouter.kind("server-output", byteArrayOf(0, 1, 2)))
    }

    @Test
    fun resolvesAmbiguousTsUsingDeclaredMimeType() {
        assertEquals(PreviewKind.Text, PreviewRouter.kind("client.ts"))
        assertEquals(PreviewKind.Video, PreviewRouter.kind("stream.ts", "video/mp2t"))
        assertEquals(PreviewKind.Video, PreviewRouter.kind("stream.ts", "application/octet-stream"))
        assertEquals(PreviewKind.Video, PreviewRouter.kind("stream.ts", null as String?))
        assertEquals(PreviewKind.Text, PreviewRouter.kind("client.ts", "text/typescript"))
        assertEquals("text/typescript", PreviewRouter.mimeType("client.ts"))
    }

    @Test
    fun combinesBoundedSampleAndDeclaredMimeForActualPreviewRouting() {
        assertEquals(PreviewKind.Text, PreviewRouter.kind("server-output", "ready\n".toByteArray(), "text/plain"))
        assertEquals(PreviewKind.Unsupported, PreviewRouter.kind("server-output", byteArrayOf(0, 1), "application/octet-stream"))
        assertEquals(PreviewKind.Unsupported, PreviewRouter.kind("README", byteArrayOf(0, 1), "application/octet-stream"))
        assertEquals(PreviewKind.Video, PreviewRouter.kind("stream.ts", "binary".toByteArray(), "video/mp2t"))
    }

    @Test
    fun mpegTsSignatureWinsOverMisleadingTypescriptMime() {
        val transportStream = ByteArray(188 * 3) { 0x80.toByte() }.apply {
            this[0] = 0x47
            this[188] = 0x47
            this[376] = 0x47
        }

        assertEquals(
            PreviewKind.Video,
            PreviewRouter.kind("recording.ts", transportStream, "text/typescript"),
        )
        assertEquals(
            "video/mp2t",
            PreviewRouter.resolvedMimeType("recording.ts", PreviewKind.Video, "text/typescript"),
        )
    }

    @Test
    fun sourceTsRemainsTextWhileUnknownBinaryTsFallsBackToVideo() {
        val source = "export const answer: number = 42\n".toByteArray()
        val binary = byteArrayOf(0, 1, 2, 3, 4)

        assertEquals(PreviewKind.Text, PreviewRouter.kind("client.ts", source, "text/typescript"))
        assertEquals(PreviewKind.Video, PreviewRouter.kind("capture.ts", binary, "text/typescript"))
        assertEquals(
            "text/typescript",
            PreviewRouter.resolvedMimeType("client.ts", PreviewKind.Text, "text/typescript"),
        )
    }

    @Test
    fun prefersSpecificTransportMimeOverGenericProbeMime() {
        assertEquals("video/mp2t", PreviewRouter.preferredMimeType("video/mp2t", "application/octet-stream"))
        assertEquals("video/mp2t", PreviewRouter.preferredMimeType("application/octet-stream", "video/mp2t"))
    }

    @Test
    fun suppliesConsistentMimeTypes() {
        assertEquals("application/pdf", PreviewRouter.mimeType("manual.PDF"))
        assertEquals("text/markdown", PreviewRouter.mimeType("notes.md"))
        assertEquals("application/octet-stream", PreviewRouter.mimeType("archive.zip"))
    }

    @Test
    fun skipsNetworkContentProbeForUnambiguousExtensions() {
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("photo.jpg"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("photo.HEIC"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("movie.mp4"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("movie.mkv"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("book.cbz"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("doc.pdf"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("notes.txt"))
        org.junit.Assert.assertFalse(PreviewRouter.requiresContentProbe("stream.ts", "video/mp2t"))
        assertTrue(PreviewRouter.requiresContentProbe("stream.ts", null))
        assertTrue(PreviewRouter.requiresContentProbe("README"))
        assertTrue(PreviewRouter.requiresContentProbe("archive.zip"))
    }
}
