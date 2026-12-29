import java.io.File;
import java.util.Objects;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;

// Linux JDK 17, run as source against the Toolkit desktop test classpath.
class CancelLoops {
    static void check(Request request) {
        Result result = new JUnitCore().run(request);
        if (!result.wasSuccessful() || result.getRunCount() != 1 || result.getIgnoreCount() != 0) {
            throw new AssertionError("Unexpected result of the cancellation test");
        }
    }

    static void snapshot(String label) {
        long workers = Thread.getAllStackTraces().keySet().stream()
            .filter(t -> t.isAlive() && t.getName().startsWith("DefaultDispatcher-worker-")).count();
        int descriptors = Objects.requireNonNull(new File("/proc/self/fd").list()).length;
        System.out.printf("%s,%d,%d%n", label, descriptors, workers);
    }

    public static void main(String[] args) throws Exception {
        Class<?> suite = Class.forName("com.niefigger.wptoolkit.generator.warp.MasqueStrategyCacheTest");
        Request test = Request.method(suite, "onlyVerifiedResultsSurviveAndBypassIsExplicit");
        for (int i = 0; i < 5; i++) check(test);
        System.out.println("point,fd,dispatcherWorkers");
        snapshot("warm");
        for (int i = 1; i <= 100; i++) {
            check(test);
            if (i % 20 == 0) snapshot(Integer.toString(i));
        }
        Thread.sleep(65_000L);
        snapshot("idle65s");
    }
}
