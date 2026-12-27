// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.crashreporter

/**
 * eDEX: OkHttp 5.5.1 bug (square/okhttp#9928, fixed by #9937, not released yet). When a TaskRunner worker
 * can't start another worker right after a task finished (the executor refuses or the thread can't be created),
 * the worker "finishes" the task a second time and `check(queue.activeTask === task)` in TaskRunner.afterRun
 * throws a bare "Check failed.", hiding the real error. It happens on an OkHttp background thread, after the
 * task's own work is done; killing the launcher for it takes the home screen down. Remove once OkHttp ships
 * the fix (bump past 5.5.1 and drop this).
 */
object OkHttpTaskRunnerBug {
    private const val TASK_RUNNER = "okhttp3.internal.concurrent.TaskRunner"

    fun matches(thread: Thread, t: Throwable): Boolean {
        if (t !is IllegalStateException || t.message != "Check failed.") return false
        if (thread === mainThread()) return false
        // R8 can outline the throw into a synthetic helper (seen as okio.Segment$$ExternalSyntheticBUOutline1),
        // so afterRun is the first or second frame, not always the top one.
        return t.stackTrace.take(3).any { it.className == TASK_RUNNER && it.methodName == "afterRun" }
    }

    private fun mainThread(): Thread? = runCatching { android.os.Looper.getMainLooper()?.thread }.getOrNull()
}
