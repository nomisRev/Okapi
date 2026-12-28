import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;

// The diagnostic JVM disables TLABs and records 512 plain calls. Sampled runs use normal TLABs.
class AllocationSites {
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            var bytes = new HashMap<String, Long>();
            try (var recording = new RecordingFile(Path.of(file))) {
                while (recording.hasMoreEvents()) {
                    var event = recording.readEvent();
                    var type = event.getEventType().getName();
                    boolean sample = type.equals("jdk.ObjectAllocationSample");
                    if (!sample && !type.equals("jdk.ObjectAllocationOutsideTLAB")) continue;
                    if (!event.getThread().getJavaName().equals("main") || event.getStackTrace() == null) continue;
                    for (var frame : event.getStackTrace().getFrames()) {
                        var method = frame.getMethod();
                        var owner = method.getType().getName();
                        if (owner.startsWith("jdk.jfr.")) break; // Recording.start and stop
                        if (!owner.startsWith("http.") && !owner.startsWith("experiment.")) continue;
                        var site = owner + "." + method.getName() + ":" + frame.getLineNumber();
                        var name = event.getClass("objectClass").getName();
                        bytes.merge(name + "  " + site, event.getLong(sample ? "weight" : "allocationSize"), Long::sum);
                        break;
                    }
                }
            }
            System.out.println(file);
            bytes.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .forEach(e -> System.out.printf(Locale.ROOT, "%12d  %s%n", e.getValue(), e.getKey()));
        }
    }
}
