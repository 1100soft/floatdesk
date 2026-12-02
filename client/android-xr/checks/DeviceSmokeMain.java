/** Supply framework initialization absent from plain app_process, including Choreographer's IDs controller. */
public final class DeviceSmokeMain {
    public static void main(String[] args) throws Exception {
        android.os.Looper.prepareMainLooper();
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        java.lang.reflect.Method systemMain = activityThread.getDeclaredMethod("systemMain");
        systemMain.setAccessible(true);
        systemMain.invoke(null);
        if (args[0].equals("WindowFanoutSmoke")) {
            // Presented capture metadata is published on Android's main handler.
            // Keep that queue running while the smoke waits for compositor frames.
            var main = new android.os.Handler(android.os.Looper.getMainLooper());
            var result = new java.util.concurrent.CompletableFuture<Void>();
            Thread worker = new Thread(() -> {
                try {
                    WindowFanoutSmoke.main(new String[0]);
                    result.complete(null);
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                }
                main.post(() -> {
                    try {
                        result.join();
                        System.exit(0);
                    } catch (java.util.concurrent.CompletionException error) {
                        error.getCause().printStackTrace();
                        System.exit(1);
                    }
                });
            });
            worker.start();
            android.os.Looper.loop();
        } else {
            Class.forName(args[0]).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        }
    }
}
