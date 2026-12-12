package ru.avvomika.ts4.core.dbpf

import kotlinx.serialization.Serializable

/** Type-Group-Instance identifier of a DBPF resource. type and group are unsigned 32-bit values stored in Int. */
@Serializable
data class ResourceKey(val type: Int, val group: Int, val instance: Long) {
    val typeHex: String get() = "%08X".format(type.toLong() and 0xFFFFFFFFL)
    val groupHex: String get() = "%08X".format(group.toLong() and 0xFFFFFFFFL)
    val instanceHex: String get() = "%016X".format(instance)

    /** S4PE-style name, the de-facto standard for exported resources: S4_TTTTTTTT_GGGGGGGG_IIIIIIIIIIIIIIII */
    val s4peName: String get() = "S4_${typeHex}_${groupHex}_${instanceHex}"

    override fun toString(): String = "$typeHex:$groupHex:$instanceHex"

    val isStbl: Boolean get() = type == STBL_TYPE

    companion object {
        const val STBL_TYPE: Int = 0x220557DA

        private val s4pe = Regex("^S4_([0-9A-Fa-f]{1,8})_([0-9A-Fa-f]{1,8})_([0-9A-Fa-f]{1,16})(?:%%.*)?.*$")
        private val colon = Regex("^([0-9A-Fa-f]{1,8})[:!_]([0-9A-Fa-f]{1,16})[:.]([0-9A-Fa-f]{1,8})$")

        /** Parses file names produced by S4PE, Sims 4 Studio and the original Translator. */
        fun parse(name: String): ResourceKey? {
            val base = name.substringAfterLast('/').substringAfterLast('\\')
            s4pe.find(base)?.let { m ->
                return ResourceKey(
                    m.groupValues[1].toLong(16).toInt(),
                    m.groupValues[2].toLong(16).toInt(),
                    java.lang.Long.parseUnsignedLong(m.groupValues[3], 16),
                )
            }
            val m0 = colon.find(base) ?: colon.find(base.substringBeforeLast('.'))
            m0?.let { m ->
                return ResourceKey(
                    m.groupValues[3].toLong(16).toInt(),
                    m.groupValues[1].toLong(16).toInt(),
                    java.lang.Long.parseUnsignedLong(m.groupValues[2], 16),
                )
            }
            return null
        }
    }
}
