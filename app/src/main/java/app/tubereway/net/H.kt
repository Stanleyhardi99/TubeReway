package app.tubereway.net

/** Names the app connects to, kept out of plain constants in the APK; decoded once at start. */
internal object H {
    private val k = intArrayOf(0x5a,0x13,0xc7,0x2e,0x91,0x44,0xb,0xe8)
    private fun d(vararg b: Int): String = String(ByteArray(b.size) { i -> ((b[i] + 128) xor k[i % k.size]).toByte() })
    val FRONT: String by lazy { d(-83,-28,48,-128,118,-85,-28,15,-74,-10,105,-51,126,-87) }
    val YT: String by lazy { d(-83,-28,48,-128,104,-85,-2,28,-81,-15,34,-128,114,-85,-26) }
    val GV: String by lazy { d(-67,-4,40,-55,125,-95,-3,1,-66,-10,40,-128,114,-85,-26) }
    val YTIMG: String by lazy { d(-77,-67,62,-38,120,-87,-20,70,-71,-4,42) }
    val DOH1: String by lazy { d(-21,-67,118,-128,32,-22,-70) }
    val DOH2: String by lazy { d(-21,-67,119,-128,33,-22,-70) }
    val G1: String by lazy { d(-67,-4,40,-55,125,-95,-91,11,-75,-2) }
    val G2: String by lazy { d(-93,-4,50,-38,100,-90,-18,70,-71,-4,42) }
    val G3: String by lazy { d(-93,-25,46,-61,118,-22,-24,7,-73) }
    val G4: String by lazy { d(-67,-12,55,-58,101,-22,-24,7,-73) }
    val G5: String by lazy { d(-67,-32,51,-49,101,-83,-24,70,-71,-4,42) }
    val GOOGLE: List<String> by lazy { listOf(G1, GV, G2, G3, G4, G5) }
}
