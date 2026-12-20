package dev.rackrun.pool.ai

import dev.rackrun.pool.core.AiJob

/** A computer player's turn, written by [AiJob.encode]: the shot it plays, as [AiJob.shotLine] writes it. */
@OptIn(ExperimentalJsExport::class)
@JsExport
fun aiThink(job: String): String = AiJob.run(job)

fun main() {}
