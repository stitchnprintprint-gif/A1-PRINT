package com.richie.a1print

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Wraps sliced gcode in the ".3mf" package Bambu printers expect
 * (same layout Bambu Studio / Kiri:Moto produce: Metadata/plate_1.gcode).
 */
object ThreeMf {

    fun build(gcode: File, out: File, title: String, seconds: Long, grams: Double) {
        val md5 = md5Hex(gcode)
        val ymd = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val big = thumbnail(512, title)
        val small = thumbnail(128, title)

        ZipOutputStream(FileOutputStream(out)).use { zip ->
            fun text(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            fun bytes(name: String, body: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body)
                zip.closeEntry()
            }

            text("[Content_Types].xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                 <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                 <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
                 <Default Extension="png" ContentType="image/png"/>
                 <Default Extension="gcode" ContentType="application/octet-stream"/>
                </Types>
            """.trimIndent())

            text("_rels/.rels", """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                 <Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
                </Relationships>
            """.trimIndent())

            text("3D/3dmodel.model", """
                <?xml version="1.0" encoding="UTF-8"?>
                <model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021">
                 <metadata name="Application">A1 Print (Kiri:Moto engine)</metadata>
                 <metadata name="CreationDate">$ymd</metadata>
                 <metadata name="ModificationDate">$ymd</metadata>
                 <metadata name="Title">${xml(title)}</metadata>
                 <resources>
                 </resources>
                 <build/>
                </model>
            """.trimIndent())

            text("Metadata/_rels/model_settings.config.rels", """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                 <Relationship Target="/Metadata/plate_1.gcode" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/gcode"/>
                </Relationships>
            """.trimIndent())

            text("Metadata/model_settings.config", """
                <?xml version="1.0" encoding="UTF-8"?>
                <config>
                  <plate>
                    <metadata key="plater_id" value="1"/>
                    <metadata key="plater_name" value=""/>
                    <metadata key="locked" value="false"/>
                    <metadata key="gcode_file" value="Metadata/plate_1.gcode"/>
                    <metadata key="thumbnail_file" value="Metadata/plate_1.png"/>
                    <metadata key="thumbnail_no_light_file" value="Metadata/plate_no_light_1.png"/>
                    <metadata key="top_file" value="Metadata/top_1.png"/>
                    <metadata key="pick_file" value="Metadata/pick_1.png"/>
                  </plate>
                </config>
            """.trimIndent())

            text("Metadata/slice_info.config", """
                <?xml version="1.0" encoding="UTF-8"?>
                <config>
                  <header>
                    <header_item key="X-BBL-Client-Type" value="slicer"/>
                    <header_item key="X-BBL-Client-Version" value="01.10.01.50"/>
                  </header>
                  <plate>
                    <metadata key="index" value="1"/>
                    <metadata key="nozzle_diameters" value="0.4"/>
                    <metadata key="timelapse_type" value="0"/>
                    <metadata key="prediction" value="$seconds"/>
                    <metadata key="weight" value="${String.format(Locale.US, "%.2f", grams)}"/>
                    <metadata key="outside" value="false"/>
                    <metadata key="support_used" value="false"/>
                    <metadata key="label_object_enabled" value="false"/>
                  </plate>
                </config>
            """.trimIndent())

            text("Metadata/project_settings.config", "{}")

            zip.putNextEntry(ZipEntry("Metadata/plate_1.gcode"))
            FileInputStream(gcode).use { it.copyTo(zip, 64 * 1024) }
            zip.closeEntry()

            text("Metadata/plate_1.gcode.md5", md5)
            bytes("Metadata/plate_1_small.png", small)
            bytes("Metadata/plate_1.png", big)
            bytes("Metadata/plate_no_light_1.png", big)
            bytes("Metadata/pick_1.png", big)
            bytes("Metadata/top_1.png", big)
        }
    }

    private fun md5Hex(file: File): String {
        val md = MessageDigest.getInstance("MD5")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02X".format(it) }
    }

    private fun thumbnail(size: Int, title: String): ByteArray {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(40, 44, 52))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 174, 66)
            textAlign = Paint.Align.CENTER
            textSize = size / 9f
        }
        c.drawText(title.take(14), size / 2f, size / 2f, p)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
