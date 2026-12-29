package com.voleybolveveleybol.volleystat.ui

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * An MP4 file with one video track, written by hand, because no video lies in the repository. Its pictures are filler, so no decoder
 * can show them; what a player reads, when and from where, is what the tests look at. Every second starts with a key frame. The
 * index stands behind the pictures, as in the files of a phone's camera.
 */
internal object TinyVideo {
    const val FRAMES_PER_SECOND = 25

    fun bytes(seconds: Int, frameBytes: Int): ByteArray {
        val frames = seconds * FRAMES_PER_SECOND
        val head = box("ftyp") { writeBytes("isom"); writeInt(512); writeBytes("isommp41") }
        val pictures = box("mdat") { write(ByteArray(frames * frameBytes) { (it / frameBytes % 251).toByte() }) }
        return head + pictures + index(seconds, frames, frameBytes, firstByte = head.size + 8)
    }

    private fun index(seconds: Int, frames: Int, frameBytes: Int, firstByte: Int) = box("moov") {
        write(box("mvhd") { int(0, 0, 0, 1000, seconds * 1000, 0x10000); writeShort(0x100); write(ByteArray(10)); matrix(); write(ByteArray(24)); writeInt(2) })
        write(box("trak") {
            write(box("tkhd") { int(7, 0, 0, 1, 0, seconds * 1000, 0, 0, 0, 0); matrix(); int(320 shl 16, 180 shl 16) })
            write(box("mdia") {
                write(box("mdhd") { int(0, 0, 0, FRAMES_PER_SECOND, frames); writeShort(0x55C4); writeShort(0) })
                write(box("hdlr") { int(0, 0); writeBytes("vide"); write(ByteArray(13)) })
                write(box("minf") {
                    write(box("vmhd") { int(1, 0, 0) })
                    write(box("stbl") {
                        write(box("stsd") { int(0, 1); write(box("H263") { sampleEntry() }) })
                        write(box("stts") { int(0, 1, frames, 1) })
                        write(box("stss") { int(0, seconds); repeat(seconds) { writeInt(it * FRAMES_PER_SECOND + 1) } })
                        write(box("stsc") { int(0, 1, 1, frames, 1) })
                        write(box("stsz") { int(0, frameBytes, frames) })
                        write(box("stco") { int(0, 1, firstByte) })
                    })
                })
            })
        })
    }

    private fun DataOutputStream.sampleEntry() {
        write(ByteArray(6)); writeShort(1); write(ByteArray(16)); writeShort(320); writeShort(180)
        int(0x480000, 0x480000, 0); writeShort(1); write(ByteArray(32)); writeShort(24); writeShort(-1)
    }

    private fun DataOutputStream.matrix() = int(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)

    private fun DataOutputStream.int(vararg values: Int) = values.forEach(::writeInt)

    private fun box(type: String, content: DataOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream().also { DataOutputStream(it).content() }.toByteArray()
        return ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(body.size + 8); writeBytes(type); write(body) } }.toByteArray()
    }
}
