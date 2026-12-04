package app.cash.zipline

import app.cash.zipline.internal.bridge.INBOUND_CHANNEL_NAME
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Correctness + latency proof for JNI UTF-16 <-> UTF-8 string conversion across
 * [InboundCallChannel.call] (exercises both `toJsString` and `toJavaString`).
 */
class QuickJsJniStringRoundTripTest {
  private val quickJs = QuickJs.create()

  @After fun tearDown() {
    quickJs.close()
  }

  @Before fun setUp() {
    quickJs.evaluate(
      """
      globalThis.$INBOUND_CHANNEL_NAME = {
        call: function(json, buffers) {
          return json;
        },
        disconnect: function(name) {
          return true;
        },
      };
      """.trimIndent(),
    )
  }

  @Test fun unicodeAndEdgeCasesRoundTripExact() {
    val channel = quickJs.getInboundChannel()
    val cases = listOf(
      "",
      "a",
      "{\"title\":\"Bohemian Rhapsody\",\"artist\":\"Queen\"}",
      "अरिजीत सिंह — तुम ही हो 🎵🔥",
      "日本語の曲タイトル・한국어 노래・中文歌曲",
      "surrogates: \uD83C\uDFB5\uD83D\uDD25\uD83C\uDDEE\uD83C\uDDF3",
      "embedded\u0000nul\u0000bytes",
      "A".repeat(4097) + "🎵" + "हिन्दी".repeat(120),
    )
    for (input in cases) {
      val echoed = channel.call(input, emptyArray())
      assertThat(echoed).isEqualTo(input)
    }
  }

  @Test fun roundTripBenchmark() {
    val channel = quickJs.getInboundChannel()
    val payloads = listOf(
      "ascii_256" to ("{\"id\":\"track_123456\",\"title\":\"Song Title Here\"," + "x".repeat(200) + "}"),
      "ascii_16k" to ("{\"items\":[" + (1..250).joinToString(",") { "{\"id\":$it,\"t\":\"Track $it\",\"u\":\"https://cdn.example.com/$it\"}" } + "]}"),
      "mixed_16k" to ("{\"lyrics\":[" + (1..180).joinToString(",") { "{\"t\":$it,\"l\":\"अरिजीत सिंह 🎵 Track 日本語 $it\"}" } + "]}"),
      "ascii_256k" to ("{\"blob\":\"" + "abcdefgh01234567".repeat(16 * 1024) + "\"}"),
    )
    for ((name, payload) in payloads) {
      // Warmup
      repeat(20) { assertThat(channel.call(payload, emptyArray()).length).isEqualTo(payload.length) }
      val iters = if (payload.length > 100_000) 100 else 1_000
      val start = System.nanoTime()
      repeat(iters) {
        val out = channel.call(payload, emptyArray())
        if (out.length != payload.length) error("length mismatch")
      }
      val elapsedUs = (System.nanoTime() - start) / 1_000.0 / iters
      println("JNI_STRING_BENCH $name len=${payload.length} avg_us=${"%.2f".format(elapsedUs)}")
    }
  }
}
