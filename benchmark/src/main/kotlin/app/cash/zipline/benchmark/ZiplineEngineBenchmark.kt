/*
 * Copyright (C) 2026 SoundBound
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.cash.zipline.benchmark

import app.cash.zipline.QuickJs
import app.cash.zipline.QuickJsRuntime
import java.io.File

/**
 * Reproducible JVM benchmark suite for Zipline's embedded QuickJS engine:
 * 1. Large AST-like JS parse/transform/codegen workload (5-run median).
 * 2. Script evaluation (500 KB bundle load + 2,000 small `evaluate()` calls) (5-run median).
 * 3. JSON / String JNI bridge round-trip (200 x 16 KB) (5-run median).
 * 4. Multi-Context Shared [QuickJsRuntime] (1 runtime + 15 isolated contexts) vs
 *    15 standalone [QuickJs.create] runtimes — measuring exact QuickJS `memoryUsedSize`,
 *    `memoryAllocatedSize`, creation latency, and OS process RSS.
 * 5. Optional real 2.46 MB YouTube player whole-player rewrite when `SOLVER_ASSETS` and
 *    `SOLVER_PLAYER` environment variables are provided.
 */
object ZiplineEngineBenchmark {
  private const val DEFAULT_RUNS = 5

  data class EngineReport(
    val ast120kMedianMs: Double,
    val eval500kbBundleMedianMs: Double,
    val eval2000SmallMedianMs: Double,
    val json200x16kbMedianMs: Double,
    val multiContext: MultiContextReport,
    val ytSolverLoadMedianMs: Double? = null,
    val ytPlayerInjectMedianMs: Double? = null,
    val ytWholePlayerSolveMedianMs: Double? = null,
  )

  data class MultiContextReport(
    val contextCount: Int,
    val standaloneCreateMs: Double,
    val sharedCreateMs: Double,
    val standaloneEmptyUsedBytes: Long,
    val sharedEmptyUsedBytes: Long,
    val standaloneEmptyAllocBytes: Long,
    val sharedEmptyAllocBytes: Long,
    val standaloneLoadedUsedBytes: Long,
    val sharedLoadedUsedBytes: Long,
    val standaloneLoadedAllocBytes: Long,
    val sharedLoadedAllocBytes: Long,
    val standaloneRssDeltaKb: Long,
    val sharedRssDeltaKb: Long,
  )

  fun runAll(runs: Int = DEFAULT_RUNS): EngineReport {
    val astMs = benchmarkAst(runs)
    val (bigEvalMs, smallEvalMs) = benchmarkEvaluate(runs)
    val jsonMs = benchmarkJsonBridge(runs)
    val multiContext = benchmarkMultiContext(contextCount = 15)
    val yt = benchmarkYoutubeSolverIfPresent(runs)

    return EngineReport(
      ast120kMedianMs = astMs,
      eval500kbBundleMedianMs = bigEvalMs,
      eval2000SmallMedianMs = smallEvalMs,
      json200x16kbMedianMs = jsonMs,
      multiContext = multiContext,
      ytSolverLoadMedianMs = yt?.first,
      ytPlayerInjectMedianMs = yt?.second,
      ytWholePlayerSolveMedianMs = yt?.third,
    )
  }

  private fun benchmarkAst(runs: Int): Double {
    val times = DoubleArray(runs)
    QuickJs.create().use { q ->
      q.evaluate(AST_WORKLOAD_JS, "ast.js")
      q.evaluate("benchAst(20000);", "warmup.js")
      for (r in 0 until runs) {
        val t0 = System.nanoTime()
        val len = q.evaluate("benchAst(120000);", "run.js") as Int
        require(len > 100_000) { "Unexpected AST output length: $len" }
        times[r] = (System.nanoTime() - t0) / 1e6
      }
    }
    return times.median()
  }

  private fun benchmarkEvaluate(runs: Int): Pair<Double, Double> {
    val bigBundle = buildSyntheticBundle(4000)
    val bigTimes = DoubleArray(runs)
    val smallTimes = DoubleArray(runs)
    for (r in 0 until runs) {
      QuickJs.create().use { q ->
        val t0 = System.nanoTime()
        val count = q.evaluate(bigBundle, "bundle.js") as Int
        require(count == 4000)
        bigTimes[r] = (System.nanoTime() - t0) / 1e6

        val s0 = System.nanoTime()
        for (i in 0 until 2000) {
          val v = q.evaluate("1 + 2", "tiny.js") as Int
          require(v == 3)
        }
        smallTimes[r] = (System.nanoTime() - s0) / 1e6
      }
    }
    return bigTimes.median() to smallTimes.median()
  }

  private fun benchmarkJsonBridge(runs: Int): Double {
    val jsonSb = StringBuilder(16_500).append("{\"items\":[")
    for (i in 0 until 200) {
      if (i > 0) jsonSb.append(',')
      jsonSb.append("{\"id\":").append(i)
        .append(",\"title\":\"Track Title Number ").append(i)
        .append(" - Artist Name (Official Audio)\",\"dur\":215000}")
    }
    jsonSb.append("]}")
    val jsonLit = "globalThis.__j = ${jsonSb.toString().toJsStringLiteral()};"

    val times = DoubleArray(runs)
    QuickJs.create().use { q ->
      q.evaluate(jsonLit, "json.js")
      for (r in 0 until runs) {
        val t0 = System.nanoTime()
        for (i in 0 until 200) {
          val out = q.evaluate("JSON.stringify(JSON.parse(globalThis.__j))", "jp.js") as String
          require(out.length > 1000)
        }
        times[r] = (System.nanoTime() - t0) / 1e6
      }
    }
    return times.median()
  }

  fun benchmarkMultiContext(contextCount: Int = 15): MultiContextReport {
    val extScript = buildSyntheticBundle(700)

    // Warm up classloading and JNI library init so create_ms measures pure native allocation.
    QuickJs.create().close()
    QuickJsRuntime.create().use { it.newContext().close() }

    // 1. Standalone: N independent QuickJs.create() runtimes
    val standaloneRssBefore = readProcessRssKb()
    val s0 = System.nanoTime()
    val standalone = Array(contextCount) { QuickJs.create() }
    val standaloneCreateMs = (System.nanoTime() - s0) / 1e6
    var standaloneEmptyUsed = 0L
    var standaloneEmptyAlloc = 0L
    for (q in standalone) {
      val mu = q.computeMemoryUsage()
      standaloneEmptyUsed += mu.memoryUsedSize
      standaloneEmptyAlloc += mu.memoryAllocatedSize
    }
    var standaloneLoadedUsed = 0L
    var standaloneLoadedAlloc = 0L
    for (i in standalone.indices) {
      standalone[i].evaluate(extScript, "ext$i.js")
      standalone[i].gc()
      val mu = standalone[i].computeMemoryUsage()
      standaloneLoadedUsed += mu.memoryUsedSize
      standaloneLoadedAlloc += mu.memoryAllocatedSize
    }
    val standaloneRssAfter = readProcessRssKb()
    for (q in standalone) q.close()

    // 2. Shared: 1 QuickJsRuntime hosting N isolated JSContexts
    val sharedRssBefore = readProcessRssKb()
    val m0 = System.nanoTime()
    val runtime = QuickJsRuntime.create()
    val shared = Array(contextCount) { runtime.newContext() }
    val sharedCreateMs = (System.nanoTime() - m0) / 1e6
    val sharedEmptyMu = runtime.computeMemoryUsage()
    for (i in shared.indices) {
      shared[i].evaluate(extScript, "ext$i.js")
    }
    runtime.gc()
    val sharedLoadedMu = runtime.computeMemoryUsage()
    val sharedRssAfter = readProcessRssKb()
    for (q in shared) q.close()
    runtime.close()

    return MultiContextReport(
      contextCount = contextCount,
      standaloneCreateMs = standaloneCreateMs,
      sharedCreateMs = sharedCreateMs,
      standaloneEmptyUsedBytes = standaloneEmptyUsed,
      sharedEmptyUsedBytes = sharedEmptyMu.memoryUsedSize,
      standaloneEmptyAllocBytes = standaloneEmptyAlloc,
      sharedEmptyAllocBytes = sharedEmptyMu.memoryAllocatedSize,
      standaloneLoadedUsedBytes = standaloneLoadedUsed,
      sharedLoadedUsedBytes = sharedLoadedMu.memoryUsedSize,
      standaloneLoadedAllocBytes = standaloneLoadedAlloc,
      sharedLoadedAllocBytes = sharedLoadedMu.memoryAllocatedSize,
      standaloneRssDeltaKb = (standaloneRssAfter - standaloneRssBefore).coerceAtLeast(0L),
      sharedRssDeltaKb = (sharedRssAfter - sharedRssBefore).coerceAtLeast(0L),
    )
  }

  private fun benchmarkYoutubeSolverIfPresent(runs: Int): Triple<Double, Double, Double>? {
    val assetsPath = System.getenv("SOLVER_ASSETS") ?: return null
    val playerPath = System.getenv("SOLVER_PLAYER") ?: return null
    val assets = File(assetsPath)
    val player = File(playerPath)
    if (!assets.isDirectory || !player.isFile) return null

    val poly = File(assets, "quickjs-polyfills.js").readText()
    val lib = File(assets, "yt.solver.lib.min.js").readText()
    val core = File(assets, "yt.solver.core.min.js").readText()
    val playerLit = "globalThis.__player = ${player.readText().toJsStringLiteral()};"
    val solve =
      """
      var result = jsc({
        type: 'player', player: globalThis.__player, output_preprocessed: true,
        requests: [
          { type: 'sig', challenges: ['abcdefghijklmnop'] },
          { type: 'n', challenges: ['xyz123'] }
        ]
      });
      JSON.stringify({
        sig: result.responses[0].data['abcdefghijklmnop'],
        n: result.responses[1].data['xyz123'],
        len: (result.preprocessed_player || '').length
      });
      """.trimIndent()

    val loadMs = DoubleArray(runs)
    val injectMs = DoubleArray(runs)
    val solveMs = DoubleArray(runs)
    for (r in 0 until runs) {
      QuickJs.create().use { q ->
        val t0 = System.nanoTime()
        q.evaluate(poly, "quickjs-polyfills.js")
        q.evaluate(lib, "yt.solver.lib.min.js")
        q.evaluate("var meriyah = lib.meriyah, astring = lib.astring;", "glue.js")
        q.evaluate(core, "yt.solver.core.min.js")
        val t1 = System.nanoTime()
        q.evaluate(playerLit, "player.js")
        val t2 = System.nanoTime()
        val json = q.evaluate(solve, "solve.js") as String
        val t3 = System.nanoTime()
        require(""""sig":"ponmlkjihgfedcba"""" in json) { "Unexpected solver result: $json" }
        loadMs[r] = (t1 - t0) / 1e6
        injectMs[r] = (t2 - t1) / 1e6
        solveMs[r] = (t3 - t2) / 1e6
      }
    }
    return Triple(loadMs.median(), injectMs.median(), solveMs.median())
  }

  private fun readProcessRssKb(): Long {
    return try {
      val pid = ProcessHandle.current().pid()
      val proc = ProcessBuilder("ps", "-o", "rss=", "-p", pid.toString()).start()
      val text = proc.inputStream.bufferedReader().readText().trim()
      proc.waitFor()
      text.toLongOrNull() ?: 0L
    } catch (_: Throwable) {
      0L
    }
  }

  private fun DoubleArray.median(): Double {
    val copy = copyOf()
    copy.sort()
    return copy[copy.size / 2]
  }

  private fun buildSyntheticBundle(functions: Int): String {
    val sb = StringBuilder(functions * 180)
    sb.append("globalThis.__fns = {};\n")
    for (i in 0 until functions) {
      sb.append("globalThis.__fns.f").append(i)
        .append(" = function(a, b) { var x = (a * 31 + b + ").append(i)
        .append(") | 0; return { id: ").append(i)
        .append(", v: (x ^ (x >>> 13)) + 'item_").append(i).append("' }; };\n")
    }
    sb.append("Object.keys(globalThis.__fns).length;\n")
    return sb.toString()
  }

  private fun String.toJsStringLiteral(): String {
    val result = StringBuilder(length + 64).append('"')
    for (c in this) {
      when {
        c == '\\' -> result.append("\\\\")
        c == '"' -> result.append("\\\"")
        c == '\n' -> result.append("\\n")
        c == '\r' -> result.append("\\r")
        c == '\t' -> result.append("\\t")
        c < ' ' || c == '\u2028' || c == '\u2029' ->
          result.append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> result.append(c)
      }
    }
    return result.append('"').toString()
  }

  private const val AST_WORKLOAD_JS =
    """
    function benchAst(nodeCount) {
      var tokens = [];
      for (var i = 0; i < nodeCount; i++) {
        tokens.push({
          type: (i & 3) === 0 ? 'Call' : ((i & 3) === 1 ? 'Binary' : ((i & 3) === 2 ? 'Ident' : 'Literal')),
          name: 'v_' + (i % 512),
          value: i * 17,
          loc: { line: (i >> 4) + 1, col: i & 15 }
        });
      }
      var ast = { type: 'Program', body: [] };
      for (var i = 0; i < tokens.length; i += 4) {
        ast.body.push({
          type: 'ExprStmt',
          expr: { type: 'CallExpr', callee: tokens[i], args: [tokens[i + 1], tokens[i + 2], tokens[i + 3]] }
        });
      }
      var out = [];
      for (var i = 0; i < ast.body.length; i++) {
        var e = ast.body[i].expr;
        out.push(e.callee.name + '(' + e.args[0].name + '+' + e.args[1].value + ',' + e.args[2].value + ');');
      }
      return out.join('\n').length;
    }
    """
}

fun main() {
  val report = ZiplineEngineBenchmark.runAll(runs = 5)
  println("=== Zipline QuickJS Engine Benchmark (5-run median, QuickJS ${QuickJs.version}) ===")
  println("BENCH|ast_120k_nodes_ms=${"%.2f".format(report.ast120kMedianMs)}")
  println("BENCH|eval_500kb_bundle_ms=${"%.2f".format(report.eval500kbBundleMedianMs)}")
  println("BENCH|eval_2000_small_ms=${"%.2f".format(report.eval2000SmallMedianMs)}")
  println("BENCH|json_200x16kb_roundtrip_ms=${"%.2f".format(report.json200x16kbMedianMs)}")
  if (report.ytWholePlayerSolveMedianMs != null) {
    println("BENCH|yt_solver_load_ms=${"%.2f".format(report.ytSolverLoadMedianMs)}")
    println("BENCH|yt_player_inject_ms=${"%.2f".format(report.ytPlayerInjectMedianMs)}")
    println("BENCH|yt_whole_player_solve_ms=${"%.2f".format(report.ytWholePlayerSolveMedianMs)}")
  }
  val mc = report.multiContext
  println("=== Multi-Context (${mc.contextCount} isolated contexts): Standalone vs Shared QuickJsRuntime ===")
  println(
    "BENCH|create_ms|standalone=${"%.2f".format(mc.standaloneCreateMs)}|shared=${"%.2f".format(mc.sharedCreateMs)}",
  )
  println(
    "BENCH|empty_used_kb|standalone=${mc.standaloneEmptyUsedBytes / 1024}|shared=${mc.sharedEmptyUsedBytes / 1024}|ratio=${"%.2f".format(mc.standaloneEmptyUsedBytes.toDouble() / mc.sharedEmptyUsedBytes)}x",
  )
  println(
    "BENCH|empty_alloc_kb|standalone=${mc.standaloneEmptyAllocBytes / 1024}|shared=${mc.sharedEmptyAllocBytes / 1024}|ratio=${"%.2f".format(mc.standaloneEmptyAllocBytes.toDouble() / mc.sharedEmptyAllocBytes)}x",
  )
  println(
    "BENCH|loaded_used_kb|standalone=${mc.standaloneLoadedUsedBytes / 1024}|shared=${mc.sharedLoadedUsedBytes / 1024}|ratio=${"%.2f".format(mc.standaloneLoadedUsedBytes.toDouble() / mc.sharedLoadedUsedBytes)}x",
  )
  println(
    "BENCH|loaded_alloc_kb|standalone=${mc.standaloneLoadedAllocBytes / 1024}|shared=${mc.sharedLoadedAllocBytes / 1024}|ratio=${"%.2f".format(mc.standaloneLoadedAllocBytes.toDouble() / mc.sharedLoadedAllocBytes)}x",
  )
  println(
    "BENCH|rss_delta_kb|standalone=${mc.standaloneRssDeltaKb}|shared=${mc.sharedRssDeltaKb}",
  )
}
