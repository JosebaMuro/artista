package app.artista.core

import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Platform for avatar tests: decodes pictures with ImageIO (the real apps use Skia or Android's Bitmap). */
private class AvatarTestPlatform(root: File) : Platform {
    override val os = OsKind.LINUX
    override val modelsDir = File(root, "models")
    override val outputDir = File(root, "out")
    override val dataDir = root
    override fun sdExecutables() = listOf(File("/bin/false"))
    override fun llamaServerExecutable() = File("/bin/false")
    override fun promptModel(): File? = null
    override fun hardware() = HardwareInfo(OsKind.LINUX, "test", "cpu", 8, 32L shl 30)
    override fun decodeImage(file: File): Rgba? = ImageIO.read(file)?.toRgba()
}

private fun BufferedImage.toRgba(): Rgba = Rgba(width, height, getRGB(0, 0, width, height, null, 0, width))

/** A face-like test picture: background, a skin disc and two eyes. */
private fun portrait(w: Int, h: Int): Rgba {
    val img = Rgba(w, h)
    img.fill(0xFF3366AA.toInt())
    for (y in 0 until h) for (x in 0 until w) {
        val dx = x - w / 2.0; val dy = y - h * 0.45
        if (dx * dx + dy * dy < (w * 0.3) * (w * 0.3)) img[x, y] = 0xFFE0B090.toInt()
        if ((x - w * 0.4) * (x - w * 0.4) + (y - h * 0.4) * (y - h * 0.4) < 16) img[x, y] = 0xFF000000.toInt()
    }
    return img
}

class AvatarTest {
    private fun tmp(): File = Files.createTempDirectory("artista-avatar").toFile()

    @Test fun statesFromNameLikeInfinito() {
        assertEquals(listOf("idle") to false, AvatarStore.statesFromName("animations/idle.mp4"))
        assertEquals(listOf("making_something") to false, AvatarStore.statesFromName("making-something.mp4"))
        assertEquals(listOf("connecting", "idle") to false, AvatarStore.statesFromName("idle-and-connecting.mp4"))
        assertEquals(listOf("working") to true, AvatarStore.statesFromName("working_dark.mp4"))
        assertEquals(listOf("milestone_level_up") to false, AvatarStore.statesFromName("Level Up.webm"))
        assertEquals("theme", AvatarStore.groupKey("theme/animations/idle.mp4"))
        assertEquals("", AvatarStore.groupKey("animations/idle.mp4"))
        assertEquals("a/b.png", AvatarStore.cleanRel("../a/./b.png"))
    }

    @Test fun clipFallbacks() {
        val a = Avatar(states = mapOf("idle" to "i.gif", "working" to "w.gif"))
        assertEquals("i.gif", a.clip("connecting"))
        assertEquals("w.gif", a.clip("waiting_for_subagents"))
        assertEquals("w.gif", a.clip("making_something"))
        assertEquals("i.gif", a.clip("milestone_level_up"))
    }

    @Test fun gifRoundTripWithImageIO() {
        val frames = AvatarAnimator.renderClip(AvatarAnimator.squareBase(portrait(200, 260), 64), "working", 64, 15, 0xFF3366AA.toInt())
        val gif = GifCodec.encode(frames, 15)
        // Java's own decoder reads every frame of our GIF…
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        reader.input = ImageIO.createImageInputStream(ByteArrayInputStream(gif))
        assertEquals(frames.size, reader.getNumImages(true))
        val first = reader.read(0)
        // …and our decoder gives back almost the same pixels (256-colour palette).
        val back = assertNotNull(GifCodec.decode(gif))
        assertEquals(frames.size, back.frames.size)
        assertEquals(70, back.delaysMs[0])
        var err = 0L
        for (i in frames[3].pixels.indices) {
            val a = frames[3].pixels[i]; val b = back.frames[3].pixels[i]
            err += abs(a.red() - b.red()) + abs(a.green() - b.green()) + abs(a.blue() - b.blue())
        }
        assertTrue(err / frames[3].pixels.size < 30, "mean error ${err / frames[3].pixels.size}")
        assertEquals(back.frames[0].pixels[10 * 64 + 10] and 0xFFFFFF, first.getRGB(10, 10) and 0xFFFFFF)
    }

    @Test fun decodesGifWrittenByImageIO() {
        val bi = BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 30) for (x in 0 until 40) bi.setRGB(x, y, if (x < 20) 0xFF0000 else 0x00FF00)
        val out = ByteArrayOutputStream()
        ImageIO.write(bi, "gif", out)
        val c = assertNotNull(GifCodec.decode(out.toByteArray()))
        assertEquals(40, c.width); assertEquals(30, c.height)
        assertEquals(0xFF0000, c.frames[0][5, 5] and 0xFFFFFF)
        assertEquals(0x00FF00, c.frames[0][35, 25] and 0xFFFFFF)
    }

    @Test fun pngWriterIsReadable() {
        val img = portrait(50, 40)
        val back = ImageIO.read(ByteArrayInputStream(PngWriter.encode(img)))
        assertEquals(50, back.width)
        assertEquals(img[25, 18], back.getRGB(25, 18))
    }

    @Test fun createExportImport(): Unit = runBlocking {
        val root = tmp()
        val platform = AvatarTestPlatform(root)
        val store = AvatarStore(platform.avatarsDir)
        val maker = AvatarMaker(platform, store)
        assertEquals(ClipFormat.GIF, maker.defaultFormat())
        val a = maker.create(portrait(300, 400), "Mi Avatar Ñoño", ClipFormat.GIF, "test")
        assertEquals("mi-avatar-nono", a.id)
        assertEquals(AvatarAnimator.clipStates.toSet(), a.states.keys)
        for (rel in a.states.values) assertTrue(store.file(a.id, rel).length() > 1000, rel)
        val still = ImageIO.read(store.file(a.id, "avatar.png"))
        assertEquals(720, still.width)
        val json = File(store.folder(a.id), "avatar.json").readText()
        assertTrue("\"format\": \"muse-avatar\"" in json && "\"animations/idle.gif\"" in json, json)

        val zip = store.export(a.id, File(root, "out"))
        val names = ZipFile(zip).use { z -> z.entries().toList().map { it.name } }
        assertTrue("avatar.json" in names && "avatar.png" in names && "animations/making-something.gif" in names, names.toString())

        val imported = store.importPath(zip).single()
        assertEquals("Mi Avatar Ñoño", imported.name)
        assertEquals("mi-avatar-nono-2", imported.id)
        assertEquals(a.states.keys, imported.states.keys)
        assertEquals(2, store.list().size)

        // Re-animate one state, remove another, rename and delete.
        val again = maker.animate(imported, maker.stillImage(imported), listOf("idle"), ClipFormat.GIF)
        assertTrue(store.file(again.id, again.states.getValue("idle")).isFile)
        val removed = store.removeClip(again.id, "working", false)
        assertEquals(null, removed.states["working"])
        assertTrue(!store.file(again.id, "animations/working.gif").exists())
        assertEquals("Otro", store.rename(again.id, "Otro").name)
        store.delete(again.id)
        assertEquals(1, store.list().size)
        root.deleteRecursively()
    }

    @Test fun importsCommunityPackWithoutManifest() {
        val root = tmp()
        val platform = AvatarTestPlatform(root)
        val store = AvatarStore(platform.avatarsDir)
        val frames = AvatarAnimator.renderClip(AvatarAnimator.squareBase(portrait(64, 64), 32), "idle", 32, 5, 0xFF000000.toInt())
        val gif = GifCodec.encode(frames, 5)
        val zipBytes = ByteArrayOutputStream().also { bo ->
            ZipOutputStream(bo).use { z ->
                for ((name, data) in listOf(
                    "cat/avatar.webp" to byteArrayOf(1, 2, 3),
                    "cat/animations/idle-and-connecting.mp4" to byteArrayOf(4),
                    "cat/animations/making-something.mp4" to byteArrayOf(5),
                    "dog/idle.gif" to gif,
                    "__MACOSX/cat/._idle.mp4" to byteArrayOf(0),
                )) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
            }
        }.toByteArray()
        val list = store.importZip(zipBytes, "pack", firstFrame = { f -> GifCodec.decode(f.readBytes(), 1)?.frames?.first() }, writePng = PngWriter::write)
        assertEquals(listOf("cat", "dog"), list.map { it.name })
        val cat = list[0]
        assertEquals("avatar.webp", cat.still)
        assertEquals(setOf("idle", "connecting", "making_something"), cat.states.keys)
        val dog = list[1]
        assertEquals("avatar.png", dog.still) // first frame of the idle GIF
        assertTrue(store.file(dog.id, "avatar.png").length() > 0)
        root.deleteRecursively()
    }

    @Test fun img2imgFlags() {
        val platform = FakePlatform()
        val req = GenerationRequest(Catalog.rapid, EnhancedPrompt("a cat", "bad", Aspect.SQUARE, true), 7, initImage = File("/tmp/init.png"), strength = 0.55f)
        val cmd = SdRunner(platform).buildCommand(req, Device("CPU", "CPU", "/opt/sd"), File("/tmp/o.png"), File("/m"), platform.hardware())
        assertEquals("/tmp/init.png", cmd[cmd.indexOf("--init-img") + 1])
        assertEquals("0.55", cmd[cmd.indexOf("--strength") + 1])
    }
}
