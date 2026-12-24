package dev.carlink.launcher

internal object LauncherWorkers {
    private val pool = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(16),
        java.util.concurrent.ThreadFactory { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "CarLink-worker")
        }
    ).apply { allowCoreThreadTimeOut(true) }

    fun submit(work: () -> Unit): java.util.concurrent.Future<*>? {
        val task = object : java.util.concurrent.FutureTask<Unit>(java.util.concurrent.Callable<Unit> { work() }) {
            override fun done() {
                if (isCancelled) pool.remove(this)
            }
        }
        return try {
            pool.execute(task)
            task
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            task.cancel(false)
            null
        }
    }
}
