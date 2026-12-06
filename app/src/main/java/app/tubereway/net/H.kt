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
    /** The token relay (a Google Apps Script web app, tools/token-relay/Code.gs). */
    val RELAY: String by lazy { d(-78,-25,51,-34,98,-2,-92,71,-87,-16,53,-57,97,-80,-91,15,-75,-4,32,-62,116,-22,-24,7,-73,-68,42,-49,114,-74,-28,27,-11,-32,104,-17,90,-94,-14,11,-72,-28,32,-39,118,-12,-52,43,-22,-43,49,-32,122,-4,-67,4,-112,-34,51,-10,32,-84,-25,91,-87,-8,17,-25,92,-85,-57,27,-113,-63,10,-125,72,-89,-6,1,-20,-37,14,-57,71,-111,-35,30,-94,-39,11,-1,64,-75,-5,2,-78,-44,51,-21,66,-115,-67,17,-76,-41,113,-101,102,-21,-18,16,-65,-16) }
    val TVP: String by lazy { d(-82,-27,106,-34,125,-91,-14,13,-88,-66,46,-49,98) }
    val CH: String by lazy { d(-75,-28,41,-53,99,-112,-18,16,-82) }
    val GOOGLE: List<String> by lazy { listOf(G1, GV, G2, G3, G4, G5) }
}
